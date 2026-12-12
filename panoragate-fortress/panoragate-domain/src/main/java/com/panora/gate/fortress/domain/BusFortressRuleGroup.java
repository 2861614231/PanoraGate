package com.panora.gate.fortress.domain;

import com.panora.gate.common.core.domain.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.util.List;

/**
 * 堡垒机规则组对象 bus_fortress_rule_group（跨类型策略包，绑定单位）
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class BusFortressRuleGroup extends BaseEntity {
    private static final long serialVersionUID = 1L;

    /** 规则组ID（UUID） */
    private String groupId;

    /** 规则组名称 */
    private String groupName;

    /** 规则类型（组内规则必须同类型，RuleType 枚举 code） */
    private String ruleType;

    /** 状态: 0启用 1停用 */
    private String status;

    /** 显示排序 */
    private Integer sort;

    /** 组内规则数量（列表查询带出） */
    private Integer ruleCount;

    /** 组内规则名称（列表查询带出，前 3 条聚合） */
    private String ruleNames;

    /** 组内规则ID列表（新增/编辑时使用；查询组详情时回显） */
    private List<String> ruleIds;

    /** 组内规则列表（查询组详情带出，含名称/类型/状态） */
    private List<BusFortressRule> rules;
}