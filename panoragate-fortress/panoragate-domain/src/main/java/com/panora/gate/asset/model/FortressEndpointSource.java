package com.panora.gate.asset.model;

import lombok.Data;

import java.io.Serializable;

/** 资产组件关联转换成堡垒机连接入口所需的同步契约。 */
@Data
public class FortressEndpointSource implements Serializable {
    private static final long serialVersionUID = 1L;

    private String sourceAssocId;
    private String sourceComponentId;
    private String componentName;
    private String componentType;
    private String protocol;
    private String componentVersion;
    private Integer port;
}
