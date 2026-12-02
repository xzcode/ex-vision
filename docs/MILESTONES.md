# Milestones

The accepted product plan is retained; each implementation stage has an observable delivery boundary.

**Status on 2026-12-03: implementation through M9 is in integration verification.** The M0–M5 acceptance record remains intact. M6–M9 add device control/actions, device-side access, optional local inference and native mobile clients. Exact commits, observed outcomes and preview artifacts are maintained in [VERIFICATION.md](VERIFICATION.md). Physical-camera, signed device installation and endurance gates remain explicit.

| Stage | Implementation boundary | Acceptance |
|---|---|---|
| M0 | Maven/Java21 server, Vue/TS workbench, desktop launcher, authentication, datastore, deploy, CI | Build, setup/login/access isolation, persistent metadata |
| M1 | Media engine adapter, RTSP source, WHEP and HLS | Actual decoded synthetic video; no fake preview |
| M2 | Device management, credentials, ONVIF discovery/profile access | CRUD/import + protocol fixture; hardware matrix remains separate |
| M3 | Live workspace, grids, layouts, quality, screenshot/zoom, native launcher | Web build/UI interaction plus desktop matrix |
| M4 | Segmented recording, schedule, retention and storage pools | Real files, restart recovery, protected cleanup and disk handling |
| M5 | Timeline, synchronized playback, ranges, asynchronous MP4 export | Indexed segments, Range request and ffprobe-readable export |
| M6 | PTZ, two-way audio, event/alarm center, event recording and notifications | Implemented; combined media and action acceptance in progress |
| M7 | GB28181 and camera-side recording access | Implemented; protocol fixtures passed, full bridge/replay acceptance in progress |
| M8 | Local AI detection and rules | Implemented; actual ONNX and RTSP→inference→alarm chain passed in initial integration |
| M9 | Android/iOS clients | Implemented; Android build/emulator passed, iOS validation in progress |
| M10 | Edge nodes, remote access, P2P/network integration | Planned |
| M11 | Electronic maps, multiple sites | Planned |
| M12 | Distributed scheduling and storage expansion | Planned |
| M13 | Fine-grained roles, tenants and enhanced audit | Planned |
| M14 | Extended locales, polished installers and product experience | Planned |
| M15 | Physical device matrix, measured capacity, endurance | Planned |

Foundational authentication, encrypted camera credentials and transport-access checks ship in M0, not M13. Current UI translations are English and Simplified Chinese; other languages have not been translated. Desktop and mobile clients connect to an NVR server rather than embedding a separate NVR per viewer. These are explicit boundaries, not hidden completion claims.

The definitive observed test results and remaining gates are in [VERIFICATION.md](VERIFICATION.md).
