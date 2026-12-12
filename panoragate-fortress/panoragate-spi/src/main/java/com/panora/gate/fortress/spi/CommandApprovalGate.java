package com.panora.gate.fortress.spi;

/**
 * 命令审批门禁契约（spi 层，供 SSH 等协议模块在"命中命令审批规则"时挂起命令）。
 * 实现由 core 提供（复用 bus_fortress_approval 工单，approval_type=command_approval）。
 */
public interface CommandApprovalGate {

    /** 工单状态（与 core 工单状态机对齐） */
    int STATUS_PENDING = 0;
    int STATUS_APPROVED = 1;
    int STATUS_REJECTED = 2;
    int STATUS_EXPIRED = 3;

    /**
     * 拦截并创建/复用的命令审批工单。
     *
     * @param userId       申请人（会话用户）
     * @param applicantName 申请人昵称快照（可空）
     * @param sessionId    会话ID
     * @param protocol     协议
     * @param command      被挂起的命令原文
     * @param ruleName     命中的规则名
     * @param ruleContent  命中的规则内容快照（JSON：auditorIds/timeoutMinutes/validMinutes）
     * @return 工单结果（approvalId 为空表示无审核人配置等异常，调用方按阻断处理）
     */
    CommandApprovalResult intercept(Long userId, String applicantName, String sessionId,
                                    String protocol, String command,
                                    String ruleName, String ruleContent);

    /** 轮询工单状态（0 待处理 / 1 已通过 / 2 已拒绝 / 3 已超时） */
    int pollStatus(Long approvalId);

    /** 命令审批工单结果 */
    final class CommandApprovalResult {
        private final Long approvalId;
        private final java.util.Date expireTime;
        private final String message;

        public CommandApprovalResult(Long approvalId, java.util.Date expireTime, String message) {
            this.approvalId = approvalId;
            this.expireTime = expireTime;
            this.message = message;
        }

        public Long getApprovalId() {
            return approvalId;
        }

        public java.util.Date getExpireTime() {
            return expireTime;
        }

        public String getMessage() {
            return message;
        }
    }
}
