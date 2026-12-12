# PanoraGate 原生桌面录像

本模块为 VNC 的 SMVA 源日志和旧 RDP 的 SMRG 任务提供原生编码与校验。新 RDP 会话保存 SMRP 协议源，由 [RDP 模块](../panoragate-protocol/panoragate-protocol-rdp/README.md)离线解码，再生成 MP4。JNI 桥接保留 `com.monitoring.fortress.audit.nativevideo` 包名以匹配原生导出，任务和存储适配位于 `com.panora.gate`。

主服务只管理会话、源日志、配额和任务。NativeAuditProcess 在独立 Java 21 进程中执行原生编码与 MP4 校验；子进程不启动 Spring，不继承数据库、Token 或目标凭据配置。取消、超时或配额失败会终止工作进程，保留源文件供恢复。生产路径不调用 FFmpeg 命令行。

## 构建原生库

公开源码不包含完整的预编译运行时。Windows 的 Maven profile 引入 FFmpeg `windows-x86_64-gpl` 构件，不替代本模块 JNI。Linux 还须按对应平台的 `audit-libraries.list` 准备运行库。只重建单个动态库不能证明整套依赖可用。

需要 JDK 21、C11 编译器、CMake 3.20+、zlib 与匹配的 FFmpeg 开发头文件及链接库。Windows 使用 MinGW：

```powershell
& ./panoragate-fortress/panoragate-native-audit/build-native.ps1 -ToolchainRoot 'C:/toolchains/mingw' -FfmpegInclude 'C:/deps/ffmpeg/include' -FfmpegLibraryDirectory 'C:/deps/ffmpeg/lib' -JdkHome 'C:/jdk-21'
```

Linux 设置 `JAVA_HOME`，确保 `pkg-config` 能找到依赖，然后从仓库根目录执行 `sh panoragate-fortress/panoragate-native-audit/build-native.sh`。构建脚本输出到本模块的 `target/native-resources`；随后直接运行 Maven 打包，不要用 `clean` 删除刚生成的资源。同时核对 JNI ABI、FFmpeg 主版本、匹配依赖和加载清单。

## 打包与验证

在仓库根目录使用 JDK 21，确认审计和 RDP 原生依赖均已就绪后执行：

```powershell
mvn -pl panoragate-server -am '-Dfortress.audit.test-native=true' verify
```

再对最终 JAR 执行[两项离线自检](../../docs/DESKTOP.md#原生构件与验收)。检查失败时先核对资源是否已打入 JAR、服务账号临时目录是否允许执行，以及原生依赖与运行架构是否一致。

## 日志、编码与校验

VNC 与旧 RDP 图形日志以 FRAME 为完整提交边界。新桌面会话先入有界队列再异步落盘，不承诺每次输入和画面都同步刷盘。损坏恢复保留原始源，恢复片段标记为 `RECOVERED`。源日志、任务文件、恢复副本、临时输出与 MP4 均计入[存储配额](../../docs/STORAGE.md)。格式、时间线和回放条件详见[桌面录像](../../docs/DESKTOP.md#本地存储与后台录像)。

## 许可与来源

[来源文件摘要](../../docs/desktop-upstream-manifest.json)记录迁入时的文件。[Ubuntu 依赖说明](src/main/resources/META-INF/third-party/ubuntu-22.04/README.md)适用于对应的构建环境。核对实际使用的 FFmpeg / libx264 构件、第三方声明和分发材料，见[第三方来源与声明](../../README.md#第三方来源与声明)。
