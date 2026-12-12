package com.panora.gate.fortress.vo;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

/**
 * 角色配置页「账号授权」矩阵行：一个 绑定（角色×入口） × 托管账号 × 授权行 的扁平投影。
 *
 * <p>账号挂在组件入口上（一个入口的账号供该入口所有 IP 使用），是否授权则按 IP 细化：
 * {@code fortressAssetIpId} 为空表示该账号在该绑定下「不限 IP」（历史数据语义）。</p>
 *
 * @author monitoring
 */
@Data
public class FortressAccountAuthVO {

    /** 角色与连接入口的绑定关系 id */
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long roleCompappId;

    /** 堡垒机本地连接入口 id */
    private String fortressEndpointId;

    /** 托管账号 id */
    private String accountId;

    /** 托管账号名 */
    private String account;

    /** 入口协议（展示用） */
    private String protocol;

    /** 授权行 id；为空表示该账号在该绑定下尚无任何授权 */
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long authId;

    /** 授权限定的资产IP记录 id；为空表示不限 IP（该绑定下全部已授权 IP 都可用） */
    private String fortressAssetIpId;

    /** 该授权行的连接参数范围（JSON，空=不限制） */
    private String paramScope;
}
