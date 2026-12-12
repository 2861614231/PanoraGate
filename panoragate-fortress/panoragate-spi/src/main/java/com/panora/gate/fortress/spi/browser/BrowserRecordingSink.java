package com.panora.gate.fortress.spi.browser;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;

/** 浏览器执行层完成录像落盘后，由 core 负责持久化和归档。 */
public interface BrowserRecordingSink {

    void archive(String sessionId, Long userId, Path videoFile,
                 LocalDateTime startTime, List<String> eventLines);
}
