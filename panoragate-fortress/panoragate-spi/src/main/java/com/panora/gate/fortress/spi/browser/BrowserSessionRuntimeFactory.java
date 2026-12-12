package com.panora.gate.fortress.spi.browser;

/**
 * HTTP/HTTPS 云浏览器运行时工厂。
 *
 * core 负责鉴权、票据和审计生命周期，协议模块负责创建具体浏览器运行时。
 */
public interface BrowserSessionRuntimeFactory {

    BrowserSessionRuntime create(String sessionId, Long logId, Long userId,
                                 BrowserLaunchRequest launch,
                                 BrowserClientChannel channel, boolean recordVideo,
                                 BrowserSessionLifecycleListener lifecycleListener);

    boolean isEnabled();

    boolean isRecordVideoEnabled();

    int getTicketMinutes();

    int getUnattachedCleanupMinutes();

    int getMaxConcurrentSessions();

    int getMaxConcurrentSessionsPerUser();
}
