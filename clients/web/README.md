# EX Vision Web

Vue 3 / TypeScript workbench for M0–M5. All management requests use the same-origin `/api` gateway with an HttpOnly session cookie and `X-EX-Vision: 1` mutation header.

## Development

Start the Java server on port 8080 and MediaMTX on its configured ports, then run:

```sh
npm ci
npm run dev
```

Open `http://127.0.0.1:5173`. The Vite proxy forwards `/api` to port 8080, `/media/hls` to port 8888 and `/media/webrtc` to port 8889. Use `VISION_API_TARGET` to change the development API destination. For explicit origin verification, set the server's `VISION_PUBLIC_URL` to the Vite URL while developing, and to the public gateway origin in deployment.

```sh
npm run build
```

This runs strict Vue TypeScript checking and creates `dist/`. Production deployment serves these files and media proxy paths from the same gateway origin. No browser should connect directly to MediaMTX's configuration API.

## Implemented workbench

- First-run administrator setup, login and logout.
- Device CRUD, JSON import, ONVIF discovery and profile selection. Stored passwords never populate the edit form; a blank edit preserves the saved password.
- 1/4/9/16/25/36/64 live grids, drag placement, local layout persistence, rotation, fullscreen, screenshot, digital zoom and main/substream selection.
- WebRTC WHEP with bounded ICE setup and HLS fallback. A tile becomes live only after a decoded frame. Viewer renewal does not restart the camera's recording path.
- HLS authorization on every playlist and segment request; scoped WHEP session teardown and timely session renewal.
- Multi-camera recording timeline, synchronized timestamp playback, speed controls and server-side MP4 exports.
- Export status/download/delete and storage reserve/retention settings.
- Black, grey, white and soft-white themes; system language selection with complete English and Simplified Chinese UI catalogs.

## Playback boundaries

H.264 is the initial browser interoperability target. H.265, audio codecs and hardware decoding depend on the browser/webview; the workbench reports an error when playback is unsupported. It never substitutes sample video for an offline camera. A configured substream reduces bandwidth in multi-camera grids. Recorded playback reads finalized segments; no recordings means an empty timeline and disabled play control.

Digital zoom is a client-side display operation. It does not move the camera. Native PTZ, audio talkback, mobile clients and AI analysis remain later milestones.
