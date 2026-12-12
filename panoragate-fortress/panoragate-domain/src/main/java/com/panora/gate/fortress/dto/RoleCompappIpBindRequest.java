package com.panora.gate.fortress.dto;

import lombok.Data;

/** 角色绑定“连接入口 × 资产IP”组合的请求。 */
@Data
public class RoleCompappIpBindRequest {
    /** 堡垒机角色ID */
    private Long fortressRoleId;

    /** 堡垒机本地连接入口ID */
    private String fortressEndpointId;

    /** 来源资产组件关联ID（兼容旧参数） */
    private String assetCompappId;

    /** 堡垒机资产IP记录ID */
    private String fortressAssetIpId;
}
