# Verification record

Date: **2026-12-02 (Asia/Kuala_Lumpur)**. M0–M5 implementation and automated acceptance are complete. The repository began empty; the delivered scope is a single-node NVR with device management, live viewing, recording, playback and MP4 export.

**Tested application source:** [`3c9b0f0d26ee89d3ad09cb32dbebf14733b5d901`](https://github.com/xzcode/ex-vision/commit/3c9b0f0d26ee89d3ad09cb32dbebf14733b5d901). The following handoff commit records these results and the exact `Cargo.lock` produced by the successful native build; it does not change application behavior.

## Completed CI gates

| Gate | Observed result | Evidence |
|---|---|---|
| Java 21 backend tests and executable JAR | PASS: 16 tests, zero failures/errors/skips | [Verification run](https://github.com/xzcode/ex-vision/actions/runs/46910626760) |
| Vue/TypeScript production build | PASS | Same verification run |
| Actual synthetic RTSP, WebRTC/HLS, recording, playback and export | PASS: all 16 integration assertions | [Media result](verification/media-result.json) |
| Built Docker images, Nginx and PostgreSQL deployment | PASS: all 7 deployment assertions | [Compose result](verification/compose-result.json) |
| Windows x64 native compilation and packaging | PASS | [Desktop run](https://github.com/xzcode/ex-vision/actions/runs/46910626664) |
| macOS Apple Silicon native compilation and packaging | PASS | Same desktop run; macOS 15 runner |
| Linux x64 native compilation and packaging | PASS | Same desktop run; Ubuntu 22.04 runner |

The two linked workflow runs have no pending or failed jobs. Native packages are unsigned previews. Successful packaging does not constitute installation or decoder acceptance on an end user's computer.

### Real media observations

The strict integration test used authenticated FFmpeg-generated RTSP video, a separate product MediaMTX instance, the real Java backend and the production Vue workbench. Camera/media responses and decoded frames were not mocked. The source was synthetic, not a physical camera.

- Chrome **158.0.8127.107** established a raw WHEP connection and decoded **4 frames at 320×240**.
- The actual workbench selected **WebRTC** and advanced from **3 to 253 decoded frames over 16.504 seconds**, across **two camera-list refresh polls**. Its video element and session remained unchanged: one stream-info request, one WHEP POST and no HLS fallback requests in that run.
- The workbench decoded **7 frames** from a finalized recording selected through its timeline.
- A UI-created export completed and downloaded a **405,068-byte H.264 MP4 lasting 5.599978 seconds**, verified with FFprobe. The separately exercised API export crossed recording segments and also passed FFprobe. Stream-copy cuts follow available keyframes, so exported duration need not exactly equal the requested interval.
- Anonymous media access was denied. Camera credentials remained absent from management responses.
- Finalized recording indexing, byte ranges, retention, preservation of unmanaged files, backend restart persistence, MediaMTX restart recovery, export deletion and preservation of recordings after camera deletion all passed.
- No unhandled browser page errors occurred. Browser-cancelled recording requests when changing playback selections are retained in the diagnostic report; they did not interrupt decoded playback or exports.

The committed [workbench media report](verification/workbench-media-result.json) contains frame, session and network observations. The [full media artifact](https://github.com/xzcode/ex-vision/actions/runs/46910626760/artifacts/15623050227) also contains screenshots, sanitized logs and the downloaded MP4. CI artifacts have a seven-day retention period; the compact JSON evidence and screenshots remain in the repository.

### Actual deployment observations

The Compose gate built and started the supplied images on a GitHub runner, using **PostgreSQL 17.12** rather than the development H2 datastore. It confirmed that Nginx serves the workbench and enforces the API/internal-route boundary, the backend authenticates MediaMTX through its internal callback, anonymous media-control requests fail, and the UID 10001 service can use its initialized persistent volumes.

Real administrator and camera rows were present in PostgreSQL. Administrator, camera and storage-policy data survived a backend restart. HLS redirects preserved the externally visible origin, proxy prefix and query parameters, and anonymous viewing still ended in a 401 response. The runner's disposable stack was removed after the test; no user production host was deployed.

Full evidence: [Compose artifact](https://github.com/xzcode/ex-vision/actions/runs/46910626760/artifacts/15622695402).

### Native packages and dependency provenance

Download previews from the [successful desktop run](https://github.com/xzcode/ex-vision/actions/runs/46910626664):

| Platform | Built formats | Artifact |
|---|---|---|
| Windows x64 | MSI, setup EXE | [`ex-vision-desktop-windows-2022`](https://github.com/xzcode/ex-vision/actions/runs/46910626664/artifacts/15622176202) |
| macOS Apple Silicon | APP, DMG | [`ex-vision-desktop-macos-15`](https://github.com/xzcode/ex-vision/actions/runs/46910626664/artifacts/15622246037) |
| Linux x64 | DEB, RPM, AppImage, pacman bundle | [`ex-vision-desktop-ubuntu-22.04`](https://github.com/xzcode/ex-vision/actions/runs/46910626664/artifacts/15620088425) |

`clients/desktop/src-tauri/Cargo.lock` was recovered unchanged from the successful Linux build's `native-dependency-lock` artifact (ID `15621837049`). The downloaded ZIP SHA-256 was verified as `e875af30b51550c6a7f682081b7b71475246592e6e3d401f7c44346858d50c1e`. This locks the dependency resolution used by that build for subsequent builds. The desktop launcher connects to the separately deployed NVR; it does not embed an additional NVR in each viewer.

## Additional local checks

| Area | Observed result |
|---|---|
| Authentication and encrypted credentials | PASS: setup, session, CSRF, credential non-disclosure, AES-GCM tamper protection, missing-key fail-closed |
| ONVIF protocol fixtures | PASS: discovery parsing, XXE rejection, Media2, Media1 fallback, WSSE and SHA-256 HTTP Digest |
| Schedule, media tokens and storage | PASS: overnight timezone semantics, exact-path ticket scope/tamper, truncated secret rejection, storage mount identity/recovery |
| Recording protection | PASS: leased-segment retention, trusted paths, export-gap rejection and UTC file names |
| Real backend and browser UI | PASS: 11 checks covering setup/login/logout, camera editing, hidden saved credentials, persistent layouts, themes, storage settings and language |
| UI layout | Inspected at 1440×900 and 880×560; no document horizontal overflow at the smaller size |
| HLS fallback in the actual workbench | PASS: decoded frames advanced from 4 to 254 over 16.503 seconds across three camera polls, with a stable session |

The local sandbox denied MediaMTX/Pion's network-interface query (`netlinkrib: operation not permitted`), preventing local WebRTC establishment. This was preserved as an environment-blocked result. The completed strict runner gate above supplies the actual WebRTC decoding evidence; local fallback success was not substituted for it.

Screenshots under `docs/images/` show the actual workbench and synthetic video. The test reports explicitly distinguish synthetic sources from physical-camera acceptance.

## Issues found and resolved during acceptance

- MediaMTX requires `%path` in the recording template. The recording path and scanner now agree, and finalized files enter the real index.
- Nginx absolute redirects exposed the container's internal port. Relative redirects now preserve the external gateway address, with a deployment regression assertion.
- Camera-list polling unnecessarily recreated players. Scalar watch dependencies now keep unchanged sessions alive; both WebRTC and HLS were observed across repeated polls.
- The initial runner browser lacked the required H.264 decoding support. CI now uses a pinned Playwright version and official Chrome while retaining actual decoded-frame assertions.
- The original macOS runner was unavailable. The supported macOS 15 matrix entry successfully produced the Apple Silicon preview.

## Remaining acceptance outside M0–M5 automation

- Physical camera models, firmware-specific interoperability and ONVIF certification.
- Measured high-channel capacity: selectable 64-cell layouts do not establish 64/128/1000-channel throughput.
- 24/72-hour endurance, production NAS failure injection and multi-node failover.
- Code signing/notarization and installation/playback acceptance on the user's actual Windows, macOS and Linux computers.
- Features after M5: PTZ/talk/events, GB28181, AI, mobile clients and distribution.

## Reproduce

```bash
./mvnw verify
cd clients/web
npm ci
npm run build
cd ../..
python3 scripts/download-mediamtx.py
python3 scripts/smoke-media.py --browser --ui
```

Browser checks require Playwright and an H.264-capable Chrome installation, as configured in `.github/workflows/ci.yml`. That workflow also reproduces the isolated Compose test. Tests create temporary credentials, own their temporary processes/directories and preserve sanitized evidence. Physical-camera acceptance requires real authorized RTSP/ONVIF endpoints and the corresponding hardware.
