package com.panora.gate.fortress.domain;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.panora.gate.common.core.domain.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;
/**
 * 角色所绑定的资产组件 和 资产组件账号关系对象 bus_fortress_role
 *
 * @author wangxz
 * @date 2025-09-08
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class BusFortressRoleCompappAccout extends BaseEntity {
    private static final long serialVersionUID = 1L;

    /** $column.columnComment */
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long id;

    /** 账号 */
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private String accountId;

    /** 角色与资产组件关系id */
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long roleCompappId;

    /**
     * 授权限定的资产IP记录ID（bus_fortress_asset_ip.id）。
     * <p>{@code null} = 该绑定下全部已授权 IP 都能用这个账号（历史数据语义，升级前行为）；
     * 非空 = 只允许在指定的这个 IP 上使用该账号。</p>
     */
    private String fortressAssetIpId;

    /**
     * 场景④ 授权维度：该绑定允许的连接参数范围（JSON，如 {"database":"report"}；空=不限制）。
     * <p>连接时用「本次生效的账号参数」逐项比对，全部满足才放行。</p>
     */
    private String paramScope;
}
