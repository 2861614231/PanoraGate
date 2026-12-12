package com.panora.gate.fortress.domain;

import com.panora.gate.common.core.domain.BaseEntity;
import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.util.List;

/** 堡垒机本地资产。 */
@Data
@EqualsAndHashCode(callSuper = true)
public class BusFortressAsset extends BaseEntity {
    private static final long serialVersionUID = 1L;

    private String id;
    private String sourceAssetId;
    private String assetName;
    private String assetGroupId;
    private String assetGroupName;
    private String systemType;
    private String sourceStatus;
    private Boolean enabled;
    private String lastSyncMessage;
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private java.util.Date lastSyncTime;

    /** 查询用：按堡垒机本地IP模糊过滤，不写入表。 */
    private String assetIp;

    /** 查询用：关键字，按资产名称/资产ID/来源资产ID/IP 包含匹配，不写入表。 */
    private String keyword;

    /** 查询用：协议多选（逗号分隔，如 ssh,http），资产需具备其中之一，不写入表。 */
    private String protocol;

    /** 查询用：资产分组多选（逗号分隔，含子分组），不写入表。 */
    private String assetGroupIds;

    private List<BusFortressAssetIp> ips;
    private List<BusFortressEndpoint> endpoints;
}
