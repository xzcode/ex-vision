# EX Vision development

- Java 21, Maven, Spring WebFlux for management APIs. Isolate JDBC, discovery, filesystem and process work on bounded workers; never block the Netty event loop.
- Vue 3 + TypeScript for the shared web workbench, Tauri for the desktop launcher.
- Keep camera passwords and media service credentials out of API responses, URLs shown in the UI, logs and commits. Encrypt camera secrets with an installation key stored outside the database.
- No artificial device-count or task-count licensing limits. Use bounded work queues for resource safety.
- English README by default; Chinese README alongside. UI follows system language with a selectable override and black, grey, white and soft-white themes.
- Do not claim a real-camera, operating-system installer or endurance test passed without evidence. Synthetic RTSP integration is distinct from physical device compatibility.
- Use meaningful tests for authentication, protocol parsing, recording retention and end-to-end media operations. Avoid redundant tests that merely mirror implementation.
- The user extended scope through M9: first-run setup, login, RTSP/ONVIF devices, live grids, continuous/scheduled recording, storage retention, timeline playback, MP4 exports, PTZ/talk/events, alarm actions, GB28181/device archives, local AI and Android/iOS clients. M10 and later remote/P2P infrastructure, maps, distributed scheduling, expanded roles and endurance/device-matrix acceptance remain deferred. Keep software, synthetic-media and physical-device acceptance evidence distinct.
