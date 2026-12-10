# PanoraGate 原生桌面录像

本模块保存 RDP 的 SMRG / VNC 的 SMVA 源审计记录，使用 C/JNI 从原始图形重建画面，编码并完整解码验证 MP4。JNI 审计 ABI 为 **2**；网页 RDP 图形 ABI 也为 **2**。保留 com.monitoring.fortress.audit.nativevideo 包名以匹配原生导出，PanoraGate 的任务与存储适配位于 com.panoragate。

主服务只管理会话、源日志、配额和任务。NativeAuditProcess 在独立 Java 21 进程中执行原生编码与 MP4 校验；子进程不启动 Spring，不继承数据库、Token 或目标凭据配置。取消、超时或配额失败会终止工作进程，保留源文件供恢复。生产路径不调用 FFmpeg 命令行。

## 构建与离线自检

在 PanoraGate 根目录使用 JDK 21：

```powershell
mvn -pl panoragate-server -am '-Dfortress.audit.test-native=true' verify
java '-Dloader.main=com.panoragate.fortress.protocol.rdp.RdpRuntimeCheck' -cp panoragate-server/target/panoragate-server.jar org.springframework.boot.loader.launch.PropertiesLauncher
java '-Dloader.main=com.panoragate.fortress.audit.process.AuditRuntimeCheck' -cp panoragate-server/target/panoragate-server.jar org.springframework.boot.loader.launch.PropertiesLauncher
```

服务产物为 panoragate-server/target/panoragate-server.jar。模块内嵌 Windows x86_64 与 Linux x86_64 原生资源；Windows FFmpeg 运行库由 Maven 固定版本 8.1.2-1.5.14 的 windows-x86_64-gpl 构件提供，Linux 依赖按 audit-libraries.list 顺序加载。运行时提取到私有目录。正常部署不需要外置 DLL/SO 或 FFmpeg 命令行。

本批在 Windows x86_64 实际执行原生编解码、恢复、VFR 时间线与独立进程测试，以及最终 Boot JAR 自检。Linux 构件来自来源工作区，本工程尚未完成 Linux 运行验收；ARM64 需重建并验收，不在本批支持范围。来源系统的历史报告不能替代 PanoraGate 的实际验收。

## 重新构建原生库

需要 JDK 21、C11 编译器、CMake 3.20+、zlib 与匹配的 FFmpeg 开发头文件及链接库。Windows 使用 MinGW：

```powershell
& ./panoragate-fortress/panoragate-native-audit/build-native.ps1 -ToolchainRoot 'C:/toolchains/mingw' -FfmpegInclude 'C:/deps/ffmpeg/include' -FfmpegLibraryDirectory 'C:/deps/ffmpeg/lib' -JdkHome 'C:/jdk-21'
mvn -pl panoragate-server -am '-DskipTests' package
```

Linux 使用 从仓库根目录执行 `sh panoragate-fortress/panoragate-native-audit/build-native.sh`。构建脚本输出到本模块 target/native-resources；紧接着 Maven package，不要先 clean 删除生成资源。更新源码内嵌基线时，同时核对 JNI ABI、FFmpeg 主版本、匹配依赖和加载清单。只重建一个 .so 不能证明整套依赖可运行。

## 日志、编码与校验

源记录采用 32 字节大端头、序号、单调微秒时间戳、负载长度及 CRC32。RDP 使用 SMRG / COMMAND，VNC 使用 SMVA / RECT；FRAME 是完整图形提交边界。先 force 源记录，再转发画面或输入。损坏恢复生成独立副本，只保留完整提交的前缀，不改写原始源。

编码按提交时间使用 VFR，保留短时画面、光标与末帧持续时间；名义 fps 仅提供编码参数，不抽样丢弃提交。verify 完整解码，返回帧数、最后 PTS、宽高与总持续时间；服务比较源摘要、帧数和时间线，验证并原子改名后才归档。恢复片段使用 RECOVERED 状态，不能标成完整录像。

录像继续使用私有本地目录与 MySQL 索引。源、恢复副本、MP4、临时输出及任务文件统一计入配额，源不自动删除。格式与运行细节见 [网页桌面文档](../../docs/DESKTOP.md) 和 [存储文档](../../docs/STORAGE.md)。

## 许可与来源

来源摘要见 [迁移清单](../../docs/desktop-upstream-manifest.json)。保留 FFmpeg / libx264 GPL 构件及已有第三方声明；公开再分发材料核对仍按 [上游说明](../../docs/UPSTREAM.md) 管理。
