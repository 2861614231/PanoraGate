package com.panora.gate.fortress.spi;

/**
 * 协议审计契约（spi 层）。
 * 协议模块（panoragate-protocol-*）把命令/输出审计事件交给 core 实现，
 * 由 core 负责持久化审计事件；当前发行使用 MySQL，连续输出写入独立录像文件。
 */
public interface ProtocolAuditSink {

    AuditReceipt auditCommand(Long userId, String sessionId, String protocol, String command, String reply);

    AuditReceipt auditCommand(Long userId, String sessionId, String protocol, String command, String reply, Long commandId);

    AuditReceipt auditCommandWithOffset(Long userId, String sessionId, String protocol, String command, String reply, Long timeOffset);

    AuditReceipt auditCommandWithOffset(Long userId, String sessionId, String protocol, String command, String reply,
                                        Long timeOffset, Long commandId);

    /** 在可拦截的命令或高风险操作发送给目标前持久化尝试事件。 */
    AuditReceipt auditAttempt(Long userId, String sessionId, String protocol, String command);

    AuditReceipt auditAttemptWithOffset(Long userId, String sessionId, String protocol, String command,
                                        Long timeOffset);

    /** 使用尝试事件回执中的 eventId 持久化目标执行结果。 */
    AuditReceipt auditResult(long eventId, Long userId, String sessionId, String protocol, String command,
                             AuditEventOutcome outcome, String reply);

    AuditReceipt auditResultWithOffset(long eventId, Long userId, String sessionId, String protocol,
                                       String command, AuditEventOutcome outcome, String reply, Long timeOffset);

    default AuditReceipt auditAttemptWithOffset(Long userId, String sessionId, String protocol, String command,
                                                Long timeOffset, AuditMetadata metadata) {
        return auditAttemptWithOffset(userId, sessionId, protocol, command, timeOffset);
    }

    default AuditReceipt auditCommandWithOffset(Long userId, String sessionId, String protocol, String command,
                                                String reply, Long timeOffset, Long commandId, AuditMetadata metadata) {
        return auditCommandWithOffset(userId, sessionId, protocol, command, reply, timeOffset, commandId);
    }

    default AuditReceipt auditResultWithOffset(long eventId, Long userId, String sessionId, String protocol,
                                               String command, AuditEventOutcome outcome, String reply,
                                               Long timeOffset, AuditMetadata metadata) {
        return auditResultWithOffset(eventId, userId, sessionId, protocol, command, outcome, reply, timeOffset);
    }

    /** 连续输出按流写入录像，不参与离散命令的尝试/结果回执。 */
    void auditOutput(String sessionId, String output);
}
