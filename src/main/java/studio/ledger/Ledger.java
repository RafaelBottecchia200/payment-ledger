package studio.ledger;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class Ledger {
    private final JdbcTemplate db;

    Ledger(JdbcTemplate db) {
        this.db = db;
    }

    UUID createWallet() {
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO wallets(id, balance) VALUES (?, 10000)", id);
        return id;
    }

    Map<String, Object> wallet(UUID id) {
        List<Map<String, Object>> rows = db.queryForList("SELECT * FROM wallets WHERE id=?", id);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Wallet not found");
        }
        return rows.getFirst();
    }

    @Transactional
    Map<String, Object> submit(UUID wallet, String key, long amount) {
        wallet(wallet);
        UUID id = UUID.randomUUID();
        int inserted = db.update("""
            INSERT INTO payments(id, wallet_id, request_key, amount, status)
            VALUES (?, ?, ?, ?, 'PENDING') ON CONFLICT(wallet_id, request_key) DO NOTHING
            """, id, wallet, key, amount);
        if (inserted == 1) {
            db.update("INSERT INTO outbox(payment_id) VALUES (?)", id);
        }
        var payment = db.queryForMap("SELECT * FROM payments WHERE wallet_id=? AND request_key=?", wallet, key);
        if (((Number) payment.get("amount")).longValue() != amount) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Key already used with a different amount");
        }
        return payment;
    }

    @Transactional
    String process(UUID id, boolean redelivered) {
        var payment = db.queryForMap("SELECT * FROM payments WHERE id=? FOR UPDATE", id);
        String outcome = "DUPLICATE";
        if ("PENDING".equals(payment.get("status"))) {
            UUID wallet = (UUID) payment.get("wallet_id");
            long amount = ((Number) payment.get("amount")).longValue();
            outcome = debit(wallet, amount) ? "APPROVED" : "DECLINED";
            if ("APPROVED".equals(outcome)) {
                db.update("INSERT INTO ledger_entries(payment_id, wallet_id, amount) VALUES (?, ?, ?)",
                    id, wallet, amount);
            }
            db.update("UPDATE payments SET status=? WHERE id=?", outcome, id);
        }
        db.update("INSERT INTO deliveries(payment_id, outcome) VALUES (?, ?)",
            id, redelivered ? outcome + " (redelivered)" : outcome);
        return outcome;
    }

    private boolean debit(UUID id, long amount) {
        for (int attempt = 0; attempt < 8; attempt++) {
            var wallet = wallet(id);
            long balance = ((Number) wallet.get("balance")).longValue();
            if (balance < amount) {
                return false;
            }
            int changed = db.update("UPDATE wallets SET balance=balance-?, version=version+1 WHERE id=? AND version=?",
                amount, id, wallet.get("version"));
            if (changed == 1) {
                return true;
            }
        }
        throw new IllegalStateException("Wallet contention exceeded the retry budget");
    }

    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    Map<String, Object> view(UUID id) {
        return Map.of("wallet", wallet(id),
            "payments", db.queryForList("SELECT * FROM payments WHERE wallet_id=? ORDER BY created_at DESC LIMIT 30", id),
            "entries", db.queryForList("SELECT * FROM ledger_entries WHERE wallet_id=? ORDER BY created_at DESC LIMIT 30", id),
            "deliveries", db.queryForList("""
                SELECT d.* FROM deliveries d JOIN payments p ON p.id=d.payment_id
                WHERE p.wallet_id=? ORDER BY d.id DESC LIMIT 50
                """, id));
    }
}
