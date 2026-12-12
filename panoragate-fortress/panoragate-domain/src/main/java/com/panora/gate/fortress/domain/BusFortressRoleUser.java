package com.panora.gate.fortress.domain;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.panora.gate.common.core.domain.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 堡垒机角色与用户关联对象 bus_fortress_role_user
 * 
 * @author wangxz
 * @date 2025-09-08
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class BusFortressRoleUser extends BaseEntity
{
    private static final long serialVersionUID = 1L;

    /** $column.columnComment */
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long id;

    /** 堡垒机角色id */
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long fortressRoleId;

    /** 用户id */
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long userId;

    public BusFortressRoleUser(Long id, Long fortressRoleId, Long userId) {
        this.id = id;
        this.fortressRoleId = fortressRoleId;
        this.userId = userId;
    }

    public BusFortressRoleUser() {
    }
}
