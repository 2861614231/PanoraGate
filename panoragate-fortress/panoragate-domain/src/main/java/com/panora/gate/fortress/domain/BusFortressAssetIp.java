package com.panora.gate.fortress.domain;

import com.panora.gate.common.core.domain.BaseEntity;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 堡垒机本地资产IP。 */
@Data
@EqualsAndHashCode(callSuper = true)
public class BusFortressAssetIp extends BaseEntity {
    private static final long serialVersionUID = 1L;

    private String id;
    private String fortressAssetId;
    private String sourceIpId;
    private String sourceKey;
    private String ipAddress;
    private String ipType;
    private String sourceType;
    private String sourceStatus;
    private Boolean enabled;
    private Integer priority;
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private java.util.Date lastSyncTime;

    /** 角色授权页面使用，不参与资产IP表写入。 */
    private Boolean authorized;
}
