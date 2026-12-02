# M6 — device control, alarms and actions

The M6 implementation passed automated acceptance as part of the M0–M9 checkpoint. See [VERIFICATION.md](VERIFICATION.md) for the exact tested commit and remaining physical-device acceptance work. Physical camera interoperability is separate from the socket and synthetic-media fixtures.

## Device control and two-way audio

ONVIF Media1/Media2, PTZ and Event services are discovered from the configured device endpoint. Credentials remain encrypted in camera records; SOAP service discovery checks host ownership and does not follow redirects. PTZ supports normalized short velocity pulses, explicit Stop, and list/save/goto/remove preset operations. Model-specific coordinate ranges still need physical-device checks.

The browser captures microphone input only after the operator presses Start. It requires a secure context (HTTPS or localhost), AudioWorklet and microphone permission. The server negotiates a separate ONVIF RTSP backchannel, converts 8 kHz mono PCM16LE to G.711 PCMA/PCMU, and transmits paced 20 ms RTP packets over the negotiated TCP interleaved channels. Periodic RTCP includes a sender report and SDES CNAME. Listening uses the live player's supported audio track.

Each session is owned by the initiating login, exclusive per camera, expires after at most 25 seconds (or earlier device timeout), and closes after five seconds without audio. Camera changes, stop/cancel, page hiding, native app backgrounding and navigation release the microphone. Late permission responses and cancelled negotiation are checked before attachment. The browser holds only the current and latest pending short audio chunk; microphone audio is not persisted.

Supported negotiation: RTSP/1.0, G.711 at 8 kHz mono, TCP interleaving, Basic or MD5/SHA-256 Digest (`qop=auth` or absent), and RTSPS with a valid certificate. The server sets up the advertised backchannel track only. Other codecs/transports, vendor-specific half-duplex modes, and devices requiring additional tracks in the same session require separate compatibility work. Successful protocol setup does not prove audible speaker output.

## Event sources and history

PullPoint event subscriptions preserve WS-Addressing reference parameters, recreate expiring leases, unsubscribe when disabled, and retry with bounded workers. Active motion/tamper notifications enter durable alarm history. Connection rules explicitly keep the main video stream connected even without viewers. Stream loss/recovery requires stable observations for `VISION_STREAM_ALARM_SECONDS` (default 15, range 3–600); media-engine outages suspend camera measurement. Event-service failure and RTSP stream failure have distinct alarm kinds.

Rules default off. History contains event time and ingestion time, supports cooldown, acknowledgement and pagination, survives camera deletion, and links to playback. AI rules use the same action pipeline and can trigger without enabling ONVIF event rules.

## Event recording

Camera action settings independently enable event recording, configure 0–300 seconds of pre-roll and 1–600 seconds of post-roll, and opt into webhook delivery. Recording and notification intents are committed in the same database transaction as the alarm.

When ordinary continuous/scheduled recording is active, its existing archive supplies the event window. Otherwise, event recording keeps the shared main stream connected and writes a rolling buffer in separate `buf_cam_<camera UUID without hyphens>` directories, normally in segments of at most five seconds (keyframe dependent). The MediaMTX template is `buf_%path`, retaining its required path variable. Ordinary archives stay under `cam_<camera UUID without hyphens>` directories and never inherit buffer deletion policy after a configuration change. The indexer also recognizes the earlier `buf_<camera UUID without hyphens>` layout.

An event's protected window uses ingestion time so an incorrect device clock cannot direct buffer retention. Overlapping windows refer to existing segments rather than copying footage. Pending post-roll continues if action capture is subsequently switched off; explicitly disabling/deleting a camera still stops its stream. Restart recovery reads the persisted windows. Closed, indexed buffer segments outside any event window expire after the configured pre-roll plus a short indexing margin. This temporary-buffer cleanup remains active when automatic archive retention is disabled.

The alarm recording API reports `PENDING`, `READY`, `PARTIAL`, `MISSING`, `UNAVAILABLE` or `NOT_REQUESTED`, verifies file availability, and returns actual segments and covered seconds. Newly enabled buffers, restarts, late source data and stream outages can leave gaps. Normal archive retention and disk reserve pressure still apply to captured footage; event retention is not an immutable legal hold. Segment and keyframe boundaries can retain extra footage around a requested window.

## Notifications

An administrator configures one optional HTTP(S) webhook receiver and a 32–1024 character signing secret. The endpoint and secret are encrypted with the installation key; API views expose only the destination origin and configured flags. Public receivers require HTTPS; explicit loopback/private-network receivers may use HTTP. Metadata/link-local destinations and redirects are rejected. Delivery validates DNS answers using the existing endpoint policy; this is not DNS pinning.

The durable outbox retries temporary failures with exponential backoff, at most six claimed attempts, and reports queued/sending/delivered/failed/cancelled state. Startup and stalled-task recovery resume interrupted delivery. Changing receiver settings cancels queued notifications for the old revision; a request already in flight may complete. Workers are bounded and do not block the WebFlux event loop.

Each JSON event is accompanied by `X-EX-Vision-Id`, `X-EX-Vision-Timestamp` (Unix seconds) and `X-EX-Vision-Signature: sha256=<hex>`. The signature is HMAC-SHA256 over the timestamp, a literal period, and the exact UTF-8 body. Receivers must validate the signature/time window and deduplicate the event ID. Delivery is at least once, including after a crash between receiver acceptance and the local success write. Email, APNs and FCM delivery are not implemented.

## Verification and references

The [successful M0–M9 workflow](https://github.com/xzcode/ex-vision/actions/runs/46973528120) tested source `08cfa0886df9ffa6a90a7a996d829a9f9d1d173f`. Its backend passed 38 tests with zero failures, errors or skips, including protocol fixtures for Digest/SDP/RTP/teardown, session isolation, stream debounce, database action atomicity, signed webhook retry/restart, and buffer retention versus ordinary archives and leases. The media job passed all 24 integration assertions, including actual RTSP frame inference, a persisted alarm, a signed local receiver with retry, finalized pre/post-event footage, browser microphone cleanup, restart recovery, and event-only buffer expiry while preserving captured footage. Exact evidence is recorded in [VERIFICATION.md](VERIFICATION.md) and the [M9 media report](verification/m9-media-result.json).

Primary references: [ONVIF Streaming specification, backchannel §5.3](https://www.onvif.org/onvif/specs/stream/ONVIF-Streaming-Spec.pdf), [ONVIF Event WSDL](https://www.onvif.org/ver10/events/wsdl/event.wsdl), [ONVIF PTZ WSDL](https://www.onvif.org/ver20/ptz/wsdl/ptz.wsdl), and [RTP/RTCP RFC 3550](https://www.rfc-editor.org/rfc/rfc3550.html).
