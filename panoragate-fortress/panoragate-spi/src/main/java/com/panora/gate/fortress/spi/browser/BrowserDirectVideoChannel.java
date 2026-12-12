package com.panora.gate.fortress.spi.browser;

import java.nio.file.Path;
import java.util.Map;

/** libwebrtc 原生采集受控浏览器；Page 不再截图或推送 JPEG。 */
public interface BrowserDirectVideoChannel extends BrowserClientChannel {

    /** 仅供服务端启动 Chromium 使用，不返回客户端。 */
    Map<String, String> getBrowserEnvironment();

    /** 先配置录像再开启采集；null 表示本次会话不录制。 */
    void startMedia(Path recordingFile) throws Exception;

    /** Windows 仅按会话随机标识选择浏览器窗口；Linux 使用会话独立显示。 */
    void selectWindow(String title) throws Exception;

    /** 等待录像封装完成，返回可归档文件；重复调用返回同一结果。 */
    Path finishMedia() throws Exception;
}
