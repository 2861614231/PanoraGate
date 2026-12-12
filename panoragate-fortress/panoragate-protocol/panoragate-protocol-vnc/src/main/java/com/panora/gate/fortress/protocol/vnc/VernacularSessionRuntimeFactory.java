package com.panora.gate.fortress.protocol.vnc;

import com.panora.gate.fortress.spi.ProtocolAuditSink;
import com.panora.gate.fortress.spi.desktop.DesktopClientChannel;
import com.panora.gate.fortress.spi.desktop.DesktopLaunchRequest;
import com.panora.gate.fortress.spi.desktop.VideoRecordingSink;
import com.panora.gate.fortress.spi.desktop.DesktopSessionLifecycleListener;
import com.panora.gate.fortress.spi.desktop.DesktopSessionRuntime;
import com.panora.gate.fortress.spi.desktop.DesktopSessionRuntimeFactory;
import com.shinyhut.vernacular.client.VernacularConfig;
import com.shinyhut.vernacular.client.exceptions.AuthenticationFailedException;
import com.shinyhut.vernacular.client.exceptions.AuthenticationRequiredException;
import com.shinyhut.vernacular.client.exceptions.HandshakingFailedException;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;

@Component("vernacularSessionRuntimeFactory")
public final class VernacularSessionRuntimeFactory implements DesktopSessionRuntimeFactory {

    private final VncProperties properties;
    private final VncRuntimeMetrics metrics;
    private final ProtocolAuditSink auditSink;
    private final VncNativeRecordingService nativeRecordings;

    public VernacularSessionRuntimeFactory(VncProperties properties,
                                            VideoRecordingSink recordingSink,
                                            VncRuntimeMetrics metrics,
                                            ProtocolAuditSink auditSink,
                                            VncNativeRecordingService nativeRecordings) {
        this.properties = properties;
        this.metrics = metrics;
        this.auditSink = auditSink;
        this.nativeRecordings = nativeRecordings;
    }

    @Override
    public String verifyCredentials(DesktopLaunchRequest launch) {
        String readinessError = readinessError();
        if (readinessError != null) return readinessError;
        Socket rawSocket = null;
        PolicyVncSocket policySocket = null;
        int timeoutMillis = clamp(properties.getCredentialVerificationTimeoutSeconds(), 1, 600) * 1_000;
        try {
            rawSocket = new Socket();
            rawSocket.connect(new InetSocketAddress(launch.getHost(), launch.getPort()), timeoutMillis);
            rawSocket.setSoTimeout(timeoutMillis);
            policySocket = new PolicyVncSocket(rawSocket, properties.isAllowInsecureNoAuth(), ignored -> { });
            RfbSessionRuntime.authenticate(policySocket, launch, properties);
            return null;
        } catch (Exception failure) {
            return userMessage(failure);
        } finally {
            closeQuietly(policySocket != null ? policySocket : rawSocket);
        }
    }

    @Override
    public DesktopSessionRuntime create(String sessionId, Long logId, Long userId,
                                        DesktopLaunchRequest launch, DesktopClientChannel channel,
                                        DesktopSessionLifecycleListener lifecycleListener) {
        return new RfbSessionRuntime(sessionId, logId, userId, launch, channel,
                lifecycleListener, properties, metrics, auditSink, nativeRecordings);
    }

    @Override public boolean isEnabled() { return properties.isEnabled(); }
    @Override public String readinessError() {
        if (!properties.isEnabled()) return "VNC 服务未启用";
        return nativeRecordings.readinessError();
    }
    @Override public int getTicketMinutes() { return Math.max(1, properties.getTicketMinutes()); }
    @Override public int getUnattachedCleanupMinutes() { return Math.max(1, properties.getUnattachedCleanupMinutes()); }
    @Override public int getViewportWidth() { return Math.max(320, properties.getViewportWidth()); }
    @Override public int getViewportHeight() { return Math.max(200, properties.getViewportHeight()); }

    static VernacularConfig baseConfig(DesktopLaunchRequest launch, VncProperties properties) {
        VernacularConfig config = new VernacularConfig();
        config.setUsernameSupplier(() -> valueOrEmpty(launch.getUsername()));
        // Missing credentials are not an implicit empty VNC password.
        if (launch.getPassword() != null) config.setPasswordSupplier(launch::getPassword);
        config.setShared(properties.isSharedSession());
        config.setEnableZLibEncoding(properties.isEnableZlibEncoding());
        config.setEnableExtendedClipboard(properties.isExtendedClipboardEnabled());
        config.setUseLocalMousePointer(false);
        return config;
    }

    static String userMessage(Throwable failure) {
        Throwable current = failure;
        while (current != null) {
            if (current instanceof AuthenticationRequiredException) return "目标 VNC 服务需要认证密码，请检查所选账号的 VNC 密码配置";
            if (current instanceof AuthenticationFailedException) return "VNC 服务认证失败，请检查目标 VNC 密码和认证方式";
            if (current instanceof HandshakingFailedException handshake) {
                String server = handshake.getServerMessage();
                if (server != null && server.contains("SecurityType None")) {
                    return "目标 VNC 服务未提供受认证的安全类型，堡垒机已拒绝无认证连接";
                }
                return server == null || server.isBlank() ? "VNC 安全握手失败" : "VNC 安全握手失败：" + server;
            }
            if (current instanceof SocketTimeoutException) return "连接 VNC 目标超时";
            if (current instanceof ConnectException) return "无法连接 VNC 目标，请检查地址、端口和网络";
            if (current instanceof UnknownHostException) return "无法解析 VNC 目标地址";
            current = current.getCause();
        }
        String message = failure == null ? null : failure.getMessage();
        if (message == null || message.isBlank()) return "VNC 连接失败";
        return message.length() > 320 ? message.substring(0, 320) : message;
    }

    private static String valueOrEmpty(String value) { return value == null ? "" : value; }
    private static int clamp(int value, int minimum, int maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }
    private static void closeQuietly(Socket socket) {
        if (socket == null) return;
        try { socket.close(); } catch (IOException ignored) { }
    }
}
