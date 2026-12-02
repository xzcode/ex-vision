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
