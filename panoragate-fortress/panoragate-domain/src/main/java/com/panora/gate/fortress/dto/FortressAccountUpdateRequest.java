package com.panora.gate.fortress.dto;

import lombok.Data;

/**
 * 修改堡垒机托管账号请求。
 *
 * <p>连接入口和数据密钥由服务端根据账号 ID 加载，客户端不能通过修改请求迁移账号或替换密钥。</p>
 */
@Data
public class FortressAccountUpdateRequest {

    /** 托管账号 ID。 */
    private String id;

    /** Parameter editing context; does not change credential ownership. */
    private String fortressEndpointId;

    private Boolean shared;

    /** 托管账号名。 */
    private String account;

    /** 可选新密码；为空表示保持原密码。 */
    private String password;

    /** 旧版单值连接参数，兼容历史前端。 */
    private String parameter;

    /** 按协议提交的明文连接参数 JSON，服务端接收后立即加密。 */
    private String paramPlainJson;

    /** 备注。 */
    private String remark;
}
