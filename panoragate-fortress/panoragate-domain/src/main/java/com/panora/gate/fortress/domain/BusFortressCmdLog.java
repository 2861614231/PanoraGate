package com.panora.gate.fortress.domain;

import tools.jackson.databind.annotation.JsonSerialize;
import tools.jackson.databind.ser.std.ToStringSerializer;
import com.panora.gate.common.core.domain.BaseEntity;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Data               // 生成 getter/setter/toString/equals/hashCode
@Builder         // 生成 builder()
@NoArgsConstructor  // 生成无参构造（MyBatis 反射需要）
@AllArgsConstructor // 生成全参构造
public class BusFortressCmdLog {
    private String logId;       // UUID
    private String sessionId;   // 会话ID
    private Long userId;        // 用户ID
    private String protocol;    // 协议
    @JsonSerialize(using = ToStringSerializer.class)
    private Long commandId;   //命令id
    private String cmd;         // 此时发送的指令
    private String reply;       // 系统的回复 (新增)
    /** Audit state is separate from terminal output. */
    private String auditPhase;
    private String auditOutcome;
    private String commandSource;
    private String contentType;
    private Boolean contentTruncated;
    @JsonSerialize(using = ToStringSerializer.class)
    private Long eventSequence;
    private String createTime;
    private Long timeOffset;

    /** 多类型过滤（protocol IN 查询，如 SSH 命令记录：SSH-CLI/SSH-CLI-BLOCKED/SSH-EXEC-BLOCKED/SSH-TRAP-LOST） */
    private List<String> protocolList;

    /** 排除指定类型（protocol NOT IN 查询，如通用详情中排除独立展示的剪贴板事件） */
    private List<String> protocolExcludeList;

    // 若使用 ruoyi 框架的 BaseEntity 风格查询，可继承 BaseEntity 或手动加 params
    private Map<String, Object> params;
}
