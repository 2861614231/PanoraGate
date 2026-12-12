package com.panora.gate.fortress.domain;

import lombok.Data;

import java.io.Serializable;
import java.util.Date;

/**
 * 堡垒机角色-规则组绑定对象 bus_fortress_role_rule_group
 */
@Data
public class BusFortressRoleRuleGroup implements Serializable {
    private static final long serialVersionUID = 1L;

    /** 主键（雪花） */
    private Long id;

    /** 堡垒机角色ID */
    private Long roleId;

    /** 规则组ID */
    private String groupId;

    /** 优先级（同类型多组时高者先判定） */
    private Integer priority;

    /** 创建者 */
    private String createBy;

    /** 创建时间 */
    private Date createTime;

    /** 规则组名称（查询带出） */
    private String groupName;

    /** 规则组状态: 0启用 1停用（查询带出） */
    private String groupStatus;

    /** 规则组类型（查询带出） */
    private String groupType;

    /** 组内规则数量（查询带出） */
    private Integer ruleCount;

    /** 组内规则名称（查询带出，聚合） */
    private String ruleNames;
}