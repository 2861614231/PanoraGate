package com.panora.gate.fortress.spi;

/**
 * 会话录屏契约（spi 层）。
 * 协议模块与 webops（Web 终端/插件执行）通过本接口写入会话录屏帧；
 * 实现由 core 提供（RecordingManager，依赖 mapper/RemoteFileService 持久化进出留 core）。
 */
public interface SessionRecorder {

    boolean startRecording(String sessionId, String protocol, Long userId);

    default boolean startRecording(String sessionId, String protocol, Long userId, int columns, int rows) {
        return startRecording(sessionId, protocol, userId);
    }

    default void recordResize(String sessionId, int columns, int rows) { }

    void recordInput(String sessionId, String data);

    void recordOutput(String sessionId, String data);

    void recordRawInput(String sessionId, byte[] data);

    void recordRawOutput(String sessionId, byte[] data);

    void stopRecording(String sessionId);

    boolean isRecording(String sessionId);

    long getLastFrameDelay(String sessionId);
}
