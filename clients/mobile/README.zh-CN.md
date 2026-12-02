# EX Vision 手机客户端 — M9

Android 与 iOS 原生客户端连接独立部署的 EX Vision 网关。实时画面、回放、云台、对讲、报警与设备设置使用同一套受登录保护的工作台。手机不会在本机运行 NVR，也不会自动创建远程穿透隧道。

## 使用

添加服务器名称和源地址，例如 `https://nvr.example:8443`，打开后在工作台登录。不接受带路径、查询参数、片段或凭据的地址。服务器配置只保存名称、地址和 HTTP 选项，不保存账号或摄像头密码；登录 Cookie 由系统网页引擎管理。

默认使用可信证书的 HTTPS。每个配置可以单独允许局域网 HTTP，仅接受 RFC 1918 私有 IPv4、回环、IPv6 ULA 或 `localhost`。不接受任意域名、链路本地地址或数字简写。HTTP 流量没有加密且不能使用麦克风。手机需通过现有局域网、VPN 或 HTTPS 网关连通服务器。

管理 API、HLS 与 WHEP 应由同一源网关提供。应用限制跨源导航和 HTTP 资源加载，用户点击的外部链接经确认后由浏览器打开。不会忽略证书错误，也不会向远程网页开放原生命令接口。

## 手机行为

- 保存、编辑、删除多个服务器配置；中英文和跟随系统语言；黑、灰、白、柔和白及系统主题。工作台自身设置页仍可修改主题与语言。
- 前台 HTTPS 对讲仅向所选服务器源请求麦克风权限，不授予手机摄像头权限。
- 进入后台停止对讲并暂停媒体；回到前台重新加载工作台，不会自动重新开启麦克风。
- MP4 导出在前台下载，完成后由系统面板保存或分享。Android 下载拒绝重定向，避免向其他源转交会话 Cookie；临时文件位于私有缓存，仅向用户选择的应用授予只读权限。Android 每次启动时会清理超过 24 小时的缓存导出，请通过分享面板另存；iOS 在分享面板结束后删除临时导出。进入后台会取消未完成下载。原生截图请使用系统截图手势；网页内 blob 截图下载尚未接入原生文件保存。
- 此阶段不含离线录像缓存、推送通知服务、自动发现、P2P 中继或本机录像服务。报警中心需连接服务器后查看。

## 安装 CI 预览包

从 [M9 验证记录](../../docs/M9-STATUS.md) 打开成功构建的产物链接，在 GitHub Actions 下载并解压对应 ZIP。工作流将这些产物保留七天。

- **Android：** `ex-vision-android-preview` 内含 `clients/mobile/android/app/build/outputs/apk/debug/app-debug.apk`、测试报告和模拟器截图。APK 可安装到 Android 8.0/API 26 或更高版本的手机或模拟器。安装 Android platform tools 并连接已授权设备后，在产物解压目录运行：

  ```sh
  adb install -r clients/mobile/android/app/build/outputs/apk/debug/app-debug.apk
  adb shell am start -n io.exvision.mobile/.MainActivity
  ```

- **iOS：** `ex-vision-ios-simulator-preview` 内含 `EXVision-simulator.zip`、测试报告和模拟器截图。在已安装 Xcode 的 Mac 上，通过 Simulator 启动一个 iPhone 模拟器，再在产物解压目录运行：

  ```sh
  ditto -x -k EXVision-simulator.zip .
  xcrun simctl install booted EXVision.app
  xcrun simctl launch booted io.exvision.mobile
  ```

Android APK 使用开发签名。iOS 产物是未签名的模拟器应用；如需运行到实体 iPhone，请用 Xcode 打开项目并配置自己的开发签名。生产签名、商店分发及真机兼容性验收仍需另外完成。

## 构建与验证

Android 使用 JDK 17、SDK 35、Gradle 8.11.1 和固定的 AGP 8.9.2，最低 Android 8.0/API 26。iOS 最低 16，由 Xcode 构建，无第三方原生依赖。命令见 [英文说明](README.md)。

[手机 CI](../../.github/workflows/mobile.yml) 包含连接策略测试、Android lint/APK 构建、Android 模拟器安装启动、iOS 模拟器构建安装启动，并保存截图与日志。APK 是开发签名预览包；iOS 产物是 **模拟器应用，不是可直接安装到 iPhone 的 IPA**。真机签名安装、硬件解码、麦克风与摄像头互通仍需对应设备验证，不用模拟器启动结果代替。

实测状态见 [M9 验证记录](../../docs/M9-STATUS.md)。
