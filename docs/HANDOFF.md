# EX Vision — M0–M5 handoff

## Goal

User approved the initial EX Vision plan and requested direct implementation through M5 in `xzcode/ex-vision`. Repository began empty. Work covers a deployable first NVR: device → live video → recording → timeline → MP4 export.

## Delivery status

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

- M5 is a single-node administrator product, not a certified or audited enterprise VMS.
- No PTZ, talk, event recording, GB28181, AI, mobile, P2P or cluster implementation is claimed.
- Browser playback depends on codec/OS support; automatic transcoding is absent.
- Latest active recording segment appears after finalization and index stabilization.
- Deleted-device recordings remain retained and available by recording IDs; the current camera picker lists configured devices only. An archive browser for removed devices is a useful later enhancement.
- Only current configured cameras participate in live layout selection; camera capacity is a measured hardware property, not a licence counter.
- No production host has been chosen or deployed by this repository bootstrap. Use the provided isolated Compose stack when a target is selected.

## Next stage

Implement M6 as device capability inspection → PTZ/presets → audio negotiation/talk → event sources/rules/alarm center. Preserve recording continuity when touching device or media controls. Obtain a small real-camera matrix before describing broad vendor support. Continue running targeted regression tests and the synthetic-media chain; avoid redundant reruns when no relevant behavior changed.
