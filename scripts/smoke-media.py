#!/usr/bin/env python3
"""Exercise a real synthetic RTSP source, media engine, app, recording and export.

No physical camera or production service is used. Every service and directory is
created for this invocation; only processes started here are terminated.
"""
import argparse
import datetime as dt
import http.cookiejar
import json
import os
from pathlib import Path
import secrets
import shutil
import signal
import socket
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request

from ai_smoke import configure as configure_ai, verify as verify_ai, verify_restart as verify_ai_restart
from alarm_smoke import WebhookProbe, verify_capture, verify_rolling_buffer
from archive_smoke import verify as verify_archive

ROOT = Path(__file__).resolve().parents[1]


def iso(value):
    return value.astimezone(dt.timezone.utc).isoformat().replace("+00:00", "Z")


def timestamp(value):
    return dt.datetime.fromisoformat(value.replace("Z", "+00:00"))


class Smoke:
    def __init__(self, args, work):
        self.args, self.work = args, work
        self.processes, self.logs, self.checks = {}, {}, []
        self.deferred_failures = []
        self.camera_secret = secrets.token_urlsafe(24)
        self.media_secret = secrets.token_urlsafe(40)
        self.setup_token = secrets.token_urlsafe(24)
        self.admin_password = secrets.token_urlsafe(24)
        self.private_values = [self.camera_secret, self.media_secret, self.setup_token, self.admin_password]
        self.reset_client()
        sockets = []
        for _ in range(7):
            sock = socket.socket()
            sock.bind(("127.0.0.1", 0))
            sockets.append(sock)
        (self.app_port, self.api_port, self.upstream_port, self.rtsp_port,
         self.hls_port, self.whep_port, self.ice_port) = [sock.getsockname()[1] for sock in sockets]
        for sock in sockets:
            sock.close()
        self.app = f"http://127.0.0.1:{self.app_port}"
        self.started_at = dt.datetime.now(dt.timezone.utc)

    def reset_client(self):
        self.cookies = http.cookiejar.CookieJar()
        self.client = urllib.request.build_opener(urllib.request.ProxyHandler({}), urllib.request.HTTPCookieProcessor(self.cookies))

    def redact(self, value):
        result = str(value)
        for secret in self.private_values:
            result = result.replace(secret, "<redacted>")
        return result

    def check(self, name, **details):
        self.checks.append({"check": name, "passed": True, **details})
        print(f"PASS {name}", flush=True)

    def start(self, name, command, env=None):
        logfile = self.work / f"{name}.log"
        output = logfile.open("ab")
        self.logs[name] = logfile
        child_env = os.environ.copy() if env is None else dict(env)
        child_env["TZ"] = "UTC"
        self.processes[name] = subprocess.Popen(command, cwd=self.work, stdout=output,
                                                stderr=subprocess.STDOUT, env=child_env, start_new_session=True)
        output.close()

    def stop(self, name):
        process = self.processes.pop(name, None)
        if process and process.poll() is None:
            os.killpg(process.pid, signal.SIGTERM)
            try:
                process.wait(timeout=15)
            except subprocess.TimeoutExpired:
                os.killpg(process.pid, signal.SIGKILL)
                process.wait(timeout=5)

    def wait(self, name, predicate, timeout=75):
        deadline, last = time.monotonic() + timeout, None
        while time.monotonic() < deadline:
            for process_name, process in self.processes.items():
                if process.poll() is not None:
                    raise RuntimeError(f"{process_name} exited unexpectedly with {process.returncode}; see sanitized log")
            try:
                result = predicate()
                if result:
                    return result
            except (OSError, urllib.error.HTTPError, ValueError, AssertionError, RuntimeError) as error:
                last = self.redact(error)
            time.sleep(0.5)
        raise AssertionError(f"Timed out waiting for {name}; last result: {last}")

    def request(self, path, method="GET", body=None, headers=None, expected=(200,), raw=False, use_session=True):
        url = path if path.startswith("http") else self.app + path
        request_headers = {}
        if method not in ("GET", "HEAD"):
            request_headers.update({"X-EX-Vision": "1", "Origin": self.app})
        if body is not None:
            request_headers["Content-Type"] = "application/json"
        if headers:
            request_headers.update(headers)
        request = urllib.request.Request(url, data=None if body is None else json.dumps(body).encode(),
                                         method=method, headers=request_headers)
        opener = self.client if use_session else urllib.request.build_opener(urllib.request.ProxyHandler({}))
        try:
            response = opener.open(request, timeout=12)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            content, status, response_headers = response.read(), response.status, response.headers
        if status not in expected:
            raise AssertionError(f"{method} {urllib.parse.urlparse(url).path}: HTTP {status}, expected {expected}: {self.redact(content.decode(errors='replace')[:600])}")
        if raw:
            return status, response_headers, content
        return json.loads(content) if content else None

    def setup_files(self):
        for name in ("data", "recordings", "exports"):
            (self.work / name).mkdir()
        self.fixture_config = self.work / "fixture.yml"
        self.fixture_config.write_text(f"""logLevel: warn
rtsp: true
rtspAddress: 127.0.0.1:{self.upstream_port}
rtspTransports: [tcp]
rtmp: false
hls: false
webrtc: false
srt: false
moq: false
authInternalUsers:
  - user: fixture
    pass: {self.camera_secret}
    permissions:
      - action: publish
        path: synthetic
      - action: read
        path: synthetic
paths:
  synthetic:
    source: publisher
""", encoding="utf-8")
        self.media_config = self.work / "media.yml"
        self.media_config.write_text(f"""logLevel: warn
authMethod: http
authHTTPAddress: {self.app}/internal/media/auth
authHTTPExclude: []
api: true
apiAddress: 127.0.0.1:{self.api_port}
apiAllowOrigins: []
rtsp: true
rtspAddress: 127.0.0.1:{self.rtsp_port}
rtspTransports: [tcp]
rtmp: false
srt: false
moq: false
hls: true
hlsAddress: 127.0.0.1:{self.hls_port}
hlsVariant: fmp4
hlsAllowOrigins: ['*']
webrtc: true
webrtcAddress: 127.0.0.1:{self.whep_port}
webrtcLocalUDPAddress: 127.0.0.1:{self.ice_port}
webrtcLocalTCPAddress: 127.0.0.1:{self.ice_port}
webrtcIPsFromInterfaces: false
webrtcAdditionalHosts: [127.0.0.1]
webrtcAllowOrigins: ['*']
pathDefaults:
  recordDeleteAfter: 0s
paths: {{}}
""", encoding="utf-8")
        self.env = os.environ.copy()
        self.env.update({
            "PORT": str(self.app_port), "TZ": "UTC",
            "VISION_DATA_DIR": str(self.work / "data"),
            "VISION_RECORDING_DIR": str(self.work / "recordings"),
            "VISION_EXPORT_DIR": str(self.work / "exports"),
            "VISION_DB_URL": f"jdbc:h2:file:{self.work / 'data/vision'};MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
            "VISION_DB_USER": "sa", "VISION_DB_PASSWORD": "",
            "VISION_MEDIA_API": f"http://127.0.0.1:{self.api_port}",
            "VISION_MEDIA_SECRET": self.media_secret,
            "VISION_SETUP_TOKEN": self.setup_token,
            "VISION_PUBLIC_URL": self.app,
            "VISION_PUBLIC_HLS": f"http://127.0.0.1:{self.hls_port}",
            "VISION_PUBLIC_WEBRTC": f"http://127.0.0.1:{self.whep_port}",
            "VISION_SEGMENT_SECONDS": "3", "VISION_ALLOW_TEST_PUBLISH": "false",
            "VISION_SERVER_RECORDING_ENABLED": "false" if getattr(self.args, "client_only", False) else "true",
        })
        if self.args.ui:
            self.env["SPRING_WEB_RESOURCES_STATIC_LOCATIONS"] = (ROOT / "clients/web/dist").as_uri() + "/"

        configure_ai(self)

    def start_backend(self):
        self.start("server", [self.args.java, "-jar", str(self.args.jar)], self.env)
        return self.wait("backend ready", lambda: self.request("/api/auth/status"), timeout=120)

    def query_recordings(self):
        query = urllib.parse.urlencode({"cameraId": self.camera_id,
            "start": iso(self.started_at - dt.timedelta(minutes=1)),
            "end": iso(dt.datetime.now(dt.timezone.utc) + dt.timedelta(minutes=1))})
        return self.request("/api/recordings?" + query)["segments"]

    def probe(self, target):
        result = subprocess.run([self.args.ffprobe, "-v", "error", "-read_intervals", "%+2",
            "-select_streams", "v:0", "-show_entries", "stream=codec_name,width,height:format=duration",
            "-of", "json", str(target)], capture_output=True, text=True, timeout=25)
        if result.returncode:
            raise AssertionError("ffprobe rejected media: " + self.redact(result.stderr[-600:]))
        data = json.loads(result.stdout)
        assert data.get("streams") and data["streams"][0].get("width", 0) > 0, "Decoded video stream missing"
        return data

    def run(self):
        self.setup_files()
        self.start("upstream", [str(self.args.mediamtx), str(self.fixture_config)])
        self.start("media", [str(self.args.mediamtx), str(self.media_config)])
        status = self.start_backend()
        assert status["setupRequired"] and not status["authenticated"]
        self.request("/api/cameras", expected=(401,), use_session=False)
        self.request("/api/auth/setup", method="POST", body={"username": "smoke-admin", "password": self.admin_password,
            "setupToken": self.setup_token}, expected=(200, 201))
        assert self.request("/api/auth/status")["authenticated"]
        self.check("first-run setup and authenticated access")
        self.request("/api/auth/logout", method="POST", headers={"X-EX-Vision": ""}, expected=(403,))
        self.check("unsafe request rejects missing application security header")

        source = f"rtsp://fixture:{self.camera_secret}@127.0.0.1:{self.upstream_port}/synthetic"
        self.start("publisher", [self.args.ffmpeg, "-hide_banner", "-loglevel", "warning", "-re", "-f", "lavfi",
            "-i", "testsrc2=size=320x240:rate=15", "-an", "-c:v", "libx264", "-preset", "ultrafast",
            "-tune", "zerolatency", "-pix_fmt", "yuv420p", "-bf", "0", "-g", "15", "-keyint_min", "15",
            "-f", "rtsp", "-rtsp_transport", "tcp", source])
        camera = self.request("/api/cameras", method="POST", body={
            "name": "Synthetic integration camera", "groupName": "Verification",
            "rtspUrl": f"rtsp://127.0.0.1:{self.upstream_port}/synthetic", "subStreamUrl": "",
            "onvifUrl": "", "username": "fixture", "password": self.camera_secret, "enabled": True,
            "recordingMode": "CONTINUOUS", "retentionDays": 7, "timezone": "UTC",
            "scheduleStart": "00:00", "scheduleEnd": "23:59", "scheduleDays": [1, 2, 3, 4, 5, 6, 7],
        }, expected=(200, 201))
        self.camera_id = camera["id"]
        assert self.camera_secret not in json.dumps(camera)
        assert "password" not in camera and camera["hasPassword"] is True
        self.check("camera credential remains absent from API responses")
        if getattr(self.args, "client_only", False):
            self.verify_client_only(camera)
            return
        stream = self.wait("RTSP pull ready", lambda: self.online_stream())
        self.private_values.append(stream["token"])
        self.check("authenticated upstream RTSP pull", cameraId=self.camera_id)
        self.webhook = WebhookProbe(self)
        ai_result = verify_ai(self)
        self.webhook.verify(ai_result["alarmId"])
        verify_archive(self)
        verify_capture(self, ai_result["alarmId"])

        self.request(f"http://127.0.0.1:{self.api_port}/v3/paths/list", expected=(401,), raw=True, use_session=False)
        self.request(f"http://127.0.0.1:{self.hls_port}/{stream['path']}/index.m3u8", expected=(401,), raw=True, use_session=False)
        self.check("media API and live stream reject anonymous access")
        self.wait("playable HLS", lambda: self.probe(stream["hlsUrl"]), timeout=50)
        self.check("live HLS contains playable H264 video")

        if self.args.browser:
            config = self.work / "whep-check.json"
            config.write_text(json.dumps({"app": self.app, "url": stream["whepUrl"], "token": stream["token"]}))
            config.chmod(0o600)
            result = subprocess.run([self.args.node, str(ROOT / "scripts/check-whep.cjs"), str(config)],
                                    capture_output=True, text=True, timeout=60)
            if result.returncode:
                failure = "Browser WHEP check failed: " + self.redact(result.stderr[-1500:])
                self.deferred_failures.append(failure)
                self.checks.append({"check": "WebRTC decodes real video frames", "passed": False, "error": failure})
                print("FAIL WebRTC decoded-frame check; continuing to diagnose recording/export independently", flush=True)
            else:
                frames = json.loads(result.stdout.strip().splitlines()[-1])
                assert frames["framesDecoded"] >= 3
                self.check("WebRTC decodes real video frames", **frames)
        else:
            self.checks.append({"check": "WebRTC decodes real video frames", "passed": None,
                                "reason": "Not run; use --browser with Playwright available"})

        segments = self.wait("two finalized recording segments", lambda: self.two_segments(), timeout=100)
        first = segments[0]
        status, headers, chunk = self.request(f"/api/recordings/{first['id']}/file", headers={"Range": "bytes=0-1023"}, expected=(206,), raw=True)
        assert len(chunk) == 1024 and headers.get("Content-Range", "").startswith("bytes 0-1023/")
        self.check("recorded MP4 is indexed and serves byte ranges", segments=len(segments))
        _, _, recording = self.request(f"/api/recordings/{first['id']}/file", raw=True)
        record_file = self.work / "recording-check.mp4"
        record_file.write_bytes(recording)
        self.probe(record_file)
        self.check("recorded MP4 passes ffprobe")

        old_stamp = self.started_at - dt.timedelta(days=90)
        expired_file = self.work / "recordings" / stream["path"] / (old_stamp.strftime("%Y-%m-%d_%H-%M-%S-%f") + ".mp4")
        expired_file.write_bytes(recording)
        unrelated_file = expired_file.parent / "keep-unmanaged.txt"
        unrelated_file.write_text("This file is outside the recording format.", encoding="utf-8")
        self.wait("expired recording retention", lambda: not expired_file.exists(), timeout=40)
        assert unrelated_file.is_file()
        self.request(f"/api/recordings/{first['id']}/file", headers={"Range": "bytes=0-31"}, expected=(206,), raw=True)
        self.check("retention removes expired recordings and preserves current and unmanaged files")

        start, end = timestamp(first["start"]), timestamp(segments[1]["end"])
        job = self.request("/api/exports", method="POST", body={"cameraId": self.camera_id,
            "start": iso(start), "end": iso(end)}, expected=(200, 201, 202))
        completed = self.wait("MP4 clip export", lambda: self.completed_export(job["id"]), timeout=90)
        _, headers, clip = self.request(f"/api/exports/{job['id']}/file", raw=True)
        assert len(clip) > 1024 and "attachment" in headers.get("Content-Disposition", "")
        clip_file = self.work / "clip-check.mp4"
        clip_file.write_bytes(clip)
        probe = self.probe(clip_file)
        assert float(probe.get("format", {}).get("duration", 0)) > 0
        self.check("multi-segment MP4 export downloads and passes ffprobe", bytes=len(clip))

        if self.args.ui:
            ui_output = self.args.output / "ui"
            ui_output.mkdir(parents=True, exist_ok=True)
            ui_config = {"appUrl": self.app, "username": "smoke-admin", "password": self.admin_password,
                         "cameraId": self.camera_id, "start": iso(start), "end": iso(end),
                         "outputDir": str(ui_output), "ffprobe": self.args.ffprobe}
            result = subprocess.run([self.args.node, str(ROOT / "clients/web/tests/real-media-smoke.cjs")],
                                    input=json.dumps(ui_config), capture_output=True, text=True, timeout=180)
            if result.returncode:
                failure = "Workbench media UI check failed: " + self.redact(result.stderr[-2000:])
                self.deferred_failures.append(failure)
                self.checks.append({"check": "workbench live playback and export use real media", "passed": False,
                                    "error": failure})
                print("FAIL actual workbench media check; continuing to verify restart persistence", flush=True)
            else:
                self.check("workbench live playback and export use real media")

        self.stop("server")
        self.reset_client()
        persisted = self.start_backend()
        assert not persisted["setupRequired"]
        self.request("/api/auth/login", method="POST", body={"username": "smoke-admin", "password": self.admin_password})
        assert any(camera["id"] == self.camera_id for camera in self.request("/api/cameras"))
        assert any(item["id"] == first["id"] for item in self.query_recordings())
        self.request(f"/api/exports/{job['id']}/file", headers={"Range": "bytes=0-31"}, raw=True, expected=(200, 206))
        self.check("account camera recording and export survive backend restart")
        verify_ai_restart(self)
        verify_capture(self, ai_result["alarmId"])

        old_end = max(timestamp(segment["end"]) for segment in self.query_recordings())
        self.stop("media")
        self.start("media", [str(self.args.mediamtx), str(self.media_config)])
        self.wait("media restart reconciliation", self.online_stream, timeout=75)
        self.wait("recording resumes after media restart", lambda: any(timestamp(s["start"]) > old_end for s in self.query_recordings()), timeout=100)
        self.check("media engine restart restores configured camera and recording")
        self.request(f"/api/exports/{job['id']}", method="DELETE", expected=(204,))
        self.request(f"/api/exports/{job['id']}/file", expected=(404,), raw=True)
        self.check("completed export cleanup removes downloadable file")
        verify_rolling_buffer(self, ai_result)
        self.request(f"/api/cameras/{self.camera_id}", method="DELETE", expected=(204,))
        self.request(f"/api/cameras/{self.camera_id}/stream", expected=(404,), raw=True)
        self.request(f"/api/recordings/{first['id']}/file", headers={"Range": "bytes=0-31"}, expected=(206,), raw=True)
        self.check("camera deletion preserves retained indexed recordings")
        if self.deferred_failures:
            raise AssertionError("; ".join(self.deferred_failures))

    def verify_client_only(self, camera):
        # Intentionally keep a continuous camera policy and alarm recording preference.
        # Neither is allowed to start server recording when the deployment gate is off.
        assert camera["recordingMode"] == "CONTINUOUS"
        status = self.request("/api/system")
        assert status["serverRecordingEnabled"] is False
        self.request(f"/api/cameras/{self.camera_id}/alarm-actions", method="PUT", body={
            "cameraId": self.camera_id, "recording": True, "preSeconds": 5,
            "postSeconds": 5, "notifyWebhook": False})
        # The optional local model may already be loaded by the fixture; no AI rules are
        # configured in this client-first test. Viewing is the only trigger for media pull.
        ui_output = self.args.output / "ui"
        ui_output.mkdir(parents=True, exist_ok=True)
        config = {"appUrl": self.app, "username": "smoke-admin", "password": self.admin_password,
                  "cameraId": self.camera_id, "clientOnly": True,
                  "outputDir": str(ui_output), "ffprobe": self.args.ffprobe}
        result = subprocess.run([self.args.node, str(ROOT / "clients/web/tests/real-media-smoke.cjs")],
                                input=json.dumps(config), capture_output=True, text=True, timeout=150)
        if result.returncode:
            raise AssertionError("Client-local recording UI failed: " + self.redact(result.stderr[-2500:]))
        report = json.loads((ui_output / "ui-media-result.json").read_text())
        assert report["success"] and report["localRecording"]["decodedFrames"] >= 3
        assert report["localRecording"]["restoredByteIdentical"] and report["localRecording"]["deletedAcrossReload"]
        assert report["localRecording"]["restoredPreview"]["decodedFrames"] >= 3
        self.check("Real live workbench records a playable file entirely in the client", **report["localRecording"])
        self.check("Client recording library survives reload, plays real frames, exports identical bytes and persists deletion")
        status = self.request("/api/system")
        assert status["serverRecordingEnabled"] is False and status["recordingCount"] == 0, status
        assert not list((self.work / "recordings").rglob("*.mp4")), "Cloud recording wrote video files"
        assert self.query_recordings() == [], "Cloud recording created archive indexes"
        self.check("Continuous and alarm recording preferences cannot write server recordings with the deployment gate off")

    def online_stream(self):
        stream = self.request(f"/api/cameras/{self.camera_id}/stream")
        return stream if stream.get("status") == "ONLINE" else None

    def two_segments(self):
        segments = sorted(self.query_recordings(), key=lambda segment: segment["start"])
        return segments if len(segments) >= 2 else None

    def completed_export(self, job_id):
        job = self.request(f"/api/exports/{job_id}")
        if job["status"] == "FAILED":
            raise RuntimeError("Export failed: " + str(job.get("message", "no reason")))
        return job if job["status"] == "COMPLETED" else None

    def finish(self, error):
        if hasattr(self, "webhook"):
            self.webhook.close()
        for name in ("publisher", "server", "media", "upstream"):
            self.stop(name)
        self.args.output.mkdir(parents=True, exist_ok=True)
        for name, logfile in self.logs.items():
            if logfile.exists():
                (self.args.output / f"{name}.log").write_text(self.redact(logfile.read_text(errors="replace")), encoding="utf-8")
        report = {"suite": "client-local-live-recording" if getattr(self.args, "client_only", False) else "synthetic-media-integration", "physicalCameraTested": False,
                  "startedAt": iso(self.started_at), "completedAt": iso(dt.datetime.now(dt.timezone.utc)),
                  "passed": error is None, "checks": self.checks,
                  "error": self.redact(error) if error else None}
        (self.args.output / "result.json").write_text(json.dumps(report, indent=2), encoding="utf-8")
        print(f"Sanitized verification report: {self.args.output / 'result.json'}", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--mediamtx", type=Path, default=ROOT / ".tools/mediamtx/mediamtx")
    parser.add_argument("--jar", type=Path, default=ROOT / "server/target/vision-server-0.9.0-SNAPSHOT.jar")
    parser.add_argument("--output", type=Path, default=ROOT / ".artifacts/media-smoke")
    parser.add_argument("--browser", action="store_true", help="Require actual WebRTC decoded-frame assertion via Node/Playwright")
    parser.add_argument("--ui", action="store_true", help="Require actual workbench live playback and export with built web assets")
    parser.add_argument("--client-only", action="store_true", help="Verify live view and client-local recording while server recording is disabled")
    parser.add_argument("--java", default="java")
    parser.add_argument("--node", default="node")
    parser.add_argument("--ffmpeg", default="ffmpeg")
    parser.add_argument("--ffprobe", default="ffprobe")
    args = parser.parse_args()
    if args.client_only:
        args.ui = True
    args.mediamtx, args.jar, args.output = args.mediamtx.resolve(), args.jar.resolve(), args.output.resolve()
    if not args.mediamtx.is_file() or not args.jar.is_file():
        parser.error("Build the backend and download MediaMTX before running this suite")
    if args.ui and not (ROOT / "clients/web/dist/index.html").is_file():
        parser.error("Build clients/web before running the actual workbench media checks")
    if os.name != "posix":
        parser.error("Run this synthetic process-isolation suite on Linux/macOS or a Linux CI runner")
    for command in (args.java, args.ffmpeg, args.ffprobe, *([args.node] if args.browser or args.ui else [])):
        if not shutil.which(command):
            parser.error(f"Required executable is unavailable: {command}")
    with tempfile.TemporaryDirectory(prefix="ex-vision-smoke-") as work:
        smoke = Smoke(args, Path(work))
        failure = None
        try:
            smoke.run()
        except BaseException as error:
            failure = error
        finally:
            smoke.finish(failure)
        if failure:
            print("FAIL " + smoke.redact(failure), file=sys.stderr)
            return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
