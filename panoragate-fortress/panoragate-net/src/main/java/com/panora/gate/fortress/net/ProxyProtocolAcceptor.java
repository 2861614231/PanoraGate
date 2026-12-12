package com.panora.gate.fortress.net;

import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.io.PushbackInputStream;
import java.net.Socket;

/**
 * PROXY protocol 接入的统一入口。
 *
 * <p>所有"面向负载均衡暴露的监听端口"（SSH/MySQL/PostgreSQL/Redis，未来新增协议同理）
 * 在 accept 到裸 socket 后，先调用 {@link #wrap(Socket)}：内部完成
 * <ol>
 *   <li>设置短读超时（防不带头客户端挂死探测）；</li>
 *   <li>探测并解析 PROXY 头（v1/v2，字节布局解析委托 Netty 官方库）；</li>
 *   <li>解析结果交还 {@link ProxyProtocolSocket}——业务层从此只认
 *       在可信代理网络中使用 {@code proxyProtocolSocket.sourceIp()} 作为来源；</li>
 *   <li>未命中 PROXY 头时按模式决定：optional 放行直连 / required 断开。</li>
 * </ol>
 *
 * <p>调用方选择以下三种模式；本工具不绑定配置中心：
 * <ul>
 *   <li>{@code off}      不解析，恒定直连语义（现状）；</li>
 *   <li>{@code optional} 有 PROXY 头则解析，无头按直连放行（上线过渡期）；</li>
 *   <li>{@code required} 强制要求 PROXY 头，无头直接断开。</li>
 * </ul>
 * <p>PROXY 头本身没有认证能力。所有解析模式都需要调用方限制可信代理的连接来源，
 * 不能单凭 required 模式防止攻击者构造合法头并伪造来源 IP。
 */
@Slf4j
public final class ProxyProtocolAcceptor {

    /** 探测 PROXY 头的读超时：正常 LB 建连即发头，2 秒足够识别"等服务器先说话"的直连客户端。 */
    private static final int PROBE_TIMEOUT_MILLIS = 2000;
    /** 探测多读字节的回退容量 ≥ 探测上限 12 字节。 */
    private static final int PUSHBACK_CAPACITY = 64;

    private final Mode mode;

    public ProxyProtocolAcceptor(Mode mode) {
        this.mode = mode == null ? Mode.OFF : mode;
    }

    /** 当前接入模式（供 SSHD 钩子等需要感知模式的调用方使用）。 */
    public Mode mode() {
        return mode;
    }

    /**
     * 包装裸连接（探测多读的字节已由 {@link ProxyProtocolCodec} 完整回退）。
     *
     * @return 已包装的连接；required 模式且对端未携带合法 PROXY 头时，连接已被关闭并返回 {@code null}
     */
    public ProxyProtocolSocket wrap(Socket raw) throws IOException {
        if (mode == Mode.OFF) {
            return new ProxyProtocolSocket(raw, new PushbackInputStream(raw.getInputStream(), PUSHBACK_CAPACITY), null);
        }

        int originalTimeout = raw.getSoTimeout();
        try {
            raw.setSoTimeout(PROBE_TIMEOUT_MILLIS);
        } catch (IOException ignored) {
            // 个别平台 socket 状态异常时 setSoTimeout 可能失败；继续探测，由读超时兜底
        }

        PushbackInputStream pin = new PushbackInputStream(raw.getInputStream(), PUSHBACK_CAPACITY);
        ProxyProtocolInfo info;
        try {
            info = ProxyProtocolCodec.parse(pin);
        } catch (ProxyProtocolCodec.InvalidProxyProtocolException e) {
            // 头部格式非法：大概率是绕过 LB 直连并伪造头，断开最安全
            log.warn("拒绝 PROXY 头解析失败的对端: remote={}, reason={}",
                    raw.getRemoteSocketAddress(), e.getMessage());
            closeQuietly(raw);
            return null;
        } catch (IOException e) {
            // SocketTimeoutException：对端不说话（等服务器先握手的直连客户端）
            if (mode == Mode.REQUIRED) {
                log.warn("required 模式拒绝未发送 PROXY 头的对端: remote={}", raw.getRemoteSocketAddress());
                closeQuietly(raw);
                return null;
            }
            log.debug("直连探测超时，按直连处理: remote={}", raw.getRemoteSocketAddress());
            info = null;
        }

        if (info == null && mode == Mode.REQUIRED) {
            log.warn("required 模式拒绝无 PROXY 头的对端: remote={}", raw.getRemoteSocketAddress());
            closeQuietly(raw);
            return null;
        }

        try {
            raw.setSoTimeout(originalTimeout);
        } catch (IOException ignored) {
        }
        return new ProxyProtocolSocket(raw, pin, info == null ? null : info.sourceAddress());
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    public enum Mode {
        OFF,
        OPTIONAL,
        REQUIRED
    }
}
