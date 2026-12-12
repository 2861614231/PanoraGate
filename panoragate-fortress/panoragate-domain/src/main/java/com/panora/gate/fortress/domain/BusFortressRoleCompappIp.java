package com.panora.gate.fortress.domain;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.io.Serializable;
import java.util.Date;

/** 角色连接入口的IP授权。 */
@Data
public class BusFortressRoleCompappIp implements Serializable {
    private static final long serialVersionUID = 1L;

    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long id;
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long roleCompappId;
    private String fortressAssetIpId;
    private String createBy;
    private Date createTime;
}
