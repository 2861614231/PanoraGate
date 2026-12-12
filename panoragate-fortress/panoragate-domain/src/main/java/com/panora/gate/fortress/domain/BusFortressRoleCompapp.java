package com.panora.gate.fortress.domain;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.panora.gate.common.core.domain.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 堡垒机角色和资产组件/资产应用关系对象 bus_fortress_role_compapp
 * 
 * @author wangxz
 * @date 2025-09-08
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class BusFortressRoleCompapp extends BaseEntity
{
    private static final long serialVersionUID = 1L;

    /** $column.columnComment */
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long id;

    /** 角色id */
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long fortressRoleId;

    /** 资产与（组件/应用 ）关联id */
    private String assetCompappId;

    /** 堡垒机本地连接入口ID。 */
    private String fortressEndpointId;

    /** IP授权范围：ALL/SELECTED。 */
    private String ipScope;

    public BusFortressRoleCompapp(Long id,  Long fortressRoleId, String assetCompappId) {
        this.id = id;
        this.assetCompappId = assetCompappId;
        this.fortressRoleId = fortressRoleId;
    }

    public BusFortressRoleCompapp() {
    }
}
