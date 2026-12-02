# M7 — GB28181 and device recording access

M7 adds an optional GB28181 receiver, a private RTP media-bridge adapter, and ONVIF camera-storage search/replay. The default deployment keeps the GB receiver disabled. Automated verification includes protocol fixtures and an actual synthetic PS/RTP stream through ZLMediaKit and MediaMTX. These checks establish the observed software paths described below; physical-camera interoperability, GB/T certification and sustained capacity still require separate acceptance.

## Delivered behavior

### Provisioned GB28181 devices

- Administrators provision a 20-digit device identifier, display name, SIP password and device timezone through the authenticated workbench. SIP passwords use the installation's AES-GCM secret store and never appear in device-list responses.
- The receiver supports SIP over UDP and MPEG-PS/RTP over UDP. It performs Digest registration with a short-lived nonce, qop `auth` or a one-use legacy nonce, nonce-count replay protection and idempotent UDP retransmissions. Only registered devices at their registered network endpoint may send catalog, recording or keepalive messages.
- Catalog refresh correlates the returned command, device ID and sequence number with the outstanding query. It persists channel names, manufacturer and status. A catalog response is bounded to 4,096 channels per operation; the result identifies a truncated response. There is no licensed device-count limit.
- Recording search sends a GB28181 `RecordInfo` query with device-local start/end times. Results retain the device's recording metadata. Search intervals are bounded to seven days by the API, with up to 500 returned entries per operation and an explicit truncation flag. The workbench's shared selection currently limits an individual playback/search selection to 30 minutes.
- Live and recorded playback use SIP `INVITE`, a negotiated SSRC and an allocated RTP port, followed by `ACK`. The ZLMediaKit adapter opens a real RTP receiver and supplies its RTSP stream to the existing camera/media pipeline. The resulting camera uses the normal authenticated MediaMTX WHEP/HLS viewing path.
- Live imports start with recording off. Existing imported cameras retain their selected recording policy when started again. Stop sends `BYE`, closes the bridge receiver and disables the live import. Device playback creates an explicitly temporary camera, expires after its selected interval plus a startup allowance, and removes that temporary camera on stop.
- A durable session journal records owned RTP receivers and SIP dialogs before the media connection starts. After an unclean restart, only journaled resources are retired. BYE uses bounded UDP retries and a stable dialog sequence; the journal remains until the device confirms termination (2xx or 481) and the bridge receiver closes. Registration expiry, missed keepalives, device removal and disabled/deleted/changed imported camera sources release their sessions. Cleanup compares the expected RTSP source inside its database mutation, preserving cameras concurrently edited to an independent source. Incoming media is not recorded by the bridge; EX Vision's normal recording/storage policy owns recording.

The current transport is intentionally explicit: SIP/TCP, TCP-active/passive RTP, platform cascading, GB35114 authentication/encryption, remote PTZ over GB28181 and formal GB/T 28181-2022 certification are not implemented. GB live sessions must be started again after a server restart. Native ONVIF PTZ remains available through M6 for cameras with an ONVIF endpoint.

### ONVIF camera storage

- The camera must advertise the ONVIF recording search and replay services. The client does not infer archive capabilities from a live RTSP URL.
- `FindRecordings` and `GetRecordingSearchResults` return recording tokens, source labels, earliest/latest recording times and recording state. `EndSearch` releases the search lease even when a later request fails. The client bounds search duration and results to 128 records and reports incomplete searches.
- Replay selects a recording token and a UTC interval of up to 30 minutes. `GetReplayUri` stays inside the server. The replay endpoint is checked against the camera's address before stored credentials are used.
- A one-client loopback RTSP relay injects the ONVIF replay feature tag, absolute `Range: clock=...` and `Rate-Control: no`. It negotiates interleaved TCP, rewrites SDP control targets to local opaque routes and forwards actual interleaved media. Camera credentials remain inside the relay instead of entering a URL returned to the browser or FFmpeg's command line.
- FFmpeg stream-copies video and normalizes supported audio to AAC, producing fragmented MP4 through an authenticated HTTP endpoint. H.264 is recommended for broad browser support. The chosen interval is a finite replay; changing to another interval starts another replay. Arbitrary native video-element seeking within an unbuffered remote interval is not provided.
- Replay tickets are bound to the login-session hash, expire if unused, and can be claimed once. Four concurrent archive/search operations bound process and socket use. Browser cancellation, explicit stop, completion and a hard deadline release the process, relay and capacity. The camera's storage is read-only; no recording-delete operation is exposed.

Replay does not promise continuity across gaps in the device's own archive. Availability, device clock accuracy, stream encoding and the camera's permission model still govern the resulting media. RTSPS uses normal certificate/hostname validation; the replay relay currently supports Basic and Digest MD5/SHA-256 authentication.

## Opt-in deployment

The ordinary Compose stack is unchanged when the GB overlay is absent. Review a ZLMediaKit image and pin it to its digest, then generate configuration without starting a service:

```sh
python3 scripts/configure-gb28181.py \
  --host 192.168.10.20 \
  --image 'zlmediakit/zlmediakit@sha256:<reviewed-image-digest>'
```

The generator writes a new private bridge credential, a private configuration file and `deploy/.env.gb28181`. It refuses to overwrite existing configuration. Use the camera-reachable private IPv4 address of the deployment host. Then start the optional overlay:

```sh
docker compose \
  --env-file deploy/.env \
  --env-file deploy/.env.gb28181 \
  -f deploy/compose.yml \
  -f deploy/gb28181.compose.yml up -d
```

The overlay publishes only SIP UDP 5060 and RTP UDP 30000–30199 on the selected host address. The bridge's HTTP control and RTSP services remain on the private container network. Configure camera keepalives at no more than 60-second intervals and allow these ports only from the intended camera networks. Configure the camera with the server ID/realm displayed in the workbench and its individually provisioned SIP password. The optional bridge's debug HTTP logging, extra media protocols, discovery and shell port are disabled by the generated configuration.

For a non-Compose deployment, the relevant environment variables are `VISION_GB_ENABLED`, `VISION_GB_BIND`, `VISION_GB_PORT`, `VISION_GB_ADVERTISED_IP`, `VISION_GB_SERVER_ID`, `VISION_GB_REALM`, `VISION_GB_BRIDGE_API`, `VISION_GB_BRIDGE_SECRET`, `VISION_GB_BRIDGE_RTSP`, `VISION_GB_RTP_START` and `VISION_GB_RTP_END`. `VISION_GB_BRIDGE_USER` and `VISION_GB_BRIDGE_PASSWORD` can be used when an independently secured bridge requires RTSP credentials. Camera storage replay requires FFmpeg (`VISION_FFMPEG`, default `ffmpeg`), already included in the server image.

## Observed automated acceptance

**Verified source:** [`08cfa0886df9ffa6a90a7a996d829a9f9d1d173f`](https://github.com/xzcode/ex-vision/commit/08cfa0886df9ffa6a90a7a996d829a9f9d1d173f), observed on **2026-12-03 (Asia/Taipei)**.

| Gate | Observed result | Evidence |
|---|---|---|
| Java 21 backend | 38 tests passed, zero failures/errors/skips; executable 0.9.0 JAR produced | [Backend job](https://github.com/xzcode/ex-vision/actions/runs/46973528120/job/143794570915) |
| M7 protocol and lifecycle tests | Eight tests passed across GB registration/session handling, recovery, atomic camera ownership, ONVIF search/replay ownership and the RTSP replay relay | Same backend job |
| Actual GB media bridge | All five integration assertions passed; authenticated HLS yielded five decoded frames; indexed MP4 and crash recovery passed | [GB bridge job](https://github.com/xzcode/ex-vision/actions/runs/46973528120/job/143795066511) |
| Earlier checkpoint at `e8f6b395` | Both independent PR and push runs passed the same GB bridge test with the same image digest | [PR job](https://github.com/xzcode/ex-vision/actions/runs/46947539069/job/143700896028), [push job](https://github.com/xzcode/ex-vision/actions/runs/46947954798/job/143702475498) |

The real bridge run started a disposable ZLMediaKit container, the actual application server and MediaMTX. A synthetic SIP device completed Digest registration and a catalog exchange, then delivered FFmpeg-generated AVC in MPEG-2 PS packets over RTP/UDP. The test observed ZLMediaKit's RTSP output through the normal authenticated MediaMTX HLS path, denied anonymous HLS access, decoded five video frames with FFmpeg and validated a finalized, indexed recording with FFprobe. It then killed the Java process without graceful shutdown and verified that restart removed the journaled RTP receiver and disabled its owned imported camera.

The exact tested image was:

```text
zlmediakit/zlmediakit@sha256:ed337b74d493cd618362327bf0ecbdfa4f6431a2d389b433fe3ee0fcc8fcee12
```

The test's `MediaServer` entrypoint successfully started this image. The optional deployment overlay still requires the operator to select a reviewed immutable image digest. A different image or network topology needs its own smoke run.

The compact [GB media result](verification/m7-gb28181-result.json) is retained in the repository. The [full artifact](https://github.com/xzcode/ex-vision/actions/runs/46973528120/artifacts/15656851266) contains the sanitized service/publisher logs; its 3,402-byte downloaded ZIP was checked against SHA-256 `8ceedb2ac321f2cc512a1b99a2d2b89fe12949ff229d2157a15e49f11c62369a`. CI artifacts have a seven-day retention period.

### Test coverage and remaining acceptance

The source includes:

- `GbProtocolTest`: actual UDP sockets for challenge/registration, retransmission, catalog, recording search, INVITE/ACK, bridge-camera creation and BYE; malformed framing and nonce replay rejection.
- `DeviceArchiveTest`: a real SOAP HTTP fixture for service discovery, escaped search/recording tokens, search lease release, recording metadata and replay ownership.
- `RtspReplayRelayTest`: real TCP sockets for private authentication, SDP target rewriting, absolute replay headers, ordered control/media forwarding and teardown.
- `GbRecoveryTest`: persistent-recovery ownership boundaries and rejection of unsupported/declined SDP answers.
- `CameraOwnershipTest`: real H2 mutations prove that stale cleanup cannot disable or delete a camera whose source has been reassigned.
- `scripts/smoke-gb28181.py`: the actual server, a synthetic SIP device, FFmpeg PS/RTP packets, the real ZLMediaKit container, MediaMTX, decoded authenticated HLS, indexed MP4 and unclean-restart receiver cleanup. The report records the exact bridge image digest.

The table above records the completed backend and GB bridge gates. The combined media suite separately exercises an authenticated ONVIF replay with absolute clock headers and decodable MP4 from an actual RTSP fixture. Its observed result and the overall M6–M9 evidence are recorded in [VERIFICATION.md](VERIFICATION.md).

The physical-device matrix still needs cameras covering catalog fragmentation, offline/re-registration, recorded playback with gaps, RTSP Digest variants, H.264/H.265 behavior and storage retention under the intended load. The synthetic source does not establish historical seek accuracy, device audio behavior or a measured channel-capacity limit.

## Protocol references

- [GB/T 28181-2022 official standard record](https://std.samr.gov.cn/gb/search/gbDetailedCNF?id=F159DFC2A98A47EFE05397BE0A0AF334) identifies the current national standard and its replacement of the 2016 edition. This project does not claim a conformity certificate.
- [ONVIF Recording Search specification](https://www.onvif.org/specs/srv/rsrch/ONVIF-RecordingSearch-Service-Spec.pdf) defines the search-session lifecycle and returned recording information.
- [ONVIF Streaming specification](https://www.onvif.org/specs/stream/ONVIF-Streaming-Spec.pdf) defines `onvif-replay`, UTC clock ranges and replay rate control.
- [ZLMediaKit REST API](https://docs.zlmediakit.com/guide/media_server/restful_api.html) documents `openRtpServer` and `closeRtpServer`, receiving ports and transport modes.
- [ZLMediaKit reference configuration](https://github.com/ZLMediaKit/ZLMediaKit/blob/master/conf/config.ini) documents private API credentials, protocol switches and RTP/PS settings.
