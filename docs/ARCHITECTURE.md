# Architecture decisions — M0–M9

## Scope and runtime

The management server is a Java 21 / Spring WebFlux modular monolith. JDBC is deliberate for transactional metadata and portable H2/PostgreSQL development/deployment; all API database calls and blocking ONVIF operations run on boundedElastic. Scheduled indexing, retention and media reconciliation have separate scheduling capacity. An export executor limits concurrent disk/process work, independently of camera count.

The shared Vue workbench is served by Nginx. The Tauri app is a native multi-window launcher for independently hosted workbenches. Remote pages are not given desktop IPC permissions. M3 does not package the NVR server/media process into each desktop client.

```mermaid
flowchart TD
  UI["Web / desktop workbench"] --> GW["Nginx gateway"]
  GW -->|"Management / protected playback"| API["Java management server"]
  GW -->|"HLS / WHEP signalling"| MTX["MediaMTX"]
  MTX -->|"Scoped token verification"| API
  CAM["IP cameras"] -->|"RTSP main / sub"| MTX
  MTX -->|"WebRTC media"| UI
  MTX -->|"Original-codec segments"| DISK["Recording pools"]
  API --> DB["PostgreSQL / H2 metadata"]
  API -->|"Index / retention / export"| DISK
```

MediaMTX is pinned to 1.22.0 and accessed through `MediaEngine`. It was selected from the planned alternatives because RTSP pull, WHEP, HLS and fragmented MP4 recording share a small independently deployable runtime. The adapter is not a claim that ZLMediaKit is implemented. Raw camera credentials exist only inside encrypted application records and the media process's in-memory source configuration.

## Recovery and storage

1. Camera records are authoritative. Every reconciliation compares desired paths with MediaMTX runtime paths. Missing paths are recreated after a restart; unchanged paths are not patched repeatedly.
2. Continuous/scheduled recording uses `sourceOnDemand=false` during active periods. Unrecorded/substream paths pull only for viewers.
3. Main paths are `cam_<uuid-without-hyphens>`; sub paths have `_sub`. Each source is shared by viewers. No arbitrary path from a browser enters MediaMTX's control API.
4. The selected storage-pool assignment is persisted. A writable pool with sufficient reserve is required before enabling recording; another available pool can be selected when the current pool reaches its reserve.
5. File names contain UTC start time at microsecond resolution. MediaMTX runs with `TZ=UTC`. Closed segments are probed by FFprobe and indexed independently of the media server. Active tail files are excluded; last segments become indexable after recording stops and their size stabilizes.
6. Retention only removes indexed, finalized files under canonical configured roots. Paths/symlinks cannot escape those roots. File and export readers lease input segments. Disconnected storage is not treated as deliberate deletion.
7. Camera deletion stops its live path but leaves archive policy/index entries. H2/PostgreSQL and the filesystem together retain the archive. Archived files can remain accessible by recording ID; the current device picker shows currently configured cameras.

MediaMTX time-based cleanup is disabled (`recordDeleteAfter:0s`); one application policy owns deletion. Storage summaries count finalized indexed recording bytes, not the active unindexed tail. Multiple pools sharing one filesystem do not multiply its reported physical capacity.

## Authentication

First-run setup requires an installation-specific token. Passwords are one-way hashed; sessions are opaque HttpOnly cookies stored hashed in the database. Unsafe API operations require an explicit application header and matching Origin when supplied. Camera secrets use AES-GCM and an installation key outside the database; this improves at-rest handling but cannot protect against an attacker who has both the database and the key.

MediaMTX's internal authentication callback does not trust network location. A backend service credential authorizes control operations. Browser tickets are HMAC-signed, exact-path scoped and expire after ten minutes; client refresh/reconnect maintains long-lived viewing. Anonymous and publish actions are denied in production. Nginx does not expose the callback or the media control API and does not log query-string tokens.

M9 retains one administrator role. Fine-grained per-camera/tenant roles and enterprise audit workflows belong to later stages; they are not implied by having a login page.

## Playback and export

Timeline queries return actual closed segment intervals and preserve gaps. The web client drives selected camera players from one wall-clock cursor; their per-file offsets account for different segment starts. Protected MP4 resources support byte ranges. Speed changes are browser playback speed changes and do not transcode video.

Exports are persistent jobs. Their source segments are leased before queueing. FFmpeg concatenates continuous segments and stream-copies codecs to ordinary MP4 with a fast-start index. Significant gaps are rejected rather than silently removing real elapsed time. Codec changes may make a range non-concatenable; the job reports failure rather than claiming successful output. Keyframe alignment is expected, not frame-accurate cutting. Interrupted jobs become FAILED after server restart with a resubmission message.

## Boundaries

M6–M9 modules are described below. Automatic codec transcoding, cluster failover, P2P, fine-grained roles and vendor SDKs remain later additions. A machine's measured capacity and a physical camera's interoperability must be established with the real workload.


## M6 actions and audio

Alarm rows, capture windows and notification outbox rows commit together. Network delivery is asynchronous, bounded and at least once; an idempotency event ID and timestamped HMAC allow receivers to reject replays/duplicates. Endpoint/key values share the installation secret store, whose missing-key guard now covers camera, webhook and provisioned GB credentials.

Event-only recording uses the existing main media path and a distinct buffer directory, so it does not open a second camera stream and cannot reclassify an ordinary archived file as disposable pre-roll. Persistent capture windows retain overlapping finalized segments. Normal retention and disk pressure remain authoritative; unavailable pools preserve metadata and return explicit unavailable recording status.

Microphone audio travels from a secure browser AudioWorklet in short bounded HTTP chunks to a login-owned RTSP session. The backend negotiates and encodes G.711 RTP; the browser never receives the camera credential. Pacing, resource bounds, inactivity expiry, maximum duration and native/background cleanup constrain the lifetime independently at both ends. This is a narrow ONVIF backchannel implementation, with physical audio testing separate.

## M7 device protocols

The optional GB registrar binds an explicitly configured private UDP endpoint. It authenticates provisioned devices and handles catalog, keepalive, RecordInfo and INVITE/ACK/BYE. A separately deployed RTP/PS bridge receives the media and exposes an internal RTSP source. The source enters the same CameraService/MediaMTX live path as other cameras. Only resources recorded as owned by this service are eligible for session cleanup; camera edits must not allow stale session cleanup to mutate an unrelated replacement source.

ONVIF archive search uses bounded search leases and trusted device endpoints. Replay tickets are short-lived and bound to the login; a loopback RTSP adapter adds the ONVIF replay clock-range requirements while FFmpeg copies video and converts any audio to AAC in fragmented MP4. Browser clients access a protected same-origin API, without an arbitrary remote URI or long-term camera credential. These paths are server-mediated, distinct from ordinary live media routing.

## M8 local inference

Local inference is optional and disabled until model configuration is supplied. The ONNX graph bytes are checksum-verified before native loading. A bounded worker set reads a single frame through an internal path-scoped MediaMTX ticket, performs declared-format preprocessing/inference, and evaluates spatial/class/confidence/occupancy rules. Temporary frames are not archived by the inference module. Persistent cooldown claims, hit history and an M6 alarm share a database transaction. Inference fixtures establish execution behavior; a separately selected trained model determines production recognition performance.

## M9 mobile clients

Android uses a native activity/WebView and iOS uses SwiftUI/WKWebView. Both store server profiles and use the existing hosted workbench rather than embedding an NVR per phone. Remote pages receive no privileged JavaScript bridge. Origin policies restrict navigation, subresources, media permissions and downloads; native lifecycle callbacks stop microphone/viewer activity when leaving the workbench or backgrounding. HTTPS is the default, with explicit private-IP HTTP opt-in. The phone layout exposes a touch navigation menu and full-width video with a compact camera picker.
