# PanoraGate Web RDP

从 `smart-monitoring` 的 `d3b75dc9` 及其工作区迁入网页 RDP：FreeRDP 3.31.1 JNI 捕获、SMRG 图形通道、SMRP 原始协议审计及离线 MP4。保留 PanoraGate 的授权、目标证书校验（默认拒绝不受信证书）、私有本地录像和旧 SMRG 任务。没有接入 `mstsc` 代理、Qagent 或来源项目的存储服务。

- `smart_rdp_jni.cpp`：RDPGFX ABI 2；PanoraGate 的 SMRP/证书策略 ABI 2。JNI 桥接保留来源包名以匹配导出符号，不能替换为跳过证书验证的上游 JNI 二进制。
- `rdp_replay_main.cpp` / `rdp_replay_graphics.hpp`：从来源代理提取的离线解码器，只接受本地 SMRP 文件，不监听端口。Java 在隔离工作进程中将解码结果编码为 30 FPS MP4。
- 源码仓库提供 Windows x86_64、Linux x86_64 和 Linux ARM64 的资源清单，不包含完整的预编译运行时。需自行补齐 FreeRDP、WinPR、OpenSSL 等依赖，并构建匹配的 JNI 与离线回放程序。回放 SHA-256 清单必须与实际打包文件一致。

Windows 使用 `src/main/native/build-gfx-windows.ps1`，传入 `-ToolchainRoot`、`-JdkHome`、`-FreeRdpPrefix`；增加 `-UpdateBundled` 可在自检通过后更新 Windows DLL、回放工具和摘要清单。Linux 使用 `JAVA_HOME=… FREERDP_PREFIX=… bash src/main/native/build-linux-jni.sh [x86_64|aarch64]`；先准备匹配的 `src/main/resources/native/linux-<arch>` 依赖，再设置 `UPDATE_BUNDLED=1` 更新随包 JNI、回放程序和摘要。跨架构构建另外指定 `CMAKE_TOOLCHAIN_FILE`；打包前用 `RDP_CROSS_EMULATOR=/usr/bin/qemu-aarch64-static`（或在目标架构原生运行）完成自检。共享 FFmpeg/native-audit 编码器位于 [panoragate-native-audit](../../panoragate-native-audit/README.md)，须配套发布；跨编译其 JNI 时应显式指定目标 FFmpeg 路径和 zlib，并设置 `-DCMAKE_DISABLE_FIND_PACKAGE_PkgConfig=TRUE`，避免链接到宿主机依赖。

运行配置、存储格式和验收步骤见 [桌面运维文档](../../../docs/DESKTOP.md)。
