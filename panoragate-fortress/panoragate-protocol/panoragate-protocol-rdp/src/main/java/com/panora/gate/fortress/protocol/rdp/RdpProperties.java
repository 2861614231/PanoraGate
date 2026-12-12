package com.panora.gate.fortress.protocol.rdp;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/** RDP Web 桌面配置。 */
@Data
@Component
@ConfigurationProperties(prefix = "fortress.management.rdp")
public class RdpProperties {
    public static final int DEFAULT_WEBSOCKET_BINARY_CHUNK_BYTES = 64 * 1024;
    /** Complete WebSocket message limit; SMRG records are reassembled by the viewer. */
    private int websocketBinaryChunkBytes = DEFAULT_WEBSOCKET_BINARY_CHUNK_BYTES;
    public void setWebsocketBinaryChunkBytes(int value) {
        if (value < 1024 || value > 64 * 1024 * 1024)
            throw new IllegalArgumentException("fortress.management.rdp.websocket-binary-chunk-bytes must be in 1024..67108864");
        websocketBinaryChunkBytes = value;
    }

    private boolean enabled = false;
    private int nativeRecordingConcurrency = 2;
    /** smart-rdp-jni 动态库绝对路径；留空时加载 JAR 内置平台库。 */
    private String nativeLibrary = "";
    /** Optional absolute path to a trusted offline replay executable. Empty uses the bundled runtime. */
    private String replayExecutable = "";
    private boolean webFramePacingEnabled = false;
    private int viewportWidth = 1280;
    private int viewportHeight = 720;
    private boolean acceptUntrustedCertificates = false;
    private int credentialVerificationTimeoutSeconds = 10;
    private int ticketMinutes = 10;
    private int unattachedCleanupMinutes = 2;
    private int maxUpdateBytes = 8 * 1024 * 1024;
    /** 单节点允许的待连接和已连接 RDP 会话总数，0 表示不限制。 */
    private int maxConcurrentSessions = 4;
    /** 单用户并发 RDP 会话数，0 表示不限制。 */
    private int maxConcurrentSessionsPerUser = 2;
    /** 单资产并发 RDP 会话数，0 表示不限制。 */
    private int maxConcurrentSessionsPerAsset = 2;
    /** 单目标 IP 并发 RDP 会话数，0 表示不限制。 */
    private int maxConcurrentSessionsPerTarget = 2;
    /** 无客户端输入的会话超时分钟数，0 表示不限制。 */
    private int sessionIdleTimeoutMinutes = 30;
    /** 单次会话最长持续分钟数，0 表示不限制。 */
    private int sessionMaxDurationMinutes = 480;
    /** WebSocket 单次发送最长允许时间。 */
    private int websocketSendTimeoutMillis = 10_000;
    /** WebSocket 装饰器的最大缓冲字节数。 */
    private int websocketBufferSizeBytes = 16 * 1024 * 1024;
    /** 每个原生会话等待处理的键鼠、剪贴板和尺寸命令上限。 */
    private int inputQueueCapacity = 1024;
    /** 部分 Windows RDP 服务端在动态分辨率重激活时会断开，默认使用浏览器等比缩放。 */
    private boolean dynamicResolutionEnabled = false;
    /** 仅同步 Unicode 文本，不开放文件剪贴板格式。 */
    private boolean clipboardEnabled = false;
    /** 允许浏览器本机剪贴板写入远程桌面。 */
    private boolean clipboardUploadEnabled = false;
    /** 允许远程桌面剪贴板写入浏览器本机。 */
    private boolean clipboardDownloadEnabled = false;
    private int clipboardMaxChars = 16_384;
    /** 将 RDP 文本剪贴板操作写入现有指令审计表。 */
    private boolean clipboardAuditEnabled = false;
    /** 审计中保存文本内容；关闭后只记录方向、长度和处置结果。 */
    private boolean clipboardAuditContentEnabled = false;
    /** 单条审计保存的最大字符数，超长内容截断但不影响实际传输。 */
    private int clipboardAuditMaxChars = 4_096;
    /** 为每个会话映射一个隔离的 FreeRDP 文件交换盘。 */
    private boolean fileTransferEnabled = false;
    /** 允许浏览器上传文件到远程会话。 */
    private boolean fileTransferUploadEnabled = false;
    /** 允许浏览器下载远程会话写入交换盘的文件。 */
    private boolean fileTransferDownloadEnabled = false;
    private String fileTransferDirectory = "recordings/transfers";
    private String fileTransferDriveName = "SmartTransfer";
    private long fileTransferMaxFileBytes = 100L * 1024 * 1024;
    private long fileTransferMaxSessionBytes = 500L * 1024 * 1024;
    private int fileTransferMaxFiles = 100;
    private long fileTransferScanIntervalMillis = 1_000;
    /** 空列表表示允许任意扩展名；值不需要带点。 */
    private List<String> fileTransferAllowedExtensions = new ArrayList<>();
    /** 拒绝高风险可执行文件，优先级高于允许列表。 */
    private List<String> fileTransferDeniedExtensions = new ArrayList<>(List.of(
            "exe", "com", "bat", "cmd", "ps1", "vbs", "vbe", "js", "jse", "msi", "msp", "scr", "dll"));
    private boolean fileTransferAuditEnabled = false;
    private boolean fileTransferCleanupOnClose = false;
    /** 在 RDP Canvas 上叠加会话级水印。 */
    private boolean watermarkEnabled = true;
    private String watermarkPrefix = "PanoraGate";
    private double watermarkOpacity = 0.18;
    private int watermarkRefreshSeconds = 60;
}
