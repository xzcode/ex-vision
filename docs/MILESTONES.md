# Milestones

The accepted product plan is retained; each implementation stage has an observable delivery boundary.

**Status on 2026-12-03 (Asia/Taipei): M0–M9 implementation and automated acceptance are complete.** The M0–M5 acceptance record remains intact. M6–M9 add device control/actions, device-side access, optional local inference and native mobile clients. The server/web/deployment/media/GB workflow passed all five jobs at `08cfa088`; both native mobile platforms also passed their recorded build and launch gates. Desktop and 390px phone workbench screenshots were inspected, including alarm actions and the complete event-recording summary. Exact commits, observed outcomes and preview artifacts are maintained in [VERIFICATION.md](VERIFICATION.md).

| Stage | Implementation boundary | Acceptance |
|---|---|---|
| M0 | Maven/Java21 server, Vue/TS workbench, desktop launcher, authentication, datastore, deploy, CI | Build, setup/login/access isolation, persistent metadata |
| M1 | Media engine adapter, RTSP source, WHEP and HLS | Actual decoded synthetic video; no fake preview |
| M2 | Device management, credentials, ONVIF discovery/profile access | CRUD/import + protocol fixture; hardware matrix remains separate |
| M3 | Live workspace, grids, layouts, quality, screenshot/zoom, native launcher | Web build/UI interaction plus desktop matrix |
| M4 | Segmented recording, schedule, retention and storage pools | Real files, restart recovery, protected cleanup and disk handling |
| M5 | Timeline, synchronized playback, ranges, asynchronous MP4 export | Indexed segments, Range request and ffprobe-readable export |
| M6 | ONVIF PTZ/presets, G.711/TCP talk, motion/tamper/connection alarms, pre/post-event recording and signed webhook outbox | Protocol tests and actual recording/webhook/restart checks passed, including event-only buffer creation, expiry and retained event windows |
| M7 | Optional GB28181 SIP/UDP and RTP/PS bridge; ONVIF device search and authenticated replay | Real GB bridge: 5 checks passed, including decoded HLS, indexed MP4 and crash cleanup; ONVIF replay produced decodable MP4 |
| M8 | Optional local ONNX inference, class/region/count/dwell rules, persistent detections and linked alarm actions | Native runtime tests and actual RTSP→inference→alarm→recording/webhook/restart checks passed within the completed full media gate |
| M9 | Android/WebView and iOS/SwiftUI/WKWebView server clients, profiles, origin policy, mobile workbench and export handling | Both platforms passed policy tests, native builds and emulator/simulator install/launch in the same run; 390px Live/Alarms/AI/linked-playback checks and screenshot review passed; physical phones and signing remain separate |
| M10 | Edge nodes, remote access, P2P/network integration | Planned |
| M11 | Electronic maps, multiple sites | Planned |
| M12 | Distributed scheduling and storage expansion | Planned |
| M13 | Fine-grained roles, tenants and enhanced audit | Planned |
| M14 | Extended locales, polished installers and product experience | Planned |
| M15 | Physical device matrix, measured capacity, endurance | Planned |

Foundational authentication, encrypted camera credentials and transport-access checks ship in M0. Current UI translations are English and Simplified Chinese; other languages have not been translated. Desktop and mobile clients connect to the separately deployed NVR server. The Android preview is development-signed; the iOS artifact is an unsigned simulator application, not an iPhone IPA.

M6–M9 automated acceptance uses synthetic media, protocol peers and an artificial input-dependent ONNX graph. Physical camera/phone interoperability, audible talk output, trained-model accuracy, measured capacity, endurance, distribution signing and store release remain separate acceptance work. The current delivery is a single-node administrator product. M10 and later implementation is outside the current request.

The definitive observed test results and remaining gates are in [VERIFICATION.md](VERIFICATION.md).
