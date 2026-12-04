# Operations and verification

## Development loop

The application targets Java 25, Node 24 and PostgreSQL 18. Compose includes the application dependencies. For frontend iteration, start `npm ci` and `npm run dev` from `frontend/`. Vite serves port 5173 and proxies `/api` to the local backend by default. For a native backend run, supply the PostgreSQL JDBC URL, user, password, demo account passwords and a writable `APP_RAW_DIR`.

Run the backend suite with `cd backend && ./mvnw verify` and a disposable PostgreSQL database configured as described below. Frontend checks are `npm run lint`, `npm run typecheck`, `npm run test` and `npm run build`. To check the whole interface after starting Compose, install Chromium with `npx playwright install chromium` and run `npm run test:e2e` from `frontend/`. CI exercises the same stages and reports container logs and browser traces on failure.

## Recovery

Run recovery only after the previous worker process has stopped. Take the work ID from the job detail or its structured log. The original import or reconciliation is the unit of retry. Creating a new run with a different input manifest is a separate business operation. Retain the input volume and database during recovery.

## Performance

Keep the dataset and Docker resource allocations constant when making comparisons. Use the fixed seed at 10,000 and 100,000 requested source movements. Observe upload transfer, parsing and reconciliation separately. Start each measured write run with a fresh database so deduplication does not turn subsequent runs into replays. Record wall times, rows/s, operating system and architecture, allocated CPU and memory, PostgreSQL version and API read p95 with five concurrent readers.

Use `EXPLAIN (ANALYZE, BUFFERS)` on the same scoped query/data before and after changing an index. Compare result counts and the execution plan as well as runtime. For optional tuning, start with a workload-specific index or JDBC batch size before trying bulk `COPY` or partitioning. Performance targets are 120 seconds for the two imports and reconciliation at 100,000 movements per source and 500 ms read p95 on a declared 4-vCPU, 8-GB container budget. Measurements made under other resource settings are labeled accordingly.

## Scope and extensions

The hash prevents duplicate file intake within the same source scope. The persistent movement identity protects amounts across different files. Run snapshots and case evidence preserve history. The design starts with one worker, local file storage and PostgreSQL. An independent worker and shared object storage are the next operational boundaries when resource isolation becomes useful. Adding a bank, REST or SOAP adapter should keep movement comparison rules inside the reconciliation module.

Generate benchmark input and run the HTTP measurement against a clean instance:

```sh
python3 samples/generate_benchmark.py --count 100000 --output-dir /tmp/settlement-100k
APP_OPERATOR_PASSWORD=settlement-local-operator \
  python3 scripts/benchmark.py --fixture-dir /tmp/settlement-100k --base-url http://127.0.0.1:8080
```

Use a fresh Compose project or database for each repetition. Run
`psql -v business_date=2026-12-08 -f scripts/explain_cases.sql`
on the disposable benchmark database after the HTTP measurement. The comparison
temporarily removes only the queue index inside a transaction and rolls it back.

### Retry a stopped job

In the one-backend local installation, restart the backend after confirming the old process is gone. The worker marks interrupted jobs **Kurtarma bekliyor**. Sign in as the reviewer, open the import or run, and select **Yeniden dene**. The retry endpoint queues the original work ID and Spring Batch uses the saved checkpoint. Other roles can inspect the job without retrying it.

When verifying this experimentally, record the committed row count before killing the backend. Restart it with the same database and raw-file volume and compare final accepted row count and total minor units with the fixture.

## HTTP contract and fixture conventions

- Authentication uses `/api/v1/auth/csrf`, `/auth/login`, `/auth/session` and `/auth/logout` with a same-origin session.
- `POST /api/v1/imports` takes multipart `file`, `source` (`POS` or `PROVIDER`) and `reportDate`. It returns the import ID and `Location`.
- `POST /api/v1/runs` takes `businessDate` (the POS day), `posImportId` and `providerImportIds`. Supply the first expected payout report and, optionally, later reports. The UI prompts for the first report when it is unavailable.
- Inspect `/api/v1/cases/{id}`. To close as a reviewer, POST `{ "decision": "CLOSE", "reason": "..." }` to `/decisions` with `If-Match: "<version>"`. Successful decisions are stored with audit events.
- Read lists use bounded offset pages and return the next offset in `X-Next-Offset` when more rows exist.
- The fixture contract uses integer minor units in CSV. A provider report must end in a single `PAYOUT` control record. The import caps are 50 MiB, 500,000 data rows and 16,384 characters per physical row. [Samples](../samples/README.md) lists the fields and fixtures.

For a backend suite outside CI, start a disposable PostgreSQL database and set `SETTLEMENT_TEST_JDBC_URL`, `SETTLEMENT_TEST_DB_USERNAME` and `SETTLEMENT_TEST_DB_PASSWORD` before running `./mvnw verify`. The suite creates an isolated schema for each invocation.

## Native demo on macOS

Run `./scripts/dev-local.sh` from the repository. The script starts PostgreSQL if needed, checks local ports, installs frontend dependencies when the lockfile changes, and starts the Java API and Vite in the same terminal. Stop the app processes with Ctrl+C. If you already have `sddev` aliased to this script, `sddev` takes the same arguments.

For a fresh local PostgreSQL installation, create the demo role and database once with your PostgreSQL admin account.

```sh
psql -h 127.0.0.1 -d postgres
```

```sql
CREATE ROLE settlement LOGIN PASSWORD 'settlement-local-db';
CREATE DATABASE settlement OWNER settlement;
```

Install the [.NET 11 SDK](https://dotnet.microsoft.com/download/dotnet/11.0) and check `dotnet --version` before starting the integrated demo. The local SOAP service listens on `127.0.0.1:8081` and the .NET bank API on `127.0.0.1:5080`.

```sh
./scripts/dev-local.sh --integrations
```

To run the same configuration with Docker Compose, set both internal source URLs and enable the integration profile.

```sh
APP_INTEGRATION_SOAP_URL=http://legacy-soap:8081/ws \
APP_INTEGRATION_BANK_URL=http://bank-rest:5080 \
docker compose --env-file .env.example --profile integrations up --build --wait
```

With Spring, both demo sources and Vite running, test the browser flow from `frontend/`. Use a separate test database for repeatable results.

```sh
SETTLEMENT_E2E_INTEGRATIONS=1 PLAYWRIGHT_BASE_URL=http://127.0.0.1:5173 npm run test:e2e
```

The .NET endpoint contract tests can run without PostgreSQL.

```sh
cd bank-rest
dotnet test SettlementDesk.Bank.Tests
```

## Inspect bank requests in Aspire

From the repo root run `./scripts/dev-local.sh --aspire`, or `sddev --aspire` if you have the local alias. This starts the same SOAP and .NET demos plus the standalone Aspire 17 dashboard using the pinned npm CLI. Docker is optional. Open the browser login link printed by Aspire in the terminal. The dashboard listens on port 18888. Java and .NET export telemetry to its OTLP/HTTP endpoint on port 4318. The startup process exits when one of the required demo processes stops.

1. Open Settlement Desk and choose **Banka doğrulaması → .NET banka servisi**. Import the 3 December 2026 statement.
2. In Aspire, open **Traces** and search for `/api/v1/integrations/bank-statement`. Open the original request. It contains the outbound Spring HTTP call, the ASP.NET Core request and the later `settlement.bank.work` span. A duplicate import returns the existing job, so inspect the first request to see all three.
3. On the work span, inspect `settlement.work.queue_ms` for time from enqueue to claim. On the .NET span, inspect request duration for the remote service. The separate bank check request also produces a traced batch job.
4. To make .NET latency visible, restart with `BankDemo__ResponseDelayMs=1250 ./scripts/dev-local.sh --aspire`. To increase the worker polling interval for a queue demo, restart with `APP_BATCH_POLL_MS=4000 ./scripts/dev-local.sh --aspire` and import a fresh statement. The actual queue wait also depends on when the request arrives between polls.

Aspire runs as a local OTLP viewer. The app still starts with `sddev` or `sddev --integrations`. Trace sampling and metrics export are enabled by the Aspire profile for this demo. The queue stores only the sampled W3C trace header, so the worker can continue the trace after the original HTTP request has returned. [Aspire standalone dashboard](https://aspire.dev/dashboard/standalone/) and [Spring Boot tracing](https://docs.spring.io/spring-boot/reference/actuator/tracing.html) document the two sides of this connection.
