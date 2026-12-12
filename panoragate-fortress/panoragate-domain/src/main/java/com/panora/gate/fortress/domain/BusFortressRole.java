package com.panora.gate.fortress.domain;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.panora.gate.common.core.domain.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.util.List;

/**
 * 堡垒机角色对象 bus_fortress_role
 * 
 * @author wangxz
 * @date 2025-09-08
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class BusFortressRole extends BaseEntity
{
    private static final long serialVersionUID = 1L;

    /** 角色ID */
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long roleId;

    /** 角色名称 */
    private String roleName;

    /** 显示顺序 */
    private Long roleSort;

    /** 角色状态（0正常 1停用） */
    private String status;

    /** 密码登陆规则 */
    private String pasRules;

    /** 允许登录的时间(星期几) */
    private String checkWeek;

    /** 允许登录的时间范围 */
    private String checkTime;

    //用户id
    private List<Long> userIds;
    //资产组件关系id
    private List<String> compappIds;

}
