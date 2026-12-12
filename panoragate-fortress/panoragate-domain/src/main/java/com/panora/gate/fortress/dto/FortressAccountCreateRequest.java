package com.panora.gate.fortress.dto;

import lombok.Data;

/**
 * 新建堡垒机托管账号请求。
 *
 * <p>只包含客户端允许提交的写入字段；数据密钥、密文和服务端审计字段不属于请求模型。</p>
 */
@Data
public class FortressAccountCreateRequest {

    /** 堡垒机连接入口 ID。 */
    private String fortressEndpointId;

    /** 来源资产组件关联 ID，仅用于兼容旧调用。 */
    private String assetComponentAssocId;

    /** 托管账号名。 */
    private String account;

    private Boolean shared;

    /** 写入型密码，服务端接收后立即加密。 */
    private String password;

    /** 旧版单值连接参数，兼容历史前端。 */
    private String parameter;

    /** 按协议提交的明文连接参数 JSON，服务端接收后立即加密。 */
    private String paramPlainJson;

    /** 备注。 */
    private String remark;
}
