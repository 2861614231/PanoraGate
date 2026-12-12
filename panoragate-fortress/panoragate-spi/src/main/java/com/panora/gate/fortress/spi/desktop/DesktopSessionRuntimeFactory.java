package com.panora.gate.fortress.spi.desktop;

/** RDP 桌面运行时工厂，由独立协议模块实现。 */
public interface DesktopSessionRuntimeFactory {

    /**
     * 在创建审计会话和前端票据前验证目标凭据。
     *
     * @return null 表示验证成功，否则返回可直接展示给用户的失败原因
     */
    String verifyCredentials(DesktopLaunchRequest launch);

    DesktopSessionRuntime create(String sessionId, Long logId, Long userId,
                                 DesktopLaunchRequest launch, DesktopClientChannel channel,
                                 DesktopSessionLifecycleListener lifecycleListener);

    boolean isEnabled();

    String readinessError();

    int getTicketMinutes();

    int getUnattachedCleanupMinutes();

    int getViewportWidth();

    int getViewportHeight();
}
