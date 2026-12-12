package com.panora.gate.fortress.spi;

import java.util.Objects;

/** 一条核心审计记录成功持久化后的回执。 */
public record AuditReceipt(long eventId, String logId, String persistedAt, AuditEventPhase phase) {

    public AuditReceipt {
        Objects.requireNonNull(logId, "logId");
        Objects.requireNonNull(persistedAt, "persistedAt");
        Objects.requireNonNull(phase, "phase");
    }
}
