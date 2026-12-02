#!/usr/bin/env python3
"""Verify a fresh CI Compose installation using the real Nginx/PostgreSQL images.

This creates a test administrator and camera. It refuses an initialized install.
The workflow owns creation and destruction of its disposable Docker volumes.
"""
import http.cookiejar
import json
import os
from pathlib import Path
import secrets
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
COMPOSE = ["docker", "compose", "--env-file", "deploy/.env", "-f", "deploy/compose.yml"]


def main():
    if os.environ.get("VISION_COMPOSE_TEST") != "1":
        raise SystemExit("This script is for a disposable CI stack. Set VISION_COMPOSE_TEST=1 only for that stack.")
    values = dict(line.split("=", 1) for line in (ROOT / "deploy/.env").read_text().splitlines()
                  if line and not line.startswith("#"))
    private = [value for key, value in values.items() if key.endswith(("PASSWORD", "SECRET", "TOKEN"))]
    password = secrets.token_urlsafe(24)
    private.append(password)
    base = values["VISION_PUBLIC_URL"]

    class PublicOriginRedirect(urllib.request.HTTPRedirectHandler):
        def redirect_request(self, req, fp, code, msg, headers, newurl):
            target, origin = urllib.parse.urlsplit(newurl), urllib.parse.urlsplit(base)
            assert (target.scheme, target.netloc) == (origin.scheme, origin.netloc), "Proxy redirect escaped the public origin or exposed an internal port"
            source = urllib.parse.urlsplit(req.full_url)
            if source.path.startswith("/media/hls/"):
                assert target.path.startswith("/media/hls/"), "HLS redirect lost its public proxy prefix"
                before, after = urllib.parse.parse_qs(source.query), urllib.parse.parse_qs(target.query)
                assert all(after.get(key) == value for key, value in before.items()), "HLS redirect lost query parameters"
            return super().redirect_request(req, fp, code, msg, headers, newurl)

    client = urllib.request.build_opener(urllib.request.ProxyHandler({}), PublicOriginRedirect(),
        urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()))
    checks, failure = [], None

    def redact(text):
        for value in private:
            if value:
                text = text.replace(value, "<redacted>")
        return text

    def command(*args):
        result = subprocess.run([*COMPOSE, *args], cwd=ROOT, capture_output=True, text=True, timeout=90)
        if result.returncode:
            raise AssertionError(f"Compose command failed: {redact(result.stderr[-500:])}")
        return result.stdout.strip()

    def request(path, method="GET", body=None, expected=(200,), raw=False, anonymous=False):
        headers = {"Origin": base, "X-EX-Vision": "1"}
        if body is not None:
            headers["Content-Type"] = "application/json"
        req = urllib.request.Request(base + path, method=method, headers=headers,
            data=None if body is None else json.dumps(body).encode())
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), PublicOriginRedirect()) if anonymous else client
        try:
            response = opener.open(req, timeout=12)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            content, status = response.read(), response.status
        assert status in expected, f"{path}: HTTP {status}, expected {expected}"
        return content if raw else json.loads(content) if content else None

    def wait(name, predicate, seconds=90):
        deadline = time.monotonic() + seconds
        last = "no successful response"
        while time.monotonic() < deadline:
            try:
                result = predicate()
                if result:
                    return result
            except Exception as error:
                last = redact(str(error))
            time.sleep(1)
        raise AssertionError(f"Timed out waiting for {name}: {last}")

    def check(name):
        checks.append({"check": name, "passed": True})
        print("PASS " + name, flush=True)

    try:
        status = wait("fresh stack", lambda: request("/api/auth/status"))
        assert status["setupRequired"], "Refusing to mutate an already initialized installation"
        assert b"EX Vision" in request("/", raw=True)
        request("/api/cameras", expected=(401,), anonymous=True)
        request("/internal/media/auth", method="POST", body={}, expected=(404,), raw=True)
        check("Nginx serves workbench and guards management/internal routes")
        request("/api/auth/setup", method="POST", body={"username": "compose-check", "password": password,
            "setupToken": values["VISION_SETUP_TOKEN"]}, expected=(200, 201))
        wait("media callback authentication", lambda: request("/api/system")["mediaOnline"])
        check("server authenticates MediaMTX through internal callback")
        code = command("exec", "-T", "server", "curl", "--silent", "--output", "/dev/null", "--write-out", "%{http_code}", "http://media:9997/v3/paths/list")
        assert code == "401", f"Unauthenticated internal media API returned {code}"
        check("media control API denies requests without credentials")
        assert command("exec", "-T", "server", "id", "-u") == "10001"
        owners = command("exec", "-T", "server", "stat", "-c", "%u", "/data", "/recordings", "/exports")
        assert owners.splitlines() == ["10001", "10001", "10001"]
        storage = request("/api/storage")
        assert storage["totalBytes"] > 0 and all(pool["available"] for pool in storage["pools"])
        check("unprivileged server can use the initialized persistent volumes")
        camera = request("/api/cameras", method="POST", body={
            "name": "Compose verification", "groupName": "Verification", "rtspUrl": "rtsp://127.0.0.1:1/offline",
            "subStreamUrl": "", "onvifUrl": "", "username": "", "password": "", "enabled": True,
            "recordingMode": "OFF", "retentionDays": 7, "timezone": "UTC", "scheduleStart": "00:00",
            "scheduleEnd": "23:59", "scheduleDays": [1, 2, 3, 4, 5, 6, 7],
        }, expected=(200, 201))
        request("/api/storage", method="PUT", body={"reservePercent": 12, "retentionEnabled": False})
        counts = command("exec", "-T", "database", "psql", "-U", "vision", "-d", "vision", "-Atqc",
            "SELECT count(*) FROM vision_admin; SELECT count(*) FROM vision_camera; SELECT current_setting('server_version');")
        lines = counts.splitlines()
        assert lines[:2] == ["1", "1"] and lines[2].startswith("17."), "Expected PostgreSQL schema state was not persisted"
        check("PostgreSQL contains real account and camera rows")
        stream = wait("camera media path", lambda: request(f"/api/cameras/{camera['id']}/stream"))
        request(f"/media/hls/{stream['path']}/index.m3u8?proxyCheck=preserved", expected=(401,), raw=True, anonymous=True)
        check("proxied HLS preserves origin prefix and query while refusing anonymous viewing")

        command("restart", "server")
        status = wait("restarted backend", lambda: request("/api/auth/status"))
        assert not status["setupRequired"]
        request("/api/auth/login", method="POST", body={"username": "compose-check", "password": password})
        assert any(item["id"] == camera["id"] for item in request("/api/cameras"))
        storage = request("/api/storage")
        assert storage["reservePercent"] == 12 and storage["retentionEnabled"] is False
        wait("media after backend restart", lambda: request("/api/system")["mediaOnline"])
        check("PostgreSQL account camera and storage policy survive server restart")
    except BaseException as error:
        failure = redact(str(error))
    finally:
        output = ROOT / ".artifacts/compose-smoke"
        output.mkdir(parents=True, exist_ok=True)
        logs = subprocess.run([*COMPOSE, "logs", "--no-color"], cwd=ROOT, capture_output=True, text=True, timeout=30)
        (output / "services.log").write_text(redact(logs.stdout + logs.stderr), encoding="utf-8")
        (output / "result.json").write_text(json.dumps({"suite": "compose-postgresql", "passed": failure is None,
            "checks": checks, "error": failure}, indent=2), encoding="utf-8")
    if failure:
        print("FAIL " + failure, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
