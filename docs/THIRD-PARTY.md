# Third-party components and technical references

EX Vision's own code uses MIT. This does not relicense dependencies or bundled system software.

| Component | Use / distribution note | Primary source |
|---|---|---|
| Spring Boot 3.5.9 / Spring Framework | Java management stack, Apache-2.0 projects | https://github.com/spring-projects/spring-boot/tree/v3.5.9 |
| MediaMTX 1.22.0 | Separate MIT media process / container | https://github.com/bluenviron/mediamtx/tree/v1.22.0 |
| Vue / Vite | Web application and build, MIT projects | https://vuejs.org/guide/quick-start.html |
| hls.js | Browser HLS loader, Apache-2.0 | https://github.com/video-dev/hls.js |
| Tauri | Desktop launcher; MIT / Apache-2.0 ecosystem | https://v2.tauri.app/ |
| ONNX Runtime 1.23.2 | Local CPU inference, MIT; model weights are installed separately and retain their own licences | https://github.com/microsoft/onnxruntime/tree/v1.23.2 |
| ZLMediaKit (optional) | Separate RTP/PS bridge, MIT; deployment pins an image digest | https://github.com/ZLMediaKit/ZLMediaKit |
| Android SDK / Apple WebKit | Native mobile launcher toolchains and system WebViews; platform terms apply | https://developer.android.com/develop/ui/views/layout/webapps/webview · https://developer.apple.com/documentation/webkit |
| Maven wrapper | Official Apache-2.0 wrapper scripts and notices | https://github.com/apache/maven-wrapper |
| FFmpeg / FFprobe | External tools installed by OS package manager in server image | https://ffmpeg.org/legal.html |
| PostgreSQL / H2 | Production/development relational storage | https://www.postgresql.org/about/licence/ · https://h2database.com/html/license.html |

FFmpeg's effective licence depends on configure flags and linked codecs. A Docker image containing a distribution FFmpeg package can include GPL components; preserve distribution notices and corresponding-source obligations when redistributing it. Codec patent licences are a separate question from source-code licences. No statement here grants a patent licence or certifies a commercial bundle.

## Protocol sources

- Pinned MediaMTX configuration: https://github.com/bluenviron/mediamtx/blob/v1.22.0/mediamtx.yml
- Pinned REST API: https://github.com/bluenviron/mediamtx/blob/v1.22.0/api/openapi.yaml
- MediaMTX authentication: https://mediamtx.org/docs/usage/authentication
- ONVIF Device WSDL: https://github.com/onvif/specs/blob/master/wsdl/ver10/device/wsdl/devicemgmt.wsdl
- ONVIF Media1 WSDL: https://github.com/onvif/specs/blob/master/wsdl/ver10/media/wsdl/media.wsdl
- ONVIF Media2 WSDL: https://github.com/onvif/specs/blob/master/wsdl/ver20/media/wsdl/media.wsdl
- Spring WebFlux resource/range handling: https://docs.spring.io/spring-framework/reference/web/webflux.html

These links document upstream behavior. The project's reproducible tests, version locks and verification report establish what was actually checked in EX Vision.
