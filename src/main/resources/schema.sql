CREATE TABLE IF NOT EXISTS wallets (
    id UUID PRIMARY KEY,
    balance BIGINT NOT NULL CHECK (balance >= 0),
    version BIGINT NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS payments (
    id UUID PRIMARY KEY,
    wallet_id UUID NOT NULL REFERENCES wallets(id),
    request_key VARCHAR(100) NOT NULL,
    amount BIGINT NOT NULL CHECK (amount > 0),
    status TEXT NOT NULL CHECK (status IN ('PENDING', 'APPROVED', 'DECLINED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE(wallet_id, request_key)
);
CREATE TABLE IF NOT EXISTS outbox (
    payment_id UUID PRIMARY KEY REFERENCES payments(id),
    sent_at TIMESTAMPTZ
);
CREATE INDEX IF NOT EXISTS outbox_pending ON outbox(payment_id) WHERE sent_at IS NULL;
CREATE TABLE IF NOT EXISTS ledger_entries (
    payment_id UUID PRIMARY KEY REFERENCES payments(id),
    wallet_id UUID NOT NULL REFERENCES wallets(id),
    amount BIGINT NOT NULL CHECK (amount > 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE TABLE IF NOT EXISTS deliveries (
    id BIGSERIAL PRIMARY KEY,
    payment_id UUID NOT NULL REFERENCES payments(id),
    outcome TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS deliveries_payment ON deliveries(payment_id, id DESC);
