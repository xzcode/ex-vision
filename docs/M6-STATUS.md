# M6 development checkpoint — PTZ and event center

This is an implementation checkpoint, not a hardware or CI acceptance claim.

## Included in this branch

- Per-camera ONVIF discovery of advertised Media1/Media2, PTZ and Event service endpoints. Credentials come from the encrypted camera record; same-host validation and non-redirecting SOAP transport remain in force.
- Profile-specific PTZ controls: short normalized velocity pulses with device-side timeout and explicit Stop; read, save, go to and remove presets. Camera-specific PTZ coordinate ranges and continuous hold controls need device testing.
- Advertised audio input/output flags. Existing player mute/unmute is used for compatible downstream audio tracks.
- ONVIF PullPoint subscriptions, WS-Addressing/reference parameters, bounded workers, lease recreation/unsubscribe, retries and health status. Active motion and tamper notifications create persistent alarms. An event-service failure alarm is not a claim that the RTSP camera is offline.
- Persistent per-camera enable/motion/tamper/health rules, cooldown, acknowledgement and paginated event history. Monitoring defaults off. Event history survives camera deletion; rules are removed.
- Web device-control dock and Alarms page, both English and Simplified Chinese; recording review starts on the alarm camera/date/time and does not create a recording if none exists.

## Not complete

Two-way microphone talk/backchannel is not implemented. A real camera-side audio transport with negotiation, exclusive session ownership, timeout and microphone lifecycle is required. The API returns `talkImplemented:false`; there is no fake talk button. Third-party push/email notifications and alarm-triggered pre/post-roll recording are not implemented. Hardware-specific PTZ, event interoperability and actual camera audio remain unverified.

## Protocol reference

[ONVIF Event WSDL](https://www.onvif.org/ver10/events/wsdl/event.wsdl), [ONVIF PTZ WSDL](https://www.onvif.org/ver20/ptz/wsdl/ptz.wsdl).

## Second checkpoint: stream loss and G.711 talk

- A connection alarm rule explicitly keeps the camera main RTSP path active even without viewers. It adds a persistent upstream stream (bandwidth cost). Initial loss and subsequent recovery require 15 seconds of continuous observation by default; media-engine outages suspend camera measurement. RTSP-only cameras can enable connection rules with motion/tamper disabled.
- Browser microphone capture requires HTTPS/localhost and AudioWorklet. The browser sends bounded mono PCM16LE chunks at 8 kHz to the management API, which negotiates a **separate** ONVIF RTSP backchannel on the configured main URL and sends interleaved TCP G.711 PCMA/PCMU RTP. The session has an explicit 25-second maximum (or shorter advertised timeout), idle expiry, one active session per camera, login ownership and bounded concurrent resources. Camera credentials never reach the browser. Audio is not stored. Stop, camera selection, page hiding and tab closure release the microphone; server expiry is independent of browser cleanup. Listening continues through the existing player.
- Protocol scope is intentionally narrow: RTSP/1.0, PCMA/PCMU at 8 kHz mono, TCP interleaving, Basic or MD5/SHA-256 Digest authentication (qop auth or absent), TLS with valid certificates for RTSPS. The server sets up only the negotiated backchannel track; devices requiring video/audio SETUP in the same session, UDP backchannel, proprietary codecs, digest variants, or device-specific half-duplex control still require interoperability work. A successful RTSP setup does not prove speaker output. Actual physical camera audio remains unverified.
- Added socket-level fixture checks for RTSP Digest negotiation, SETUP/PLAY, interleaved RTP packets with actual G.711 payload and TEARDOWN, session ownership, invalid audio, and stream-health transition debounce.
- Remaining: alarm-triggered pre/post-roll recording, external notification delivery, extended talk interoperability, and real-camera acceptance. The branch is not a completed M6 release.
