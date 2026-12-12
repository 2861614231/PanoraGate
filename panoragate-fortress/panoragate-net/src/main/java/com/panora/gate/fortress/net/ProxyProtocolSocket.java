package com.panora.gate.fortress.net;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketAddress;

/**
 * 已消费 PROXY 头的连接包装。
 *
 * <p>非 PROXY 直连时：{@code sourceAddress()} 返回 {@code null}，行为等同普通 Socket；
 * 经负载均衡（nginx {@code proxy_protocol on;} / HAProxy {@code send-proxy-v2}）接入时：
 * {@code sourceAddress()} 返回头内声明的客户端真实来源，用于堡垒机凭据的来源 IP 校验。
 *
 * <p>{@link #getRemoteSocketAddress()} 仍返回对端（负载均衡器）地址，仅审计用途；
 * 业务层判断"谁在连"一律使用 {@link #sourceAddress()}。
 */
public final class ProxyProtocolSocket extends Socket {

    private final Socket delegate;
    private final PushbackInputStream filteredIn;
    private final InetSocketAddress sourceAddress;

    ProxyProtocolSocket(Socket delegate, PushbackInputStream filteredIn,
                        InetSocketAddress sourceAddress) {
        this.delegate = delegate;
        this.filteredIn = filteredIn;
        this.sourceAddress = sourceAddress;
    }

    /** 是否为经负载均衡接入且携带 PROXY 头（true 时 {@link #sourceAddress()} 非空）。 */
    public boolean isProxied() {
        return sourceAddress != null;
    }

    /** 客户端真实来源（PROXY 头内声明）；直连时返回 {@code null}。 */
    public InetSocketAddress sourceAddress() {
        return sourceAddress;
    }

    /**
     * 客户端真实来源 IP 文本：直连时退回 socket 远端地址。
     * 业务层（凭据校验、会话日志）应统一使用本方法，而不是直接读 socket。
     */
    public String sourceIp() {
        if (sourceAddress != null) {
            return sourceAddress.getAddress() == null
                    ? sourceAddress.getHostString()
                    : sourceAddress.getAddress().getHostAddress();
        }
        SocketAddress remote = delegate.getRemoteSocketAddress();
        if (remote instanceof InetSocketAddress inet) {
            return inet.getAddress() == null ? inet.getHostString() : inet.getAddress().getHostAddress();
        }
        return remote == null ? "" : remote.toString();
    }

    // ------------------------------------------------------------------
    // 转发给底层 delegate；输入流必须是"头已消费"的 filteredIn
    // ------------------------------------------------------------------

    @Override
    public InputStream getInputStream() {
        return filteredIn;
    }

    @Override
    public OutputStream getOutputStream() throws IOException {
        return delegate.getOutputStream();
    }

    @Override
    public void close() throws IOException {
        delegate.close();
    }

    @Override
    public boolean isClosed() {
        return delegate.isClosed();
    }

    @Override
    public boolean isConnected() {
        return delegate.isConnected();
    }

    @Override
    public boolean isInputShutdown() {
        return delegate.isInputShutdown();
    }

    @Override
    public boolean isOutputShutdown() {
        return delegate.isOutputShutdown();
    }

    @Override
    public void shutdownInput() throws IOException {
        delegate.shutdownInput();
    }

    @Override
    public void shutdownOutput() throws IOException {
        delegate.shutdownOutput();
    }

    @Override
    public SocketAddress getRemoteSocketAddress() {
        return delegate.getRemoteSocketAddress();
    }

    @Override
    public SocketAddress getLocalSocketAddress() {
        return delegate.getLocalSocketAddress();
    }

    @Override
    public int getPort() {
        return delegate.getPort();
    }

    @Override
    public int getLocalPort() {
        return delegate.getLocalPort();
    }

    @Override
    public void setSoTimeout(int timeout) throws java.net.SocketException {
        delegate.setSoTimeout(timeout);
    }

    @Override
    public int getSoTimeout() throws java.net.SocketException {
        return delegate.getSoTimeout();
    }
}