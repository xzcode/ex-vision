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

**Observed execution:** pending the first mobile CI run. The source/workflow are implemented; no native build or emulator pass is asserted until that run finishes. Root verification documentation should replace this paragraph with exact run/commit evidence after completion.

## Explicit remaining device/distribution gates

The iOS build artifact is for simulators, not an iPhone IPA. Production Android signing, Apple development/distribution signing, store review and physical-phone installations require the owner's signing credentials and devices. None have been performed by this milestone implementation.

Native decoder behavior, HTTPS microphone permissions, audio routing, actual camera talk interoperability, cellular/VPN reconnection and long-duration battery/thermal behavior need physical-phone evidence. The workbench's in-page blob screenshot download is not bridged to native storage; the phone's screenshot gesture is available. Shared workbench feature coverage and phone-width layout are verified separately by the web/media regression.

Implementation and build details: [mobile README](../clients/mobile/README.md), [中文说明](../clients/mobile/README.zh-CN.md).
