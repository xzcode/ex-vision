# EX Vision

<img src="assets/ex-brand/icon.png" width="80" height="80" alt="EX Vision logo" />

[English](README.md) · [简体中文](README.zh-CN.md)

可独立部署的视频监控与网络录像平台。接入标准 IP 摄像头，在多分屏工作台观看实时视频，按连续或定时策略录像，通过时间轴同步回放并导出 MP4。视频保存在自己的设备和存储中。

**M0～M9 功能实现与自动验收已完成。** 已包含 PTZ/对讲、事件录像与通知、GB28181/设备端录像、本地 AI，以及 Android/iOS 原生客户端。后端/Web、真实媒体链路、GB 媒体桥、Compose/PostgreSQL 部署和 Android/iOS 双端原生构建与启动均已有通过记录，电脑与手机工作台截图也已复核。具体结果、对应提交、报告和预览产物见[验证记录](docs/VERIFICATION.md)。实体摄像头兼容性、手机真机行为、分发签名和长期运行单独验收。

## 已实现范围

| 阶段 | 主要内容 |
|---|---|
| M0 | Java 21 + Maven + WebFlux；Vue 3 + TypeScript；首次管理员设置、会话认证、摄像头凭据加密；部署和 CI |
| M1 | MediaMTX 接入；RTSP/RTSPS 拉流；WebRTC/WHEP、HLS 播放；共享上游流；媒体服务配置恢复 |
| M2 | 摄像头增删改、分组、主子码流、JSON 批量导入；ONVIF 发现、Media1/Media2 服务和码流配置读取 |
| M3 | 1/4/9/16/25/36/64 分屏、拖放、轮巡、全屏、截图、数字放大、静音、码流选择；桌面启动器、多窗口 |
| M4 | 原始码流分段录像；连续/每周定时策略；跨午夜与时区处理；多存储池、保留期、磁盘余量与循环清理 |
| M5 | 日历/时间轴、多路同步回放、定位、倍速；异步 MP4 导出、任务状态、下载、删除 |
| M6 | ONVIF PTZ/预置点、G.711/TCP 音频回传、事件与断流报警、持久化历史/确认、前后事件录像、签名 Webhook |
| M7 | 可选 GB28181 UDP 注册/目录/实时视频/RecordInfo 回放、独立 RTP/PS 媒体桥；ONVIF 设备录像查询与受保护回放 |
| M8 | 可选本地 ONNX 推理；类别/区域/置信度/数量/持续时间/冷却规则；检测历史和报警联动 |
| M9 | Android/iOS 原生客户端；服务器配置、来源限制、麦克风生命周期、原生导出；手机工作台布局 |

不以授权规则限制摄像头数量。实际承载量由码率、磁盘、网络和客户端解码性能决定。界面支持纯黑、灰色、白色、柔和白色；已提供完整中英文，默认跟随系统，其他语种需要补充翻译。

![EX Vision 实时工作台](docs/images/live-workbench.png)

上图保留自 M0～M5 的实际工作台验收：彩条是经鉴权 RTSP 接入并在浏览器解码的合成视频源。回放界面见[实际录像截图](docs/images/playback-workbench.png)。当前 M6～M9 的证据另列于验证记录；这些截图不代表实体摄像头兼容性验收。

## 快速启动

需要 Docker Engine、Docker Compose v2 和 Python 3。

```bash
git clone https://github.com/xzcode/ex-vision.git
cd ex-vision
python3 scripts/configure.py
docker compose --env-file deploy/.env -f deploy/compose.yml up -d --build
```

访问 `http://localhost:8090`。从本地私密文件 `deploy/.env` 取出 `VISION_SETUP_TOKEN`，在首次设置页建立管理员，密码至少 12 位。没有通用默认账号密码。

如需局域网其他电脑访问，首次生成配置时指定实际服务器地址：

```bash
python3 scripts/configure.py --host 192.168.1.10 --bind 0.0.0.0
```

初始化脚本不会覆盖已有配置。已初始化时请编辑现有 `.env` 的地址参数。TCP 8090 提供网页/API，UDP/TCP 8189 用于 WebRTC。默认仅绑定本机；数据库和媒体控制接口留在内部网络。远程部署时使用 HTTPS 反向代理，并把 `VISION_PUBLIC_URL` 设置为浏览器实际访问的来源地址。

### 接入设备

在“设备管理”中填写设备名和不含密码的 RTSP 地址，例如 `rtsp://192.168.1.50:554/stream1`，账号密码填写在独立字段；按需填写子码流并设置录像策略。随后在“实时监控”中拖动摄像头到画面格子。

也可以使用 ONVIF 发现，或手动输入设备服务地址后读取视频配置。Docker 默认桥接网络通常不能跨网卡接收摄像头组播发现；这时使用手动地址，或按[部署说明](docs/OPERATIONS.zh-CN.md)配置可接收组播的网络。

浏览器首选 H.264、不使用 B 帧的码流。H.265 可以接入和录像，但能否播放取决于浏览器、系统和硬件。本阶段没有自动转码。ONVIF 功能包括发现、码流、控制、事件和可用的设备录像服务，**不表示获得 Profile S/T 认证**。

## 录像和导出行为

- 没有观众时，连续录像和处于计划时段内的定时录像仍会拉流。
- 默认约 60 秒一个分段，实际切分跟随关键帧。只有已经完成的分段进入回放索引，最新画面到可回放之间会有一个分段加索引轮询的延迟。
- 停用/删除摄像头后停止接入；已经保存的录像按原保留策略清理，删除设备不会立即擦除历史文件。
- 保留期和磁盘余量由应用统一管理，清理只涉及已索引的录像文件；正在写入、正在下载或用于导出的分段不会被删除。
- 导出按原编码复制到普通 MP4，速度快、没有重复编码损失；起止位置跟随可用关键帧，不承诺逐帧精确裁剪。含明显断档的导出区间会提示重新选择。
- 默认单次导出上限 24 小时，可通过 `VISION_MAX_EXPORT_SECONDS` 调整。一个工作线程和有界队列控制资源，队列繁忙会提示稍后重试。

## 开发和验证

```bash
./mvnw verify
cd clients/web
npm ci
npm run build
```

需要完整 JDK 21（仅安装 JRE 无法编译）、Node.js 22.12+、FFmpeg/FFprobe。默认开发数据库是本地 H2，Compose 使用 PostgreSQL。业务服务不转发实时视频，录像文件回放/下载通过受保护的 API 提供。

```bash
python3 scripts/download-mediamtx.py
python3 scripts/smoke-media.py --browser --ui
```

`--browser --ui` 需要 Playwright 和能够解码 H.264 的 Chrome。集成脚本使用真实 FFmpeg 视频源和 RTSP 服务，检查 HLS、WebRTC 解码、录像索引、Range 回放、MP4 导出、ONVIF 设备回放、本地 ONNX 推理、报警录像、签名 Webhook，以及重启后的恢复；工作台检查还覆盖手机宽度导航和对讲回传被拒绝后的麦克风清理。它是可重复的协议链路验证，不替代真实摄像头、特定固件或 24/72 小时稳定性测试。

GitHub Actions 自动执行服务端、Web、真实媒体链路和 Compose/PostgreSQL 部署检查。独立 GB 验证把真实 PS/RTP 数据送入 ZLMediaKit，验证鉴权 HLS 解码、MP4 索引和崩溃重启清理。桌面工作流构建 Windows/macOS/Linux 预览包；移动工作流构建开发签名 Android APK 和未签名 iOS 模拟器应用，并验证安装启动。历史桌面产物和当前移动端产物按各自源码提交记录，复现命令与每项实际结果见[验证记录](docs/VERIFICATION.md)。

## M6～M9 使用入口

- “实时监控 → 设备控制”提供 PTZ、预置点与开始/停止对讲。对讲需要 HTTPS/localhost、麦克风授权，以及兼容的摄像头 G.711/TCP 回传通道。
- “报警”配置事件源、前后录像和签名 Webhook。无连续/定时录像时会持续写入循环预录；首次开启、断流或重启可能导致前录不足，界面显示实际覆盖和存储可用性。事件录像仍遵循保留期和磁盘余量策略。详见 [M6](docs/M6-STATUS.md)。
- “设备录像”管理国标设备及 ONVIF 录像。GB28181 需要额外启用私有 SIP 与 RTP/PS 媒体桥，默认关闭；配置与协议范围见 [M7](docs/M7-STATUS.md)。
- “AI 规则”使用本地模型推理。默认关闭，不捆绑生产模型；需指定可信 ONNX 模型、标签与 SHA-256，模型格式和部署方法见 [M8](docs/M8-STATUS.md)。
- [Android/iOS 客户端](clients/mobile/README.zh-CN.md)连接同一 NVR 工作台，保存服务器来源地址。[双端通过记录及产物](docs/M9-STATUS.md#observed-native-acceptance-at-e8c1e72)包含开发签名 Android APK 和未签名 iOS 模拟器应用；后者不是可安装到 iPhone 的 IPA，真机构建需要 Apple 签名。HTTPS 是默认选项，私有 IP 的明文 LAN 连接需显式开启；麦克风需要安全上下文。连接依赖现有局域网、VPN 或网关，当前不含 P2P、APNs/FCM 推送或手机后台录像。

远程 P2P、边缘节点、多站点地图、分布式管理和精细权限仍属于 M10 及后续里程碑。

更多信息：[架构](docs/ARCHITECTURE.md)、[API](docs/API-CONTRACT.md)、[部署运维](docs/OPERATIONS.zh-CN.md)、[阶段进度](docs/MILESTONES.md)、[交接](docs/HANDOFF.md)。
