package com.panora.gate.asset.model;

import lombok.Data;

import java.io.Serializable;

/** 资产主IP/副IP的堡垒机同步契约。 */
@Data
public class FortressAssetIpSource implements Serializable {
    private static final long serialVersionUID = 1L;

    private String sourceIpId;
    private String sourceKey;
    private String ipAddress;
    private String ipType;
}
