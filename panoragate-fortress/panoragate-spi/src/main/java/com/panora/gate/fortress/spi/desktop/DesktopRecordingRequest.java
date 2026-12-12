package com.panora.gate.fortress.spi.desktop;

/** 创建桌面录像所需的稳定元数据与资源上限。 */
public record DesktopRecordingRequest(
        String sessionId,
        String protocol,
        Long userId,
        int width,
        int height,
        int queueCapacity,
        long maxBytes) {
}
