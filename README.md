# EX Vision

[English](README.md) · [简体中文](README.zh-CN.md)

An independently deployable video management and network recording platform. Connect standard IP cameras, watch a configurable live grid, record continuously or on a schedule, browse a synchronized timeline, and export MP4 clips. Camera video stays on your own infrastructure.

**Current milestone: M0–M5 implemented and automated acceptance passed.** This repository contains the management server, web workbench, desktop launcher and deployment stack. Backend/web, actual synthetic media, Compose/PostgreSQL and Windows/macOS/Linux packaging gates all passed. The [verification record](docs/VERIFICATION.md) includes evidence, preview installer downloads and the remaining physical-camera, installation and endurance acceptance work.

## Included

| Area | Functionality |
|---|---|
| Setup and access | One-time bootstrap token, administrator account, HttpOnly sessions, request-origin/CSRF checks, login throttling |
| Devices | RTSP/RTSPS sources, main/sub streams, groups, editing, enable/disable, JSON batch import |
| ONVIF | WS-Discovery, advertised Media1/Media2 service discovery, stream profiles, WS-Security and HTTP authentication |
| Live workbench | 1/4/9/16/25/36/64 cells, drag and drop, persisted layout, rotation, fullscreen, snapshots, zoom, mute, quality selection |
| Video transport | WebRTC/WHEP with HLS fallback; one shared upstream source per configured stream |
| Recording | Original-codec fMP4 segments, continuous/weekly schedules, timezone-aware overnight periods, automatic recovery |
| Storage | Configurable recording pools, persistent assignments, retention by age, free-space reserve, trusted-path checks |
| Playback | Calendar/day timeline, gaps remain visible, synchronized cameras, seeking, variable speed, HTTP byte ranges |
| Export | Persistent asynchronous jobs, MP4 stream-copy export, pinned input segments, download and removal |
| Appearance | Black, grey, white and soft-white themes; system language with English/Chinese overrides |
| Desktop | Tauri launcher for server workbenches, isolated remote windows, multi-server/multi-window use |

No device-count licence limit. Actual stream capacity depends on bitrate, disk throughput, network bandwidth and client decoding resources.

![EX Vision live workbench](docs/images/live-workbench.png)

Actual workbench screenshot from the authenticated synthetic RTSP integration test. The color-bar source is transmitted and decoded video, not a physical-camera compatibility claim.

## Start with Docker Compose

Requirements: Docker Engine with Compose v2, Python 3 for initial configuration, and storage sized for your recordings. CPU recording does not require a GPU; browser playback requires compatible camera codecs.

```bash
git clone https://github.com/xzcode/ex-vision.git
cd ex-vision
python3 scripts/configure.py
docker compose --env-file deploy/.env -f deploy/compose.yml up -d --build
```

Open `http://localhost:8090`. Retrieve `VISION_SETUP_TOKEN` from the private `deploy/.env` file and set your administrator username and a password of at least 12 characters. There is no shared default password. The setup token stops working after the first administrator is created.

For an explicitly accessible LAN installation, create the configuration with your server's reachable address **before** starting:

```bash
python3 scripts/configure.py --host 192.168.1.10 --bind 0.0.0.0
```

The initializer preserves an existing configuration. Edit its address settings if you already generated one. TCP 8090 serves the UI/API; UDP and TCP 8189 carry WebRTC media. The database, camera RTSP listener, MediaMTX control API and internal authentication callback are not published. Use an HTTPS reverse proxy and set `VISION_PUBLIC_URL` to its exact origin for remote access. See [operations](docs/OPERATIONS.zh-CN.md) for NAS, backup and discovery networking.

### Add a camera

1. Open **Devices → Add camera**, enter a name and a credential-free RTSP URL such as `rtsp://192.168.1.50:554/stream1`.
2. Put the device username/password in their separate fields. Add a substream when available.
3. Choose continuous, scheduled or disabled recording, retention days and the schedule timezone.
4. Open **Live** and drag the camera into a cell. The camera's stream must use a browser-supported codec for viewing.

For ONVIF, discover LAN devices or enter the device-service endpoint, request its stream profiles and choose a profile. Docker bridge networks usually do not forward discovery multicast across interfaces; manual ONVIF endpoint entry works without multicast. Report compatibility by model and firmware. This project does **not** claim ONVIF certification.

H.264 without B-frames is the recommended starting point for browser interoperability. H.265 ingestion/recording does not guarantee playback in every browser. This release preserves source codecs; automatic transcoding is not implemented.

## Development

Use a **full JDK 21**, Node.js 22.12+ and FFmpeg/FFprobe. Maven is bootstrapped by the checked-in, checksum-pinned wrapper.

```bash
./mvnw verify
cd clients/web
npm ci
npm run build
```

The default server datastore is embedded file H2. Compose uses PostgreSQL. JDBC, ONVIF and filesystem work are isolated from WebFlux event-loop threads. To run a local backend use `java -jar server/target/vision-server-0.5.0-SNAPSHOT.jar`; `npm run dev` in `clients/web` starts the web development server. A separately configured MediaMTX instance is required for live video/recording; its callback and `VISION_MEDIA_SECRET` must match the backend. The default media ports are 9997/8888/8889, with `/media/hls` and `/media/webrtc` proxied by Vite.

The first local launch writes `data/setup-token`, `data/camera-key`, and `data/media-secret` (unless supplied in environment/config). Keep the installation key with a protected database backup: encrypted camera passwords cannot be recovered without it. Exact file names are listed in [operations](docs/OPERATIONS.zh-CN.md).

### Meaningful verification

```bash
./mvnw verify
python3 scripts/download-mediamtx.py
python3 scripts/smoke-media.py
```

The smoke test creates an authenticated FFmpeg → RTSP fixture, runs the actual MediaMTX and Java server, creates a camera through the public API, checks HLS decoding, waits for finalized recordings, downloads a byte range, exports a playable MP4, and restarts both services to check recovery. It terminates only its own processes and redacts temporary credentials from retained logs.

Use `--browser` with Playwright on `NODE_PATH` for a decoded WebRTC video-frame check. GitHub Actions runs backend/web checks, Compose validation and this real-media integration. A separate desktop matrix builds Linux, Windows and macOS preview packages. Desktop packages are unsigned previews unless signing is configured separately.

## Repository

```text
server/             Java management API, auth, ONVIF, media adapter, recording and storage
clients/web/        Vue workbench and actual WebRTC/HLS players
clients/desktop/    Tauri launcher and native packaging
deploy/             Compose, Nginx, MediaMTX configuration, Dockerfiles
scripts/            Installation configuration and real-media verification
docs/               Architecture, API contract, milestones, operations and handoff
```

The server is a modular monolith to keep the first deploy manageable. `MediaEngine` separates orchestration from the media implementation. AI, GB28181, PTZ/talk, mobile apps, multi-tenant roles, P2P and distributed scheduling are later milestones, not placeholder controls presented as functioning features.

## Licence

EX Vision source is MIT licensed. Dependencies and the separately distributed FFmpeg, MediaMTX, Java runtime, PostgreSQL and Tauri/WebView components retain their respective licences. See [third-party notes](docs/THIRD-PARTY.md). Camera codec licensing and binary redistribution need review for the exact product distribution.
