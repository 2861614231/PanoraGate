package com.panora.gate.fortress.vo;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.panora.gate.common.core.domain.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 应用对象 bus_asset_application
 * 
 * @author ruoyi
 * @date 2025-04-01
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class BusAssetCompAppVO extends BaseEntity
{
    private static final long serialVersionUID = 1L;

    /** id */
    private String id;

    /** 堡垒机本地资产ID */
    private String fortressAssetId;

    /** 来源资产组件关联ID，仅用于同步兼容 */
    private String sourceAssocId;

    /** 堡垒机角色和资产组件/资产应用关系表Id */
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long roleCompappId;
    /** 资产id */
    private String assetId;

    /** 应用名称 */
    private String componentId;

//    /** 版本 */
//    private String appComType;

    /** 应用组件名称 */
    private String componentName;

    /** 堡垒机连接插件协议 */
    private String protocol;


    /*版本*/
    private String version;

    /** 协议 */
    private String port;

    /*堡垒机角色和资产组件/资产应用关系Id*/
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long roleId;
    /** 资产分组id */
    private String assetGroupId;
    private String assetGroupName;
    /** 资产分组父级id */
    private String ancestors;
    /** 资产ip */
    private String assetIp;
    /** 资产名 */
    private String assetName;

    /** 来源状态：ACTIVE/MISSING/CHANGED/SYNC_ERROR */
    private String sourceStatus;

    /** 堡垒机本地启用状态 */
    private Boolean enabled;

    /** 组合绑定：堡垒机资产IP记录ID */
    private String assetIpId;

    /** 组合绑定：IP类型 PRIMARY/SECONDARY */
    private String ipType;

    /** 组合绑定：IP来源状态 */
    private String ipSourceStatus;

    /** 组合绑定：IP启用状态 */
    private Boolean ipEnabled;

    /** 组合绑定：角色-入口-IP明细ID */
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long roleCompappIpId;

    /** IP授权范围：ALL/SELECTED */
    private String ipScope;

    /** 绑定状态快速筛选：bound=已绑定 / unbound=未绑定 / 空=全部 */
    private String bindState;

//    //资产
//    private Asset  asset;
//
//    //组件
//    private BusAssetComponent component;
//
//    //堡垒机账号
//    private List<BusFortressAccount>  fortressAccount;

}
