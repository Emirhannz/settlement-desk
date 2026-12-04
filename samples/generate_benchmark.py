#!/usr/bin/env python3
"""Generate reproducible POS and provider CSVs without external services."""

import argparse
import csv
import json
from datetime import datetime, timedelta, timezone
from pathlib import Path

POS_COLUMNS = (
    "schemaVersion",
    "merchantId",
    "branchCode",
    "movementId",
    "paymentReference",
    "originalPaymentReference",
    "type",
    "occurredAt",
    "amountMinor",
    "currency",
)
PROVIDER_COLUMNS = (*POS_COLUMNS, "payoutId")
BRANCHES = ("CANKAYA", "ERYAMAN", "KECIOREN")
POS_DATE = "2026-12-08"
PROVIDER_DATE = "2026-12-09"
PAYOUT_ID = "BENCH-20261209"
LOCAL_OFFSET = timezone(timedelta(hours=3))
SALE_DAY_START = datetime(2026, 12, 8, 0, 0, tzinfo=LOCAL_OFFSET)
PAYOUT_TIME = "2026-12-09T08:00:00+03:00"
SECONDS_BEFORE_CUTOFF = 23 * 60 * 60
MISSING_INTERVAL = 100


def generate(count: int, output_dir: Path) -> dict[str, int | str]:
    output_dir.mkdir(parents=True, exist_ok=True)
    pos_path = output_dir / f"pos-{POS_DATE}.csv"
    provider_path = output_dir / f"provider-{PROVIDER_DATE}.csv"
    expected_path = output_dir / "expected.json"
    for path in (pos_path, provider_path, expected_path):
        if path.exists():
            raise FileExistsError(path)

    pos_total = 0
    provider_total = 0
    matched_count = 0
    with (
        pos_path.open("x", encoding="utf-8", newline="") as pos_file,
        provider_path.open("x", encoding="utf-8", newline="") as provider_file,
    ):
        pos_csv = csv.writer(pos_file, lineterminator="\n")
        provider_csv = csv.writer(provider_file, lineterminator="\n")
        pos_csv.writerow(POS_COLUMNS)
        provider_csv.writerow(PROVIDER_COLUMNS)

        for index in range(1, count + 1):
            branch = BRANCHES[(index - 1) % len(BRANCHES)]
            reference = f"B{index:06}"
            seconds_since_start = (index - 1) % SECONDS_BEFORE_CUTOFF
            timestamp = (SALE_DAY_START + timedelta(seconds=seconds_since_start)).isoformat()
            amount = 1000 + (index * 7919) % 99000

            pos_csv.writerow(
                (1, "DEMO", branch, f"S{index:06}", reference, "", "SALE", timestamp, amount, "TRY")
            )
            pos_total += amount

            # Leave every hundredth reference out of the complete provider report.
            if index % MISSING_INTERVAL == 0:
                continue
            provider_csv.writerow(
                (1, "DEMO", branch, f"P{index:06}", reference, "", "SALE", timestamp, amount, "TRY", PAYOUT_ID)
            )
            provider_total += amount
            matched_count += 1

        provider_csv.writerow(
            (1, "DEMO", "", "PAYOUT-BENCH", "", "", "PAYOUT", PAYOUT_TIME, provider_total, "TRY", PAYOUT_ID)
        )

    expected = {
        "currency": "TRY",
        "posReportDate": POS_DATE,
        "providerReportDate": PROVIDER_DATE,
        "payoutId": PAYOUT_ID,
        "posMovements": count,
        "providerMovements": matched_count,
        "providerRowsIncludingPayout": matched_count + 1,
        "matchedMovements": matched_count,
        "missingMovements": count - matched_count,
        "expectedNetMinor": pos_total,
        "computedProviderNetMinor": provider_total,
        "reportedNetMinor": provider_total,
        "expectedMinusReportedMinor": pos_total - provider_total,
    }
    with expected_path.open("x", encoding="utf-8") as expected_file:
        json.dump(expected, expected_file, indent=2)
        expected_file.write("\n")
    return expected


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--count", type=int, choices=(10000, 100000), required=True)
    parser.add_argument("--output-dir", type=Path, required=True)
    arguments = parser.parse_args()

    try:
        expected = generate(arguments.count, arguments.output_dir)
    except OSError as error:
        parser.exit(1, f"Could not create benchmark fixtures: {error}\n")
    print(json.dumps(expected, indent=2))


if __name__ == "__main__":
    main()
