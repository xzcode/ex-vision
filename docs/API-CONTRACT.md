# M0–M5 integration contract

All routes are same-origin under `/api`. JSON error `{message, code?}`. Session cookie is HttpOnly. Unsafe requests carry `X-EX-Vision: 1`. Controllers isolate blocking work on boundedElastic. Responses use ISO-8601 UTC timestamps. Credentials never appear in camera/ONVIF response URLs.

## Account

- GET `/auth/status` -> `{setupRequired:boolean, authenticated:boolean, username?:string}`
- POST `/auth/setup` `{username,password}` -> session + `{username}`; one-time, password >=12, first-run bootstrap token required remotely (implementation to document).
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

## Server Java contracts (parallel ownership)

Backend agent owns `io.exvision.auth`, `.camera`, `.onvif`, `.common`, `VisionApplication`, `application.yml`, `schema.sql`, server pom + backend tests. Root owns `.media`, `.recording`, `.storage`, `.system`, root pom/build/deploy/scripts/docs.

CameraService public blocking methods: `List<Camera> list()`, `Camera get(String id)` (404 when absent), `String sourceUrl(String id, boolean sub)`, with the public `Camera` record in `io.exvision.camera.Camera`; fields as above. Root schedules media reconciliation every 5s, camera changes need no direct media dependency. Auth filter permits `/internal/media/auth` without session; validates every other API. Root media callback independently verifies media credentials or signed path tokens.

Use JdbcTemplate bean and transaction-capable JDBC datasource (file H2 in dev, PostgreSQL in deployment), Jackson ObjectMapper. Root recording schema initialized separately, so no edits to agent schema file needed. Persistent data under `VISION_DATA_DIR` default `./data`. Basic config properties available via `@Value` environment/property values. Server port 8080. Backend can serve classpath static web files; Nginx deployment serves frontend and streams directly.
