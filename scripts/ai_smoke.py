"""Real RTSP -> FFmpeg -> ONNX -> durable alarm smoke helpers.

The tiny graph is an input-dependent inference fixture. It tests the complete
execution chain and does not measure a trained detector's accuracy.
"""
import base64
import datetime as dt
import hashlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def configure(smoke):
    model = base64.b64decode((ROOT / "server/src/test/resources/ai/luminance.onnx.base64").read_bytes())
    model_path = smoke.work / "ai-fixture.onnx"
    labels_path = smoke.work / "ai-labels.txt"
    model_path.write_bytes(model)
    labels_path.write_text("person\n")
    smoke.env.update({
        "VISION_AI_ENABLED": "true", "VISION_AI_MODEL": str(model_path),
        "VISION_AI_MODEL_SHA256": hashlib.sha256(model).hexdigest(),
        "VISION_AI_LABELS": str(labels_path), "VISION_AI_FORMAT": "XYXY_NMS",
        "VISION_AI_SIZE": "32", "VISION_AI_THREADS": "1",
        "VISION_AI_RTSP_BASE": f"rtsp://127.0.0.1:{smoke.rtsp_port}",
        "VISION_FFMPEG": smoke.args.ffmpeg,
    })


def verify(smoke):
    smoke.request("/api/ai/status", expected=(401,), use_session=False)
    smoke.request("/api/ai/rules", expected=(401,), use_session=False)
    status = smoke.request("/api/ai/status")
    assert status["detector"]["ready"], status["detector"]["state"]
    assert status["detector"]["format"] == "XYXY_NMS"
    smoke.request(f"/api/cameras/{smoke.camera_id}/alarm-actions", method="PUT", body={
        "recording": True, "preSeconds": 3, "postSeconds": 3, "notifyWebhook": bool(getattr(smoke, "webhook_enabled", False))})

    def buffered():
        segments = smoke.query_recordings()
        cutoff = dt.datetime.now(dt.timezone.utc) - dt.timedelta(seconds=6)
        return len(segments) >= 2 and any(dt.datetime.fromisoformat(s["start"].replace("Z", "+00:00")) < cutoff for s in segments)
    smoke.wait("AI event pre-roll buffer", buffered, timeout=40)
    rule = smoke.request("/api/ai/rules", method="POST", body={
        "cameraId": smoke.camera_id, "name": "Input-dependent inference fixture", "enabled": True,
        "label": "person", "confidence": 0.05, "x1": 0, "y1": 0, "x2": 1, "y2": 1,
        "minimumObjects": 1, "dwellSeconds": 0, "cooldownSeconds": 3600, "sampleSeconds": 2})
    hits = smoke.wait("RTSP frame reaches local ONNX inference and alarm persistence",
        lambda: smoke.request(f"/api/ai/detections?cameraId={smoke.camera_id}"), timeout=45)
    hit = next(h for h in hits if h["ruleId"] == rule["id"])
    assert hit["confidence"] > 0.05 and hit["objectCount"] == 1
    assert 0 <= hit["x1"] < hit["x2"] <= 1 and 0 <= hit["y1"] < hit["y2"] <= 1
    alarms = smoke.request(f"/api/alarms?cameraId={smoke.camera_id}")
    assert any(a["id"] == hit["alarmId"] and a["kind"] == "AI_DETECTION" for a in alarms)
    rule["enabled"] = False
    smoke.request("/api/ai/rules/" + rule["id"], method="PUT", body=rule)
    smoke.ai_detection = hit
    smoke.check("real RTSP frame local ONNX inference and durable AI alarm", alarmId=hit["alarmId"], confidence=hit["confidence"])
    return {"alarmId": hit["alarmId"], "cameraId": smoke.camera_id, "ruleId": rule["id"], "rule": rule}


def verify_restart(smoke):
    hits = smoke.request(f"/api/ai/detections?cameraId={smoke.camera_id}")
    assert any(hit["id"] == smoke.ai_detection["id"] for hit in hits)
    smoke.check("AI detection and alarm linkage survive backend restart")
