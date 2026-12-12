# RDP / VNC 网页桌面

通过「我的资产」或「运维终端」打开网页桌面。使用前请先[准备并自检原生构件](#原生构件与验收)。本仓库不提供 mstsc / Qagent 接入。

## 接入与授权

按[迁移清单](OPERATIONS.md#数据库初始化与追加升级)升级。V034 为资源授权增加剪贴板和交换盘开关。`pg_desktop_session` 记录会话与录像状态，桌面事件写入 `pg_fortress_audit_event`。

在「资产管理」编辑主机，配置 RDP / VNC 入口及托管账号，再分配精确的入口、IP、账号授权。平台管理员也需要资源授权。[登录审批](ACCESS.md#登录审批)、规则、时段、票据和在线撤权仍由主服务校验。审批中心与运维审计使用统一列表，通过协议筛选。

选定授权账号后，其账号名不可编辑。已保存托管密码时，连接请求只使用账号 ID，由服务端读取密码；未保存密码时仅输入本次连接的密码，不改变账号授权。传统 `VncAuth` 握手只验证目标 VNC 服务的密码，不使用选中的 `root` 作为 Linux 登录用户名。连接到哪一个桌面由目标 VNC 服务绑定的桌面会话决定；如远端画面显示系统登录或解锁界面，堡垒机不代填系统密码，也不会切换远端用户。

WebSocket 使用 30 秒一次性票据，绑定登录态、Origin 和网络对端，通过子协议头传递。连接前、每次操作前及每两秒验证授权、凭据版本和时段；单节点最多八个会话，每用户及每目标最多两个。无实际输入三十分钟、建立连接超过两分钟、会话超过八小时均会关闭。帧确认和心跳不刷新操作空闲时间，也不计入操作数量。

「断开连接」停止浏览器绘制并移除最后一帧；主动关闭、WebSocket 关闭或传输异常都会停止服务端协议运行时，VNC 随即关闭到目标的 TCP。后台录像封存和转码可以继续，不表示桌面仍在线。从资产重新发起连接会使用新票据、新会话编号和新目标连接。断开 VNC 不会注销远端系统用户；重新连接同一个 VNC 入口看到原来的窗口和桌面，不能据此判断网络连接被复用。

## 剪贴板与文件传输

在「资源管理 → 资源授权」选择角色，切到「资产授权」并展开主机，在「桌面交换权限」中选择具体协议和账号。可分别授予本机到远程、远程到本机的文本权限；RDP 可单独授权交换盘。新增和存量授权默认均关闭。设置还受服务器总开关限制，权限变更会在复核时结束受影响会话，请重新连接。

- **文本**：单击网页桌面获取焦点后用 Ctrl+V 粘贴本机文本，Ctrl+C 复制远程选中文本。仅在当前标签可见且用户刚发起复制时尝试写入系统剪贴板，不自动读取本机剪贴板。浏览器拒绝系统剪贴板操作时，打开「剪贴板」面板手动粘贴或复制。每次最多 16384 个字符，不支持图片和文件剪贴板。VNC 在服务端确认支持扩展剪贴板后启用 UTF-8；传统 RFB 剪贴板只发送 Latin-1，无法编码的内容会提示，不会静默替换为问号。RDP 目标需允许剪贴板重定向。
- **RDP 文件**：允许驱动器重定向的目标中，通过「文件传输」上传或拖入文件，在远程资源管理器打开 `\\tsclient\PGFiles` 取用。反向传输时，将文件复制到该交换盘根目录，等复制完成后在网页刷新、下载。只开放普通文件，不覆盖同名文件，不允许路径分隔符、链接或受限扩展名。交换盘为单会话临时目录，断开后清理，重要文件请先移出。默认单文件 100 MiB、每会话总量 500 MiB、最多 100 个条目。远端写入由周期检查限制，超过限额会结束会话。非容器部署需使用独立受限的 `PANORAGATE_RDP_DRIVE_PATH`，禁止放在网页根目录或公共下载目录，建议配置磁盘硬配额；异常退出的残留目录应在停机后核实清理。Compose 将其放在容器专用 1 GiB tmpfs，容量由所有会话共享。
- **VNC 文件**：本项目的 RFB 通道不发送文件字节。「文件传输」在桌面内打开同一资产、同一 IP 的独立 [Web SFTP](SSH.md#web-sftp)。须有可达的 SSH/SFTP 服务、已登记的主机指纹、账号与路径授权；按 SSH 策略登录和审批，不复用桌面凭据。仅有 VNC 且未配置 SSH 的主机不能传文件。RDP 没有启用交换盘时也可用该方式。收起面板不中断文件传输；断开文件会话不关闭桌面，关闭网页桌面会卸载关联文件面板。

服务器可用 `PANORAGATE_DESKTOP_CLIPBOARD_ENABLED`、`PANORAGATE_DESKTOP_CLIPBOARD_UPLOAD`、`PANORAGATE_DESKTOP_CLIPBOARD_DOWNLOAD` 和 `PANORAGATE_RDP_DRIVE_ENABLED`、`PANORAGATE_RDP_DRIVE_UPLOAD`、`PANORAGATE_RDP_DRIVE_DOWNLOAD` 进一步限制各方向。调整 `PANORAGATE_RDP_FILE_MAX_BYTES`、`PANORAGATE_RDP_SESSION_MAX_BYTES` 时同时核对代理与挂载限额。浏览器不能直接流式保存时，下载限制为 64 MiB。

桌面会话事件记录剪贴板方向、文件名及交换结果，SFTP 有独立文件审计。剪贴板正文不进入事件或输入录像记录；出现在桌面画面中的内容仍可能被录制。键鼠不解析成 shell 命令。

远端锁屏或桌面的关机、网络设置等菜单由目标系统绘制。图标可见不代表该操作已获准；PanoraGate 转发键鼠，不单独授予这些权限，也不靠遮住画面阻止点击。需要限制此类操作时，应使用目标机的最小权限账号和锁屏、关机、网络策略；若只需看画面，使用目标 VNC 服务的只读模式（须确认服务端确实拒绝键鼠输入）。

连接后可在工具栏点「全屏」，点「退出全屏」或按 `Esc` 返回。全屏只按可用空间等比缩放，不改变远端分辨率；两边宽高比不同时仍会有留边。断开连接时自动退出全屏。

## 图形链路

- RDP 的显示与审计分开。浏览器仍接收 RDPGFX 转出的 SMRG 图形记录，AVC420 / Planar 保持压缩负载，RemoteFX / CAVIDEO 由原生桥转成实际脏矩形。Worker 优先绘制到 OffscreenCanvas，不支持时回退到位图绘制；完整帧绘制后才发送 frame-ack。
- RDP 默认不限制发送帧率。未确认帧上限为 8，发送线程等待 ACK 而不跳帧；可通过 `fortress.management.rdp.web-frame-pacing-enabled=true` 为新会话启用 30 FPS 发送间隔。键鼠在独立有界队列内按序执行，不等待浏览器 ACK。
- VNC 使用受认证的 RFB 握手，转发原始 rectangle，浏览器 Worker 处理 Raw、CopyRect、RRE、Hextile、Zlib、光标与尺寸变化。Worker 优先在 OffscreenCanvas 更新脏矩形，不支持时回退到局部位图；仅移动光标不重绘桌面。帧绘制完成后才发送 `vnc-ack`，服务端收到确认再向目标请求更新。
- RDP 在解密后、图形解码前捕获目标发来的 PDU，NLA/CredSSP 握手不进入源文件。PDU 和输入元数据必须先进入有界审计队列，再交付显示或执行输入。写入线程批量落盘，正常结束时强制刷盘并封存；异常退出时可能遗失尚未写入的尾部，不能当作完整录像。
- VNC 保留 SMVA 原始 RFB 矩形和输入记录，不在线重编码。完整的 RECT…FRAME 事务及输入先入有界审计队列，再转发原字节；磁盘写入不占用实时图形与输入的发送锁。队列按会话 160 MiB、节点 512 MiB 和记录数限额计入在途写入；达到容量或源文件配额立即失败，不跳过录像。独立写线程每批最多聚合 128 条/约 1 MiB（单条大矩形单独写），最多等待约 2 ms 聚合，约每秒检查存储并刷盘。实时交付不再等待每帧或每个输入的 fsync；硬退出可能丢失未刷盘的尾部，不能承诺零丢失。
- 落盘、配额、ACK 超时、序号、CRC 或解码失败均会终止受影响会话。
- 窗口外 mouseup、失焦、页面隐藏、组件卸载时释放按键；支持左、中、右键组合，移动时先补发遗漏的释放。

RDP 仅接受 TLS/NLA 协商，默认校验目标证书；不支持传统 RDP Security 模式。VNC 默认拒绝 SecurityType None；传统密码认证不提供传输加密，生产应在受控网络或经验证的加密隧道中接入。生产页面使用 HTTPS，AVC420 需要安全上下文及支持 WebCodecs 的浏览器。新链路不使用 VNC WebRTC，也不需要 STUN / TURN。

RDP 每条 SMRG 记录可拆成多条完整 WebSocket 消息，默认每条不超过 65,536 字节。配置 fortress.management.rdp.websocket-binary-chunk-bytes 支持 1,024～67,108,864；低于网关限制配置，后端和前端一起升级。Worker 重组跨消息的头和负载，完整记录到齐后仍校验 CRC、序号和 FRAME；图形处理积压总量上限 160 MiB。发送锁保持整条图形记录连续，控制消息不插入其中，关闭或发送错误立即停止余下分块。VNC 不采用该分块格式。

原生回调发生异常后，即使浏览器收到 error 立即断开，会话仍按失败结束；保留第一个异常并只发送一次 error。执行前已被取消的任务不再加载原生库或连接目标。

## 本地存储与后台录像

继续使用私有本地目录，不引入 ClickHouse、MinIO 或数据库 BLOB。新文件布局：

```text
recordings/desktop/
  .panoragate.lock
  rdp-native/<UUID>/job.json, job.lock, session.smrp[.part], session.mp4
  vnc-native/<UUID>/job.json, job.lock, session.smvj[.part], session.mp4
```

RDP 在会话中写入 `session.smrp.part`，成功写入 END 后原子改名为 `session.smrp`；不另外保存浏览器 SMRG 图形流。旧版本的 `session.smrg` 和 `session.recovered.smrg` 任务保留兼容。VNC 在会话中写入 `session.smvj.part`；正常断开排空队列、写 END、强制刷盘并关闭文件后原子改名为 `session.smvj`。历史 `session.smvj` 仍可读取。失败保留原始文件；仅校验通过的完整帧前缀进入 `session.recovered.smvj`，不会补写原始记录。重启后可验证并封存已完整写入 END 的临时文件。编码暂存为 `session.mp4.part`。校验失败的旧输出保留为 `session.rejected-<UUID>.mp4`。源文件保留，不自动清理。

连接前预留整个会话预算。源日志、恢复副本、MP4、暂存和拒绝输出一起计入单会话及目录配额。源日志限额为会话预算的四分之一减 64 KiB，给恢复副本、编码输出及元数据留出空间；编码工作期间持续检查容量，超限终止工作进程并保留源记录。默认：

| 环境变量 | 默认值 |
| --- | --- |
| PANORAGATE_DESKTOP_RECORDING_PATH | ./recordings/desktop |
| PANORAGATE_DESKTOP_RECORDING_MAX_BYTES | 536870912 |
| PANORAGATE_DESKTOP_RECORDING_TOTAL_MAX_BYTES | 10737418240 |
| PANORAGATE_DESKTOP_RECORDING_MIN_FREE_BYTES | 268435456 |
| PANORAGATE_RDP_ENABLED / PANORAGATE_VNC_ENABLED | true |

目录锁、私有 ACL / POSIX 权限、文件身份和链接检查继续生效。目录不能位于平台公开文件目录或网站目录。多个实例不能共享写入同一录像目录。

会话结束后，RDP 回放子进程验证 SMRP 的 CRC、序号、SHA-256 和 END，离线解码 RDPGFX 并流式编码成 30 FPS MP4。中途退出只回放可验证前缀中的完整图形帧，不修改或补写原始记录。旧 SMRG 和现有 VNC 继续由原编码路径处理。子进程不启动 Spring，不继承数据库、Token 或目标凭据配置。每协议默认两项后台任务，可配置 `fortress.management.rdp.native-recording-concurrency` / `fortress.management.vnc.native-recording-concurrency`；SMRP 任务最长十二小时，旧路径最长六小时。失败保留源文件并按任务清单重试。

MP4 必须与源 SHA-256 及编码进度匹配，并覆盖源时间线，经校验、强制落盘和原子改名后才提交索引。MySQL 显示 ENCODING（生成中）、READY（完整）、RECOVERED（恢复片段）或 INCOMPLETE（未完成）。RECOVERED 可以回放，但页面明确标注未知尾部未包含。源文件非法时任务清单显示 AUDIT_ERROR，不能作为完整录像发布。

每十五秒扫描未完成任务，崩溃恢复仅保留完整提交的帧，不修改原始源文件。编码或归档重试复用已经校验且绑定源摘要的 MP4。旧 RDP UUID.smrd / SMRR 与旧 VNC UUID.mp4 仍可读取和回放。

离线备份必须停止主服务及后台录像工作，使用 deploy/panoragate-backup.py 同时备份 MySQL、SSH 与桌面目录，包括任务清单和源日志。恢复后保留私有权限，由后台任务继续处理未完成录像。主密钥与部署配置另行受控备份。

## 原生构件与验收

**公开源码不分发完整的预编译桌面运行时。** 构建前按目标系统和架构准备 [FreeRDP JNI 与离线回放程序](../panoragate-fortress/panoragate-protocol/panoragate-protocol-rdp/README.md)及[审计 JNI 和编解码依赖](../panoragate-fortress/panoragate-native-audit/README.md)。资源布局区分 Windows x86_64、Linux x86_64 与 Linux ARM64；存在目录或摘要文件不等于构件齐全。使用 JDK 21，并核对实际动态库和 glibc 要求。未准备好时可将 `PANORAGATE_RDP_ENABLED`、`PANORAGATE_VNC_ENABLED` 设为 `false`。

RDP 图形 JNI ABI 为 2，PanoraGate 的协议捕获/证书策略 ABI 为 2。保留 com.monitoring 下的 JNI 桥接包名以匹配原生导出；业务逻辑使用 com.panora.gate。升级建议清除指向旧库的 `fortress.management.rdp.native-library`、`fortress.management.rdp.replay-executable` 和 JVM `-Dfortress.audit.native-library` 覆盖项，改用本次构建并自检过的产物；确需外置时，须用匹配架构和 ABI 的文件。Linux 服务的 `java.io.tmpdir` 必须可写且允许执行文件。

新 RDP 会话只写 SMRP，PanoraGate 已有 SMRG/SMRR 录像仍可读取或恢复；不自动删除历史文件。

打包后的离线自检（JDK 21，不连接业务目标）：

```powershell
java '-Dloader.main=com.panora.gate.fortress.protocol.rdp.RdpRuntimeCheck' -cp panoragate-server/target/panoragate-server.jar org.springframework.boot.loader.launch.PropertiesLauncher
java '-Dloader.main=com.panora.gate.fortress.audit.process.AuditRuntimeCheck' -cp panoragate-server/target/panoragate-server.jar org.springframework.boot.loader.launch.PropertiesLauncher
```

自检只覆盖当前构件的离线运行条件。部署前须在实际目标架构上验证 RDP 的证书、NLA/域、分辨率和键盘布局，以及 VNC 的断开与重连；两者都要检查文件与剪贴板授权、长时并发、异常中断恢复和浏览器回放。模拟器或合成录像不能替代实机验收。

## 旧录像边界

旧 SMRG/VNC 由原 VFR 编码器处理。此前在 Chrome 观察到约 120 毫秒、首批图形提交挤在数毫秒内的旧格式合成录像可能只显示初始化画面。不能把独立解码通过等同于这类旧录像的浏览器呈现验收。
