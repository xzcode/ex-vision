# M9 — Android and iOS clients

## Implemented boundary

Native Android/WebView and iOS/SwiftUI/WKWebView launchers reuse the self-hosted workbench. They provide editable local server profiles, English/Chinese/system language, system/black/grey/white/soft-white launcher themes, HTTPS by default, explicit literal-LAN HTTP opt-in, exact-origin navigation and microphone checks, no remote-to-native command bridge, certificate validation, foreground/background audio cleanup, and MP4 export download integration.

The mobile client is a viewer/controller of the existing server. Reachability through the LAN, VPN or an existing gateway is a prerequisite. P2P/remote infrastructure belongs to M10. No APNs/FCM background push service, offline footage cache or automatic local discovery is claimed.

## Automated acceptance

The added workflow `Build and verify M9 mobile clients` contains:

1. Android origin-policy tests: clean HTTPS normalization, credentials/path/query/fragment rejection, explicit private-IP HTTP, ambiguous IPv4/IPv6/address tricks, cross-origin navigation and permission boundaries.
2. Android SDK 35/AGP 8.9.2/Gradle 8.11.1 build, lint and development-signed APK artifact.
3. Android emulator install/launch, actual launcher hierarchy assertion and screenshot.
4. Swift origin-policy tests using the same address and permission threat cases.
5. Unsigned iOS simulator app compilation, install/launch and actual screenshot; actual Xcode version retained in the artifact.

### Observed native acceptance at `e8c1e72`

Both platform jobs completed successfully in [workflow run `46970331849`](https://github.com/xzcode/ex-vision/actions/runs/46970331849) for source head [`e8c1e72c0ad0274a2d835062b43ca35facc7b629`](https://github.com/xzcode/ex-vision/commit/e8c1e72c0ad0274a2d835062b43ca35facc7b629). As a PR run, both jobs checked out GitHub's test-merge commit `c784ebf4ae1117509ddec48e7d49627820835239`. Terminal logs, downloaded reports and actual launcher screenshots were inspected on 2026-12-03 (Asia/Taipei).

| Platform | Observed result | Evidence |
|---|---|---|
| Android | 3 policy tests, zero failures/ignored; APK build and lint passed (0 errors, 5 warnings); installed and launched on Android 35 / Pixel 6 emulator with `Status: ok`; actual launcher hierarchy and screenshot checked | [Successful job](https://github.com/xzcode/ex-vision/actions/runs/46970331849/job/143782860851), [development APK and reports](https://github.com/xzcode/ex-vision/actions/runs/46970331849/artifacts/15652514456) |
| iOS | Xcode 16.4 (16F6); 3 policy tests with zero failures; unsigned arm64/x86_64 simulator app build passed; installed and launched on iPhone 16 Pro simulator; actual screenshot checked | [Successful job](https://github.com/xzcode/ex-vision/actions/runs/46970331849/job/143782860398), [simulator app and reports](https://github.com/xzcode/ex-vision/actions/runs/46970331849/artifacts/15653929048) |

The verified source includes canonical compressed/expanded IPv6 origins, bounded Android export downloads, Android service-worker origin restrictions and iOS off-origin WebSocket blocking. This Android run encountered the exact **Pixel Launcher** system ANR dialog; the fixture retained `emulator-home-overlay-0.xml`, dismissed that system dialog, then verified the EX Vision launcher. An EX Vision or unknown-process crash/ANR still fails the test. Both retained screenshots show the native EX Vision launcher, server-add control, theme/language settings and connection guidance without an overlay. This confirms native install/launch; a live camera connection and phone hardware behavior are separate gates below.

Android lint's five warnings are one `OldTargetApi`, one `DataExtractionRules`, two `UsableSpace` and one `SetTextI18n`; all are retained in the artifact.

Downloaded artifact ZIPs matched the SHA-256 digests reported by GitHub:

| Artifact | SHA-256 | Retained until (Asia/Taipei) |
|---|---|---|
| Android `15652514456` | `09bae6bd8bc59ac3d4a43047ff0dee07cace21116ff84e64a965f357167ae917` | 2026-12-10 05:08:06 |
| iOS `15653929048` | `bbef7d7fa339f2d95186c1442b0fe284263288ea5892993b1ce23c49678024a1` | 2026-12-10 05:08:30 |

### Earlier verified checkpoint

The same native source previously passed at `e8f6b3951d500659a25301e1fb6cbe868ad9f754`: [Android job `143700076512`](https://github.com/xzcode/ex-vision/actions/runs/46947538892/job/143700076512) and [iOS job `143700793744`](https://github.com/xzcode/ex-vision/actions/runs/46947324560/job/143700793744). Their logs, artifact hashes and screenshots were also checked. Those successes came from separate PR and push runs: the duplicate push Android job failed to download Maven Central dependencies with HTTP 429 responses, while the duplicate PR iOS job was cancelled. The later `e8c1e72` change only corrects an archive smoke test's expected HTTP status and leaves the native source/workflow unchanged; its shared run above passed both platforms.

## Shared phone workbench acceptance

The shared web workbench at source `08cfa0886df9ffa6a90a7a996d829a9f9d1d173f` passed the [actual media/browser job](https://github.com/xzcode/ex-vision/actions/runs/46973528120/job/143795066159): 24 media assertions and 9 workbench checks, with no unhandled page errors. Chrome decoded real video at a 390px phone viewport, cleared the connecting overlay, displayed the actual six-second alarm recording summary, and opened AI-linked recorded footage. Live, alarm actions, AI rules and linked playback retained 390px document/content widths with zero horizontal page scroll. The event summary occupied x=16 through x=374, fully inside the viewport. Both phone screenshots and the three desktop media screenshots were inspected after the run and passed visual review.

This checkpoint fixes the alarm grid's automatic minimum width, keeping wide-table scrolling inside its table container. The native clients and native workflow are unchanged from the verified `e8c1e72` checkpoint above. These phone-width browser results cover the shared interface; native install/launch and physical-device behavior retain their separate evidence boundaries. Exact geometry and artifact hashes are retained in the [workbench report](verification/m9-workbench-media-result.json).

## Explicit remaining device/distribution gates

The iOS build artifact is for simulators, not an iPhone IPA. Production Android signing, Apple development/distribution signing, store review and physical-phone installations require the owner's signing credentials and devices. None have been performed by this milestone implementation.

Native decoder behavior, HTTPS microphone permissions, audio routing, actual camera talk interoperability, cellular/VPN reconnection and long-duration battery/thermal behavior need physical-phone evidence. The workbench's in-page blob screenshot download is not bridged to native storage; the phone's screenshot gesture is available. Shared workbench feature coverage and phone-width layout are verified separately by the web/media regression.

Implementation and build details: [mobile README](../clients/mobile/README.md), [中文说明](../clients/mobile/README.zh-CN.md).
