package studio.ledger;

import java.util.UUID;
import java.util.concurrent.TimeUnit;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Configuration
@EnableScheduling
class Messaging {
    static final String QUEUE = "ledger.payments";
    static final String DEAD = "ledger.payments.dead";

    @Bean
    Declarables queues() {
        return new Declarables(QueueBuilder.durable(QUEUE).deadLetterExchange("")
            .deadLetterRoutingKey(DEAD).build(), QueueBuilder.durable(DEAD).build());
    }
}

@Component
@Profile("!worker")
class OutboxRelay {
    private static final Logger LOG = LoggerFactory.getLogger(OutboxRelay.class);
    private final JdbcTemplate db;
    private final RabbitTemplate rabbit;
    private final MeterRegistry meters;

    OutboxRelay(JdbcTemplate db, RabbitTemplate rabbit, MeterRegistry meters) {
        this.db = db;
        this.rabbit = rabbit;
        this.meters = meters;
        meters.gauge("ledger.outbox.pending", db,
            jdbc -> jdbc.queryForObject("SELECT count(*) FROM outbox WHERE sent_at IS NULL", Long.class));
    }

    @Scheduled(fixedDelayString = "${ledger.relay-delay:700}")
    @Transactional
    public void publish() {
        var ids = db.queryForList("""
            SELECT o.payment_id FROM outbox o JOIN payments p ON p.id=o.payment_id
            WHERE o.sent_at IS NULL ORDER BY p.created_at, o.payment_id LIMIT 16 FOR UPDATE OF o SKIP LOCKED
            """, UUID.class);
        for (UUID id : ids) {
            try {
                var correlation = new CorrelationData(UUID.randomUUID().toString());
                rabbit.convertAndSend("", Messaging.QUEUE, id.toString(), correlation);
                var confirm = correlation.getFuture().get(3, TimeUnit.SECONDS);
                if (!confirm.isAck() || correlation.getReturned() != null) {
                    throw new IllegalStateException("Broker did not route the payment");
                }
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception error) {
                meters.counter("ledger.publish.failures").increment();
                LOG.atWarn().addKeyValue("payment_id", id).log("Payment queued for relay retry");
                return;
            }
            db.update("UPDATE outbox SET sent_at=now() WHERE payment_id=?", id);
        }
    }
}

@Component
@Profile("worker | integration")
class PaymentWorker {
    private static final Logger LOG = LoggerFactory.getLogger(PaymentWorker.class);
    private final Ledger ledger;
    private final MeterRegistry meters;

    PaymentWorker(Ledger ledger, MeterRegistry meters) {
        this.ledger = ledger;
        this.meters = meters;
    }

    @RabbitListener(queues = Messaging.QUEUE)
    void consume(String payload, org.springframework.amqp.core.Message message) {
        UUID id = UUID.fromString(payload);
        String result = ledger.process(id, Boolean.TRUE.equals(message.getMessageProperties().isRedelivered()));
        meters.counter("ledger.deliveries", "outcome", result).increment();
        LOG.atInfo().addKeyValue("payment_id", id).addKeyValue("outcome", result).log("Processed payment delivery");
    }
}
