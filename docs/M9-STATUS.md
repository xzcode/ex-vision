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

### Observed native acceptance at `d183b9c`

| Platform | Observed result | Evidence |
|---|---|---|
| Android | 3 policy tests, zero failures/ignored; lint and APK build passed; installed and launched on Android 35 / Pixel 6 emulator; actual launcher hierarchy and screenshot checked | [Successful job](https://github.com/xzcode/ex-vision/actions/runs/46940009226/job/143671698652), [APK and reports](https://github.com/xzcode/ex-vision/actions/runs/46940009226/artifacts/15639587185) |
| iOS | Xcode 16.4; 3 policy tests with zero failures; simulator app build passed; installed and launched on iPhone 16 Pro simulator; actual screenshot checked | [Successful job](https://github.com/xzcode/ex-vision/actions/runs/46940495785/job/143673424757), [simulator app and reports](https://github.com/xzcode/ex-vision/actions/runs/46940495785/artifacts/15638688732) |

The duplicate Android PR job compiled and passed its policy/lint gates but was obscured by an unrelated **Pixel Launcher** emulator ANR dialog. Its retained hierarchy identified the system process. The revised launch fixture dismisses only that exact emulator-home dialog, retains the evidence and still requires the real EX Vision launcher; an EX Vision or unknown-process crash/ANR fails the test. Subsequent origin-normalization/resource-policy changes and this fixture change must pass on their own final commit; these checkpoint results are not substituted for that run.

## Explicit remaining device/distribution gates

The iOS build artifact is for simulators, not an iPhone IPA. Production Android signing, Apple development/distribution signing, store review and physical-phone installations require the owner's signing credentials and devices. None have been performed by this milestone implementation.

Native decoder behavior, HTTPS microphone permissions, audio routing, actual camera talk interoperability, cellular/VPN reconnection and long-duration battery/thermal behavior need physical-phone evidence. The workbench's in-page blob screenshot download is not bridged to native storage; the phone's screenshot gesture is available. Shared workbench feature coverage and phone-width layout are verified separately by the web/media regression.

Implementation and build details: [mobile README](../clients/mobile/README.md), [中文说明](../clients/mobile/README.zh-CN.md).
