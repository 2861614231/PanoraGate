package com.panora.gate.fortress.service;

import java.time.LocalDateTime;
import lombok.Data;

@Data
public class FortressAuditEvent {
    private Long id,attemptId;
    private String sessionId,phase,protocol,commandText,replyText,outcome,commandSource,contentType;
    private boolean contentTruncated;
    private long timeOffset;
    private LocalDateTime createdAt;
}
