package com.panora.gate.fortress.dto;

import lombok.Data;

/**
 * 堡垒机托管账号展示模型。
 *
 * <p>该模型明确排除 password、secretKey、paramJson、paramPlainJson 和 accountParams，
 * 避免数据库实体被直接序列化到外部响应。</p>
 */
@Data
public class FortressAccountView {

    private String id;
    private String assetComponentAssocId;
    private String fortressEndpointId;
    private String ownerEndpointId;
    private boolean shared;
    private String account;
    private String protocol;
    private String paramSchemaVersion;
    private String paramSummary;
    private boolean passwordConfigured;
    private boolean paramConfigured;
}
