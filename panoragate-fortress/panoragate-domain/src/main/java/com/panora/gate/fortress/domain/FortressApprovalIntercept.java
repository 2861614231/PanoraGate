package com.panora.gate.fortress.domain;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.util.Date;

/**
 * 登录前审批拦截结果。
 * <ul>
 *   <li>null = 无审批规则，直接放行</li>
 *   <li>{@code resumed=true} = 命中已通过未消费的工单，自动放行（连接成功后应调用消费）</li>
 *   <li>其余 = 需拦截，前端展示 message 并轮询工单状态</li>
 * </ul>
 */
@Data
public class FortressApprovalIntercept {

    /** 工单ID */
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long approvalId;

    /** 是否命中已通过未消费的工单（自动放行） */
    private boolean resumed;

    /** 超时时间（待审批工单） */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private Date expireTime;

    /** 审批通过后授权有效期（分钟，<720）；仅历史工单兜底展示用 */
    private Integer validMinutes;

    /** 使用方式: once=单次审批 / window=时间段审批（前端展示与按钮文案用） */
    private String usageMode;

    /** 授权窗口起（申请人填写；早于此时间不可使用） */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private Date windowStart;

    /** 授权窗口止（晚于此时间授权作废） */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private Date windowEnd;

    /** 是否指定账号（前端提示「仅 xx 账号可用」） */
    private Boolean accountSpecified;

    /** 指定账号名快照 */
    private String accountUsername;

    /** 提示消息 */
    private String message;

    public FortressApprovalIntercept() {
    }

    public FortressApprovalIntercept(Long approvalId, boolean resumed, Date expireTime,
                                     Integer validMinutes, String message) {
        this.approvalId = approvalId;
        this.resumed = resumed;
        this.expireTime = expireTime;
        this.validMinutes = validMinutes;
        this.message = message;
    }

    /** 带窗口信息的构造（登录审批新流程） */
    public FortressApprovalIntercept(Long approvalId, boolean resumed, Date expireTime,
                                     Integer validMinutes, String usageMode,
                                     Date windowStart, Date windowEnd,
                                     Boolean accountSpecified, String accountUsername,
                                     String message) {
        this(approvalId, resumed, expireTime, validMinutes, message);
        this.usageMode = usageMode;
        this.windowStart = windowStart;
        this.windowEnd = windowEnd;
        this.accountSpecified = accountSpecified;
        this.accountUsername = accountUsername;
    }

    /**
     * 由工单构建放行/拦截结果（窗口、使用方式、账号信息一次带全）。
     *
     * @param approvalId 工单ID
     * @param resumed    true=命中已通过工单自动放行；false=需拦截等待
     * @param expireTime 待审批工单的审批超时时刻（resumed 时可为空）
     * @param message    提示消息
     */
    public static FortressApprovalIntercept of(BusFortressApproval approval,
                                               boolean resumed, Date expireTime, String message) {
        return new FortressApprovalIntercept(
                approval.getId(), resumed, expireTime, approval.getValidMinutes(),
                approval.getUsageMode(), approval.getWindowStart(), approval.getWindowEnd(),
                approval.getAccountSpecified() != null && approval.getAccountSpecified() == 1,
                approval.getAccountUsername(), message);
    }
}
