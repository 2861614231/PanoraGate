package com.panora.gate.fortress.spi.browser;

/** 云浏览器运行时的启动与终止通知，由 core 维护审计和传输生命周期。 */
public interface BrowserSessionLifecycleListener {

    /** 受控浏览器完成页面加载，可以对外视为已连接。 */
    void onStarted(BrowserSessionRuntime session);

    /** 运行时已经退出；failure 为空表示正常停止。 */
    void onTerminated(BrowserSessionRuntime session, Throwable failure);
}
