package com.panora.gate.fortress.spi;

import com.panora.gate.fortress.domain.BusFortressAssetIp;
import com.panora.gate.fortress.vo.AuthorizedConnectionTarget;

import java.util.List;

/**
 * 连接目标解析契约（spi 层）。
 * 协议模块（fortress-protocol-*）通过本接口把"用户请求的连接（资产/端点/IP）"
 * 解析为已授权的连接目标（目标地址 + 托管凭据），实现由 core 提供。
 */
public interface ConnectionTargetResolver {

    /**
     * 解析单条连接目标；无授权/不存在时抛异常（ServiceException）。
     */
    AuthorizedConnectionTarget resolve(Long userId, String endpointReference, String assetIpId);

    /**
     * 用户在某端点（协议族）下可用的资产 IP 列表。
     */
    List<BusFortressAssetIp> listAuthorizedIps(Long userId, String endpointReference);

    /**
     * 用户所有已授权的连接目标（连接页展示）。
     */
    List<AuthorizedConnectionTarget> listAuthorizedEndpoints(Long userId);
}