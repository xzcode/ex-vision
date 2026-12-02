"""Exercise durable event recording and signed delivery against local fixtures only."""
import datetime as dt
import hashlib
import hmac
import http.server
import json
import secrets
import threading
import urllib.parse


class WebhookProbe:
    def __init__(self, smoke):
        self.smoke = smoke
        self.secret = secrets.token_urlsafe(40)
        smoke.private_values.append(self.secret)
        self.received, self.failures = [], []
        owner = self

        class Handler(http.server.BaseHTTPRequestHandler):
            def log_message(self, *_args):
                pass

            def do_POST(self):
                length = int(self.headers.get("Content-Length", "0"))
                if length < 1 or length > 65536:
                    self.send_error(400)
                    return
                body = self.rfile.read(length)
                stamp = self.headers.get("X-EX-Vision-Timestamp", "")
                digest = hmac.new(owner.secret.encode(), stamp.encode() + b"." + body, hashlib.sha256).hexdigest()
                try:
                    assert hmac.compare_digest(self.headers.get("X-EX-Vision-Signature", ""), "sha256=" + digest)
                    assert abs(dt.datetime.now(dt.timezone.utc).timestamp() - int(stamp)) < 30
                    payload = json.loads(body)
                    assert payload["id"] == self.headers.get("X-EX-Vision-Id")
                    assert "rtsp://" not in body.decode() and owner.secret not in body.decode()
                    owner.received.append(payload)
                    self.send_response(503 if len(owner.received) == 1 else 204)
                except (AssertionError, ValueError, KeyError) as error:
                    owner.failures.append(str(error))
                    self.send_response(400)
                self.end_headers()

        self.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        endpoint = f"http://127.0.0.1:{self.server.server_port}/events"
        smoke.request("/api/notifications/webhook", method="PUT", body={"enabled": True, "url": endpoint, "secret": self.secret})
        smoke.webhook_enabled = True

    def verify(self, alarm_id):
        self.smoke.wait("signed webhook retry reaches local receiver", lambda: len([x for x in self.received if x["id"] == alarm_id]) >= 2, timeout=25)
        assert not self.failures
        rows = self.smoke.wait("webhook success is persisted", lambda: [r for r in self.smoke.request("/api/notifications/deliveries") if r["alarmId"] == alarm_id and r["status"] == "DELIVERED"])
        assert rows[0]["attempts"] == 2
        self.smoke.check("signed alarm webhook retries and persists receiver acceptance", attempts=2)

    def close(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(timeout=3)


def verify_capture(smoke, alarm_id):
    def ready():
        capture = smoke.request(f"/api/alarms/{alarm_id}/recording")
        return capture if capture["state"] == "READY" else None
    result = smoke.wait("event pre/post-roll is present in actual indexed video", ready, timeout=50)
    assert result["coveredSeconds"] >= 5.25 and result["segments"]
    smoke.check("alarm pre/post-roll links to actual retained recording segments", coveredSeconds=result["coveredSeconds"])
    return result


def verify_rolling_buffer(smoke, ai_result):
    camera = next(c for c in smoke.request("/api/cameras") if c["id"] == smoke.camera_id)
    camera["recordingMode"] = "OFF"
    camera["password"] = ""
    smoke.request(f"/api/cameras/{smoke.camera_id}", method="PUT", body=camera)
    folder = smoke.work / "recordings" / ("buf_cam_" + smoke.camera_id.replace("-", ""))
    smoke.wait("event-only rolling recording starts", lambda: len(list(folder.glob("*.mp4"))) >= 3, timeout=35)
    rule = dict(ai_result["rule"])
    rule.pop("id", None)
    rule["enabled"] = True
    rule["name"] = "Event-only rolling buffer fixture"
    new_rule = smoke.request("/api/ai/rules", method="POST", body=rule)
    hit = smoke.wait("new event arrives while archive schedule is off", lambda: next((x for x in smoke.request(f"/api/ai/detections?cameraId={smoke.camera_id}") if x["ruleId"] == new_rule["id"]), None), timeout=45)
    new_rule["enabled"] = False
    smoke.request("/api/ai/rules/" + new_rule["id"], method="PUT", body=new_rule)
    capture = verify_capture(smoke, hit["alarmId"])
    protected = set(s["id"] for s in capture["segments"])
    # Stop filling the buffer. Pending post-roll still has to finish, and protected event windows survive.
    smoke.request(f"/api/cameras/{smoke.camera_id}/alarm-actions", method="PUT", body={"recording": False, "preSeconds": 3, "postSeconds": 3, "notifyWebhook": False})
    # Observe bounded cleanup by file age rather than assuming any particular keyframe/segment boundary.
    def cleaned():
        oldest = dt.datetime.now(dt.timezone.utc) - dt.timedelta(seconds=28)
        for path in folder.glob("*.mp4"):
            start = dt.datetime.strptime(path.stem, "%Y-%m-%d_%H-%M-%S-%f").replace(tzinfo=dt.timezone.utc)
            if start < oldest:
                end = start + dt.timedelta(seconds=5)
                a = dt.datetime.fromisoformat(capture["start"].replace("Z", "+00:00"))
                b = dt.datetime.fromisoformat(capture["end"].replace("Z", "+00:00"))
                if not (start < b and end > a):
                    return False
        return True
    # Require one cleanup cycle after the old-buffer retention horizon.
    import time
    time.sleep(28)
    smoke.wait("unprotected rolling buffer expires", cleaned, timeout=20)
    latest = smoke.request(f"/api/alarms/{hit['alarmId']}/recording")
    assert latest["state"] == "READY" and protected.issubset({s["id"] for s in latest["segments"]})
    smoke.check("event-only buffer expires unrelated footage while preserving event window")
