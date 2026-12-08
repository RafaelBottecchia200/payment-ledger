package studio.ledger;

import java.util.Map;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Profile("!worker")
class PaymentApi {
    record Request(long amount) {}

    private final Ledger ledger;

    PaymentApi(Ledger ledger) {
        this.ledger = ledger;
    }

    @PostMapping("/api/wallets")
    @ResponseStatus(HttpStatus.CREATED)
    Map<String, UUID> create() {
        return Map.of("id", ledger.createWallet());
    }

    @GetMapping("/api/wallets/{id}")
    Map<String, Object> view(@PathVariable UUID id) {
        return ledger.view(id);
    }

    @PostMapping("/api/wallets/{id}/payments")
    @ResponseStatus(HttpStatus.ACCEPTED)
    Map<String, Object> submit(@PathVariable UUID id, @RequestHeader("Idempotency-Key") String key,
                               @RequestBody Request request) {
        validate(key, request.amount());
        return ledger.submit(id, key, request.amount());
    }

    static void validate(String key, long amount) {
        if (!key.matches("[a-zA-Z0-9._-]{1,100}") || amount < 1 || amount > 100_000_000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a valid key and amount in cents");
        }
    }
}
