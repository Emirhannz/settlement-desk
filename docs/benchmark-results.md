# Local benchmark results

Measured on December 4, 2026, on macOS 26.5.2 with an arm64 host (10 logical CPUs), Temurin 25 with a 1 GiB JVM heap, and a local PostgreSQL 18.1 instance. PostgreSQL reported an x86_64 executable. These runs did not use Docker CPU or memory limits. The Compose deployment and its 4-vCPU/8-GB budget require a separate measurement.

Each row is based on three runs from fresh databases. Both imports and reconciliation used their authenticated HTTP endpoints. The p95 column is the median of three run-level p95 values. Five authenticated readers sampled the paginated case list during reconciliation.

| POS movements | Provider movements | POS import | Provider import | Reconciliation | Total | POS rows/s | Case GET p95 |
|---:|---:|---:|---:|---:|---:|---:|---:|
| 10,000 | 9,900 | 1.32 s | 1.42 s | 0.52 s | 3.27 s | 7,605 | 9.70 ms |
| 100,000 | 99,000 | 5.68 s | 6.10 s | 2.14 s | 13.52 s | 17,595 | 4.95 ms |

The provider CSV also carries one payout control row. All six runs passed the independent count and money assertions. At the larger size there were 99,000 matched movements and 1,000 open cases. The expected, reported and difference amounts were 5,051,430,000, 5,000,490,000 and 50,940,000 kuruş. There were 145 and 559 overlapping read samples respectively across the three runs at each size. The total column is a median of per-run sums.

## Finding and fixing the bottlenecks

The first 100,000-row attempt exposed slow PostgreSQL plans during conflict detection and the attachment of payout evidence. Materializing only the filtered candidate rows, adding an index on staged movement identity, and joining evidence by indexed source keys addressed both hotspots.

On the final 100,000-row database, the open-case query returned 50 rows in both configurations. With the queue index temporarily removed, PostgreSQL scanned 1,000 matching cases and sorted the top 50 (0.183 ms execution, 21 shared buffer hits). With the index restored, it read the first 50 in index order (0.020 ms execution, 49 shared buffer hits). This is one local plan comparison and considers SQL execution time separately from HTTP latency.

## Recovery drill

The Java process was stopped with SIGKILL after PostgreSQL showed 1,000 committed staging rows. After starting against the original database and raw-file directory, the reviewer retried the original work ID. The import ended with 100,000 accepted rows, zero duplicate rows and the fixture's exact 5,051,430,000 kuruş total.
