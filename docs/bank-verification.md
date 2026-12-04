# Bank verification

The retailer has two distinct reconciliation questions. POS reconciliation asks whether card movements make it into the provider's payout report. Bank verification asks whether that reported payout appears in the retailer's bank account. In the golden demo the first provider report states 94,750 TRY. A bank receipt for 94,500 TRY opens a 250 TRY bank case. The original 750 TRY late provider movement has its own case and review history.

## Sources and contracts

| Source | Interface | What Settlement Desk imports |
| --- | --- | --- |
| Store register | CSV upload | Sales and refunds |
| Legacy provider | CSV or SOAP 1.1, document/literal | Settlement movements and the payout footer |
| Demo bank | CSV, ISO 20022 camt.053 XML or ASP.NET Core REST | Booked credit/debit movements and evidence of statement completeness |

The legacy server publishes `/ws/settlement.wsdl` and `/ws/settlementTypes.xsd`. The operation is `GetSettlementReport` for account `DEMO`. The .NET service offers `GET /api/v1/bank-statements/DEMO-TRY-01/{statementDate}`, an OpenAPI 3.2 document at `/openapi/v1.json`, and `/health`. Both providers serve versioned demo data and run on loopback by default. Provider reports are available for 2–3 December 2026, and bank statements for 2–4 December 2026. A missing date returns an explicit SOAP or REST error.

Spring imports upstream data through these same canonical contracts as uploaded files. The caller sets the report date. The trusted endpoint addresses come from deployment configuration. Both connectors use a 2-second connection timeout, a 5-second read timeout and a 2 MiB response cap. The SOAP adapter validates response payloads against the XSD and checks the closing payout before conversion. The bank adapter checks account, date, currency and declared entry count before normalizing to CSV. CSV and connector inputs with the same canonical bytes share an import ID and preserve the first import's provenance.

The bank CSV contract lives in [the fixture folder](../samples/bank/). Every line has the account code, statement date and currency. A valid statement ends with one `STATEMENT` line and the number of entries above it. A statement with zero entries is complete when it has a valid footer. Amounts are positive integer kuruş values, with direction recorded separately. Each bank import is bounded to 10,000 movements and 2 MiB.

## ISO 20022 XML

In **Banka doğrulaması**, choose **ISO 20022 camt.053 XML** and set the statement date. The application stores the original XML, validates it offline against the bundled `camt.053.001.14` XSD and sends normalized movements through the usual bank checks. The evidence points to the original filename and the numbered `Ntry` movement within that file. Identical XML replayed for the same account and date reuses the import ID. CSV, REST and XML share the same bank movement identity when the statement sources use the same movement identifier.

The demo profile supports one complete statement for `DEMO-TRY-01` in TRY, with booked entries, an opening booked balance (OPBD) and a reconcilable closing booked balance (CLBD). If present, pagination must identify a complete first page and the statement period must cover the selected day. A movement uses `AcctSvcrRef` or `NtryRef` for its stable identity. A single non-reversal transaction can match a payout by its exact `EndToEndId`. Reference-less entries, reversals and combined transactions can appear as review evidence. Missing page, date, balance or schema checks prevent the statement from expanding coverage. Regional profile variations and other camt versions need their own contract mapping.

1. Choose the 2 December provider report and upload [2 December XML with zero movements](../samples/camt053/bank-2026-12-02.xml).
2. Upload [3 December XML without a payout reference](../samples/camt053/bank-2026-12-03-unreferenced.xml). Select both statements and verify **Banka referansı incelenmeli**.
3. Upload [3 December XML with the payout reference](../samples/camt053/bank-2026-12-03.xml). Select the 2 December statement and this version of 3 December. Verify **Bankada doğrulandı** and **XML hareketi 1** as the source.
4. Try [3 December XML with an inconsistent closing balance](../samples/camt053/bank-2026-12-03-invalid-balance.xml). Its syntax matches the schema. The balance check makes it ineligible for a bank run.

The bundled schema is an ISO 20022 repository snapshot. See [schema attribution and provenance](../backend/src/main/resources/contracts/iso20022/README.md).

## Decision rules

A bank run compares one completed, clean provider import with one payout footer against up to 15 dated bank statements. Select at most one statement per date, starting at the payout report date. Settlement Desk matches a booked TRY credit by account and exact payout reference. Matching never uses amount alone. The demo due date is **the calendar day after the payout report date**. The bank deadline policy is local demo data and includes weekends and holidays.

| Result | When it applies |
| --- | --- |
| `WAITING` | No matching credit and either the payout day or the day after lacks a complete selected statement |
| `MISSING` | Both required statements are complete and neither contains a matching credit |
| `MISMATCH` | One matching credit has a different amount |
| `AMBIGUOUS` | More than one distinct matching credit appears in the selected statements |
| `UNRESOLVED_REFERENCE` | Both required statements are complete and an equal-amount credit lacks a usable reference. The related movement is shown for review and the verified bank amount remains unset. |
| `VERIFIED` | One matching credit equals the reported payout and was booked by the due date |
| `VERIFIED_LATE` | One matching credit equals the reported payout and was booked after the due date |

Runs keep their exact provider row and bank statement IDs. An identical selection reuses the original run. A different statement selection creates a new snapshot. The bank case is keyed by account and payout reference, with its own history. A missing, ambiguous or mismatched outcome opens a case. A subsequent successful bank check records evidence. Reviewers close cases with a reason and a version check. A previously seen finding with the same evidence leaves the recorded decision in place.

## Demo file combinations

Use the [2 December provider report](../samples/golden/provider-2026-12-02.csv) or pull it with SOAP.

| Expected result | Bank statements to add and select |
| --- | --- |
| Waiting | [2 December, empty](../samples/bank/bank-2026-12-02.csv) |
| Missing | 2 December empty and [3 December, empty](../samples/bank/bank-2026-12-03-empty.csv) |
| Mismatch of 250 TRY | 2 December empty and [3 December, mismatch](../samples/bank/bank-2026-12-03-mismatch.csv) |
| Ambiguous | 2 December empty and [3 December, two credits](../samples/bank/bank-2026-12-03-ambiguous.csv) |
| Verified | 2 December empty and [3 December, correct](../samples/bank/bank-2026-12-03.csv) |
| Verified late | 2 December empty, 3 December empty and [4 December, late](../samples/bank/bank-2026-12-04-late.csv) |

To verify the later provider payout after the original 750 TRY demo, use the [3 December provider report](../samples/golden/provider-2026-12-03.csv) and [4 December bank statement](../samples/bank/bank-2026-12-04.csv). Both the banking and POS steps retain their individual source evidence.

## Deployment boundaries

Bank imports and checks use the existing PostgreSQL queue and Spring Batch. A single worker publishes runs and case events transactionally. Raw files are retained in the same local store as POS and provider uploads. The API paginates statement, run and case listings. The demo covers one TRY account, one provider, a single payout footer per selected report, and one matching credit per payout. Real provider onboarding, bank calendars, split credits and tenant-specific policies would require expanded contracts and verification.
