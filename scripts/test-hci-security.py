"""Run defensive checks against a dedicated local Compose project with throwaway accounts."""

import argparse
from datetime import datetime, timedelta, timezone
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import threading
import time
from urllib.error import HTTPError
from urllib.request import Request, urlopen
from uuid import uuid4

ROOT = Path(__file__).resolve().parents[1]
MQTT_TOPIC = "smart-parking/v1/spaces/{space}/occupancy"
DB_KEYS = ("AUTH_DB_PASSWORD", "PARKING_DB_PASSWORD", "OCCUPANCY_DB_PASSWORD", "PAYMENT_DB_PASSWORD")


def checked(condition, description):
    if not condition:
        raise RuntimeError(description)


def invoke(command, *, env=None, input_text=None, timeout=20):
    return subprocess.run(command, cwd=ROOT, env=env, input=input_text, text=True,
                          capture_output=True, timeout=timeout, check=False)


class LocalChecks:
    def __init__(self, project):
        self.directory = ROOT / "target" / "mqtt-secure" / project
        self.directory.mkdir(parents=True, exist_ok=True)
        seed = invoke(["powershell.exe", "-NoProfile", "-File", str(ROOT / "scripts/init-mqtt-secure.ps1"),
                       "-ProjectName", project], timeout=50)
        checked(seed.returncode == 0, "MQTT credential initialization failed")

        database_env = self.directory / "qa-db.env"
        if not database_env.exists():
            database_env.write_text("".join(f"{key}={secrets.token_hex(24)}\n" for key in DB_KEYS),
                                    encoding="ascii")
        test_environment = self.directory / "qa-session.yaml"
        test_environment.write_text("services:\n  auth-service:\n    environment:\n"
                                    "      AUTH_SESSION_LIFETIME: PT30S\n", encoding="ascii")
        self.private_values = [line.partition("=")[2]
                               for line in database_env.read_text(encoding="ascii").splitlines()]
        self.private_values.append((self.directory / "subscriber.password").read_text().strip())
        for name in ("simulator.conf", "health.conf"):
            private_line = (self.directory / name).read_text().splitlines()[1]
            self.private_values.append(private_line.removeprefix("-P "))

        self.env = os.environ.copy()
        for key in (*DB_KEYS, "COMPOSE_PROFILES"):
            self.env.pop(key, None)
        self.env["MQTT_SECURE_DIR"] = self.directory.as_posix()
        self.env["OSRM_BASE_URL"] = ""
        self.env["BOOKING_HOLD_DURATION"] = "PT5M"
        self.compose = ["docker", "--context", "default", "compose", "--project-directory", str(ROOT),
                        "--env-file", str(database_env), "-p", project]
        for definition in (ROOT / "compose.yaml", ROOT / "compose.demo.yaml",
                           ROOT / "compose.mqtt-secure.yaml", test_environment):
            self.compose.extend(("-f", str(definition)))
        self.compose.extend(("--profile", "mqtt-secure"))
        self.addresses = {}

    def docker(self, *command, input_text=None, timeout=20):
        return invoke(self.compose + list(command), env=self.env, input_text=input_text, timeout=timeout)

    def start(self):
        config = self.docker("config", "--quiet")
        checked(config.returncode == 0, "Authenticated Compose config failed")
        # Reuse the built JARs. Newly built artifacts are selected by Compose contexts.
        start = self.docker("up", "-d", "--build", "--wait", "--wait-timeout", "150",
                            "recommendation-service", "forecast-service", "occupancy-service", timeout=195)
        if start.returncode != 0:
            diagnostic = start.stderr.strip().splitlines()[-1:] or ["Check the isolated Compose project"]
            raise RuntimeError(f"Isolated Compose failed to start: {diagnostic[0]}")
        for service, port in {"auth": 8083, "booking": 8082, "payment": 8086, "parking": 8081,
                              "recommendation": 8087, "occupancy": 8084}.items():
            lookup = self.docker("port", f"{service}-service", str(port))
            endpoint = lookup.stdout.strip()
            checked(lookup.returncode == 0 and re.fullmatch(r"127\.0\.0\.1:\d+", endpoint) is not None,
                    f"{service} should publish only to loopback")
            self.addresses[service] = "http://" + endpoint
        broker = self.docker("ps", "-q", "mosquitto").stdout.strip()
        bindings = invoke(["docker", "--context", "default", "inspect",
                           "--format", "{{json .HostConfig.PortBindings}}", broker], env=self.env)
        checked(bindings.returncode == 0 and not json.loads(bindings.stdout),
                "The authenticated broker still has a host publication")

    def request(self, service, path, expected, *, payload=None, token=None, method=None):
        body = json.dumps(payload).encode("utf-8") if payload is not None else None
        headers = {"Content-Type": "application/json"} if body is not None else {}
        if token is not None:
            headers["Authorization"] = "Bearer " + token
        request = Request(f"{self.addresses[service]}/api/{path}", body, headers, method=method)
        try:
            with urlopen(request, timeout=10) as response:
                status, data = response.status, response.read()
        except HTTPError as error:
            status, data = error.code, error.read()
        checked(status == expected, f"{service}/{path}: expected {expected}, got {status}")
        return json.loads(data) if data and status < 400 else None

    def account(self):
        email = f"{uuid4().hex}@example.invalid"
        password = secrets.token_urlsafe(30)
        self.private_values.append(password)
        session = self.request("auth", "auth/register", 201, payload={
            "name": "Security QA", "email": email, "password": password, "passwordConfirmation": password})
        self.private_values.append(session["token"])
        return email, password, session["token"]

    def check_http(self):
        _, _, first = self.account()
        email, password, second = self.account()
        self.request("booking", "bookings", 401)
        self.request("auth", "auth/introspect", 200, token=first)

        start = datetime.now(timezone.utc).replace(microsecond=0) + timedelta(days=8 + secrets.randbelow(1000))
        end = start + timedelta(minutes=40)
        interval = {"startAt": start.isoformat(), "endAt": end.isoformat()}
        self.request("booking", "bookings", 400, token=first, payload={
            "spaceId": 1, "startAt": end.isoformat(), "endAt": start.isoformat()})
        self.request("auth", "auth/register", 400, payload={
            "name": "", "email": "invalid", "password": password, "passwordConfirmation": password})
        latitude, longitude = 37.973491731, 23.733331743
        self.private_values.extend((str(latitude), str(longitude)))
        criteria = {"destination": {"latitude": latitude, "longitude": longitude}, **interval}
        self.request("recommendation", "recommendations", 200, token=first, payload=criteria)
        self.request("recommendation", "recommendations", 400, token=first, payload={**criteria, "limit": 21})
        print("PASS: authenticated search; invalid registration, interval and recommendation limit -> 400.")

        a = self.request("booking", "bookings", 201, token=first, payload={"spaceId": 1, **interval})
        b = self.request("booking", "bookings", 201, token=second, payload={"spaceId": 2, **interval})
        checked(a["status"] == b["status"] == "PENDING_PAYMENT", "Expected two independent temporary holds")
        mine = self.request("booking", "bookings", 200, token=first)
        theirs = self.request("booking", "bookings", 200, token=second)
        checked({booking["id"] for booking in mine} == {a["id"]} and
                {booking["id"] for booking in theirs} == {b["id"]}, "Ownership separation failed")
        self.request("booking", f"bookings/{a['id']}", 404, token=second)
        self.request("booking", f"bookings/{b['id']}", 404, token=first)
        print("PASS: each account lists its own booking; both foreign booking lookups -> 404.")

        action = f"bookings/{a['id']}/pay"
        result = self.request("booking", action, 200, token=first, payload={"outcome": "SUCCEEDED"})
        receipt_path = f"payments/booking/{a['id']}"
        receipt = self.request("payment", receipt_path, 200, token=first)
        repeated = self.request("booking", action, 200, token=first, payload={"outcome": "FAILED"})
        same_receipt = self.request("payment", "payments", 200, token=first)
        checked(result["status"] == repeated["status"] == "CONFIRMED" and
                receipt["amountCents"] == 200 and receipt["outcome"] == "SUCCEEDED" and
                same_receipt == [receipt], "The payment retry modified the stored result")
        self.request("payment", receipt_path, 404, token=second)
        print("PASS: replay preserved one successful receipt, and foreign receipt lookup -> 404.")

        self.request("auth", "auth/logout", 204, token=first, method="POST")
        self.request("auth", "auth/introspect", 401, token=first)
        self.request("booking", "bookings", 401, token=first)
        print("PASS: logout revoked the token immediately in both Auth and Booking.")

        expired = self.request("auth", "auth/login", 200, payload={"email": email, "password": password})
        self.private_values.append(expired["token"])
        self.request("auth", "auth/introspect", 200, token=expired["token"])
        deadline = datetime.fromisoformat(expired["expiresAt"].replace("Z", "+00:00"))
        remaining = (deadline - datetime.now(timezone.utc)).total_seconds()
        checked(0 < remaining < 35, "Test session TTL should be 30 seconds")
        time.sleep(remaining + 0.3)
        self.request("auth", "auth/introspect", 401, token=expired["token"])
        self.request("booking", "bookings", 401, token=expired["token"])
        print("PASS: a 30-second test token expired and was rejected by Auth and Booking.")

    def simulator_client(self, action, *, terminal=False):
        # A container-side terminal makes mosquitto_sub diagnostics line-buffered.
        # Its stdin is not needed, so Docker can allocate the terminal for a captured process.
        input_mode = ["--no-TTY=false", "--interactive=false"] if terminal else ["-T"]
        return ["run", "--rm", "--no-deps", *input_mode, "--entrypoint", action, "mqtt-simulator",
                "-o", "/run/secrets/mqtt-simulator-config", "-h", "mosquitto", "-V", "mqttv5", "-q", "1"]

    def check_mqtt(self):
        probe = self.docker("exec", "-T", "mosquitto", "mosquitto_pub", "-h", "127.0.0.1",
                            "-V", "mqttv5", "-t", MQTT_TOPIC.format(space=1), "-n", "-q", "1")
        checked(probe.returncode != 0 and re.search(r"authori[sz]|refused", probe.stderr, re.I),
                "The broker did not explicitly reject an anonymous connection")
        print("PASS: anonymous MQTT connection rejected; broker has no host port.")

        outside = self.docker(*self.simulator_client("mosquitto_pub"), "-d",
                              "-t", MQTT_TOPIC.format(space=4), "-n")
        evidence = outside.stdout + outside.stderr
        checked(re.search(r"not authori[sz]ed|rc[=: ]+135", evidence, re.I),
                "MQTT publish outside the simulator ACL was not explicitly rejected")
        print("PASS: authenticated simulator publish outside its topic ACL rejected.")

        command = self.compose + self.simulator_client("mosquitto_sub", terminal=True) + [
            "-d", "-W", "12", "-C", "1", "-R", "-t", MQTT_TOPIC.format(space=1)]
        subscription = subprocess.Popen(command, cwd=ROOT, env=self.env, stdout=subprocess.PIPE,
                                        stderr=subprocess.STDOUT, text=True)
        subscribed = threading.Event()
        transcript = []

        def collect():
            for line in subscription.stdout:
                transcript.append(line)
                if "suback" in line.lower() or "subscribed (mid" in line.lower():
                    subscribed.set()

        reader = threading.Thread(target=collect, daemon=True)
        reader.start()
        try:
            checked(subscribed.wait(7), "Could not see the simulator's MQTT subscription acknowledgement")
            event = {"eventId": str(uuid4()), "spaceId": 1, "state": "OCCUPIED",
                     "measuredAt": datetime.now(timezone.utc).isoformat(), "source": "simulator"}
            payload = json.dumps(event)
            publish = self.docker(*self.simulator_client("mosquitto_pub"),
                                  "-t", MQTT_TOPIC.format(space=1), "-l", input_text=payload + "\n")
            checked(publish.returncode == 0, "Authorized telemetry publish failed")
            for _ in range(18):
                data = self.request("occupancy", "occupancy/parkings/1", 200)
                if any(row["spaceId"] == 1 and row["state"] == "OCCUPIED" and
                       row["source"] == "simulator" and
                       datetime.fromisoformat(row["measuredAt"]) == datetime.fromisoformat(event["measuredAt"])
                       for row in data["spaces"]):
                    break
                time.sleep(0.25)
            else:
                raise RuntimeError("Published measurement did not reach the Occupancy API")
            print("PASS: authorized simulator event delivered via MQTT QoS 1 and read from Occupancy.")

            subscription.wait(timeout=16)
            reader.join(timeout=1)
            raw = "".join(transcript)
            checked(subscription.returncode != 0 and event["eventId"] not in raw and
                    re.search(r"timed out|not authori[sz]ed|subscription denied", raw, re.I),
                    "The publisher identity unexpectedly read telemetry or no denial was observed")
            print("PASS: simulator identity cannot receive an authorized telemetry event.")
        finally:
            if subscription.poll() is None:
                subscription.terminate()
                subscription.wait(timeout=5)

    def check_logs(self):
        logs = self.docker("logs", "--no-color", "auth-service", "booking-service", "payment-service",
                           "parking-service", "recommendation-service", "occupancy-service", "mosquitto")
        checked(logs.returncode == 0, "Could not read the isolated service logs")
        output = logs.stdout + logs.stderr
        checked(not any(value and value in output for value in self.private_values),
                "One or more sensitive test values appeared in service logs")
        print("PASS: service logs excluded exact test tokens, passwords and destination coordinates.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--project", default="smart-parking-sec-qa")
    args = parser.parse_args()
    if not re.fullmatch(r"smart-parking-sec-qa(?:-[a-z0-9]+)?", args.project):
        parser.error("Use a dedicated project named smart-parking-sec-qa or smart-parking-sec-qa-<suffix>")
    checks = LocalChecks(args.project)
    checks.start()
    checks.check_http()
    checks.check_mqtt()
    checks.check_logs()
    print("All defensive checks passed in the isolated Compose project.")


if __name__ == "__main__":
    main()
