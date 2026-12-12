package com.panora.gate.fortress.domain;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

/** 堡垒机角色与 HTTP/HTTPS 应用的独立绑定关系。 */
@Data
public class BusFortressRoleApplication {
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long id;

    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long fortressRoleId;

    private String fortressEndpointId;

    private String fortressAssetIpId;
}
