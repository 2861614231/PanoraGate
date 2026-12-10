# 上游来源

整理日期：2026-11-12。

- 后端：RuoYi-Vue，https://github.com/yangzongzhuan/RuoYi-Vue ，提交 `091a97bded748f0ddbececcd08f8503bd5aa4a25`。
- 前端：RuoYi-Vue3，https://github.com/yangzongzhuan/RuoYi-Vue3 ，提交 `838965c5a18d2c61b73ec30c6e288057aaa08b63`。
- Spring 官方版本入口：https://spring.io/projects/spring-boot ，核对稳定版 4.1.2。
- 堡垒机模型、SPI、PROXY protocol：由本地 smart-monitoring 工作区迁入。
- SSH VT 引擎及合成回放夹具：由同一工作区的 fortress-protocol-ssh 迁入。Termux 派生终端文件保留原始声明，许可与 NOTICE 位于 [Termux 许可目录](../panoragate-fortress/panoragate-protocol/panoragate-protocol-ssh/src/main/resources/META-INF/third-party/termux/)，随 JAR 一起打包。
- SSH 传输：Apache MINA SSHD 2.20.1（稳定 2.x 分支，未使用 3.0 里程碑）。版本通过 Maven Central 官方构件元数据核对，Maven 按 POM 固定解析；上游 Apache 2.0 许可随依赖包保留。
- 网页终端：@xterm/xterm 6.0.0、@xterm/addon-fit 0.11.0，npm 官方构件元数据及 package-lock.json 固定版本，MIT 许可随依赖保留。

- 第六批数据库连接：MySQL Connector/J 9.7.0、PostgreSQL JDBC 42.7.14，版本由 Spring Boot 4.1.2 BOM 管理，Maven Central 正式构件已下载并打包；保留依赖 JAR 自带的许可声明。Redis 有界 RESP2 适配器在本工程实现，不复制旧 Jedis 终端实现。

保留上游 MIT 许可及原始作者声明。自主代码的正式开源发布方案另行确认；本次只建立本地工程，不发布远端仓库。

## 第十批桌面与媒体来源，2026-11-16

- RDP、VNC、媒体运行时及原有测试来自本地 smart-monitoring 的对应 fortress 模块。业务包名迁至 com.panoragate；FreeRdpNative 单独保留 com.monitoring.fortress.protocol.rdp 包名与 JNI 导出符号，匹配本次随包的旧原生库。C++ 构建源码及各平台运行库随 panoragate-protocol-rdp 保留。
- RDP 随包包括 FreeRDP/WinPR、OpenSSL 等原生依赖。Windows x86_64、Linux x86_64/aarch64 文件从本地旧模块复制，非本批重新编译；当前只进行 Windows 原生 ABI 生命周期自检，不能据此声明 Linux 或国产系统认证。
- VNC 客户端固定 io.xpipe:vernacular:1.19。媒体固定 dev.onvoid.webrtc:webrtc-java:0.20.0、org.bytedeco:javacpp:1.5.14、org.bytedeco:ffmpeg:8.1.2-1.5.14，POM 按构建主机选择 native classifier，Maven 缓存离线解析。
- FFmpeg 明确使用带 libx264 的 **-gpl classifier**。根目录 MIT 及平台许可不能代表全部原生二进制；没有将该构件改标为 MIT，也没有在本批完成公开再分发合规验收。发布前需核对各实际构件的许可/NOTICE、原生构建来源与选项、对应源码及再分发材料，并据此确定发行许可和分发方式。
- 本批保留依赖 JAR 内声明和本地来源文件，不上传远端仓库；以上版本为工程固定版本，不表示重新调查了上游最新版本。完整软件物料清单和原生组件许可材料归档仍是公开发布前事项。

## 网页桌面重新迁移，2026-11-23

- 来源为本地全景堡垒机当前工作区的 RDPGFX、RFB、native-audit、浏览器 Worker 与相关回归测试，保留来源声明；mstsc 代理未迁入。来源文件摘要见 desktop-upstream-manifest.json。
- 新增 panoragate-native-audit，保留 com.monitoring.fortress.audit.nativevideo JNI 包名，原生源码一并交付。Windows x86_64、Linux x86_64 构件同步自来源目录，旧 ARM64 图形 ABI 不兼容，本批删除，需另行构建验收。
- VNC 原始图形 Worker 使用 pako；保留 src/utils/vendor/pako.LICENSE。FFmpeg / libx264 沿用 GPL 构件，依赖版本及原生再分发边界继续按上述要求管理。
- PanoraGate 为原生录像增加独立 JVM、统一本地配额和 MySQL 状态适配，源与输出不上传远端、不自动删除。


## RDP 增量修复来源，2026-11-24

对比上一批摘要，仅迁入全景当前工作区网页 RDP 的 RemoteFX 规范化、分块接收、首异常保留和对应原生构件；摘要与新增来源文件见 desktop-upstream-manifest.json。WebSocket 通道在 PanoraGate 内保留关闭状态检查、既有装饰器与主服务终止逻辑，心跳也通过同一发送锁。未复制原生代理、TLS 自动签发、文件交换或剪贴板新功能。来源仍包含未提交变更，不能把全部文件视为 HEAD 内容。
