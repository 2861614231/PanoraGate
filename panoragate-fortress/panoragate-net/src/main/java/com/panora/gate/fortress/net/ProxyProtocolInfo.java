package com.panora.gate.fortress.net;

import java.net.InetSocketAddress;

/**
 * PROXY protocol（HAProxy 制定，RFC 兼容）解析结果。
 *
 * <p>当客户端经 Nginx stream / HAProxy 4 层负载均衡接入堡垒机时，负载均衡会把客户端的
 * 真实来源地址放进 PROXY 头一起转发（nginx: {@code proxy_protocol on;}；
 * haproxy: {@code send-proxy-v2}）。堡垒机解析出该头后，才能继续做基于来源 IP 的
 * 一次性凭据校验；否则拿到的一律是负载均衡器的内网地址。
 *
 * @param type           PROXY v1 文本 / PROXY v2 二进制
 * @param sourceAddress  头内声明的真实来源（IP:端口）
 */
public record ProxyProtocolInfo(Type type, InetSocketAddress sourceAddress) {

    public enum Type {
        /** PROXY v1：一行文本 {@code PROXY TCP4 <src> <dst> <sp> <dp>\r\n} */
        V1,
        /** PROXY v2：12 字节签名 + 元数据 + 地址块（含 TLVs）的二进制布局 */
        V2
    }

    public static ProxyProtocolInfo v1(InetSocketAddress source) {
        return new ProxyProtocolInfo(Type.V1, source);
    }

    public static ProxyProtocolInfo v2(InetSocketAddress source) {
        return new ProxyProtocolInfo(Type.V2, source);
    }
}