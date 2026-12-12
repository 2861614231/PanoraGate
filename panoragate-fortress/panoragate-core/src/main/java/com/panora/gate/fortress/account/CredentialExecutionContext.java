package com.panora.gate.fortress.account;

import java.time.Instant;

/**
 * 服务端签发的凭据执行上下文。
 *
 * <p>构造器和内部校验字段不对 account 包之外开放，调用方只能通过
 * {@link ManagedCredentialService} 获取短时、单次使用的上下文。</p>
 */
@tools.jackson.databind.annotation.JsonSerialize(using=SecretSerializationDenied.class)
public final class CredentialExecutionContext {

    private final String executionId;
    private final Long userId;
    private final String endpointId;
    private final String assetIpId;
    private final String protocol;
    private final String applicationConfigId;
    private final String executionNodeId;
    private final Instant issuedAt;
    private final Instant expiresAt;

    CredentialExecutionContext(String executionId, Long userId, String endpointId,
                               String assetIpId, String protocol, String applicationConfigId,
                               String executionNodeId, Instant issuedAt, Instant expiresAt) {
        this.executionId = executionId;
        this.userId = userId;
        this.endpointId = endpointId;
        this.assetIpId = assetIpId;
        this.protocol = protocol;
        this.applicationConfigId = applicationConfigId;
        this.executionNodeId = executionNodeId;
        this.issuedAt = issuedAt;
        this.expiresAt = expiresAt;
    }

    String executionId() {
        return executionId;
    }

    Long userId() {
        return userId;
    }

    String endpointId() {
        return endpointId;
    }

    String assetIpId() {
        return assetIpId;
    }

    String protocol() {
        return protocol;
    }

    String applicationConfigId() {
        return applicationConfigId;
    }

    String executionNodeId() {
        return executionNodeId;
    }

    Instant issuedAt() {
        return issuedAt;
    }

    Instant expiresAt() {
        return expiresAt;
    }

    @Override
    public String toString() {
        return "CredentialExecutionContext[redacted]";
    }
}
