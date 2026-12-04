#!/usr/bin/env python3
"""Measure fresh Settlement Desk imports and reconciliation against local fixtures."""

import argparse
import json
import math
import os
import sys
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass
from datetime import date
from http.cookiejar import CookieJar
from pathlib import Path
from threading import Barrier, BrokenBarrierError, Event
from time import perf_counter, sleep
from typing import Any
from urllib.error import HTTPError, URLError
from urllib.parse import quote, urlencode
from urllib.request import HTTPCookieProcessor, Request, build_opener
from uuid import uuid4

READER_COUNT = 5
READER_INTERVAL_SECONDS = 0.05
ACTIVE_STATUSES = {"QUEUED", "RUNNING"}


class BenchmarkError(RuntimeError):
    """The benchmark could not produce a valid fresh measurement."""


class ApiClient:
    def __init__(self, base_url: str, request_timeout: float):
        self.base_url = base_url.rstrip("/") + "/api/v1"
        self.request_timeout = request_timeout
        self.opener = build_opener(HTTPCookieProcessor(CookieJar()))

    def request(
        self,
        method: str,
        path: str,
        body: bytes | None = None,
        headers: dict[str, str] | None = None,
        *,
        status: int = 200,
    ) -> Any:
        request = Request(self.base_url + path, data=body, headers=headers or {}, method=method)
        try:
            with self.opener.open(request, timeout=self.request_timeout) as response:
                if response.status != status:
                    raise BenchmarkError(
                        f"{method} {path}: expected HTTP {status}, got {response.status}"
                    )
                response_body = response.read()
        except HTTPError as error:
            detail = error.read(600).decode("utf-8", errors="replace")
            raise BenchmarkError(f"{method} {path}: HTTP {error.code}: {detail}") from error
        except (URLError, TimeoutError) as error:
            raise BenchmarkError(f"{method} {path}: {error}") from error
        if not response_body:
            return None
        try:
            return json.loads(response_body)
        except ValueError as error:
            raise BenchmarkError(f"{method} {path}: response was not JSON") from error

    def csrf_headers(self) -> dict[str, str]:
        csrf = self.request("GET", "/auth/csrf")
        return {csrf["headerName"]: csrf["token"]}

    def login(self, username: str, password: str) -> None:
        headers = self.csrf_headers()
        headers["Content-Type"] = "application/x-www-form-urlencoded"
        body = urlencode({"username": username, "password": password}).encode()
        self.request("POST", "/auth/login", body, headers, status=204)


@dataclass(frozen=True)
class Upload:
    source: str
    report_date: str
    path: Path
    expected_rows: int


@dataclass(frozen=True)
class Measurement:
    started_at: float
    submitted_at: float
    completed_at: float
    result: dict[str, Any]

    def summarize(self, rows: int) -> dict[str, Any]:
        elapsed = self.completed_at - self.started_at
        return {
            "id": self.result["id"],
            "status": self.result["status"],
            "rows": rows,
            "httpSeconds": round(self.submitted_at - self.started_at, 6),
            "waitSeconds": round(self.completed_at - self.submitted_at, 6),
            "elapsedSeconds": round(elapsed, 6),
            "rowsPerSecond": round(rows / elapsed, 1),
        }


def multipart(upload: Upload) -> tuple[bytes, str]:
    boundary = f"settlement-bench-{uuid4().hex}"
    marker = f"--{boundary}\r\n".encode()
    parts = []
    for name, value in (("source", upload.source), ("reportDate", upload.report_date)):
        disposition = f'Content-Disposition: form-data; name="{name}"\r\n\r\n'
        parts.extend((marker, disposition.encode(), value.encode(), b"\r\n"))
    disposition = (
        f'Content-Disposition: form-data; name="file"; filename="{upload.path.name}"\r\n'
        "Content-Type: text/csv\r\n\r\n"
    )
    parts.extend(
        (marker, disposition.encode(), upload.path.read_bytes(), f"\r\n--{boundary}--\r\n".encode())
    )
    return b"".join(parts), f"multipart/form-data; boundary={boundary}"


def wait_for_completion(
    client: ApiClient,
    collection: str,
    submitted: dict[str, Any],
    prior_ids: set[str],
    timeout: float,
    poll_interval: float,
) -> dict[str, Any]:
    job_id = str(submitted["id"])
    path = f"{collection}/{quote(job_id, safe='')}"
    if job_id in prior_ids or submitted["status"] == "COMPLETED":
        raise BenchmarkError(
            f"{path}: server returned an existing job instead of fresh work. "
            "Use a fresh database or generate unused fixture report dates."
        )

    deadline = perf_counter() + timeout
    current = submitted
    while current["status"] in ACTIVE_STATUSES:
        remaining = deadline - perf_counter()
        if remaining <= 0:
            raise BenchmarkError(f"{path}: timed out after {timeout:g} seconds ({current['status']})")
        sleep(min(poll_interval, remaining))
        current = client.request("GET", path)
    if current["status"] != "COMPLETED":
        raise BenchmarkError(f"{path}: {current['status']}: {current.get('error') or 'job did not complete'}")
    return current


def check_values(stage: str, actual: dict[str, Any], expected: dict[str, int]) -> None:
    for name, value in expected.items():
        observed = actual.get(name)
        if not isinstance(observed, (str, int)) or isinstance(observed, bool) or str(observed) != str(value):
            raise BenchmarkError(f"{stage}: {name} expected {value}, got {observed!r}")


def measure_upload(client: ApiClient, upload: Upload, arguments: argparse.Namespace) -> Measurement:
    prior = client.request("GET", "/imports")
    body, content_type = multipart(upload)
    headers = client.csrf_headers()
    headers["Content-Type"] = content_type
    started_at = perf_counter()
    submitted = client.request("POST", "/imports", body, headers, status=202)
    submitted_at = perf_counter()
    result = wait_for_completion(
        client, "/imports", submitted, {str(job["id"]) for job in prior},
        arguments.job_timeout, arguments.poll_interval
    )
    completed_at = perf_counter()
    check_values(
        f"{upload.source} import",
        result,
        {
            "totalRows": upload.expected_rows,
            "acceptedRows": upload.expected_rows,
            "rejectedRows": 0,
            "duplicateRows": 0,
        },
    )
    return Measurement(started_at, submitted_at, completed_at, result)


def collect_latency(
    client: ApiClient, ready: Barrier, stopped: Event, request_timeout: float
) -> list[tuple[float, float]]:
    samples = []
    ready.wait(timeout=request_timeout)
    while not stopped.is_set():
        started_at = perf_counter()
        client.request("GET", "/cases")
        samples.append((started_at, perf_counter()))
        stopped.wait(READER_INTERVAL_SECONDS)
    return samples


def benchmark_run(
    client: ApiClient,
    reader_clients: list[ApiClient],
    payload: dict[str, Any],
    arguments: argparse.Namespace,
) -> tuple[Measurement, list[float]]:
    prior_runs = client.request("GET", "/runs")
    prior_ids = {str(run["id"]) for run in prior_runs}
    body = json.dumps(payload).encode()
    headers = client.csrf_headers()
    headers["Content-Type"] = "application/json"

    stopped = Event()
    ready = Barrier(len(reader_clients) + 1)
    with ThreadPoolExecutor(max_workers=len(reader_clients)) as pool:
        readers = [
            pool.submit(collect_latency, reader, ready, stopped, arguments.request_timeout)
            for reader in reader_clients
        ]
        try:
            ready.wait(timeout=arguments.request_timeout)
            started_at = perf_counter()
            submitted = client.request("POST", "/runs", body, headers, status=202)
            submitted_at = perf_counter()
            result = wait_for_completion(
                client, "/runs", submitted, prior_ids, arguments.job_timeout, arguments.poll_interval
            )
            completed_at = perf_counter()
        finally:
            stopped.set()

        latencies = [
            (finished - started) * 1000
            for reader in readers
            for started, finished in reader.result()
            if started_at <= finished and started <= completed_at
        ]
    if not latencies:
        raise BenchmarkError("No authenticated reader requests overlapped the reconciliation measurement.")
    return Measurement(started_at, submitted_at, completed_at, result), latencies


def run_benchmark(arguments: argparse.Namespace) -> dict[str, Any]:
    password = os.getenv("APP_OPERATOR_PASSWORD", "settlement-local-operator")
    expected = json.loads((arguments.fixture_dir / "expected.json").read_text(encoding="utf-8"))
    pos_date = date.fromisoformat(expected["posReportDate"]).isoformat()
    provider_date = date.fromisoformat(expected["providerReportDate"]).isoformat()
    pos_rows = expected["posMovements"]
    provider_rows = expected["providerRowsIncludingPayout"]
    pos_upload = Upload("POS", pos_date, arguments.fixture_dir / f"pos-{pos_date}.csv", pos_rows)
    provider_upload = Upload(
        "PROVIDER", provider_date, arguments.fixture_dir / f"provider-{provider_date}.csv", provider_rows
    )
    for upload in (pos_upload, provider_upload):
        if not upload.path.is_file():
            raise BenchmarkError(f"Fixture CSV not found: {upload.path}")

    client = ApiClient(arguments.base_url, arguments.request_timeout)
    client.login(arguments.username, password)
    imported_scopes = {
        (job["source"], job["reportDate"]) for job in client.request("GET", "/imports")
    }
    for upload in (pos_upload, provider_upload):
        if (upload.source, upload.report_date) in imported_scopes:
            raise BenchmarkError(
                f"{upload.source} report date {upload.report_date} already exists. "
                "Run the benchmark on a fresh database to measure a new import."
            )
    pos = measure_upload(client, pos_upload, arguments)
    provider = measure_upload(client, provider_upload, arguments)

    reader_clients = [ApiClient(arguments.base_url, arguments.request_timeout) for _ in range(READER_COUNT)]
    for reader in reader_clients:
        reader.login(arguments.username, password)
        reader.request("GET", "/cases")

    payload = {
        "businessDate": pos_date,
        "posImportId": pos.result["id"],
        "providerImportIds": [provider.result["id"]],
    }
    reconciliation, latencies = benchmark_run(client, reader_clients, payload, arguments)
    expected_run = {
        "expectedMinor": expected["expectedNetMinor"],
        "reportedMinor": expected["reportedNetMinor"],
        "differenceMinor": expected["expectedMinusReportedMinor"],
        "matchedCount": expected["matchedMovements"],
        "caseCount": expected["missingMovements"],
    }
    check_values("Reconciliation", reconciliation.result, expected_run)
    p95 = sorted(latencies)[math.ceil(0.95 * len(latencies)) - 1]
    return {
        "baseUrl": arguments.base_url,
        "fixtureDirectory": str(arguments.fixture_dir),
        "posReportDate": pos_date,
        "providerReportDate": provider_date,
        "imports": {
            "pos": pos.summarize(pos_rows),
            "provider": provider.summarize(provider_rows),
        },
        "reconciliation": {
            **reconciliation.summarize(pos_rows),
            "rowsMeasured": "POS movements",
            **expected_run,
        },
        "readers": {
            "endpoint": "GET /api/v1/cases",
            "concurrency": READER_COUNT,
            "samples": len(latencies),
            "p95Ms": round(p95, 3),
            "percentileMethod": "nearest rank, requests overlapping reconciliation",
        },
    }


def positive_seconds(value: str) -> float:
    seconds = float(value)
    if seconds <= 0 or not math.isfinite(seconds):
        raise argparse.ArgumentTypeError("must be a finite positive number")
    return seconds


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--fixture-dir", type=Path, required=True)
    parser.add_argument("--base-url", default="http://127.0.0.1:8080")
    parser.add_argument("--username", default="operator")
    parser.add_argument("--request-timeout", type=positive_seconds, default=30.0)
    parser.add_argument("--job-timeout", type=positive_seconds, default=180.0)
    parser.add_argument("--poll-interval", type=positive_seconds, default=0.05)
    arguments = parser.parse_args()
    try:
        result = run_benchmark(arguments)
    except (BenchmarkError, BrokenBarrierError, OSError, KeyError, TypeError, ValueError) as error:
        print(f"Benchmark failed: {error}", file=sys.stderr)
        return 1
    print(json.dumps(result, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
