# Settlement Desk

Settlement Desk matches a retailer's POS movements with payment-provider settlement reports. Finance operators upload CSVs and run reconciliation. Reviewers trace discrepancies to their source rows and record decisions with an audit trail.

## Start locally

Use Docker Engine with the Docker Compose plugin. The published application port binds to loopback. The included credentials and data are for this synthetic local demo.

```sh
cp .env.example .env
docker compose up --build --wait
```

Open [localhost:8080](http://localhost:8080). Sign in as `operator` or `reviewer` using the corresponding password from `.env`. PostgreSQL and raw uploads use separate named volumes, so `docker compose down` retains data. To practice on a separate database, set a distinct Compose project name and host port.

### Walk through the 750 TL case

1. As `operator`, upload [the POS file](samples/golden/pos-2026-12-01.csv) for **2026-12-01** and [the first provider file](samples/golden/provider-2026-12-02.csv) for **2026-12-02**. Wait for both imports to become ready.
2. Run reconciliation for POS business day **2026-12-01**, whose expected payout report is dated **2026-12-02**. The expected net is **95,500.00 TRY**, the provider reports **94,750.00 TRY**, and the open difference is **750.00 TRY** on `ODEME-4821`.
3. Upload [the second provider file](samples/golden/provider-2026-12-03.csv) for **2026-12-03**. Reconcile the same period using both provider files. The new report links the exact reference to the later payout and preserves the first run's figures.
4. As `reviewer`, open the case, check the source rows and record a reasoned decision. [Expected results](samples/golden/expected.json) are independent of the engine.

The totals describe what the provider reported. A third source, a bank statement, would be needed to confirm the cash landed in the account.

## Design

- `backend/` — Java 25, Spring Boot, Spring Batch, Spring Security, Flyway and PostgreSQL. HTTP requests persist work, and one batch worker processes the queue.
- `frontend/` — React, TypeScript and Vite. Nginx serves the UI and forwards API requests to Spring on the same origin.
- `samples/` — CSV contracts, independent expected results, edge fixtures and deterministic load data.
- [Operations and verification](docs/operations.md) — how to test, recover a job and measure performance.
- [Local benchmark results](docs/benchmark-results.md) — three measurements per dataset, a query-plan comparison and the recovery drill.

A source movement ID prevents duplicates across uploads. A separate shared reference connects POS and provider movements. A payout reference groups the provider's reported rows. Each run records its exact source inputs and policy version, so a late report adds new evidence without rewriting the original result.

This local learning product uses synthetic data. Its cutoff and fees are explicit demo rules. Live integrations, bank confirmation, multi-tenant deployment and automated failover are future work.
