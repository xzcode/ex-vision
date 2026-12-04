# Client-first recording checkpoint

Server-side recording is **off by default**. Both normal camera schedules and alarm pre/post recording respect the deployment-wide VISION_SERVER_RECORDING_ENABLED setting (default false). Existing server recording policies and archives are retained; existing archive indexing/retention still applies. For future self-hosted NVR use, administrators may explicitly set it to true and restart the server. New cameras and import templates default to OFF.

Live viewing continues through authenticated WebRTC or HLS, independently of the recorder and storage pool selection. This is not direct LAN camera discovery on the client: the current media gateway still needs network reachability to the camera.

## Local clips

Open a camera in the live workbench, wait for decoded frames, click the record icon, then stop and download the clip from Local recordings. The recorder operates on the displayed video track, or a capturable HLS picture; it does not upload recording data or call server export APIs. It captures video only in this checkpoint. The browser chooses a supported MP4 or WebM encoder; the result is not an original-codec archive. For browsers supporting the File System Access save picker, the Local recordings panel offers direct file writes, with the file finalized when stopped. Other browsers use a bounded short-clip buffer in the current window, then a user-initiated download. A download request is not confirmation that the OS wrote the file. Clear clips after checking the local file. Disconnect, view changes and reconnects (including ticket renewal) end the current clip. Keep the client open and prevent sleep.

The Tauri launcher and Android/iOS WebViews retain their existing isolation policies: remote content receives no new native filesystem or shell privileges. Browser-engine, codec, download and native-wrapper behavior must be verified on the actual devices before claiming desktop/mobile local recording support. This checkpoint is not a native background 24/7 recording engine, automatic folder retention, direct-camera edge connection or cloud sync.

## Acceptance

The client-only real-media test starts a disposable RTSP fixture and server with recording disabled, despite a saved continuous camera policy and alarm recording preference. It exercises real decoded frames and saves a client-side video download, then checks the file with ffprobe and verifies that the server has no recorded media or indexed segments. The existing server-archive integration fixture explicitly opts in so previous recording features remain tested without enabling them in deployments.
