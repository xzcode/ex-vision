# EX Vision — M0–M9 handoff

## Goal

User extended the accepted EX Vision plan through M9 in `xzcode/ex-vision`. M0–M5 established device → live video → recording → timeline → MP4 export. M6–M9 add control/events/actions, device archives, local inference and Android/iOS clients.

## Original M0–M5 acceptance record

**M0–M5 implemented and automated acceptance complete on 2026-12-02.** Application commit `3c9b0f0d26ee89d3ad09cb32dbebf14733b5d901` passed all four [verification jobs](https://github.com/xzcode/ex-vision/actions/runs/46910626760): 16 backend tests, production web build, 16 real synthetic-media assertions and seven actual Compose/PostgreSQL assertions. The [desktop matrix](https://github.com/xzcode/ex-vision/actions/runs/46910626664) passed on Windows x64, macOS Apple Silicon and Linux x64.

Actual Vue playback decoded WebRTC frames continuously across two camera refresh polls; timeline playback and a UI-created downloaded MP4 also passed. Compact raw reports are retained in `docs/verification/`. The handoff commit adds these records and the unchanged native dependency lock from the successful build. Detailed observations and installer links are in [VERIFICATION.md](VERIFICATION.md).

Physical-camera interoperability, endurance and user-device installation remain separate acceptance work. No production server has been deployed.

## Architecture and decisions

- Java21/Maven, Spring Boot 3.5.9 WebFlux. Blocking JDBC/ONVIF/process work stays off event loops.
- H2 default development datastore; PostgreSQL in Compose. No separate cache/broker required for this single-node stage.
- MediaMTX 1.22.0 selected from the originally planned alternatives, behind MediaEngine. Credentials never go to the browser; signed media tokens expire in ten minutes.
- Vue3/TypeScript shared workbench, four themes, en/zh-CN, language follows system.
- Tauri2 launcher opens isolated server windows without giving remote pages native IPC capabilities. Native packages are previews until their platform acceptance/signing is complete.
- Recording ownership is in the application. MediaMTX writes original-codec fMP4 files under `%path` directories; FFprobe indexes finalized segments. Retention, storage identity checks and leases protect data.
- FFmpeg export is asynchronous, keyframe-aligned stream copy. Gaps are not silently compressed out of export timestamps.

## Files to read first

1. `AGENTS.md` for project constraints.
2. `docs/API-CONTRACT.md` for frontend/backend payloads.
3. `docs/ARCHITECTURE.md` for data paths and recovery.
4. `docs/VERIFICATION.md` for measured outcomes, exact commits/CI, preview packages and remaining hardware acceptance.
5. `docs/OPERATIONS.zh-CN.md` for installation, secrets, NAS and troubleshooting.

## Known boundaries

- M9 remains a single-node administrator product, not a certified or audited enterprise VMS.
- PTZ/talk, alarm actions, GB/device archives, AI and mobile implementation boundaries are recorded in M6–M9 status documents. P2P, clusters and fine-grained roles remain later milestones.
- Browser playback depends on codec/OS support; automatic transcoding is absent.
- Latest active recording segment appears after finalization and index stabilization.
- Deleted-device recordings remain retained and available by recording IDs; the current camera picker lists configured devices only. An archive browser for removed devices is a useful later enhancement.
- Only current configured cameras participate in live layout selection; camera capacity is a measured hardware property, not a licence counter.
- No production host has been chosen or deployed by this repository bootstrap. Use the provided isolated Compose stack when a target is selected.

## M6–M9 integration handoff

Current source is on `m6-device-control` / PR #1. The first combined checkpoint `d183b9c77585b9158778e6fd486838055b14b792` passed 34 backend tests, Web and actual Compose/PostgreSQL verification. Its media suite passed real ONNX-triggered alarms, signed webhook retries, real event footage and restart persistence, then exposed a test-client call to an unsupported individual-camera GET route; the test was corrected to use the camera-list contract. The remaining buffer, phone-layout, GB bridge and ONVIF replay paths are being checked in the following integration run. Android build, policy tests and emulator launch passed; Apple build evidence is still pending at this checkpoint.

Read [M6](M6-STATUS.md), [M7](M7-STATUS.md), [M8](M8-STATUS.md), [M9](M9-STATUS.md) and the newest [verification record](VERIFICATION.md) before reporting final acceptance. M7 audit fixes cover replay cancellation/attachment, managed-source ownership, persistent receiver/dialog cleanup, SDP validation and UDP retransmission handling. Source-only readiness must not be described as an actual media or mobile installation pass.

After all declared integration gates pass, use the exact validated head for review/merge. M10 and later work is outside the current request. No production camera or production receiver was configured during testing; all exercised sources, SIP devices, webhook receivers and model graphs are explicit local fixtures.
