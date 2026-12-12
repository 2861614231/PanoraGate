package com.panora.gate.asset.model;

import lombok.Data;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 资产服务提供给堡垒机的注册/同步数据。
 * 该对象是跨服务契约，不暴露资产模块的持久化实体。
 */
@Data
public class FortressAssetSource implements Serializable {
    private static final long serialVersionUID = 1L;

    private String assetId;
    private String assetName;
    private String assetGroupId;
    private String assetGroupName;
    private String systemType;
    private List<FortressAssetIpSource> ips = new ArrayList<>();
    private List<FortressEndpointSource> endpoints = new ArrayList<>();
}
