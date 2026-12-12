package com.panora.gate.fortress.spi;

/**
 * Command policy result returned to protocol adapters before a request is sent to its target.
 * 四态：ALLOW 放行 / DENY 阻断 / REQUIRE_APPROVAL 需审批 / ERROR_DENY 策略异常时拒绝。
 */
public final class CommandRuleDecision {

    public enum Outcome {
        ALLOW,
        DENY,
        REQUIRE_APPROVAL,
        ERROR_DENY
    }

    private static final CommandRuleDecision ALLOW =
            new CommandRuleDecision(Outcome.ALLOW, null, null, null);

    private final Outcome outcome;
    private final String message;
    private final String ruleName;
    private final String ruleContent;

    private CommandRuleDecision(Outcome outcome, String message, String ruleName,
                                String ruleContent) {
        this.outcome = outcome;
        this.message = message;
        this.ruleName = ruleName;
        this.ruleContent = ruleContent;
    }

    public static CommandRuleDecision allow() {
        return ALLOW;
    }

    public static CommandRuleDecision deny(String message, String ruleName) {
        return new CommandRuleDecision(Outcome.DENY, message, ruleName, null);
    }

    /** 命中命令审批规则：挂起命令，携带规则内容快照供创建审批工单（审核人/超时等） */
    public static CommandRuleDecision approvalRequired(String message, String ruleName, String ruleContent) {
        return new CommandRuleDecision(Outcome.REQUIRE_APPROVAL, message, ruleName, ruleContent);
    }

    /** 策略上下文缺失、配置损坏或规则服务异常时拒绝，不把异常等同于无规则。 */
    public static CommandRuleDecision errorDeny(String message) {
        return new CommandRuleDecision(Outcome.ERROR_DENY, message, null, null);
    }

    public boolean isAllowed() {
        return outcome == Outcome.ALLOW;
    }

    /** 是否命中命令审批规则（挂起等待审批） */
    public boolean isApprovalRequired() {
        return outcome == Outcome.REQUIRE_APPROVAL;
    }

    public boolean isErrorDeny() {
        return outcome == Outcome.ERROR_DENY;
    }

    public Outcome getOutcome() {
        return outcome;
    }

    public String getMessage() {
        return message;
    }

    public String getRuleName() {
        return ruleName;
    }

    /** 命中的规则内容快照（JSON：auditorIds/timeoutMinutes/validMinutes 等） */
    public String getRuleContent() {
        return ruleContent;
    }
}
