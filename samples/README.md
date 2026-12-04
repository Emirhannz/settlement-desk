# Sample reports

These files describe a fictional three-branch retailer named DEMO. Reports use TRY minor units. A value of `75000` means 750.00 TL. Dates and payout rules belong to the fixture. Source files contain synthetic identifiers.

## Golden case

Upload the files in this order. Use the file date when the app asks for the report date.

| File | Source | Report date |
|---|---|---|
| `golden/pos-2026-12-01.csv` | POS | 2026-12-01 |
| `golden/provider-2026-12-02.csv` | PROVIDER | 2026-12-02 |
| `golden/provider-2026-12-03.csv` | PROVIDER | 2026-12-03 |

Run the initial reconciliation after the first provider report arrives. The POS recorded 100,000.00 TL of sales and a 3,000.00 TL refund. Apply the scenario's 1,500.00 TL fee for the first payout. The expected amount is **95,500.00 TL**. The provider's first report lists 99,250.00 TL of sales with the same refund and fee, giving the declared **94,750.00 TL**. Three sales and the refund match. The remaining sale, `ODEME-4821`, is **750.00 TL** and was expected in the first payout.

Upload the third file and continue the review. It lists the same `ODEME-4821` sale in payout `HAKEDIS-20261203`. The original 750.00 TL variance stays in the first payout record. The second report supplies evidence of which payout contains the movement. The two reported payouts sum to 95,500.00 TL. Reimporting either file keeps those amounts unchanged.

`golden/expected.json` contains the hand-checked amounts and outcomes. The provider payout lines are reported totals and are compared separately against the constituent sales, refunds, and fees.

## Edge cases

Use each case independently so the outcomes come from its specified inputs.

| Case | Files and dates | Expected outcome |
|---|---|---|
| Same amount, different references | `same-amount-pos.csv` on 2026-12-05 plus `same-amount-provider.csv` on 2026-12-06 | Both sides contain 750.00 TL. Each remains unmatched because the references differ. |
| Transaction copied into another file | Golden POS, then `repeated-pos.csv`, both on 2026-12-01 | Movement `C-0001` is recognized as a repeat. Sales do not increase. |
| Conflicting version of a movement | Golden POS, then `conflicting-pos.csv`, both on 2026-12-01 | Movement `C-0001` is reported as conflicting. The earlier 50,000.00 TL record remains authoritative for the original run. |
| Invalid rows | `invalid-pos.csv` on 2026-12-05 | One valid record, an invalid amount on line 3, and a refund missing its original reference on line 4. The two invalid rows do not contribute to totals. |
| Cutoff | `cutoff-pos.csv` on 2026-12-05 | At the synthetic 23:00 Istanbul cutoff boundary, 22:59:59 is expected on 2026-12-06 and 23:00:00 is expected on 2026-12-07. |
| Provider arithmetic variance | `same-amount-pos.csv` on 2026-12-05 plus `payout-total-mismatch-provider.csv` on 2026-12-06 | The 750.00 TL sale matches. Provider detail computes to 700.00 TL while its declared payout is 690.00 TL. The 10.00 TL difference is at payout level. |
| Two partial refunds | `partial-refunds-pos.csv` on 2026-12-05 plus `partial-refunds-provider.csv` on 2026-12-06 | The 500.00 TL sale and both refunds of 120.00 and 80.00 TL match individually. The reported net payout is 300.00 TL. |

## Benchmark reports

Run with Python 3.10 or later from the repository root. Choose `10000` or `100000` POS rows and a fresh output directory.

```sh
python3 samples/generate_benchmark.py --count 10000 --output-dir /tmp/settlement-10k
python3 samples/generate_benchmark.py --count 100000 --output-dir /tmp/settlement-100k
```

Upload `pos-2026-12-08.csv` as POS for 2026-12-08 and `provider-2026-12-09.csv` as PROVIDER for 2026-12-09. The provider report deliberately omits every hundredth movement. At 100,000 POS rows this produces 99,000 exact matches and 1,000 missing movements. The additional provider row is its complete payout summary. The generated `expected.json` records the expected counts and totals for comparison. This fixture measures processing and reconciliation of one payout with no fees or refunds. Use the golden and edge fixtures for those rules.
