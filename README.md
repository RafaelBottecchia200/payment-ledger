# Payment Ledger

![Java](https://img.shields.io/badge/Java-21-1d3656) ![Spring Boot](https://img.shields.io/badge/Spring_Boot-3.5-397456) ![Verify](https://github.com/RafaelBottecchia200/payment-ledger/actions/workflows/ci.yml/badge.svg) ![License](https://img.shields.io/badge/license-MIT-536176)

A simulated BRL wallet with asynchronous settlement, a transactional outbox and an auditable debit ledger.

![Settlement console showing one debit and a BRL 20.00 balance](docs/settlement-console.png)

## Why I built this

A payment request can arrive twice, two purchases can compete for the same funds and a broker can be temporarily unavailable. I wanted a small system where those failures can be reproduced and the outcome verified directly against the balance, delivery history and debit ledger.

## Getting started

Install Docker with the Compose plugin. From the repository root:

```sh
docker compose up --build
```

Open <http://localhost:8080>. Each new test wallet starts with BRL 100.00. Prometheus is available at <http://localhost:9090>. The demo uses simulated funds and binds published ports to loopback.

### Demonstrate recovery and concurrency

1. Click **Run two competing BRL 80 payments**. One payment should settle as approved, the other as declined. The wallet ends with BRL 20.00 and one ledger entry.
2. Open a new wallet and submit the same request twice. The same idempotency key and amount resolve to one payment ID. Keep the key and change the amount to see HTTP 409.
3. Run `docker compose stop worker`, open a new wallet and submit a payment. The request stays pending while the worker is stopped. Run `docker compose start worker` to settle it.
4. Run `docker compose stop rabbit` and submit a payment on a wallet with sufficient funds. The API accepts it and records an outbox row. Run `docker compose start rabbit` and watch the payment settle.

## Architecture

```mermaid
flowchart LR
    UI["Console / HTTP client"] --> API["Payment API"]
    API --> DB[("PostgreSQL")]
    DB --> Relay["Outbox relay"]
    Relay -->|"Confirmed publication"| Queue["RabbitMQ"]
    Queue --> Worker["Settlement worker"]
    Worker -->|"Commit before acknowledgment"| DB
    Queue -->|"Retries exhausted"| Dead["Dead-letter queue"]
```

The API and worker run as separate processes built from the same Spring Boot image. The API exposes HTTP and runs the relay. The worker consumes queue messages and exposes metrics within the Compose network.

| Concern | Implementation and trade-off |
| --- | --- |
| Repeat HTTP requests | The unique wallet/key constraint arbitrates concurrent requests. Retries with the original amount return the existing payment and its current status. |
| Broker outage | The API writes the payment and outbox row in one database transaction. The relay uses a bounded batch and PostgreSQL row locks with SKIP LOCKED. It marks a row sent only after confirmation and checks for unroutable messages. Holding the locks through confirmation simplifies recovery and bounds concurrency per batch. |
| Duplicate messages | Publishing can repeat if the relay stops after broker confirmation. The worker locks the payment row and applies a terminal-status check. The debit table independently enforces one entry per payment. |
| Competing charges | Integer cents avoid rounding in storage. A balance version check and bounded retries arbitrate concurrent debits. Payment status, balance, debit and delivery record commit together. |
| Poison messages | Five consumer attempts use exponential backoff before rejection to a durable dead-letter queue. A terminal handler failure can leave a payment pending for operator investigation. |
| Deployment footprint | PostgreSQL and RabbitMQ are shared within one local Compose deployment. This setup demonstrates recovery from application and broker interruptions. Replication, authentication and an operator redrive workflow would be separate deployment concerns. |

## API and observability

- `POST /api/wallets` creates a funded test wallet.
- `POST /api/wallets/{id}/payments` accepts `{"amount":8000}` with an `Idempotency-Key` header. Amounts are integer BRL cents.
- `GET /api/wallets/{id}` returns the balance and recent payments, ledger entries and processed deliveries.
- Spring Boot emits ECS JSON logs. Prometheus scrapes both processes. Inspect `ledger_outbox_pending`, `ledger_publish_failures_total` and `ledger_deliveries_total`. A delivery record represents a transaction that committed, including successful deduplication.
- Inspect process logs with `docker compose logs -f api worker`.

## Verification

```sh
mvn verify
```

Java 21 and a Docker daemon are required for the full suite. Checkstyle runs during validation. The unit test checks API input boundaries. The Testcontainers integration test starts real PostgreSQL and RabbitMQ, submits concurrent HTTP payments, checks a conflicting key reuse and sends a duplicate RabbitMQ message. It asserts a single debit and a final balance of BRL 20.00. GitHub Actions runs verification and builds the Docker image on pushes and pull requests.

## Screenshots and recordings

The screenshot above shows the competing-payments scenario. Replace `docs/settlement-console.png` to update it. A short broker-outage and recovery walkthrough can be saved as `docs/outbox-recovery.gif`.

## License

[MIT](LICENSE)
