package com.panora.gate.fortress.domain;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.panora.gate.common.core.domain.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.util.Date;

/**
 * 堡垒机审批工单对象 bus_fortress_approval
 * <p>审批类型（approval_type）：session_approval（登录前审批）/ command_approval（命令审批，预留）等。
 * 状态：0待处理 1已通过 2已拒绝 3已超时 4已撤销 5已审批 6已过期。
 * <p>说明：status=5 原展示为「已消费」，指授权已通过且已被使用（回填了会话日志），
 * 页面统一展示为「已审批」。</p>
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class BusFortressApproval extends BaseEntity {
    private static final long serialVersionUID = 1L;

    /** 工单ID（雪花） */
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long id;

    /** 审批类型: session_approval / command_approval（预留扩展） */
    private String approvalType;

    /** 审批标题摘要 */
    private String title;

    /** 申请人ID */
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long applicantId;

    /** 申请人昵称快照 */
    private String applicantName;

    /** 审核人ID列表（逗号分隔；任一审核人处理即生效） */
    private String auditorIds;

    /** 命中的规则ID（全局规则为空） */
    private String ruleId;

    /** 规则名称快照 */
    private String ruleName;

    /** 规则内容快照（JSON，防规则后续变更影响工单判定） */
    private String ruleContent;

    /** 业务指纹（申请去重键，构造见 ApprovalBizKeys#requestKey：类型|端点|IP|acc:账号|使用方式|窗口起|窗口止）。
     *  含时间段，故「同一目标可同时存在多张不同时间段的工单，时间段重合不做冲突处理」。 */
    private String bizKey;

    /** 业务快照 JSON（登录审批：端点/协议/账号/目标IP等） */
    private String bizSnapshot;

    /** 关联会话日志ID（通过后连接时回填） */
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long sessionLogId;

    /** 状态: 0待处理 1已通过 2已拒绝 3已超时 4已撤销 5已审批（原「已消费」，即授权已使用） 6已过期 */
    private Integer status;

    /** 使用方式: once=单次审批（连一次即消费） / window=时间段审批（窗口内可多次连接）。
     *  为空 = 历史工单，按单次处理。 */
    private String usageMode;

    /** 超时时间（申请时间 + 规则 timeoutMinutes） */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private Date expireTime;

    /** 授权有效期（分钟，规则配置，<720）。<b>仅历史工单（window_start 为空）兜底使用</b>；
     *  新工单以 window_start/window_end 为权威边界。 */
    private Integer validMinutes;

    /** 是否指定账号: 1=指定账号 / 0=不指定（目标级，任意账号可用）；为空按历史工单处理（目标级） */
    private Integer accountSpecified;

    /** 指定账号ID（bus_fortress_account.id；不指定时为空） */
    private String accountId;

    /** 指定账号名快照（展示用） */
    private String accountUsername;

    /** 授权窗口起（申请人填写；早于此时间不可使用）；为空 = 历史工单 */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private Date windowStart;

    /** 授权窗口止（申请人填写；晚于此时间授权作废） */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private Date windowEnd;

    /** 已使用次数（window 模式累加；once 模式连接成功后 status 置 5，此处保持 0/1） */
    private Integer usedCount;

    /** 最近使用时间 */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private Date lastUsedTime;

    /** 处理时间 */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private Date handleTime;

    /** 处理人ID */
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long handlerId;

    /** 处理人昵称快照 */
    private String handlerName;

    /** 处理备注 */
    private String handleRemark;

    /* ================= 业务扩展显示字段（不参与Insert/Update） ================= */
    /** 审核人昵称列表（逗号分隔，查询时联表带出） */
    private String auditorNames;

    /** 目标作用域键（不含时间段，授权门禁匹配用；由 service 查询时回填，不落库） */
    private String scopeKey;

    /* ================= 兼容与判定辅助 ================= */

    /**
     * 是否为「历史工单」：没有授权窗口。
     * <p>历史工单按旧逻辑判定——一次性消费，有效期 = handleTime + validMinutes。</p>
     */
    public boolean isLegacyWindow() {
        return windowStart == null;
    }

    /** 是否「时间段审批」：显式声明 window，或历史工单为空时按单次处理 */
    public boolean isReusableWindow() {
        return "window".equalsIgnoreCase(usageMode);
    }

    /**
     * 授权截止时刻。
     * <ul>
     *   <li>新工单（有窗口）→ windowEnd</li>
     *   <li>历史工单 → handleTime + validMinutes（validMinutes 为空按 30 分钟兜底）</li>
     * </ul>
     *
     * @return 截止时刻；无法计算（无窗口且无处理时间）时返回 null
     */
    public Date effectiveDeadline() {
        if (windowEnd != null) {
            return windowEnd;
        }
        if (handleTime == null) {
            return null;
        }
        int minutes = validMinutes == null || validMinutes < 1 ? DEFAULT_VALID_MINUTES : validMinutes;
        return new Date(handleTime.getTime() + minutes * 60_000L);
    }

    /** 历史工单兜底授权有效期（分钟），与 FortressApprovalServiceImpl.DEFAULT_VALID_MINUTES 保持一致 */
    private static final int DEFAULT_VALID_MINUTES = 30;

    /**
     * 指定时刻是否落在授权窗口内。
     *
     * @param at 判定时刻（null 视为当前时间）
     * @return true 可放行
     */
    public boolean covers(Date at) {
        Date moment = at == null ? new Date() : at;
        if (windowStart != null && moment.before(windowStart)) {
            return false;
        }
        Date deadline = effectiveDeadline();
        return deadline == null || !moment.after(deadline);
    }

    /**
     * 是否使用完毕（不能再复用）。
     * <p>一次性工单连接成功即置 status=5；时间段工单窗口内始终可复用。</p>
     */
    public boolean isConsumed() {
        return status != null && status == 5;
    }

    /**
     * 该工单能否用于指定账号的连接。
     *
     * <p><b>必须与「指定账号」申请一起使用</b>：本方法只做「工单侧」判定——指定账号的工单
     * 仅对该账号生效。至于「连接指定了账号但只拿到了目标级工单」是否放行，属于安全策略，
     * 由 service 层决定（当前实现为放行，以兼容历史工单），参见
     * {@code FortressApprovalServiceImpl#pickUsable}。</p>
     *
     * @param connectAccountId 本次连接的账号ID（可为空：未选账号连接）
     */
    public boolean matchesAccount(String connectAccountId) {
        boolean specified = accountSpecified != null && accountSpecified == 1;
        if (!specified || accountId == null || accountId.isEmpty()) {
            return true;
        }
        return accountId.equals(connectAccountId);
    }
}
