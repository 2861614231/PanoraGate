package com.panora.gate.fortress.spi;

/** 审计记录在一次目标操作中的阶段。 */
public enum AuditEventPhase {
    RECORDED,
    ATTEMPT,
    RESULT
}
