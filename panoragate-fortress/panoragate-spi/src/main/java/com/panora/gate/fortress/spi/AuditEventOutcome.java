package com.panora.gate.fortress.spi;

/** 目标操作的审计结果。 */
public enum AuditEventOutcome {
    SUCCEEDED,
    FAILED,
    /** 无法判定：未取得退出码（非 bash、钩子不可用等），不得当成成功。 */
    UNKNOWN
}
