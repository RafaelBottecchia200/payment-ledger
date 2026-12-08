package studio.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("integration")
class PaymentFlowIT {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");
    @Container
    static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.1-alpine")
        .withAdminUser("ledger-test").withAdminPassword("ledger-test");

    @DynamicPropertySource
    static void connections(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.rabbitmq.host", RABBIT::getHost);
        registry.add("spring.rabbitmq.port", RABBIT::getAmqpPort);
        registry.add("spring.rabbitmq.username", RABBIT::getAdminUsername);
        registry.add("spring.rabbitmq.password", RABBIT::getAdminPassword);
    }

    @Autowired
    TestRestTemplate http;
    @Autowired
    RabbitTemplate rabbit;
    @Autowired
    Ledger ledger;

    @Test
    void concurrentPaymentsAndRepeatedDeliveriesPreserveTheLedger() throws Exception {
        String wallet = http.postForObject("/api/wallets", null, Map.class).get("id").toString();
        String endpoint = "/api/wallets/" + wallet + "/payments";
        String firstId;
        String secondId;
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(() -> send(endpoint, "order-a", 8000));
            var repeated = pool.submit(() -> send(endpoint, "order-a", 8000));
            var second = pool.submit(() -> send(endpoint, "order-b", 8000));
            assertThat(first.get().getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
            firstId = first.get().getBody().get("id").toString();
            assertThat(repeated.get().getBody().get("id")).isEqualTo(firstId);
            secondId = second.get().getBody().get("id").toString();
        }
        assertThat(send(endpoint, "order-a", 6000).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        await().atMost(Duration.ofSeconds(25)).untilAsserted(() ->
            assertThat(rows(wallet, "deliveries")).hasSize(2));
        String approved = rows(wallet, "entries").getFirst().get("payment_id").toString();
        assertThat(approved).isIn(firstId, secondId);
        rabbit.convertAndSend("", Messaging.QUEUE, approved);
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
            assertThat(rows(wallet, "deliveries")).anyMatch(row -> row.get("outcome").equals("DUPLICATE")));
        assertThat(rows(wallet, "entries")).hasSize(1);
        assertThat(ledger.wallet(UUID.fromString(wallet)).get("balance")).isEqualTo(2000L);
        assertThat(rows(wallet, "payments")).anyMatch(row -> row.get("status").equals("DECLINED"));
    }

    @SuppressWarnings("unchecked")
    private java.util.List<Map<String, Object>> rows(String id, String field) {
        return (java.util.List<Map<String, Object>>) ledger.view(UUID.fromString(id)).get(field);
    }

    private org.springframework.http.ResponseEntity<Map> send(String endpoint, String key, long cents) {
        HttpHeaders headers = new HttpHeaders();
        headers.set("Idempotency-Key", key);
        return http.postForEntity(endpoint, new HttpEntity<>(Map.of("amount", cents), headers), Map.class);
    }
}
