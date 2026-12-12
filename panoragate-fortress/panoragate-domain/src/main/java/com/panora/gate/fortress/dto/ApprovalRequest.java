package com.panora.gate.fortress.dto;

import lombok.Data;

import java.util.Date;

/**
 * 登录审批申请参数（四个登录入口共用：终端连接 / 运维操作 / 云浏览器 / 应用代填）。
 *
 * <p>对应需求：</p>
 * <ul>
 *   <li>{@code accountId} —— 选账号或不选账号。为空 = 目标级（该目标下任意账号可用）；
 *       非空 = 仅该账号可用。账号必须是当前用户在该目标下的已授权托管账号。</li>
 *   <li>{@code usageMode} —— 单次审批 / 时间段审批（{@code ApprovalUsageMode}）。</li>
 *   <li>{@code windowStart}/{@code windowEnd} —— 使用时间段，必填。
 *       同一用户同一目标可多次申请不同时间段，时间段重合不做冲突校验。</li>
 * </ul>
 */
@Data
public class ApprovalRequest {

    /** 指定账号ID（bus_fortress_account.id）；为空 = 不指定账号（目标级） */
    private String accountId;

    /**
     * 是否指定账号（前端单选结果）。
     * <p>为空时按 {@code accountId} 是否非空推断。应用代填入口的登录账号即申请账号，
     * 但用户也可能刻意选择「不指定账号」，故前端可显式传 false 覆盖推断。</p>
     */
    private Boolean accountSpecified;

    /** 指定账号名快照（前端展示/审计用，服务端会以账号表为准回填） */
    private String accountUsername;

    /** 使用方式：once=单次审批 / window=时间段审批 */
    private String usageMode;

    /** 授权窗口起（早于此时间不可使用） */
    private Date windowStart;

    /** 授权窗口止（晚于此时间授权作废） */
    private Date windowEnd;

    /** 是否携带了授权申请参数（前端点了「申请授权」并填了表单） */
    public boolean hasWindow() {
        return windowStart != null && windowEnd != null;
    }

    /**
     * 最终判定是否按「指定账号」处理。
     *
     * @return true = 指定账号（accountId 必非空）；false = 目标级
     */
    public boolean isAccountSpecified() {
        if (Boolean.FALSE.equals(accountSpecified)) {
            return false;
        }
        return accountId != null && !accountId.trim().isEmpty();
    }

    /** 空对象（无审批参数时使用，避免调用方到处判空） */
    public static ApprovalRequest empty() {
        return new ApprovalRequest();
    }
}
