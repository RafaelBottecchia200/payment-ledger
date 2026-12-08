package studio.ledger;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class ValidationTest {
    @Test
    void requiresPositiveBoundedCentsAndSafeKeys() {
        assertDoesNotThrow(() -> PaymentApi.validate("checkout-01", 8000));
        assertThrows(ResponseStatusException.class, () -> PaymentApi.validate("checkout-01", 0));
        assertThrows(ResponseStatusException.class, () -> PaymentApi.validate("checkout-01", 100_000_001));
        assertThrows(ResponseStatusException.class, () -> PaymentApi.validate("bad key", 100));
    }
}
