# Verification record

Date: **2026-12-03 (Asia/Taipei)**. **M0–M9 implementation and automated acceptance are complete.** All declared integration gates below passed, and the retained desktop/phone workbench screenshots were inspected. M0–M5 historical evidence is preserved later in this document. M6–M9 add control/events/actions, GB28181 and device archives, optional local AI and Android/iOS clients.

**Verified application source:** [`08cfa0886df9ffa6a90a7a996d829a9f9d1d173f`](https://github.com/xzcode/ex-vision/commit/08cfa0886df9ffa6a90a7a996d829a9f9d1d173f) for the server, web, deployment, combined media and GB gates. The native mobile evidence is from [`e8c1e72c0ad0274a2d835062b43ca35facc7b629`](https://github.com/xzcode/ex-vision/commit/e8c1e72c0ad0274a2d835062b43ca35facc7b629). The subsequent changes correct event-buffer recording and phone workbench layout/testing; `clients/mobile` and its native workflow have no source changes between these commits.

## Current automated gates

| Gate | Observed result | Evidence |
|---|---|---|
| Java 21 backend and executable 0.9.0 JAR | PASS: 38 tests, zero failures/errors/skips | [Backend job](https://github.com/xzcode/ex-vision/actions/runs/46973528120/job/143794570915) |
| Vue/TypeScript production build | PASS | [Web job](https://github.com/xzcode/ex-vision/actions/runs/46973528120/job/143794570423) |
| Actual combined RTSP, media, replay, alarms, AI and workbench regression | PASS: 24 integration assertions and 9 workbench checks | [Media job](https://github.com/xzcode/ex-vision/actions/runs/46973528120/job/143795066159), [media report](verification/m9-media-result.json), [workbench report](verification/m9-workbench-media-result.json) |
| Built Docker images, Nginx and PostgreSQL deployment | PASS: all 7 deployment assertions | [Compose job](https://github.com/xzcode/ex-vision/actions/runs/46973528120/job/143794570922), [Compose report](verification/m9-compose-result.json) |
| Actual GB28181 PS/RTP media bridge | PASS: all 5 assertions, including 5 decoded HLS frames, indexed MP4 and crash cleanup | [GB job](https://github.com/xzcode/ex-vision/actions/runs/46973528120/job/143795066511), [GB report](verification/m7-gb28181-result.json) |
| Android origin policy, build, lint and emulator | PASS: 3 policy tests; development-signed APK installed and launched on Android 35 / Pixel 6 emulator | [Android job](https://github.com/xzcode/ex-vision/actions/runs/46970331849/job/143782860851) |
| iOS origin policy, build and simulator | PASS: 3 policy tests; unsigned simulator app installed and launched on iPhone 16 Pro simulator with Xcode 16.4 | [iOS job](https://github.com/xzcode/ex-vision/actions/runs/46970331849/job/143782860398) |

All five jobs in the [main verification run](https://github.com/xzcode/ex-vision/actions/runs/46973528120) succeeded. Both jobs in the [native mobile run](https://github.com/xzcode/ex-vision/actions/runs/46970331849) also succeeded. Native installation/launch evidence covers the emulator or simulator shown in the reports; it does not establish physical-phone camera playback, microphone audio or store distribution.

### Phone layout and visual acceptance

All five retained workbench screenshots were inspected. At **390×844**, Live, Alarms before and after its recording action, AI rules and linked playback each reported a **390px document and content width with zero horizontal page offset**. The complete event-recording summary occupied **x=16px, width=358px**, within the viewport, and displayed its six-second captured window. The live screenshot showed decoded video with its Connecting overlay cleared.

An earlier screenshot review exposed the alarm grid's minimum-width overflow and a screenshot captured before the player reached its playing state. The final source corrects grid sizing and makes the regression assert actual player readiness, absent connecting overlays, page geometry before/after alarm actions and the whole recording-summary bounds. Both the expanded assertions and the final screenshots passed.

## Observed M6–M9 behavior

### Device control, alarms and event recording

The 38-test backend run includes actual socket/HTTP fixtures for ONVIF control and events, negotiated RTSP/TCP backchannel audio, session isolation and teardown, stream debounce, action atomicity, notification recovery and recording-buffer ownership. The workbench regression supplies synthetic microphone audio, observes an actual RTSP backchannel rejection and verifies microphone cleanup. No human microphone or physical-camera speaker is used by that test.

The real-media test passed local AI-triggered alarm creation, HMAC-signed webhook retry and receiver acceptance, actual pre/post-event recording coverage, and persistence across backend restart. It then disabled ordinary recording and verified that the separate rolling buffer writes real media, ages out non-event segments and preserves captured event windows. This last check uses the corrected MediaMTX `buf_%path` template together with the matching scanner and cleanup policy. Ordinary archives remain outside temporary-buffer cleanup.

Coverage is determined from actual indexed files. Startup gaps, disconnections and retention can still yield partial/missing event footage; event windows are not an immutable legal hold. Notification delivery is a signed webhook with bounded retries and event-ID deduplication, not APNs/FCM push. Configuration and supported backchannel limits are in [M6](M6-STATUS.md).

### Device archives and the GB media bridge

The ONVIF replay fixture verified absolute clock-range headers and returned authenticated fragmented MP4 from actual RTSP media. The accepted output was **168,902 bytes** and **3 decoded frames**. The relay, process and single-use ticket belong to the initiating login; camera credentials are retained server-side.

The separate GB run used a synthetic SIP device, the real Java receiver, a disposable ZLMediaKit container and MediaMTX. FFmpeg-generated AVC in MPEG-2 PS traveled over RTP/UDP, emerged from ZLMediaKit as RTSP, and passed through authenticated HLS with **5 decoded frames**. A finalized MP4 was indexed and verified with FFprobe. Killing and restarting the Java process retired the journaled RTP receiver and disabled only its owned imported camera.

Exact bridge image:

```text
zlmediakit/zlmediakit@sha256:ed337b74d493cd618362327bf0ecbdfa4f6431a2d389b433fe3ee0fcc8fcee12
```

The compact [GB result](verification/m7-gb28181-result.json) retains the image digest and all five observations. The **3,402-byte** [full GB artifact](https://github.com/xzcode/ex-vision/actions/runs/46973528120/artifacts/15656851266) was downloaded and checked against ZIP SHA-256 `8ceedb2ac321f2cc512a1b99a2d2b89fe12949ff229d2157a15e49f11c62369a`. Supported protocols, recovery behavior and deployment instructions are in [M7](M7-STATUS.md). No physical GB device, historical seek-accuracy claim or formal protocol certification is implied.

### Local inference and linked actions

The backend tests execute the real ONNX Runtime CPU against an input-dependent graph, verify model checksum and tensor validation, and exercise rule matching, dwell, cooldown persistence and transaction rollback. The media fixture samples actual RTSP video through shared MediaMTX, extracts an image with FFmpeg, performs native inference and creates linked detection/alarm records. Its webhook, actual recording window and detection linkage survive the tested restart sequence.

The fixture graph is artificial and is not a trained object detector or an accuracy benchmark. Production use requires an operator-supplied compatible model, labels and exact SHA-256. AI remains optional and local; occupancy rules do not perform identity tracking. Model contracts and resource limits are in [M8](M8-STATUS.md).

### Actual workbench media

The standalone WHEP check decoded **5 frames at 320×240**. The workbench used the real backend and video path; its **320×240** live video remained stable across camera-list polling for **16.503 seconds**, reaching **253 decoded frames**. Timeline playback decoded **7 frames**. A UI-created export downloaded an H.264 MP4 of **414,158 bytes** lasting **5.733311 seconds**, verified with FFprobe. Stream-copy cuts follow available keyframes, so the exported duration need not exactly equal the requested interval.

The nine workbench checks also exercised the device-control entry, microphone cleanup after backchannel rejection, phone navigation and AI-linked recording review. The report contains no unhandled browser page errors. Its geometry assertions and the inspected screenshots supply the phone-layout evidence described above.

The [full media artifact](https://github.com/xzcode/ex-vision/actions/runs/46973528120/artifacts/15658040340) contains the raw reports, screenshots, sanitized logs and downloaded export. Its **879,172-byte** ZIP was downloaded and matched GitHub's SHA-256 `bc93339f691aef53e96e32be65f140cd8a3ea917200b223bec2c2ac62f268ff9`. Current compact reports have `m9-` filenames; the original unprefixed M0–M5 reports remain unchanged.

### Actual Compose deployment

All seven checks passed against images built and started on the runner. Nginx served the workbench while guarding management/internal routes, the application authenticated MediaMTX through its internal callback, anonymous media-control access was refused, and the unprivileged service used its initialized persistent volumes. PostgreSQL contained actual account/camera rows, and account, camera and storage-policy data survived a server restart. Proxied HLS preserved its public origin, prefix and query while refusing anonymous viewing.

The [Compose report](verification/m9-compose-result.json) retains these assertions. The downloaded [Compose artifact](https://github.com/xzcode/ex-vision/actions/runs/46973528120/artifacts/15655726986) was **3,062 bytes** and matched SHA-256 `01c9d3ebd302c2289b8cc8913f24bb067b798b9d86717ba44eae78f2319fd220`. The disposable stack was removed after verification; this was not a deployment to a user production host.

### Native mobile previews

Both platforms passed in the same workflow run at source `e8c1e72`. The PR jobs checked out GitHub's test-merge commit `c784ebf4ae1117509ddec48e7d49627820835239`. Downloaded artifact hashes and actual launcher screenshots were inspected. The screenshots show EX Vision's native launcher, server-add control, theme/language settings and connection guidance.

| Platform | Preview | Download |
|---|---|---|
| Android | Development-signed APK, policy/lint reports, emulator launch hierarchy and screenshot | [Android artifact](https://github.com/xzcode/ex-vision/actions/runs/46970331849/artifacts/15652514456) |
| iOS | Unsigned arm64/x86_64 simulator application, policy results, toolchain record and simulator screenshot | [iOS artifact](https://github.com/xzcode/ex-vision/actions/runs/46970331849/artifacts/15653929048) |

The Android job passed with zero lint errors and five documented warnings. Its fixture dismissed a known Pixel Launcher system ANR before confirming the EX Vision launcher; an application or unknown-process crash remains a test failure. The iOS artifact is **not an iPhone IPA**. Physical-device builds and distribution need the owner's signing credentials and devices. Detailed outcomes, artifact hashes and remaining native-device checks are in [M9](M9-STATUS.md).

CI artifacts have a seven-day retention period. Compact reports remain in the repository after artifact expiry.

## Historical M0–M5 acceptance

Original acceptance date: **2026-12-02 (Asia/Kuala_Lumpur)**. M0–M5 implementation and automated acceptance are complete. The repository began empty; the delivered scope is a single-node NVR with device management, live viewing, recording, playback and MP4 export.

**Tested application source:** [`3c9b0f0d26ee89d3ad09cb32dbebf14733b5d901`](https://github.com/xzcode/ex-vision/commit/3c9b0f0d26ee89d3ad09cb32dbebf14733b5d901). The historical handoff commit recorded these results and the exact `Cargo.lock` produced by the successful native build; it does not change application behavior.

### Completed CI gates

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

#### Real media observations

The strict integration test used authenticated FFmpeg-generated RTSP video, a separate product MediaMTX instance, the real Java backend and the production Vue workbench. Camera/media responses and decoded frames were not mocked. The source was synthetic, not a physical camera.

- Chrome **158.0.8127.107** established a raw WHEP connection and decoded **4 frames at 320×240**.
- The actual workbench selected **WebRTC** and advanced from **3 to 253 decoded frames over 16.504 seconds**, across **two camera-list refresh polls**. Its video element and session remained unchanged: one stream-info request, one WHEP POST and no HLS fallback requests in that run.
- The workbench decoded **7 frames** from a finalized recording selected through its timeline.
- A UI-created export completed and downloaded a **405,068-byte H.264 MP4 lasting 5.599978 seconds**, verified with FFprobe. The separately exercised API export crossed recording segments and also passed FFprobe. Stream-copy cuts follow available keyframes, so exported duration need not exactly equal the requested interval.
- Anonymous media access was denied. Camera credentials remained absent from management responses.
- Finalized recording indexing, byte ranges, retention, preservation of unmanaged files, backend restart persistence, MediaMTX restart recovery, export deletion and preservation of recordings after camera deletion all passed.
- No unhandled browser page errors occurred. Browser-cancelled recording requests when changing playback selections are retained in the diagnostic report; they did not interrupt decoded playback or exports.

The committed [workbench media report](verification/workbench-media-result.json) contains frame, session and network observations. The [full media artifact](https://github.com/xzcode/ex-vision/actions/runs/46910626760/artifacts/15623050227) also contains screenshots, sanitized logs and the downloaded MP4. CI artifacts have a seven-day retention period; the compact JSON evidence and screenshots remain in the repository.

#### Actual deployment observations

The Compose gate built and started the supplied images on a GitHub runner, using **PostgreSQL 17.12** rather than the development H2 datastore. It confirmed that Nginx serves the workbench and enforces the API/internal-route boundary, the backend authenticates MediaMTX through its internal callback, anonymous media-control requests fail, and the UID 10001 service can use its initialized persistent volumes.

Real administrator and camera rows were present in PostgreSQL. Administrator, camera and storage-policy data survived a backend restart. HLS redirects preserved the externally visible origin, proxy prefix and query parameters, and anonymous viewing still ended in a 401 response. The runner's disposable stack was removed after the test; no user production host was deployed.

Full evidence: [Compose artifact](https://github.com/xzcode/ex-vision/actions/runs/46910626760/artifacts/15622695402).

#### Native packages and dependency provenance

Download previews from the [successful desktop run](https://github.com/xzcode/ex-vision/actions/runs/46910626664):

| Platform | Built formats | Artifact |
|---|---|---|
| Windows x64 | MSI, setup EXE | [`ex-vision-desktop-windows-2022`](https://github.com/xzcode/ex-vision/actions/runs/46910626664/artifacts/15622176202) |
| macOS Apple Silicon | APP, DMG | [`ex-vision-desktop-macos-15`](https://github.com/xzcode/ex-vision/actions/runs/46910626664/artifacts/15622246037) |
| Linux x64 | DEB, RPM, AppImage, pacman bundle | [`ex-vision-desktop-ubuntu-22.04`](https://github.com/xzcode/ex-vision/actions/runs/46910626664/artifacts/15620088425) |

`clients/desktop/src-tauri/Cargo.lock` was recovered unchanged from the successful Linux build's `native-dependency-lock` artifact (ID `15621837049`). The downloaded ZIP SHA-256 was verified as `e875af30b51550c6a7f682081b7b71475246592e6e3d401f7c44346858d50c1e`. This locks the dependency resolution used by that build for subsequent builds. The desktop launcher connects to the separately deployed NVR; it does not embed an additional NVR in each viewer.

### Additional local checks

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

### Issues found and resolved during acceptance

- MediaMTX requires `%path` in the recording template. The recording path and scanner now agree, and finalized files enter the real index.
- Nginx absolute redirects exposed the container's internal port. Relative redirects now preserve the external gateway address, with a deployment regression assertion.
- Camera-list polling unnecessarily recreated players. Scalar watch dependencies now keep unchanged sessions alive; both WebRTC and HLS were observed across repeated polls.
- The initial runner browser lacked the required H.264 decoding support. CI now uses a pinned Playwright version and official Chrome while retaining actual decoded-frame assertions.
- The original macOS runner was unavailable. The supported macOS 15 matrix entry successfully produced the Apple Silicon preview.

### Remaining acceptance outside M0–M5 automation

- Physical camera models, firmware-specific interoperability and ONVIF certification.
- Measured high-channel capacity: selectable 64-cell layouts do not establish 64/128/1000-channel throughput.
- 24/72-hour endurance, production NAS failure injection and multi-node failover.
- Code signing/notarization and installation/playback acceptance on the user's actual Windows, macOS and Linux computers.
- At this historical checkpoint, PTZ/talk/events, GB28181, AI and mobile clients had not yet been implemented. Their later implementation and evidence are recorded above; distribution and hardware acceptance remain separate.


## Acceptance outside the implemented M0–M9 automated scope

- Physical camera models and firmware, audible two-way audio, camera archive behavior and protocol certification.
- Physical Android/iPhone installation, native codec support, microphone permission/audio routing, VPN/cellular reconnection and battery/thermal behavior.
- Production Android signing, Apple signing/notarization, store review and installation/playback on the user's desktop computers. The desktop artifacts above are historical M0–M5 previews.
- Measured high-channel capacity, trained-model detection quality and false positives, 24/72-hour endurance and production storage failure injection.
- P2P/edge connectivity, maps/sites, distributed scheduling/storage, fine-grained roles/tenants and other M10+ implementation.

No user production server, production camera or production notification receiver was deployed by these tests. The current product is a single-node administrator system; a 64-cell selector does not establish 64/128/1000-channel throughput.

## Reproduce the current gates

Use a full JDK 21, Node.js 22.12+, FFmpeg/FFprobe and the pinned MediaMTX binary:

```bash
./mvnw verify
cd clients/web
npm ci
npm run build
cd ../..
python3 scripts/download-mediamtx.py
python3 scripts/smoke-media.py --browser --ui
```

Browser checks require Playwright on `NODE_PATH` and an H.264-capable Chrome installation, as configured in [.github/workflows/ci.yml](../.github/workflows/ci.yml). That workflow also builds and verifies the isolated Compose/PostgreSQL deployment.

The real GB bridge gate additionally requires Docker. To reuse the recorded immutable image:

```bash
python3 scripts/smoke-gb28181.py \
  --image zlmediakit/zlmediakit@sha256:ed337b74d493cd618362327bf0ecbdfa4f6431a2d389b433fe3ee0fcc8fcee12
```

Native build commands and prerequisites are in the [mobile README](../clients/mobile/README.md) and the [mobile workflow](../.github/workflows/mobile.yml). Tests create temporary credentials, own their processes/directories and retain sanitized evidence. Actual camera/phone acceptance requires authorized hardware and endpoints.
