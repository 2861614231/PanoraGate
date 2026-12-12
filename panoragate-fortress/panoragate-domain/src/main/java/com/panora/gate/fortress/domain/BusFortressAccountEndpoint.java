package com.panora.gate.fortress.domain;

import lombok.Data;

/** Protocol parameters for one credential at one endpoint. */
@Data
public class BusFortressAccountEndpoint {
    private String accountId;
    private String fortressEndpointId;
    private String paramJson;
    private String paramSchemaVersion;
}
