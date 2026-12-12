package com.panora.gate.fortress.domain;

import com.panora.gate.common.core.domain.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 堡垒机规则定义对象 bus_fortress_rule
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class BusFortressRule extends BaseEntity {
    private static final long serialVersionUID = 1L;

    /** 规则ID（UUID） */
    private String ruleId;

    /** 规则名称 */
    private String ruleName;

    /** 规则类型（RuleType 枚举 code） */
    private String ruleType;

    /** 规则内容（按类型结构化 JSON，入库前经 RuleContentValidator 校验） */
    private String ruleContent;

    /** 状态: 0启用 1停用 */
    private String status;

    /** 显示排序 */
    private Integer sort;

    /** 所属规则组ID（规则从属组，一对一归属） */
    private String groupId;
}