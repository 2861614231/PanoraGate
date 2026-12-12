package com.panora.gate.fortress.protocol.rdp;

import com.monitoring.fortress.protocol.rdp.FreeRdpNative;

import com.panora.gate.fortress.spi.desktop.DesktopClientChannel;
import com.panora.gate.fortress.spi.desktop.DesktopLaunchRequest;
import com.panora.gate.fortress.spi.desktop.DesktopSessionLifecycleListener;
import com.panora.gate.fortress.spi.desktop.DesktopSessionRuntime;
import com.panora.gate.fortress.spi.desktop.DesktopSessionRuntimeFactory;
import com.panora.gate.fortress.spi.ProtocolAuditSink;
import org.springframework.stereotype.Component;

@Component
public class FreeRdpSessionRuntimeFactory implements DesktopSessionRuntimeFactory {

    private static final int ERROR_CONNECT_BASE = 0x00020000;

    private final RdpProperties properties;
    private final RdpRuntimeMetrics metrics;
    private final ProtocolAuditSink auditSink;
    private final RdpNativeRecordingService nativeRecordings;

    public FreeRdpSessionRuntimeFactory(RdpProperties properties,
                                        RdpRuntimeMetrics metrics,
                                        ProtocolAuditSink auditSink,
                                        RdpNativeRecordingService nativeRecordings) {
        this.properties = properties;
        this.metrics = metrics;
        this.auditSink = auditSink;
        this.nativeRecordings = nativeRecordings;
    }

    @Override
    public String verifyCredentials(DesktopLaunchRequest launch) {
        String readinessError = readinessError();
        if (readinessError != null) return readinessError;
        int timeoutSeconds = Math.max(1, Math.min(600,
                properties.getCredentialVerificationTimeoutSeconds()));
        try {
            int error = FreeRdpNative.nativeVerifyCredentials(
                    launch.getHost(), launch.getPort(), launch.getUsername(), launch.getPassword(),
                    launch.getDomain(), timeoutSeconds * 1000,
                    properties.isAcceptUntrustedCertificates());
            return credentialError(error);
        } catch (UnsatisfiedLinkError e) {
            return "RDP JNI 原生库版本过旧，请更新 smart-rdp-jni 原生库";
        }
    }

    @Override
    public DesktopSessionRuntime create(String sessionId, Long logId, Long userId,
                                        DesktopLaunchRequest launch, DesktopClientChannel channel,
                                        DesktopSessionLifecycleListener lifecycleListener) {
        return new FreeRdpJniSession(sessionId, logId, userId, launch, channel, lifecycleListener,
                properties, metrics, auditSink, nativeRecordings);
    }

    @Override public boolean isEnabled() { return properties.isEnabled(); }

    @Override
    public String readinessError() {
        if (!properties.isEnabled()) return "RDP 服务未启用";
        String nativeError = FreeRdpNativeLibrary.readinessError(properties.getNativeLibrary());
        if (nativeError != null) return nativeError;
        try {
            if (FreeRdpNative.nativeGraphicsAbi() != 2
                || FreeRdpNative.nativeProtocolReplayAbi() != FreeRdpNative.PROTOCOL_AUDIT_ABI) return "RDP 原生库不支持当前图形直转接口，请更新原生库";
        } catch (LinkageError error) { return "RDP 原生库版本过旧，请重新编译支持 RDPGFX 的 JNI 模块"; }
        return nativeRecordings.readinessError();
    }

    @Override public int getTicketMinutes() { return Math.max(1, properties.getTicketMinutes()); }
    @Override public int getUnattachedCleanupMinutes() { return Math.max(1, properties.getUnattachedCleanupMinutes()); }
    @Override public int getViewportWidth() { return Math.max(640, properties.getViewportWidth()); }
    @Override public int getViewportHeight() { return Math.max(480, properties.getViewportHeight()); }

    private static String credentialError(int error) {
        if (error == 0) return null;
        switch (error) {
            case ERROR_CONNECT_BASE + 0x09:
            case ERROR_CONNECT_BASE + 0x14:
            case ERROR_CONNECT_BASE + 0x15:
            case ERROR_CONNECT_BASE + 0x1B:
                return "RDP 账号或密码错误";
            case ERROR_CONNECT_BASE + 0x0E:
            case ERROR_CONNECT_BASE + 0x0F:
                return "RDP 账号密码已过期";
            case ERROR_CONNECT_BASE + 0x13:
                return "RDP 账号必须先修改密码";
            case ERROR_CONNECT_BASE + 0x12:
                return "RDP 账号已被禁用";
            case ERROR_CONNECT_BASE + 0x18:
                return "RDP 账号已被锁定";
            case ERROR_CONNECT_BASE + 0x19:
                return "RDP 账号已过期";
            case ERROR_CONNECT_BASE + 0x0A:
            case ERROR_CONNECT_BASE + 0x16:
            case ERROR_CONNECT_BASE + 0x17:
            case ERROR_CONNECT_BASE + 0x1A:
                return "RDP 账号没有远程登录权限";
            case ERROR_CONNECT_BASE + 0x04:
            case ERROR_CONNECT_BASE + 0x05:
                return "无法解析 RDP 目标地址";
            case ERROR_CONNECT_BASE + 0x06:
                return "无法连接 RDP 目标，请检查地址、端口和网络";
            case ERROR_CONNECT_BASE + 0x0D:
                // ERRCONNECT_CONNECT_TRANSPORT_FAILED 并不只是「网络不通」：NLA/CredSSP
                // 握手失败（例如目标要求 NLA，而本机 OpenSSL 拿不到 NTLM 需要的 MD4）
                // 同样会走到这里。只报「检查网络」会把排查方向带偏，
                // 真正的第一现场是堡垒机日志里 FreeRDP 自己打的 [ERROR][com.winpr.*]。
                return "RDP 在协商或认证阶段失败：请先确认地址端口可达，"
                        + "再查看堡垒机日志中 FreeRDP 的原始报错（如 winpr_Digest_Init_Internal、SEC_E_*）";
            case ERROR_CONNECT_BASE + 0x08:
                return "RDP TLS 连接失败，请检查目标证书或 TLS 配置";
            case ERROR_CONNECT_BASE + 0x0C:
                return "RDP 安全协议协商失败";
            case ERROR_CONNECT_BASE + 0x11:
                return "RDP 域认证服务不可达";
            case -1:
                return "无法创建 RDP 凭据验证实例";
            case -2:
                return "无法初始化 RDP 凭据验证上下文";
            case -3:
                return "无法配置 RDP 凭据验证参数";
            case -4:
                return "RDP 运行环境缺少 HOME，且无法获取当前用户主目录";
            default:
                return String.format("RDP 登录验证失败（错误码 0x%08X）", error);
        }
    }
}
