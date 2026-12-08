"""Interrupt the SQL finalization of one newly created hold in an isolated Compose project."""
import argparse
import concurrent.futures
import json
import os
import secrets
import subprocess
import time
import uuid
from datetime import datetime, timedelta, timezone
from pathlib import Path
from urllib.error import HTTPError
from urllib.request import Request, urlopen


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--project", required=True, help="Isolated Compose project using compose.demo.yaml")
    project = parser.parse_args().project
    root = Path(__file__).resolve().parents[1]
    if project == "smart-parking":
        parser.error("Use the isolated demo project for this interruption test.")
    docker = ["docker", "--context", "default", "compose", "-p", project,
              "-f", str(root / "compose.yaml"), "-f", str(root / "compose.demo.yaml")]
    token = os.environ["SMART_PARKING_TOKEN_A"]
    def endpoint(service, port):
        address = subprocess.check_output([*docker, "port", service, str(port)], text=True).strip()
        return "http://" + address

    bookings = endpoint("booking-service", 8082) + "/api/bookings"
    payments = endpoint("payment-service", 8086) + "/api/payments/booking"
    def http(url, body=None):
        request = Request(url, data=None if body is None else json.dumps(body).encode(),
                          headers={"Authorization": "Bearer " + token, "Content-Type": "application/json"})
        try:
            with urlopen(request, timeout=45) as response:
                return response.status, json.load(response)
        except HTTPError as error:
            return error.code, None

    marker = "hold_probe_" + uuid.uuid4().hex
    psql = ["psql", "-XqAt", "-v", "ON_ERROR_STOP=1", "-U", "parking", "-d", "smart_parking"]
    def sql(query):
        return subprocess.check_output([*docker, "exec", "-T", "postgres", *psql, "-c", query],
                                       text=True, timeout=8).strip()

    def wait(probe, description):
        deadline = time.monotonic() + 22
        while time.monotonic() < deadline:
            value = probe()
            if value:
                return value
            time.sleep(0.15)
        raise RuntimeError("Timed out waiting for " + description)

    start = datetime.now(timezone.utc) + timedelta(days=180 + secrets.randbelow(600), seconds=secrets.randbelow(86400))
    status, hold = http(bookings, {"spaceId": 1, "startAt": start.isoformat(),
                                  "endAt": (start + timedelta(minutes=30)).isoformat()})
    if status != 201 or hold["status"] != "PENDING_PAYMENT":
        raise RuntimeError(f"Expected a new hold, got HTTP {status}")
    booking_id = int(hold["id"])
    action = f"{bookings}/{booking_id}/pay"
    receipt_url = f"{payments}/{booking_id}"

    # A row lock delays the coordinator's update while leaving ownership reads possible.
    # The only query we cancel is the one demonstrably waiting on this test's session.
    locker = subprocess.Popen([*docker, "exec", "-T", "-e", "PGAPPNAME=" + marker, "postgres", *psql],
                              stdin=subprocess.PIPE, stdout=subprocess.DEVNULL, text=True)
    with concurrent.futures.ThreadPoolExecutor(max_workers=1) as worker:
        try:
            locker.stdin.write(f"BEGIN; SELECT id FROM bookings WHERE id={booking_id} FOR UPDATE;\n")
            locker.stdin.flush()
            locker_pid = int(wait(lambda: sql(f"SELECT pid FROM pg_stat_activity WHERE application_name='{marker}' "
                                              "AND state='idle in transaction' AND query LIKE '%FOR UPDATE%'"),
                                  "the test row lock"))
            pending = worker.submit(http, action, {"outcome": "SUCCEEDED"})
            receipt = wait(lambda: http(receipt_url)[1], "a committed receipt")
            if receipt["outcome"] != "SUCCEEDED":
                raise AssertionError("Unexpected recorded gateway outcome")
            waiting = (f"SELECT pid FROM pg_stat_activity WHERE {locker_pid} = ANY(pg_blocking_pids(pid)) "
                       "AND datname=current_database() AND query ILIKE '%bookings%'")
            wait(lambda: sql(waiting), "the Booking SQL finalization")
            if sql(f"SELECT pg_cancel_backend(pid) FROM ({waiting}) AS own_probe") != "t":
                raise RuntimeError("Could not interrupt the test finalization")
            status, _ = pending.result(timeout=15)
            if status != 503:
                raise AssertionError(f"Expected retryable HTTP 503 after interruption, got {status}")
        finally:
            locker.stdin.close()
            locker.wait(timeout=10)

    status, still_held = http(f"{bookings}/{booking_id}")
    if status != 200 or still_held["status"] != "PENDING_PAYMENT":
        raise AssertionError("Expected an unfinalized hold with its first receipt committed")
    # Deliberately submit the opposite option to prove the stored receipt wins.
    status, recovered = http(action, {"outcome": "FAILED"})
    receipt_status, replay = http(receipt_url)
    if status != 200 or recovered["status"] != "CONFIRMED" or receipt_status != 200 or replay != receipt:
        raise AssertionError("Recovery did not reuse the original receipt")
    print(f"PASS | booking {booking_id}: PENDING_PAYMENT after interrupted write (503), "
          f"then CONFIRMED on retry | same SUCCEEDED receipt {receipt['id']}")


if __name__ == "__main__":
    main()
