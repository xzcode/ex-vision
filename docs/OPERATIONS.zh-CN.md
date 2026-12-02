# 部署与运维 — M0～M5

## 1. 组件和端口

Compose 启动 PostgreSQL、Java 管理服务、MediaMTX、Nginx。默认绑定 `127.0.0.1`，不自动开放公网。

| 用途 | 默认端口 | 暴露范围 |
|---|---:|---|
| 网页 / 管理 API / HLS / WHEP 信令 | TCP 8090 | `VISION_BIND` 指定接口 |
| WebRTC 视频 | UDP / TCP 8189 | 同上；设置实际可达的 `VISION_MEDIA_HOST` |
| Java API | TCP 8080 | Compose 内网 |
| MediaMTX API | TCP 9997 | Compose 内网 |
| PostgreSQL | TCP 5432 | Compose 内网 |

`python3 scripts/configure.py --host <实际地址> --bind <监听地址>` 生成安装专用秘密。后续重启/更新必须沿用原 `deploy/.env`，不要重新生成数据库密码。设置 `VISION_PUBLIC_URL` 为浏览器真实来源，例如 `https://vision.example.com`，不含路径。HTTPS 部署时应保留原 Host，限制代理入口，并正确转发 HLS/WHEP 路由与响应 Location；只有 HTTP 代理不足以传送 WebRTC UDP 媒体。

## 2. 首次启动与更新

```bash
python3 scripts/configure.py
docker compose --env-file deploy/.env -f deploy/compose.yml up -d --build
docker compose --env-file deploy/.env -f deploy/compose.yml ps
```

访问网页并填写 `deploy/.env` 中的 `VISION_SETUP_TOKEN`，建立管理员。应用没有共享默认密码，初始化成功后不能用安装令牌再次创建管理员。

更新前备份元数据、加密密钥和部署配置；再执行 `git pull` 与相同的 Compose `up -d --build`。数据库、录像、导出和应用数据位于命名卷，更新容器不应删除这些卷。不要把 `down -v` 当作普通重启命令。

本阶段没有在线修改管理员密码/多用户角色管理界面；凭据恢复需要管理员在受控维护环境处理数据库和安装备份，后续版本应提供专门流程。

## 3. 摄像头接入

在设备中分别填写地址、用户名和密码。地址不得包含 `user:password@`，也不得用敏感查询参数传递密码。设备 URL 和服务端日志不会回显已保存密码。

ONVIF 自动发现是 IPv4 WS-Discovery，要求运行管理服务的网络能够接收局域网 UDP 3702 组播。默认 Docker bridge 常见情况是无法发现宿主机外的设备，此时：

1. 先填写摄像头的实际 ONVIF Device Service URL，读取配置和码流地址。
2. 如业务要求自动发现，可为管理服务设计与摄像头同网段的 macvlan/物理网络；不要直接公开内部媒体 API。
3. 用具体型号/固件进行确认。消费级仅支持厂商云协议的型号不在本阶段兼容保证范围内。

ONVIF 优先使用设备广告的 Media2 服务，再回退 Media1。跨主机广告地址、重定向、外部 XML 实体和云元数据/链路本地目标被拒绝，避免把设备凭据发送到无关主机。HTTPS 使用正常证书信任；本版本不会静默忽略无效证书。

## 4. 存储与 NAS

默认 `recordings` 卷同时挂载到媒体服务与 Java 服务的 `/recordings`，两个进程必须看到**相同的绝对路径和相同的文件内容**。服务器数据 `/data` 与导出 `/exports` 单独保存。服务使用 UID/GID 10001，初始卷权限通过一次性 volume-init 设置。

默认录像格式：

```text
/recordings/cam_<摄像头UUID去掉横线>/YYYY-MM-DD_HH-mm-ss-ffffff.mp4
```

所有媒体进程必须使用 `TZ=UTC`。摄像头录像计划可以用当地时区，但文件名使用 UTC，与夏令时无关。

多个存储池通过 `VISION_STORAGE_POOLS` 配置 JSON 数组；数组元素含 `id`、`name`、`path`，ID 唯一，路径不能嵌套或相互覆盖。显式配置的磁盘/NAS 路径必须事先准备并正确挂载。修改 Compose 时，把每个池同时挂载到 Java 与媒体容器的相同路径。例如：

```yaml
# 与主 compose.yml 合并的示意配置，路径按服务器实际情况调整。
services:
  server:
    environment:
      VISION_STORAGE_POOLS: '[{"id":"disk-a","name":"Disk A","path":"/recordings-a"},{"id":"disk-b","name":"Disk B","path":"/recordings-b"}]'
    volumes:
      - /srv/vision/disk-a:/recordings-a
      - /srv/vision/disk-b:/recordings-b
  media:
    volumes:
      - /srv/vision/disk-a:/recordings-a
      - /srv/vision/disk-b:/recordings-b
```

对外置池，应用使用安装标记与存储身份检查判断可用性。失联时保留原索引、停止向失联池写入，并尝试其他可用池。首次接入前需要确认真实磁盘已经挂载；普通空目录不能说明 NAS 本身在线。不要手动删除存储身份标记。卷丢失或需要替换磁盘时，要先备份并按实际数据位置处理池的绑定，不能直接把空目录冒充原录像盘。

磁盘余量默认 10%，可以在设置页调整 1～50%。启用清理时按摄像头保留期删旧分段，低于余量阈值时继续清理最旧的可清理分段。停用清理意味着录像可以在达到阈值时暂停，界面会显示存储警告，不会无限写满磁盘。容量数字中“录像大小”指已完成并建立索引的录像，不包含仍在写入的尾段。

## 5. 回放和导出

正常情况下，约 60 秒一个录像段，切分受关键帧间隔影响。索引轮询默认 4 秒，还要等待文件大小稳定，因此刚录下的最后一小段不会立即出现。可用 `VISION_SEGMENT_SECONDS` 调整分段，范围 2～3600 秒；过短分段会增加文件数量和索引开销。

回放和导出只对经过认证的会话开放。HTTP Range 支持播放器定位；请求期间的分段会被保留，清理不会主动删除其输入文件。导出使用 FFmpeg 原码流复制，遇到明显断档会拒绝；摄像头在期间更换编码/分辨率可能导致拼接失败。原码流复制的剪辑精度受关键帧影响。

导出任务和状态持久化。服务重启会把未完成任务标为失败，提示重新提交，不会留下“永远处理中”的状态。完成的导出可下载或删除；本阶段不自动清除用户导出的文件，因此应定期在导出列表清理已下载结果。

## 6. 备份和密钥

至少保留以下内容的匹配备份：

- PostgreSQL 数据库，或停服后复制的 H2 数据文件。
- 应用数据目录里的 `camera-key`（32 字节 AES 安装密钥）。丢失后不能解密已保存的摄像头密码。
- 私密 `deploy/.env`，以及单机开发模式生成的 `setup-token`、`media-secret`。
- 需要保留的录像文件、导出文件和存储身份标记。

备份数据库不能替代录像文件备份；RAID 也不能替代备份。恢复时保持池 ID 和实际文件路径一致，并确认密钥与数据库匹配。不要把这些秘密放入 Git 仓库、截图或公开日志。

## 7. 验收与排查

| 现象 | 首先检查 |
|---|---|
| 媒体服务不可用 | MediaMTX 是否启动，`VISION_MEDIA_API` 和服务秘密是否一致 |
| ONVIF 发现不到 | 容器组播网络；先手动输入 Device Service URL |
| 录像正常但没有画面 | 浏览器是否支持当前编码；先尝试 H.264、关闭 B 帧；检查 ICE 8189 端口 |
| 出现录像空洞 | 摄像头断流、计划时段、磁盘警告、当前段尚未完成 |
| 导出失败 | 区间是否连续、编码是否变化、FFmpeg/FFprobe 和导出空间 |
| 重启后摄像头仍连接中 | 媒体配置重建通常在几个轮询周期内完成，之后检查 RTSP 地址和账号 |
| 浏览器请求被拒绝来源 | `VISION_PUBLIC_URL` 必须匹配真实浏览器来源，包括协议和非默认端口 |

真实设备建议先选 2～3 个不同厂商型号，覆盖 H.264/H.265、带密码主子码流、拔网线恢复、重启录像、跨午夜计划、磁盘满、时钟偏差。容量测试按实际码率和观看分屏数进行；当前合成媒体测试不构成“已验证 64 路/128 路”的性能承诺。
