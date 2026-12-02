# M8 — Local AI detection and rules

## Delivery boundary

The server runs optional local object detection using ONNX Runtime CPU. It samples an already configured camera through the shared MediaMTX stream, extracts a frame with FFmpeg, executes the operator's local model, evaluates occupancy rules and commits linked AI detections and alarms. Camera audio, images and model input do not go to a cloud inference service. No model or trained weights are bundled or downloaded automatically.

The workbench includes model readiness, model labels, per-camera sampling health, rule creation/editing/deletion, a rectangle preview, paged trigger history and a link to review the associated recording. English and Simplified Chinese follow the same selected language as the rest of the workbench. Colors inherit the existing themes.

This stage implements rectangle occupancy and class/count/confidence/dwell rules. It does not claim face recognition, person identity tracking, line crossing, license plate recognition or a measured accuracy rate. Detection quality depends on the model and deployment scene. The included test graph verifies the execution chain; it is not a trained object detector.

## Configure a model

Set these environment values for the **management server**, then restart it:

| Variable | Meaning | Default |
|---|---|---|
| `VISION_AI_ENABLED` | Enable local model loading and scheduled sampling | `false` |
| `VISION_AI_MODEL` | Path to a local ONNX file | Empty |
| `VISION_AI_MODEL_SHA256` | Required SHA-256 of that exact file | Empty |
| `VISION_AI_LABELS` | UTF-8 file, one class name per line in model output order | Empty |
| `VISION_AI_FORMAT` | `YOLO_RAW` or `XYXY_NMS` | `YOLO_RAW` |
| `VISION_AI_SIZE` | Square static input dimension, a multiple of 32 from 32 through 1280 | `640` |
| `VISION_AI_THREADS` | ONNX intra-op CPU threads, 1–8 | `2` |
| `VISION_AI_INFERENCE_SECONDS` | Cooperative runtime cancellation deadline, 1–30 seconds | `5` |
| `VISION_AI_FRAME_SECONDS` | FFmpeg process deadline, 2–30 seconds | `10` |
| `VISION_AI_RTSP_BASE` | Internal MediaMTX RTSP origin, without credentials/path/query | `rtsp://127.0.0.1:8554` |
| `VISION_AI_RETENTION_DAYS` | Retention for AI detection metadata, 1–3650 days | `30` |
| `VISION_FFMPEG` | FFmpeg executable; shared with clip export | `ffmpeg` |

In the provided Compose stack the internal media origin is `rtsp://media:8554`. Mount model/label files into the server container read-only at the configured paths. Model paths are deployment settings and are not editable through an API. Use a trusted model whose license permits the intended deployment. ONNX Runtime is pinned separately from the model; no Ultralytics package or weights are redistributed.

Model loading verifies the file hash before passing those exact bytes to ONNX Runtime. The file must be a regular file of at most 512 MiB. External-data weight files are not supported. The label file is bounded at 64 KiB with 1–1000 unique, nonempty class names. A missing/invalid model leaves the normal NVR operational and reports AI unavailable. After changing model files or these settings, restart the management server.

### Input/output contract

Only one float32 input and one float32 output are accepted, with static shapes. Input is `[1,3,S,S]`: RGB channels in CHW order, divided by 255. The implementation resizes with preserved aspect ratio, centers the image in a square and pads with RGB `(114,114,114)`.

- `YOLO_RAW`: output `[1,4+C,N]`, `C` matching the label count, `N` between 1 and 50,000. The first four rows are center-x, center-y, width and height in input-image pixels. Remaining rows are class probabilities with no separate objectness column. The highest scoring class is selected, candidates below 0.05 are dropped, and class-aware NMS uses IoU 0.45. At most 300 detections are retained after bounding the NMS candidates to the top 3000 scores.
- `XYXY_NMS`: output `[1,N,6]`, with `N` between 1 and 1000. Each row contains `[x1,y1,x2,y2,confidence,class_id]` in input-image pixels. The model has already applied suppression or produces independent final detections; the server does not apply a second NMS. At most 300 rows survive confidence and validity checks.

Boxes are mapped out of letterbox coordinates, clipped to the scene and returned normalized from 0 to 1. NaN, infinity, invalid scores, unknown class IDs and empty/inverted boxes are rejected. Classification, segmentation, pose, rotated-box and older objectness-based YOLO output tensors require a compatible export; they are not guessed from dimensions.

The raw contract matches documented YOLOv8/YOLO11-style detector exports. An operator should inspect the actual exported graph and class order before installation. The contract, not a model filename, decides compatibility. Primary references:

- [ONNX Runtime Java guide](https://onnxruntime.ai/docs/get-started/with-java.html)
- [ONNX Runtime `RunOptions` cancellation API](https://onnxruntime.ai/docs/api/java/ai/onnxruntime/OrtSession.RunOptions.html)
- [Ultralytics ONNX export options](https://docs.ultralytics.com/modes/export/)
- [Ultralytics documented raw and processed detection tensors](https://docs.ultralytics.com/guides/end2end-detection/)

## Rules and persistence

A rule selects a camera, an exact class label, a minimum score, a normalized rectangle, a minimum object count, continuous occupancy duration, cooldown and sample interval. A detection matches a region when its center lies inside the rectangle, including its boundary. Counts are computed after inference post-processing.

Dwell is **region occupancy across successive samples**, not tracking of the same object. A sample with too few matches, a capture/inference failure, a camera/rule revision, a restart or a sufficiently large sampling gap resets dwell. If several rules use one camera, the camera is sampled at the smallest configured interval and that frame is shared by its rules. Sampling capacity is finite and the observed interval may increase under load; gaps beyond the continuity threshold reset dwell instead of fabricating observations.

Two frame workers with no waiting task queue bound capture concurrency. ONNX inference runs one image at a time and its CPU thread count is configurable. The scheduler rotates eligible cameras. These are resource controls, not licensed device limits. Frames are transient and not saved by AI; ordinary NVR/event recording policies separately control recording retention.

Cooldown uses a conditional database update and persists across a backend restart. A trigger claims the rule revision/cooldown, creates its `AI_DETECTION` alarm and inserts linked detection metadata in one transaction. Failure rolls the claim back. Deleting a rule retains its history. Editing a rule resets dwell but retains the previous trigger time. Alarm actions configured for that camera handle recording windows and webhook delivery independently of whether ONVIF motion rules are enabled.

AI metadata cleanup uses its own retention period. Alarm and recording retention remain governed by their corresponding policies. Only the strongest matching box and matched-object count are stored for each trigger; the API is a trigger history, not a continuously retained detection feed.

## API

All routes use the existing authenticated session and mutation protections. Blocking database, process and inference operations stay off the WebFlux event loop.

| Route | Behavior |
|---|---|
| `GET /api/ai/status` | Model readiness, format/hash/labels, camera sampling health, worker usage |
| `GET /api/ai/rules?cameraId=…` | Rules for one camera or all current cameras |
| `POST /api/ai/rules` | Create a rule |
| `PUT /api/ai/rules/{id}` | Replace rule configuration; preserve prior cooldown timestamp |
| `DELETE /api/ai/rules/{id}` | Delete rule, retain trigger history |
| `GET /api/ai/detections?cameraId=…&limit=50&offset=0` | Trigger metadata, with a maximum page size of 200 |

Rule body fields are `cameraId`, `name`, `enabled`, `label`, `confidence`, `x1`, `y1`, `x2`, `y2`, `minimumObjects`, `dwellSeconds`, `cooldownSeconds`, and `sampleSeconds`. Coordinates and score must be finite. Server-assigned IDs, revision and last-fire timestamp cannot be overwritten by request values.

## Verification

Evidence recorded on **2026-12-03 (Asia/Taipei)** for implementation commit [`08cfa088`](https://github.com/xzcode/ex-vision/commit/08cfa0886df9ffa6a90a7a996d829a9f9d1d173f):

- The [backend verification job](https://github.com/xzcode/ex-vision/actions/runs/46973528120/job/143794570915) completed successfully: **38 tests, zero failures, errors or skipped tests**. This includes the native ONNX runtime and both AI rule/persistence suites below.
- The [real-media job](https://github.com/xzcode/ex-vision/actions/runs/46973528120/job/143795066159) completed successfully with **24 recorded checks**, including actual RTSP-to-inference-to-alarm, signed webhook retry/acceptance, linked pre/post-event recording, AI detection/alarm linkage after a backend restart, and event-only buffer cleanup that preserves the event window. Its artifact SHA-256 was independently checked before extracting the [compact media report](verification/m9-media-result.json).
- The workbench completed **9 recorded checks** with no unhandled page errors, covering actual live video, recording playback/export, synthetic microphone release after backchannel rejection, and phone navigation to AI-linked recording. All five screenshots were inspected. Live, Alarms before and after its action, AI rules and linked playback each retained a 390px document/content width and zero horizontal page scroll; the complete event recording summary was visible and the live connection overlay cleared after decoding. The [workbench report](verification/m9-workbench-media-result.json) retains the measured geometry, media observations and screenshot checksums.

| Check | Verified behavior |
|---|---|
| `OnnxDetectorTest` — 2 tests | Native ONNX inference on a small input-dependent graph; white and black input images produce different results, checksum rejection, letterbox reversal, same-class NMS and malformed tensor rejection |
| `AiRuleEvaluatorTest` — 2 tests | Class/score/region matching, dwell, missing observations, camera revision, count and finite-value validation |
| `AiPersistenceTest` — 1 test | Restart-safe cooldown, stale-revision rejection, failed alarm transaction rollback and history after rule deletion |
| `scripts/ai_smoke.py` | Real RTSP video passes through shared MediaMTX, FFmpeg PNG extraction, native ONNX inference and persisted alarm/detection linkage; the same detection survives a backend restart |
| `scripts/alarm_smoke.py` and workbench media smoke | The resulting AI alarm reaches signed webhook retry/acceptance, links actual retained pre/post-event segments, and opens its recording through the phone workbench |

The inference fixture is an explicitly artificial input-dependent graph, not a trained-accuracy benchmark. These checks exercise the real runtime and media pipeline with synthetic video.

The fixture is stored as Base64 text for deterministic source distribution. Its generator uses `onnx==1.18.0`; rebuilding it is optional and not part of application startup or CI inference. CI consumes the committed graph with the Java runtime.

Physical camera compatibility, scene accuracy, hardware capacity, sustained thermal/load behavior and trained-model false-positive rates remain deployment acceptance work. They have not been established by a protocol fixture or a synthetic video test.
