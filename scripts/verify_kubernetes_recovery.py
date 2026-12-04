#!/usr/bin/env python3
"""Verify that the disposable CI cluster retains an import and reconciliation after a restart."""

import argparse
import hashlib
import json
import os
import subprocess
from pathlib import Path
from uuid import UUID

from benchmark import ApiClient, Upload, multipart


KUBECTL = ["kubectl", "--context", "kind-settlement-ci", "--namespace", "settlement-ci"]
GOLDEN = Path(__file__).resolve().parents[1] / "samples" / "golden"


def kube(*arguments: str) -> str:
    return subprocess.check_output([*KUBECTL, *arguments], text=True, timeout=250).strip()


def require(condition: bool, message: str) -> None:
    if not condition:
        raise RuntimeError(message)


def one(items: list, predicate, description: str) -> dict:
    matches = [item for item in items if predicate(item)]
    require(len(matches) == 1, f"{description}: expected one record, got {len(matches)}")
    return matches[0]


def client(base_url: str) -> ApiClient:
    result = ApiClient(base_url, request_timeout=10)
    result.login("operator", os.environ["APP_OPERATOR_PASSWORD"])
    return result


def backend_pod_uid() -> str:
    pods = json.loads(kube("get", "pods", "-l", "app=backend", "-o", "json"))["items"]
    pod = one(pods, lambda item: not item["metadata"].get("deletionTimestamp"), "Backend Pod")
    require(
        any(condition["type"] == "Ready" and condition["status"] == "True"
            for condition in pod["status"].get("conditions", [])),
        "Backend Pod is not ready",
    )
    return pod["metadata"]["uid"]


def raw_hash(import_id: str) -> str:
    filename = f"/data/raw/{UUID(import_id)}.csv"
    return kube("exec", "deployment/backend", "--", "sha256sum", filename).split()[0]


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("base_url")
    arguments = parser.parse_args()

    expected = json.loads((GOLDEN / "expected.json").read_text())
    fixture = Upload("POS", expected["posReportDate"], GOLDEN / "pos-2026-12-01.csv", 5)
    before = client(arguments.base_url)

    def matches_import(record: dict) -> bool:
        return record["source"] == fixture.source and record["filename"] == fixture.path.name

    item = one(before.request("GET", "/imports"), matches_import, "Golden POS import")
    item_id = item["id"]
    item_path = f"/imports/{item_id}"
    import_before = before.request("GET", item_path)
    require(import_before["acceptedRows"] == fixture.expected_rows, "Golden POS import row count differs")
    require(import_before["status"] == "COMPLETED", "Golden POS import is incomplete")
    expected_hash = hashlib.sha256(fixture.path.read_bytes()).hexdigest()
    require(raw_hash(item_id) == expected_hash, "Golden POS file differs before restarting")

    run = one(
        before.request("GET", "/runs"),
        lambda record: record["posImportId"] == item_id and len(record["providerImportIds"]) == 1,
        "First golden reconciliation",
    )
    run_path = f"/runs/{run['id']}"
    run_before = before.request("GET", run_path)
    payout = expected["firstPayout"]
    for field, expected_minor in (
        ("expectedMinor", payout["expectedNetMinor"]),
        ("reportedMinor", payout["reportedNetMinor"]),
        ("differenceMinor", payout["expectedMinusReportedMinor"]),
    ):
        require(str(run_before[field]) == str(expected_minor), f"{field}: unexpected golden amount")

    previous_uid = backend_pod_uid()
    print(f"Replacing backend Pod {previous_uid}", flush=True)
    kube("rollout", "restart", "deployment/backend")
    kube("rollout", "status", "deployment/backend", "--timeout=240s")
    new_uid = backend_pod_uid()
    require(new_uid != previous_uid, "Deployment did not create a new backend Pod")

    # Spring Security sessions are kept in memory. Log in again on the new Pod.
    after = client(arguments.base_url)
    require(after.request("GET", item_path) == import_before, "Restart changed or lost the import")
    require(after.request("GET", run_path) == run_before, "Restart changed or lost the reconciliation")
    require(raw_hash(item_id) == expected_hash, "Restart changed or lost the raw POS file")

    body, content_type = multipart(fixture)
    headers = after.csrf_headers() | {"Content-Type": content_type}
    duplicate = after.request("POST", "/imports", body, headers, status=202)
    require(duplicate["id"] == item_id, "Duplicate upload created a new import after restarting")
    one(after.request("GET", "/imports"), matches_import, "Golden POS import after replay")

    print(f"New backend Pod {new_uid}: the 750 TL result, original CSV hash and import ID survived.")


if __name__ == "__main__":
    main()
