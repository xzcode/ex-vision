# EX Vision — M0–M9 handoff

## Goal

User extended the accepted EX Vision plan through M9 in `xzcode/ex-vision`. M0–M5 established device → live video → recording → timeline → MP4 export. M6–M9 add control/events/actions, device archives, local inference and Android/iOS clients.

## Completed M0–M9 acceptance

**2026-12-03 (Asia/Taipei): M0–M9 implementation and automated acceptance are complete.** Verified application source is [`08cfa0886df9ffa6a90a7a996d829a9f9d1d173f`](https://github.com/xzcode/ex-vision/commit/08cfa0886df9ffa6a90a7a996d829a9f9d1d173f), submitted through [PR #1](https://github.com/xzcode/ex-vision/pull/1).

The [final verification run](https://github.com/xzcode/ex-vision/actions/runs/46973528120) passed all five jobs: backend verification (**38 tests, zero failures/errors/skips**), the production web build, **seven actual Compose/PostgreSQL checks**, **24 combined real-media assertions with nine workbench checks**, and **five real GB media-bridge assertions**. This includes ONVIF replay, local inference and linked alarm actions, actual workbench playback/export, restart recovery, and event-only buffer creation and expiry while preserving captured event windows. The recording template, scanner and cleanup agree on the MediaMTX `buf_%path` layout.

Android and iOS both passed in [native run `46970331849`](https://github.com/xzcode/ex-vision/actions/runs/46970331849) at source `e8c1e72c0ad0274a2d835062b43ca35facc7b629`. Their native source and workflow are unchanged by the subsequent buffer and web-layout corrections. This establishes policy tests, builds and emulator/simulator installation and launch. The Android preview is development-signed; the iOS preview is an unsigned simulator application, not an iPhone IPA.

The exact sources, job links, reports and preview artifacts are in [VERIFICATION.md](VERIFICATION.md). The historical desktop build and current mobile build evidence remain tied to their own source commits. All five retained workbench screenshots were inspected. At 390px, Live, Alarms before/after its recording action, AI and linked playback remain within the page width with no horizontal page offset. The live screenshot shows decoded video with no Connecting overlay, and the alarm screenshot displays the complete six-second event-recording summary.

## Original M0–M5 acceptance record

**M0–M5 implemented and automated acceptance complete on 2026-12-02.** Application commit `3c9b0f0d26ee89d3ad09cb32dbebf14733b5d901` passed all four [verification jobs](https://github.com/xzcode/ex-vision/actions/runs/46910626760): 16 backend tests, production web build, 16 real synthetic-media assertions and seven actual Compose/PostgreSQL assertions. The [desktop matrix](https://github.com/xzcode/ex-vision/actions/runs/46910626664) passed on Windows x64, macOS Apple Silicon and Linux x64.

Actual Vue playback decoded WebRTC frames continuously across two camera refresh polls; timeline playback and a UI-created downloaded MP4 also passed. Compact raw reports are retained in `docs/verification/`. The historical handoff commit recorded those results and the unchanged native dependency lock from the successful build. Those desktop packages belong to the M0–M5 source above; current mobile packages have separate evidence. Detailed observations and installer links are in [VERIFICATION.md](VERIFICATION.md).

Physical-camera interoperability, endurance and user-device installation remain separate acceptance work. No production server has been deployed.

## Architecture and decisions

- Java21/Maven, Spring Boot 3.5.9 WebFlux. Blocking JDBC/ONVIF/process work stays off event loops.
- H2 default development datastore; PostgreSQL in Compose. No separate cache/broker required for this single-node stage.
- MediaMTX 1.22.0 selected from the originally planned alternatives, behind MediaEngine. Credentials never go to the browser; signed media tokens expire in ten minutes.
- Vue3/TypeScript shared workbench, four themes, en/zh-CN, language follows system.
- Tauri2 launcher opens isolated server windows without giving remote pages native IPC capabilities. Native packages are previews until their platform acceptance/signing is complete.
- Recording ownership is in the application. MediaMTX writes original-codec fMP4 files under `%path` directories; FFprobe indexes finalized segments. Retention, storage identity checks and leases protect data.
- FFmpeg export is asynchronous, keyframe-aligned stream copy. Gaps are not silently compressed out of export timestamps.
- Event recording reuses ordinary archives when active and otherwise maintains a separate rolling buffer. The recording template retains MediaMTX's required `%path` variable as `buf_%path`. Persisted event windows protect their indexed segments from temporary-buffer cleanup; ordinary retention and disk-pressure policies still apply.
- GB28181 is disabled by default and uses a separate private ZLMediaKit bridge. Owned RTP receivers and SIP dialogs have a durable recovery journal; conditional database mutations protect imported cameras that an operator has reassigned.
- ONVIF replay uses a login-bound single-use ticket and a bounded RTSP relay/FFmpeg process. It supplies an absolute clock interval and streams authenticated fragmented MP4 without exposing camera credentials.
- ONNX Runtime CPU is optional and requires a locally supplied model, labels and exact SHA-256. Sampling shares the existing media path; bounded capture/inference workers feed persistent AI rules and the normal alarm action pipeline.
- Android/WebView and iOS/SwiftUI/WKWebView launchers reuse the same workbench. Saved profiles, exact-origin controls, microphone lifecycle and native export handling stay in the platform wrappers; the remote page receives no native command bridge.

## Files to read first

1. `AGENTS.md` for project constraints.
2. `docs/API-CONTRACT.md` for frontend/backend payloads.
3. `docs/ARCHITECTURE.md` for data paths and recovery.
4. `docs/VERIFICATION.md` for measured outcomes, exact commits/CI, preview packages and remaining hardware acceptance.
5. `docs/OPERATIONS.zh-CN.md` for installation, secrets, NAS and troubleshooting.

## Known boundaries

- M9 remains a single-node administrator product, not a certified or audited enterprise VMS.
- PTZ/talk, alarm actions, GB/device archives, AI and mobile implementation boundaries are recorded in M6–M9 status documents. P2P, clusters and fine-grained roles remain later milestones.
- Talk currently negotiates 8 kHz mono G.711 over RTSP/TCP; protocol tests do not prove audible output on a particular camera. GB currently uses SIP/UDP and PS/RTP over UDP; TCP modes, cascading, GB PTZ and certification are outside this stage.
- AI supports occupancy rules over a compatible static-shape object detector. The test graph proves the runtime and action chain; it supplies no trained-model accuracy, identity-tracking or recognition claim.
- Mobile access needs an existing LAN, VPN or gateway. APNs/FCM push, offline footage, physical-phone decoder/audio behavior, signing and store distribution remain separate work.
- Browser playback depends on codec/OS support; automatic transcoding is absent.
- Latest active recording segment appears after finalization and index stabilization.
- Deleted-device recordings remain retained and available by recording IDs; the current camera picker lists configured devices only. An archive browser for removed devices is a useful later enhancement.
- Only current configured cameras participate in live layout selection; camera capacity is a measured hardware property, not a licence counter.
- No production host has been chosen or deployed by this repository bootstrap. Use the provided isolated Compose stack when a target is selected.

## M6–M9 integration handoff

Read [M6](M6-STATUS.md), [M7](M7-STATUS.md), [M8](M8-STATUS.md), [M9](M9-STATUS.md) and the [verification record](VERIFICATION.md) for the delivered scope and its evidence. M7 audit fixes cover replay cancellation/attachment, managed-source ownership, persistent receiver/dialog cleanup, SDP validation and UDP retransmission handling. Event capture reports actual file coverage, including partial/missing windows, and preserves pending capture intent across restarts.

Use the exact validated application source and its accompanying evidence for review and release preparation. M10 and later implementation is outside the current request. No production camera or production receiver was configured during testing; all exercised sources, SIP devices, webhook receivers and model graphs are explicit local fixtures.
