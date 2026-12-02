# M0–M9 integration contract

All routes are same-origin under `/api`. JSON error `{message, code?}`. Session cookie is HttpOnly. Unsafe requests carry `X-EX-Vision: 1`. Controllers isolate blocking work on boundedElastic. Responses use ISO-8601 UTC timestamps. Credentials never appear in camera/ONVIF response URLs.

## Account

- GET `/auth/status` -> `{setupRequired:boolean, authenticated:boolean, username?:string}`
- POST `/auth/setup` `{username,password,setupToken}` -> session + `{username}`; one-time, password >=12. The installation bootstrap token is required for local and remote setup alike.
- POST `/auth/login` `{username,password}` -> session + `{username}`
- POST `/auth/logout` -> 204
- GET `/system` -> `{version,mediaOnline,mediaVersion,cameraCount,onlineCount,recordingCount,storage:{totalBytes,usableBytes,recordingBytes,reservePercent},warnings:string[]}`

## Cameras

Camera JSON `{id,name,groupName,rtspUrl,subStreamUrl,onvifUrl,username,hasPassword,enabled,recordingMode,retentionDays,timezone,scheduleStart,scheduleEnd,scheduleDays,status?,createdAt,updatedAt}`. `recordingMode` is `OFF|CONTINUOUS|SCHEDULED`; scheduleDays use ISO 1=Monday..7=Sunday. Empty groupName defaults to Default. URLs are credential-free. Blank password in update preserves saved value. Camera request uses same editable fields + password, no id/hasPassword/timestamps/status.

- GET `/cameras` -> Camera[]
- POST `/cameras` -> Camera
- PUT `/cameras/{id}` -> Camera
- DELETE `/cameras/{id}` -> 204 (removes live route, preserves indexed recordings until retention)
- POST `/cameras/import` `{cameras:CameraRequest[]}` -> `{imported:Camera[],errors:{index,message}[]}`
- POST `/onvif/discover` -> `{devices:[{endpoint,name,addresses:string[],scopes:string[]}],warnings:string[]}`
- POST `/onvif/profiles` `{endpoint,username,password}` -> `{manufacturer,model,profiles:[{token,name,rtspUrl,width,height}]} `

## Live

- GET `/cameras/{id}/stream?quality=main|sub` -> `{cameraId,status,path,whepUrl,hlsUrl,token,expiresAt,message?}`. Status `ONLINE|OFFLINE|CONNECTING|DISABLED`; HLS URL includes token, client MUST append current token to every playlist/segment request (hls.js loader). WHEP POST SDP (Authorization Bearer token) returns SDP + Location; clean up DELETE on close. Errors must show an offline card, never fabricated video.
- POST `/cameras/{id}/reconnect` -> `{status}`
- GET `/streams/status` -> `{[cameraId]:{status,recording:boolean,tracks:string[],bytesReceived:number}}`

## Recording / playback

- GET `/recordings?cameraId=...&start=ISO&end=ISO` -> `{segments:[{id,cameraId,start,end,duration,bytes,playbackUrl}],totalDuration,source:"index"}`
- GET `/recordings/{id}/file` -> video/mp4, Range supported
- POST `/exports` `{cameraId,start,end}` -> `{id,status,createdAt,progress,message?,downloadUrl?}`; status `QUEUED|RUNNING|COMPLETED|FAILED`
- GET `/exports` -> export job[]
- GET `/exports/{id}` -> export job
- GET `/exports/{id}/file` -> downloadable MP4 when completed
- DELETE `/exports/{id}` -> 204; delete completed/failed job and its file only
- GET `/storage` -> `{totalBytes,usableBytes,recordingBytes,reservePercent,retentionEnabled,pools:[{id,name,path,totalBytes,usableBytes,recordingBytes,available}],warnings:string[]}`
- PUT `/storage` `{reservePercent,retentionEnabled}` -> storage summary. Paths are server-side config, not arbitrary browser filesystem paths.

## Server integration boundaries

The server packages separate account/authentication, cameras, ONVIF, media control, recording, storage and system status. Device services do not depend directly on a particular media engine.

CameraService public blocking methods: `List<Camera> list()`, `Camera get(String id)` (404 when absent), `String sourceUrl(String id, boolean sub)`, with the public `Camera` record in `io.exvision.camera.Camera`; fields as above. Media reconciliation runs every 3 seconds by default (`VISION_RECONCILE_MS`), so camera changes need no direct engine dependency. The auth filter permits the explicitly public setup/login/status routes and the internal media callback; the latter independently verifies service credentials or scoped media tokens. All other management APIs require an authenticated session.

Use the JdbcTemplate bean, transaction-capable datasource (file H2 in development, PostgreSQL in deployment) and Jackson ObjectMapper. Recording/storage tables initialize independently of account/camera tables. Persistent application data uses `VISION_DATA_DIR` (default `./data`); configurable recording/export roots can live on separate disks. The default server port is 8080. Spring can serve packaged or configured static web resources; Nginx serves frontend assets and forwards live streaming in the Compose installation.

## M6 development endpoints

All use existing administrator session and mutation CSRF checks.

- `GET /api/cameras/{id}/control/capabilities`: advertised ONVIF/event/media profiles, PTZ/audio flags, `talkImplemented` (server implementation available; a device still has to negotiate support).
- `POST /api/cameras/{id}/control/move`: `{profileToken,pan,tilt,zoom,millis}`, each axis -1..1 and 100..1000 ms.
- `POST /api/cameras/{id}/control/stop`: `{profileToken}`.
- `GET /api/cameras/{id}/control/presets?profile=...`, `POST /api/cameras/{id}/control/presets`: `{profileToken,name,token?}`; POST to `/presets/goto` or `/presets/remove`: `{profileToken,token}`.
- `GET|PUT /api/cameras/{id}/alarm-rule`: `{cameraId,enabled,motion,tamper,connection,cooldownSeconds}`; enabled defaults false.
- `GET /api/cameras/{id}/event-health`: state, failures, lastSuccess, sanitized error code.
- `GET /api/alarms?cameraId=&unacknowledged=false&limit=50&offset=0`; `POST /api/alarms/{id}/acknowledge`. Event time and receive time are separate UTC instants. Use the recording-status endpoint below to inspect actual event footage.

### M6 stream alarms and audio backchannel

- A camera alarm rule with `enabled:true,connection:true` keeps its main RTSP path connected. It emits `STREAM_LOST` / `STREAM_RECOVERED` after debounced observations, independent of `EVENT_UNREACHABLE` / `EVENT_RECOVERED`. `VISION_STREAM_ALARM_SECONDS` defaults to 15 (3–600 seconds). An engine outage is not a camera outage.
- `POST /api/cameras/{cameraId}/talk/start` returns a negotiated ticket `{id,codec,sampleRate,frameSamples,maxSeconds,expiresAt}`. One session per camera; same authenticated login owns the ticket. It returns an explicit unsupported error when no compatible G.711/TCP track is negotiated.
- `POST /api/cameras/{cameraId}/talk/{id}/audio` requires `Content-Type: application/octet-stream` and the existing `X-EX-Vision: 1` header. Body: 320–1600 bytes, an integer number of 20 ms signed PCM16LE frames (8 kHz mono). Successful sends return 204. Excess rate, invalid frames, expired sessions and cross-session access are rejected.
- `POST /api/cameras/{cameraId}/talk/{id}/stop` releases the audio session. Hard expiry is at most 25 seconds and idle expiry is 5 seconds. No recording or storage of microphone input.


### M6 recording actions and notifications

- `GET|PUT /api/cameras/{id}/alarm-actions`: `{cameraId,recording,preSeconds,postSeconds,notifyWebhook}`. Pre-roll 0–300 seconds, post-roll 1–600. Independent from ONVIF rule enablement; applies to accepted ONVIF, connection and AI alarms.
- `GET /api/alarms/{id}/recording`: `{state,start?,end?,expiresAt?,coveredSeconds?,unavailableSegments?,segments}`. State is `NOT_REQUESTED|PENDING|READY|PARTIAL|MISSING|UNAVAILABLE`; segments reference existing authenticated recording endpoints.
- `GET /api/notifications/webhook`: `{enabled,origin,hasUrl,hasSecret}`. `PUT` accepts `{enabled,url,secret}`. Blank URL/secret preserves the saved value; disabling does not erase it. Configuration changes cancel queued deliveries for the previous revision.
- `GET /api/notifications/deliveries`: latest 100 `{alarmId,status,attempts,updatedAt,message}`; status `QUEUED|SENDING|DELIVERED|FAILED|CANCELLED`. No endpoint path or signing secret is returned. See [M6](M6-STATUS.md) for signature verification and at-least-once semantics.

## M7 GB28181 and device recordings

All management routes use the existing authenticated administrator session. GB service is disabled unless deployment configuration enables it. SIP registration independently requires a provisioned device ID, source address and Digest authentication.

- `GET /api/gb28181/status`, `GET /api/gb28181/devices`.
- `PUT /api/gb28181/devices`: provision a device; `DELETE /api/gb28181/devices/{id}` removes it and closes its owned sessions.
- `GET /api/gb28181/devices/{id}/channels`; `POST /api/gb28181/devices/{id}/catalog` requests a fresh catalog.
- `GET /api/gb28181/devices/{id}/channels/{channel}/recordings?start=ISO&end=ISO` issues RecordInfo and returns a bounded result with an explicit truncation flag.
- `POST /api/gb28181/devices/{id}/channels/{channel}/play`: `{}` for live, or `{start,end}` for device recording playback. Returns a session and imported camera ID; use existing live stream endpoints for the browser transport.
- `GET /api/gb28181/sessions`; `POST /api/gb28181/sessions/{id}/stop`.
- `GET /api/cameras/{id}/archive/recordings` discovers the device's ONVIF Recording Search service, completes a bounded search and ends the search lease.
- `POST /api/cameras/{id}/archive/replay`: `{recordingToken,start,end}` returns a short-lived login-owned ticket. `GET /api/cameras/{id}/archive/replay/{ticket}` streams fragmented MP4, copying video and converting any audio to AAC, with the ONVIF clock-range replay headers applied server-side; `POST .../{ticket}/stop` cancels it. There is no arbitrary device URI in the browser request.

Protocol and deployment boundaries: [M7](M7-STATUS.md). The optional RTP/PS bridge is a separate media component.

## M8 local AI

- `GET /api/ai/status`: detector enabled/readiness/state, exact model hash, format/input size/labels, sampled-camera health and worker occupancy. A configured feature is not reported as ready unless the model is loaded and validated.
- `GET /api/ai/rules?cameraId=...`; `POST /api/ai/rules`; `PUT|DELETE /api/ai/rules/{id}`.
- Rule fields: `{id?,cameraId,name,enabled,label,confidence,x1,y1,x2,y2,minimumObjects,dwellSeconds,cooldownSeconds,sampleSeconds,lastFiredAt?,updatedAt?}`. Rectangle coordinates are normalized 0–1; continuous sampled occupancy resets on missed observations or revisions.
- `GET /api/ai/detections?cameraId=...&limit=50&offset=0`: persistent detections with class, confidence, normalized bounding box, object count, time and linked alarm ID. Limit is 1–200.
- `AI_DETECTION` alarms use the M6 history, acknowledgement, recording and webhook actions. Rules do not require ONVIF.

Model contracts, installation and capacity: [M8](M8-STATUS.md).

## M9 clients

Android and iOS clients connect to the same hosted workbench and authenticated API. They add server profiles, origin-restricted native WebViews, lifecycle cleanup and native export handling; there is no separate unauthenticated mobile API. Passwords are entered into the server's sign-in page, and no privileged native JavaScript bridge is exposed to it. Native build/installation instructions are in [clients/mobile](../clients/mobile/README.md).
