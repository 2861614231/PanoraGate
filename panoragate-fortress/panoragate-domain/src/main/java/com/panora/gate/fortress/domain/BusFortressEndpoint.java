package com.panora.gate.fortress.domain;

import com.panora.gate.common.core.domain.BaseEntity;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.util.List;

/** 堡垒机本地连接入口。 */
@Data
@EqualsAndHashCode(callSuper = true)
public class BusFortressEndpoint extends BaseEntity {
    private static final long serialVersionUID = 1L;

    private String id;
    private String fortressAssetId;
    private String sourceAssocId;
    private String sourceComponentId;
    private String componentName;
    private String protocol;
    private String componentVersion;
    private Integer sourcePort;
    private Integer overridePort;
    private String defaultIpId;
    private String sourceStatus;
    private Boolean enabled;
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private java.util.Date lastSyncTime;

    private String assetName;
    private String assetGroupId;
    private String assetGroupName;
    private String defaultIp;

    /** 该入口下已配置的账号（展示用，不落库） */
    private List<BusFortressAccount> accounts;

    /** 该入口已配置的应用代理数量（展示用，不落库） */
    private Integer appCount;

    public Integer getEffectivePort() {
        return sourcePort;
    }
}
