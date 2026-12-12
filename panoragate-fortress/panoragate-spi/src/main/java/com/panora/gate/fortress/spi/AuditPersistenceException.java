package com.panora.gate.fortress.spi;

/** 核心审计记录未能持久化。调用方不得把该异常当作审计成功后继续执行。 */
public class AuditPersistenceException extends RuntimeException {

    public AuditPersistenceException(String message) {
        super(message);
    }

    public AuditPersistenceException(String message, Throwable cause) {
        super(message, cause);
    }
}
