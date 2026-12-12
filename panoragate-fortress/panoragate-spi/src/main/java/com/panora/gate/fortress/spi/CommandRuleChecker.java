package com.panora.gate.fortress.spi;

/**
 * Protocol-facing command policy contract. Implementations must make a decision before target
 * forwarding and must not treat audit-only events as enforcement points.
 */
public interface CommandRuleChecker {

    CommandRuleDecision check(Long userId, String protocol, String command);

    default CommandRuleDecision checkUnconfirmed(Long userId, String protocol) {
        return CommandRuleDecision.errorDeny("无法确认是否存在适用的命令规则");
    }

    /**
     * 执行级熔断判定：只按黑名单裁决（白名单/审批不参与）。
     * 用于远端 DEBUG trap 上报的"实际执行命令"实时裁决——命中即断会话止损。
     * 默认实现等同 check；实现方（core）覆盖为黑名单专用语义。
     */
    default CommandRuleDecision checkExec(Long userId, String protocol, String command) {
        return check(userId, protocol, command);
    }
}
