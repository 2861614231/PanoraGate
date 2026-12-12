package com.panora.gate.fortress.vo;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

/**
 * 角色配置页「绑定应用」的账号授权矩阵行：一个 应用绑定（角色 × 入口 × IP） × 托管账号 × 授权状态。
 *
 * <p>应用绑定本身就带 IP 维度（bus_fortress_role_application 含 fortress_asset_ip_id），
 * 所以应用这条线的账号授权天然是按 IP 的。</p>
 *
 * @author monitoring
 */
@Data
public class FortressApplicationAuthVO {

    /** 角色与应用（入口 × IP）的绑定关系 id */
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long roleApplicationId;

    /** 堡垒机本地连接入口 id */
    private String fortressEndpointId;

    /** 资产IP记录 id */
    private String fortressAssetIpId;

    /** 托管账号 id */
    private String accountId;

    /** 托管账号名 */
    private String account;

    /** 该账号是否已授权给这个应用绑定：1=已授权 / 0=未授权 */
    private Integer authorized;
}
