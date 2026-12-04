# EX Vision Mobile — M9 (0.9.0)

Native Android and iOS launchers connect to an independently hosted EX Vision gateway. Live grids, playback, PTZ, talk, alarms and device settings use the same authenticated workbench as the web/desktop client. The mobile app does not embed an NVR or create a remote tunnel.

## Connect

1. Install the Android preview APK or launch the iOS simulator preview using the steps below. To run iOS on a physical phone, open the project in Xcode and use your own development signing identity. The CI iOS artifact is an **unsigned simulator app**, not an installable iPhone IPA.
2. Add a server name and its gateway **origin**, such as `https://nvr.example:8443`. Paths, query parameters, fragments and URL credentials are rejected.
3. Open the server and sign in using the server's own login page. Local profiles contain only the name, origin and explicit HTTP preference; the launcher never stores a camera or account password.
4. Use the native Servers button to switch servers. Android back returns to the server picker. Clear saved sign-ins from the picker to remove cookies and web storage for all servers on the device. This also removes any recordings in the workbench local library; export important clips first. Native local recording and downloads still require device-specific verification.

HTTPS with a trusted certificate is the default. A per-profile switch permits HTTP only for literal RFC 1918 IPv4, loopback, IPv6 unique-local addresses or `localhost`. Arbitrary DNS names, link-local/metadata addresses and IPv4 shorthand are not accepted for cleartext. HTTP traffic remains unencrypted and microphone capture is disabled. The phone must already be able to reach the server through LAN, VPN or an existing HTTPS gateway.

Management, HLS and WHEP requests must be served through the same gateway origin. Off-origin navigation and HTTP subresources are blocked; user-activated external links require confirmation before opening in the system browser. Certificate errors are never bypassed. The remote workbench has no native command bridge.

## Native behavior

- Named server profiles with edit/remove, English/Simplified Chinese and system-language mode, and system/black/grey/white/soft-white launcher themes. Workbench language/theme preferences remain available in its Settings page.
- Browser media decoders provide live H.264 and supported recording playback. Codec and WebRTC behavior depends on the platform web engine.
- HTTPS audio-only microphone permission is tied to the exact selected origin. Camera-capture requests are denied. The server remains responsible for authentication, camera authorization and talk expiry.
- On backgrounding, talk is stopped and media is suspended. Native views are discarded when appropriate and reload on foreground; transmission never automatically resumes. This deliberately favors stopping microphone capture over preserving a background live stream.
- MP4 exports download in the foreground, then open the system share/save sheet. Android rejects HTTP redirects before forwarding any session cookie, stores the file in private cache and grants read-only access to the selected sharing destination. On each Android launcher startup, cached exports older than 24 hours are removed; save a copy through the share sheet. iOS removes its temporary export when the share sheet completes. Backgrounding cancels an active download. Native screenshot saving uses the operating system's screenshot gesture; the workbench's blob-download screenshot button is not yet a native file-export integration.
- No push notification service, offline footage cache, automatic LAN discovery, embedded recording service or P2P relay is included in M9. The server's event center is available while connected.

## Install CI previews

Open the successful artifact links in [M9-STATUS.md](../../docs/M9-STATUS.md), download the relevant ZIP from GitHub Actions and extract it. The workflow retains these artifacts for seven days.

- **Android:** `ex-vision-android-preview` contains `clients/mobile/android/app/build/outputs/apk/debug/app-debug.apk`, reports and the emulator screenshot. Install that APK on an Android 8.0/API 26 or later device or emulator. With Android platform tools and an authorized device connected, run these commands from the extracted artifact directory:

  ```sh
  adb install -r clients/mobile/android/app/build/outputs/apk/debug/app-debug.apk
  adb shell am start -n io.exvision.mobile/.MainActivity
  ```

- **iOS:** `ex-vision-ios-simulator-preview` contains `EXVision-simulator.zip`, reports and the simulator screenshot. On a Mac with Xcode, boot an iPhone simulator in Simulator, then run these commands from the extracted artifact directory:

  ```sh
  ditto -x -k EXVision-simulator.zip .
  xcrun simctl install booted EXVision.app
  xcrun simctl launch booted io.exvision.mobile
  ```

The Android APK uses a development signing key. The unsigned iOS bundle targets the simulator. Production signing, App Store/Play distribution and physical-device acceptance remain separate from these previews.

## Build and verify

Android requires JDK 17, Android SDK 35 and Gradle **8.11.1**. Android Gradle Plugin **8.9.2** is pinned. Android 8.0/API 26 or later is supported by this project.

```sh
cd clients/mobile/android
gradle --no-daemon :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

The preview APK is `app/build/outputs/apk/debug/app-debug.apk`. It uses a development signing key; production distribution requires your release signing process.

iOS requires macOS and Xcode with an iOS simulator SDK, targeting iOS 16 or later. It has no third-party native dependencies. The checked-in project opens directly in Xcode. Run the following commands from the repository root:

```sh
swift test --package-path clients/mobile/ios/OriginPolicy
xcodebuild -project clients/mobile/ios/EXVision.xcodeproj \
  -scheme EXVision -configuration Debug -sdk iphonesimulator \
  -destination 'generic/platform=iOS Simulator' \
  -derivedDataPath clients/mobile/ios/DerivedData CODE_SIGNING_ALLOWED=NO build
```

[The mobile workflow](../../.github/workflows/mobile.yml) runs both security-policy test suites, Android lint/APK build, Android emulator install/launch, iOS simulator build/install/launch and preserves screenshots/build logs. It records the actual Xcode version used by the runner. Build/launch evidence is not physical-device or camera compatibility evidence. See [M9-STATUS.md](../../docs/M9-STATUS.md) for the observed results.

## Primary references

- [Android Gradle Plugin 8.9 compatibility](https://developer.android.com/build/releases/agp-8-9-0-release-notes)
- [Android WebView permission requests](https://developer.android.com/reference/android/webkit/PermissionRequest)
- [Android SSL-error handling](https://developer.android.com/reference/android/webkit/WebViewClient#onReceivedSslError(android.webkit.WebView,android.webkit.SslErrorHandler,android.net.http.SslError))
- [Apple media-capture permission delegate](https://developer.apple.com/documentation/webkit/wkuidelegate/webview(_:requestmediacapturepermissionfor:initiatedbyframe:type:decisionhandler:))
- [Apple local-network ATS exception](https://developer.apple.com/documentation/bundleresources/information-property-list/nsapptransportsecurity/nsallowslocalnetworking)
- [WebKit resource rules](https://webkit.org/blog/3476/content-blockers-first-look/)
- [Apple download delegate](https://developer.apple.com/documentation/webkit/wkdownloaddelegate)
