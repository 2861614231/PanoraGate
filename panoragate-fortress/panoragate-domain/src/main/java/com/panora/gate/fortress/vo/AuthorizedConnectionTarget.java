package com.panora.gate.fortress.vo;

import lombok.Data;

/** 已通过角色、连接入口和IP授权校验的本地连接目标。 */
@Data
public class AuthorizedConnectionTarget {
    private String fortressAssetId;
    private String fortressEndpointId;
    private String fortressAssetIpId;
    private String sourceAssocId;
    private String assetName;
    private String assetGroupId;
    private String assetGroupName;
    private String ipAddress;
    private Integer port;
    private String protocol;
    private String componentName;
    private String componentVersion;
    private boolean manualLogin;
    private Boolean loginApprovalRequired;
}
