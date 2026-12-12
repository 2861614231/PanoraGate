package com.panora.gate.fortress.net;

import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.haproxy.HAProxyMessage;
import io.netty.handler.codec.haproxy.HAProxyMessageDecoder;
import io.netty.handler.codec.haproxy.HAProxyProtocolVersion;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

/**
 * PROXY protocol（HAProxy 制定）的探测与解析。
 *
 * <p>职责边界：本类只负责「判断客户端发的第一段数据是不是 PROXY 头、切出完整头部」，
 * 并把解析（v1/v2/TLV 的全部边界情况）委托给 Netty 官方 {@link HAProxyMessageDecoder}。
 * 调用方（{@link ProxyProtocolAcceptor}）负责超时控制。
 *
 * <p>v1（文本，nginx {@code proxy_protocol on;} 默认发送）：
 * <pre>
 *   PROXY TCP4 &lt;srcIp&gt; &lt;dstIp&gt; &lt;srcPort&gt; &lt;dstPort&gt;\r\n
 * </pre>
 * v2（二进制，HAProxy {@code send-proxy-v2}）：
 * <pre>
 *   0D 0A 0D 0A 00 0D 0A 51 55 49 54 0A           12 字节固定签名
 *   verCmd | famProto | len(2B BE) | 地址块(+TLVs)
 * </pre>
 */
public final class ProxyProtocolCodec {

    /** PROXY v2 12 字节固定签名 "\r\n\r\n\0\r\nQUIT\n" */
    private static final byte[] V2_SIGNATURE = {
            0x0D, 0x0A, 0x0D, 0x0A, 0x00, 0x0D, 0x0A, 0x51, 0x55, 0x49, 0x54, 0x0A
    };
    /** PROXY v1 行前缀 */
    private static final byte[] V1_PREFIX = {'P', 'R', 'O', 'X', 'Y', ' '};

    /** v1 单行上限（头部 + UNKNOWN 最长 107 字节），超出即视为伪造 */
    private static final int MAX_V1_LINE = 107;
    /** v2 TLV 总长上限：正常 LB 只发 12/36 字节地址块，限制防恶意大块拖死解析 */
    private static final int MAX_V2_LENGTH = 256;

    private ProxyProtocolCodec() {
    }

    /**
     * 探测并解析 PROXY 头。
     *
     * <p>保证：无论命中与否，本方法返回后输入流停留在"业务第一个字节"处——
     * 探测阶段多读的字节已完整回退，业务握手可无缝继续。
     *
     * @param in 探测输入流（由 {@link ProxyProtocolAcceptor} 传入 PushbackInputStream
     *           并负责读超时）
     * @return 解析结果；{@code null} 表示首段数据不是 PROXY 头（直连客户端），
     *         或头部声明 UNKNOWN/LOCAL（无真实来源，按直连同等对待）
     * @throws IOException         读取失败（含对端 EOF）
     * @throws InvalidProxyProtocolException 头部格式非法（应断开连接，而非回退）
     */
    public static ProxyProtocolInfo parse(PushbackInputStream in) throws IOException {
        // 探测前 12 字节：同时覆盖 v2 签名（12B）与 v1 前缀（6B）。
        // 探测字节无论命中与否都会完整回退，命中分支再从零重新解析，避免"探测吞掉行内容"。
        byte[] probe = new byte[12];
        int n = readUpTo(in, probe, probe.length);
        if (n <= 0) {
            return null; // EOF：对端不发数据（等服务器先说话），视为直连
        }
        in.unread(probe, 0, n);

        if (n >= V2_SIGNATURE.length && matches(probe, 0, V2_SIGNATURE)) {
            return parseV2(in);
        }
        if (probe[0] == 'P' && n >= V1_PREFIX.length && matches(probe, 0, V1_PREFIX)) {
            return parseV1(in);
        }
        // 业务首字节（如 Redis "PING"）：已回退，按直连处理
        return null;
    }

    // ------------------------------------------------------------------
    // v1 文本 / v2 二进制：只负责"切出完整头部字节"，解析统一委托 Netty 官方
    // ------------------------------------------------------------------

    /**
     * 探测一段已收到的字节（如 SSHD {@code ServerProxyAcceptor} 回调里的首包），
     * 判定其是否构成完整 PROXY 头，并返回头部字节数。
     *
     * @param  data 已收到的字节（可只是首包的一部分）
     * @return &gt;0 完整 PROXY 头长度（后续业务数据从该偏移开始）；
     *         {@code 0} 数据不足以判定/头部未完整，需等待更多字节后重新探测；
     *         {@code -1} 首字节不属于 PROXY 头（直连客户端）
     * @throws InvalidProxyProtocolException 头部格式非法/畸长（应断开连接）
     */
    public static int headerLength(byte[] data) throws InvalidProxyProtocolException {
        if (data == null || data.length == 0) {
            return 0;
        }
        // ---- v2 二进制签名 ----
        int sigMatch = prefixMatchLength(data, 0, V2_SIGNATURE);
        if (sigMatch == V2_SIGNATURE.length) {
            // 签名完整：需要 4 字节 meta 才能拿到 len
            if (data.length < 16) {
                return 0;
            }
            int length = ((data[14] & 0xFF) << 8) | (data[15] & 0xFF);
            if (length > MAX_V2_LENGTH) {
                throw new InvalidProxyProtocolException("PROXY v2 header too large: " + length);
            }
            int total = 16 + length;
            return data.length >= total ? total : 0;
        }
        if (sigMatch == data.length) {
            return 0; // 已收数据全部是签名前缀：等更多字节
        }
        // ---- v1 文本 "PROXY ..." ----
        if (data[0] == 'P') {
            int v1Match = prefixMatchLength(data, 0, V1_PREFIX);
            if (v1Match == V1_PREFIX.length) {
                int crlf = indexOfCrLf(data, V1_PREFIX.length);
                if (crlf >= 0) {
                    int lineEnd = crlf + 2;
                    if (lineEnd > MAX_V1_LINE) {
                        throw new InvalidProxyProtocolException("PROXY v1 header line too long: " + lineEnd);
                    }
                    return lineEnd;
                }
                if (data.length > MAX_V1_LINE) {
                    throw new InvalidProxyProtocolException("PROXY v1 header line too long");
                }
                return 0; // 行未收完整
            }
            if (v1Match == data.length) {
                return 0; // 已收数据全是 "PROXY " 前缀：等更多字节
            }
        }
        // ---- 业务首字节 ----
        return -1;
    }

    /** 用已切出的完整头部字节解析（v1 行含 \r\n；v2 含签名+meta+地址块）。 */
    public static ProxyProtocolInfo parseHeaderBytes(byte[] headerBytes) throws InvalidProxyProtocolException {
        return decodeWithNetty(headerBytes);
    }

    private static ProxyProtocolInfo parseV1(InputStream in) throws IOException {
        // 逐字节读取行内容直到 "\r\n"（上限 107）。
        // 绝不使用缓冲读行，避免吞掉行后的业务首字节。
        StringBuilder line = new StringBuilder(48);
        int b;
        int count = 0;
        boolean cr = false;
        while ((b = in.read()) != -1) {
            if (++count > MAX_V1_LINE) {
                throw new InvalidProxyProtocolException("PROXY v1 header line too long");
            }
            if (b == '\n') {
                if (!cr) {
                    throw new InvalidProxyProtocolException("PROXY v1 header line missing CR");
                }
                // line 已含 "PROXY " 前缀（逐字节读取自行的起始字节），原样交给官方解析
                return parseHeaderBytes((line + "\r\n").getBytes(StandardCharsets.US_ASCII));
            }
            if (b == '\r') {
                cr = true;
                continue;
            }
            cr = false;
            line.append((char) b);
        }
        throw new EOFException("PROXY v1 header truncated");
    }

    private static ProxyProtocolInfo parseV2(InputStream in) throws IOException {
        byte[] signature = new byte[12];
        readExact(in, signature, "PROXY v2 signature");
        byte[] meta = new byte[4]; // verCmd | famProto | len(2B BE)
        readExact(in, meta, "PROXY v2 metadata");
        int length = ((meta[2] & 0xFF) << 8) | (meta[3] & 0xFF);
        if (length > MAX_V2_LENGTH) {
            throw new InvalidProxyProtocolException("PROXY v2 header too large: " + length);
        }
        byte[] addr = new byte[length];
        readExact(in, addr, "PROXY v2 address block");

        int command = meta[0] & 0x0F;
        if (command == 0x00) {
            return null; // LOCAL：无真实来源，与直连同等对待
        }
        return parseHeaderBytes(concat(signature, meta, addr));
    }

    /**
     * 把完整的 PROXY 头字节交给 Netty 官方 {@link HAProxyMessageDecoder} 解析。
     * 借用 {@link io.netty.channel.embedded.EmbeddedChannel} 跑解码器（每连接仅一次、头 ≤ 数百字节，
     * 开销可忽略），换取 v1/v2/TLV 全部边界由官方实现兜底。
     */
    private static ProxyProtocolInfo decodeWithNetty(byte[] headerBytes) throws InvalidProxyProtocolException {
        EmbeddedChannel channel = new EmbeddedChannel(new HAProxyMessageDecoder());
        try {
            channel.writeInbound(Unpooled.wrappedBuffer(headerBytes));
            HAProxyMessage message = channel.readInbound();
            channel.finish();
            if (message == null || message.sourceAddress() == null) {
                return null; // UNKNOWN / 无地址：无真实来源，与直连同等对待
            }
            ProxyProtocolInfo.Type type;
            try {
                type = message.protocolVersion() == HAProxyProtocolVersion.V1
                        ? ProxyProtocolInfo.Type.V1 : ProxyProtocolInfo.Type.V2;
            } catch (Exception e) {
                type = ProxyProtocolInfo.Type.V2; // 老版本库无 protocolVersion 时的兜底
            }
            return new ProxyProtocolInfo(type,
                    new InetSocketAddress(message.sourceAddress(), message.sourcePort()));
        } catch (Exception e) {
            throw new InvalidProxyProtocolException("Invalid PROXY header: " + e.getMessage(), e);
        } finally {
            channel.close();
        }
    }

    // ------------------------------------------------------------------
    // 小工具
    // ------------------------------------------------------------------

    /** 读取至多 max 字节（SocketTimeoutException 由调用方 SoTimeout 天然触发）。 */
    private static int readUpTo(InputStream in, byte[] dst, int max) throws IOException {
        int off = 0;
        while (off < max) {
            int n = in.read(dst, off, max - off);
            if (n < 0) {
                break;
            }
            off += n;
        }
        return off;
    }

    private static void readExact(InputStream in, byte[] dst, String what) throws IOException {
        int off = 0;
        while (off < dst.length) {
            int n = in.read(dst, off, dst.length - off);
            if (n < 0) {
                throw new EOFException(what + " truncated");
            }
            off += n;
        }
    }

    private static boolean matches(byte[] data, int offset, byte[] pattern) {
        if (data.length - offset < pattern.length) {
            return false;
        }
        for (int i = 0; i < pattern.length; i++) {
            if (data[offset + i] != pattern[i]) {
                return false;
            }
        }
        return true;
    }

    /** 返回 data[offset..) 与 pattern 从头匹配的字节数：0=首字节即不匹配，len=完全匹配。 */
    private static int prefixMatchLength(byte[] data, int offset, byte[] pattern) {
        int max = Math.min(data.length - offset, pattern.length);
        int i = 0;
        while (i < max && data[offset + i] == pattern[i]) {
            i++;
        }
        return i;
    }

    /** 在 data 中从 from 位置开始查找 "\r\n"，返回 '\r' 的下标；未找到返回 -1。 */
    private static int indexOfCrLf(byte[] data, int from) {
        for (int i = from; i < data.length - 1; i++) {
            if (data[i] == '\r' && data[i + 1] == '\n') {
                return i;
            }
        }
        return -1;
    }

    private static byte[] concat(byte[] a, byte[] b, byte[] c) {
        byte[] out = new byte[a.length + b.length + c.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        System.arraycopy(c, 0, out, a.length + b.length, c.length);
        return out;
    }

    /** 头部格式非法：通常意味着对端绕过负载均衡直连并伪造 PROXY 头，应断开。 */
    public static final class InvalidProxyProtocolException extends IOException {
        public InvalidProxyProtocolException(String message) {
            super(message);
        }

        public InvalidProxyProtocolException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}