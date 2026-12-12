package com.panora.gate.fortress.model;

import lombok.Data;

/** A grant covers one role, endpoint and account, with optional legacy IP scope. */
@Data
public class ResourceGrant {
    private Long id;
    private Long roleId;
    private String endpointId;
    private String assetIpId;
    private Boolean sharedIps;
    private String accountId;
    private String fortressAssetId;
    private String assetName;
    private String assetGroupId;
    private String assetGroupName;
    private String ipAddress;
    private String protocol;
    private String account;
    private boolean clipboardUpload, clipboardDownload, rdpDrive;
    private String sftpRoot, sftpActions, sftpExclusions;
}
