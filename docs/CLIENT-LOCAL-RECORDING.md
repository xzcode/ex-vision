# Client-first recording checkpoint

Server-side recording is **off by default**. Both normal camera schedules and alarm pre/post recording respect the deployment-wide VISION_SERVER_RECORDING_ENABLED setting (default false). Existing server recording policies and archives are retained; existing archive indexing/retention still applies. For future self-hosted NVR use, administrators may explicitly set it to true and restart the server. New cameras and import templates default to OFF.

Live viewing continues through authenticated WebRTC or HLS, independently of the recorder and storage pool selection. This is not direct LAN camera discovery on the client: the current media gateway still needs network reachability to the camera.

## Local recording and playback

Open a camera in the live workbench, wait for decoded frames, then click the record icon. Stop recording and open **Local recordings** in the account toolbar. The local library supports search, playback, download and deletion; completed clips persist across page reloads and sign-out/sign-in within the same browser/app profile, server origin and account. It is not a server-side archive and never uploads footage or calls server export APIs.

The default library stores MediaRecorder chunks incrementally in IndexedDB on this device; metadata and each chunk commit together. Completed clips become playable only after finalization. There is no fixed 128 MiB total clip-buffer limit. Writes apply a bounded 32 MiB outstanding-write threshold to stop when storage cannot keep up, and browser/device storage quotas still apply. Interrupted writes are not represented as playable recordings. The UI lists stale incomplete writes after five minutes and permits deliberate deletion. Active recent writes in another window are protected against deletion; refresh to see its completed clips.

For browsers supporting the File System Access save picker, the Local recordings panel offers direct file writes (remembered per origin). Direct-file recordings are finalized into the selected file, and are not copied into the local library. Their status is session-only. Browser downloads and direct files are distinct from the app's origin-local storage. Downloading a library clip does not delete it; deletion requires confirmation. Browser storage eviction, profile changes or clearing site data can remove the library, so export important recordings to ordinary files. Origin/account separation is a UI boundary, not at-rest encryption or isolation from other software running as the same OS user.

The recorder captures the displayed video track, or a capturable HLS picture, without audio in this checkpoint. The browser chooses a supported MP4 or WebM encoder; the result is not an original-codec archive. Disconnect, view changes and reconnects (including ticket renewal) end the current clip. Keep the client open and prevent sleep. Native background recording, automatic rollover, filesystem retention and direct-camera edge connection are not implemented.

The Tauri launcher and Android/iOS WebViews retain their existing isolation policies: remote content receives no new native filesystem or shell privileges. Browser-engine, codec, download and native-wrapper behavior must be verified on actual devices before claiming desktop/mobile local recording support. The mobile clear-sign-ins action clears site data, including the local recording library.

## Acceptance

The client-only real-media test starts a disposable RTSP fixture and server with recording disabled, despite a saved continuous camera policy and alarm recording preference. It exercises real decoded frames and saves a client-side video download, checks the file with ffprobe, verifies continuing live playback, reloads the workbench and plays back the persisted recording using a local Blob. It compares a second export byte-for-byte and verifies persistent deletion; server directories and recording indexes must remain empty. The existing server-archive integration fixture explicitly opts in so previous recording features remain tested without enabling them in deployments.
