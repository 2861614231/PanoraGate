package com.panora.gate.fortress.protocol.vnc;

import lombok.Data;
import com.panora.gate.fortress.media.MediaSettings;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** VNC Web desktop configuration. */
@Data
@Component
@ConfigurationProperties(prefix = "fortress.management.vnc")
public class VncProperties {

    private boolean enabled = false;
    private int nativeRecordingConcurrency = 2;
    private int viewportWidth = 1280;
    private int viewportHeight = 720;
    private int connectTimeoutSeconds = 10;
    private int credentialVerificationTimeoutSeconds = 10;
    private int targetFramesPerSecond = 30;
    /** H.264 ultrafast. No virtual display or external encoding program is needed. */
    private MediaSettings video = new MediaSettings();
    private boolean enableZlibEncoding = false;
    private boolean sharedSession = true;
    private boolean allowInsecureNoAuth = false;
    private int ticketMinutes = 10;
    private int unattachedCleanupMinutes = 2;
    private int maxConcurrentSessions = 4;
    private int maxConcurrentSessionsPerUser = 2;
    private int maxConcurrentSessionsPerAsset = 2;
    private int maxConcurrentSessionsPerTarget = 2;
    private int sessionIdleTimeoutMinutes = 30;
    private int sessionMaxDurationMinutes = 480;
    private int websocketSendTimeoutMillis = 10_000;
    private int websocketBufferSizeBytes = 16 * 1024 * 1024;
    private boolean clipboardEnabled = false;
    private boolean clipboardUploadEnabled = false;
    private boolean clipboardDownloadEnabled = false;
    private int clipboardMaxChars = 16_384;
    private boolean extendedClipboardEnabled = false;
    private boolean clipboardAuditEnabled = false;
    private boolean clipboardAuditContentEnabled = false;
    private int clipboardAuditMaxChars = 4_096;
    private boolean recordingEnabled = true;
    private boolean recordingRequired = true;
    private int recordingQueueCapacity = 64;
    private long recordingMaxBytes = 5L * 1024 * 1024 * 1024;
    private String recordingsDir = "recordings";
    private boolean watermarkEnabled = true;
    private String watermarkPrefix = "PanoraGate";
    private double watermarkOpacity = 0.18;
    private int watermarkRefreshSeconds = 60;
}
