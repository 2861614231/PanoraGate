package com.panora.gate.fortress.net;
// 临时验证程序：验证 com.panora.gate.fortress.net 的 PROXY protocol 探测/解析/回退/模式行为。
// 用法: java -cp <编译输出>;netty-buffer.jar Verify
// 本文件不进入源码树。
import com.panora.gate.fortress.net.ProxyProtocolAcceptor;
import com.panora.gate.fortress.net.ProxyProtocolCodec;
import com.panora.gate.fortress.net.ProxyProtocolInfo;
import com.panora.gate.fortress.net.ProxyProtocolSocket;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PushbackInputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

class ProxyProtocolMigrationTest {

    private static int passed = 0;
    private static int failed = 0;

    @org.junit.jupiter.api.Test
    void verifiesProtocolModesAndWireCompatibility() throws Exception {
        System.out.println("== 1. v1 TCP4 ==");
        v1Tcp4();
        System.out.println("== 2. v1 TCP6 ==");
        v1Tcp6();
        System.out.println("== 3. v2 INET ==");
        v2Inet();
        System.out.println("== 4. v2 INET6 ==");
        v2Inet6();
        System.out.println("== 5. 直连业务字节(PING) ==");
        directRedisPing();
        System.out.println("== 6. 直连 0x0D 开头业务字节 ==");
        directCrLfLike();
        System.out.println("== 7. EOF 空流 ==");
        eofStream();
        System.out.println("== 8. v1 UNKNOWN ==");
        unknownV1();
        System.out.println("== 9. v2 LOCAL ==");
        localV2();
        System.out.println("== 10. 畸形 v1 ==");
        malformedV1();
        System.out.println("== 11. v2 超长 ==");
        oversizedV2();
        System.out.println("== 12. 端到端 OPTIONAL + v1 头 ==");
        endToEndOptional();
        System.out.println("== 13. 端到端 REQUIRED 拒直连 ==");
        endToEndRequired();
        System.out.println("== 14. headerLength 分段 v1（SSH 钩子语义）==");
        headerLengthV1Segmented();
        System.out.println("== 15. headerLength 直连判定 ==");
        headerLengthDirect();
        System.out.println("== 16. headerLength 分段 v2 ==");
        headerLengthV2Segmented();
        System.out.println("== 17. headerLength 超长 v1 拒绝 ==");
        headerLengthOversizedV1();

        System.out.println("\n================== 结果: PASS=" + passed + " FAIL=" + failed + " ==================");
        if (failed > 0) {
            throw new AssertionError("PROXY protocol migration regressions: " + failed);
        }
    }

    // ---------- 用例 ----------

    static void v1Tcp4() throws Exception {
        String head = "PROXY TCP4 1.2.3.4 5.6.7.8 1111 2222\r\n";
        byte[] business = "BZ".getBytes(StandardCharsets.UTF_8);
        PushbackInputStream in = pin(head + "BZ");
        ProxyProtocolInfo info = ProxyProtocolCodec.parse(in);
        check("返回非空", info != null);
        check("类型 V1", info != null && info.type() == ProxyProtocolInfo.Type.V1);
        check("来源 1.2.3.4:1111", info != null && info.sourceAddress().equals(new InetSocketAddress("1.2.3.4", 1111)));
        byte[] rest = readAll(in);
        check("业务字节无损", new String(rest, StandardCharsets.UTF_8).equals("BZ"));
    }

    static void v1Tcp6() throws Exception {
        String head = "PROXY TCP6 2001:db8::1 2001:db8::2 3333 4444\r\n";
        PushbackInputStream in = pin(head);
        ProxyProtocolInfo info = ProxyProtocolCodec.parse(in);
        check("来源 IPv6", info != null && info.sourceAddress().getAddress().getHostAddress().startsWith("2001:db8"));
        check("端口 3333", info != null && info.sourceAddress().getPort() == 3333);
    }

    static void v2Inet() throws Exception {
        byte[] head = v2Header(0x11, new byte[]{1, 2, 3, 4}, new byte[]{5, 6, 7, 8}, 1111, 2222);
        byte[] business = {0x0D, 0x0A, 0x00};
        PushbackInputStream in = pin(concat(head, business));
        ProxyProtocolInfo info = ProxyProtocolCodec.parse(in);
        check("v2 来源 1.2.3.4:1111", info != null && info.sourceAddress().equals(new InetSocketAddress("1.2.3.4", 1111)));
        check("业务字节无损", java.util.Arrays.equals(readAll(in), business));
    }

    static void v2Inet6() throws Exception {
        byte[] src = java.net.InetAddress.getByName("2001:db8::1").getAddress();
        byte[] dst = java.net.InetAddress.getByName("2001:db8::2").getAddress();
        byte[] head = v2Header(0x21, src, dst, 5555, 6666);
        PushbackInputStream in = pin(head);
        ProxyProtocolInfo info = ProxyProtocolCodec.parse(in);
        check("v2 IPv6 来源", info != null && info.sourceAddress().getAddress().getHostAddress().startsWith("2001:db8"));
        check("v2 IPv6 端口 5555", info != null && info.sourceAddress().getPort() == 5555);
    }

    static void directRedisPing() throws Exception {
        // 直连客户端第一个业务包是 "PING\r\n"（'P' 开头，但不是 "PROXY "）
        PushbackInputStream in = pin("PING\r\n");
        ProxyProtocolInfo info = ProxyProtocolCodec.parse(in);
        check("PING 返回 null", info == null);
        check("PING 字节完整回退", new String(readAll(in), StandardCharsets.UTF_8).equals("PING\r\n"));
    }

    static void directCrLfLike() throws Exception {
        // 直连业务首字节恰好是 0x0D（v2 签名首字节），必须完整回退
        byte[] business = {0x0D, 0x0A, 0x00, 0x01, 0x02, (byte) 0xCC};
        PushbackInputStream in = pin(business);
        ProxyProtocolInfo info = ProxyProtocolCodec.parse(in);
        check("0x0D 开头返回 null", info == null);
        check("0x0D 字节完整回退", java.util.Arrays.equals(readAll(in), business));
    }

    static void eofStream() throws Exception {
        PushbackInputStream in = pin("");
        ProxyProtocolInfo info = ProxyProtocolCodec.parse(in);
        check("EOF 返回 null", info == null);
    }

    static void unknownV1() throws Exception {
        PushbackInputStream in = pin("PROXY UNKNOWN\r\nhello");
        ProxyProtocolInfo info = ProxyProtocolCodec.parse(in);
        check("UNKNOWN 返回 null", info == null);
        check("UNKNOWN 后业务字节无损", new String(readAll(in), StandardCharsets.UTF_8).equals("hello"));
    }

    static void localV2() throws Exception {
        byte[] head = v2Header(0x11, new byte[]{1, 2, 3, 4}, new byte[]{5, 6, 7, 8}, 1111, 2222);
        head[12] = 0x20; // command = LOCAL (0x00)
        PushbackInputStream in = pin(head);
        ProxyProtocolInfo info = ProxyProtocolCodec.parse(in);
        check("LOCAL 返回 null", info == null);
    }

    static void malformedV1() throws Exception {
        PushbackInputStream in = pin("PROXY TCP4 1.2.3.4\r\nREST");
        try {
            ProxyProtocolCodec.parse(in);
            check("畸形 v1 抛异常", false);
        } catch (ProxyProtocolCodec.InvalidProxyProtocolException expected) {
            check("畸形 v1 抛异常", true);
        }
    }

    static void oversizedV2() throws Exception {
        byte[] head = new byte[16];
        System.arraycopy(new byte[]{0x0D, 0x0A, 0x0D, 0x0A, 0x00, 0x0D, 0x0A, 0x51, 0x55, 0x49, 0x54, 0x0A}, 0, head, 0, 12);
        head[12] = 0x21;
        head[13] = 0x11;
        head[14] = (byte) 0xFF; // length 65535 > 256 上限
        head[15] = (byte) 0xFF;
        PushbackInputStream in = pin(head);
        try {
            ProxyProtocolCodec.parse(in);
            check("超长 v2 抛异常", false);
        } catch (ProxyProtocolCodec.InvalidProxyProtocolException expected) {
            check("超长 v2 抛异常", true);
        }
    }

    static void endToEndOptional() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            ExecutorService pool = Executors.newFixedThreadPool(1);
            try {
                Future<?> client = pool.submit(() -> {
                    try (Socket s = new Socket("127.0.0.1", server.getLocalPort())) {
                        s.getOutputStream().write("PROXY TCP4 10.9.8.7 6.6.6.6 4321 13306\r\nBZ".getBytes(StandardCharsets.UTF_8));
                        s.getOutputStream().flush();
                        // 读回显，确认服务端读到了业务字节
                    } catch (IOException ignored) {
                    }
                });
                try (Socket raw = server.accept()) {
                    ProxyProtocolAcceptor acceptor = new ProxyProtocolAcceptor(ProxyProtocolAcceptor.Mode.OPTIONAL);
                    ProxyProtocolSocket wrapped = acceptor.wrap(raw);
                    check("isProxied=true", wrapped != null && wrapped.isProxied());
                    check("sourceIp=10.9.8.7", wrapped != null && wrapped.sourceIp().equals("10.9.8.7"));
                    byte[] rest = readAll(wrapped.getInputStream());
                    check("端到端业务字节无损 BZ", new String(rest, StandardCharsets.UTF_8).equals("BZ"));
                }
                client.get();
            } finally {
                pool.shutdownNow();
            }
        }
    }

    static void endToEndRequired() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            ExecutorService pool = Executors.newFixedThreadPool(1);
            try {
                Future<?> client = pool.submit(() -> {
                    try (Socket s = new Socket("127.0.0.1", server.getLocalPort())) {
                        s.getOutputStream().write("NOHEADER".getBytes(StandardCharsets.UTF_8));
                        s.getOutputStream().flush();
                        Thread.sleep(200);
                    } catch (Exception ignored) {
                    }
                });
                try (Socket raw = server.accept()) {
                    ProxyProtocolAcceptor acceptor = new ProxyProtocolAcceptor(ProxyProtocolAcceptor.Mode.REQUIRED);
                    ProxyProtocolSocket wrapped = acceptor.wrap(raw);
                    check("required 直连被拒返回 null", wrapped == null);
                    check("required 连接已关闭", raw.isClosed());
                }
                client.get();
            } finally {
                pool.shutdownNow();
            }
        }
    }

    // ---------- headerLength（SSH ServerProxyAcceptor 钩子路径）----------

    static void headerLengthV1Segmented() throws Exception {
        // 分段到达：部分前缀 → 前缀完整但行未收完 → 完整行
        int part1 = ProxyProtocolCodec.headerLength("PRO".getBytes(StandardCharsets.US_ASCII));
        check("分段1部分前缀返回 0", part1 == 0);
        int part2 = ProxyProtocolCodec.headerLength(
                "PROXY TCP4 1.2.3".getBytes(StandardCharsets.US_ASCII));
        check("分段2行未收完整返回 0", part2 == 0);
        byte[] full = "PROXY TCP4 1.2.3.4 5.6.7.8 1111 2222\r\nBZ".getBytes(StandardCharsets.US_ASCII);
        int len = ProxyProtocolCodec.headerLength(full);
        check("完整 v1 头长度>0", len == "PROXY TCP4 1.2.3.4 5.6.7.8 1111 2222\r\n".length());
        ProxyProtocolInfo info = ProxyProtocolCodec.parseHeaderBytes(
                java.util.Arrays.copyOf(full, len));
        check("v1 头解析来源 1.2.3.4:1111",
                info != null && info.sourceAddress().equals(new InetSocketAddress("1.2.3.4", 1111)));
        check("业务字节偏移正确", new String(full, len, 2, StandardCharsets.UTF_8).equals("BZ"));
    }

    static void headerLengthDirect() throws Exception {
        check("PING 不是头(-1)", ProxyProtocolCodec.headerLength(
                "PING\r\n".getBytes(StandardCharsets.US_ASCII)) == -1);
        check("普通字节不是头(-1)", ProxyProtocolCodec.headerLength(
                "abc".getBytes(StandardCharsets.US_ASCII)) == -1);
        check("空数据返回 0", ProxyProtocolCodec.headerLength(new byte[0]) == 0);
    }

    static void headerLengthV2Segmented() throws Exception {
        byte[] head = v2Header(0x11, new byte[]{1, 2, 3, 4}, new byte[]{5, 6, 7, 8}, 1111, 2222);
        byte[] sig = java.util.Arrays.copyOf(head, 12);
        check("仅签名返回 0（等 meta）", ProxyProtocolCodec.headerLength(sig) == 0);
        byte[] sigMeta = java.util.Arrays.copyOf(head, 16);
        check("签名+meta 返回 0（等地址块）", ProxyProtocolCodec.headerLength(sigMeta) == 0);
        int len = ProxyProtocolCodec.headerLength(head);
        check("完整 v2 头长度 32", len == 32);
        ProxyProtocolInfo info = ProxyProtocolCodec.parseHeaderBytes(
                java.util.Arrays.copyOf(head, len));
        check("v2 头解析来源 1.2.3.4:1111",
                info != null && info.sourceAddress().equals(new InetSocketAddress("1.2.3.4", 1111)));
    }

    static void headerLengthOversizedV1() throws Exception {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            sb.append('x');
        }
        byte[] data = ("PROXY TCP4 1.2.3.4 5.6.7.8 " + sb + "\r\n").getBytes(StandardCharsets.US_ASCII);
        try {
            ProxyProtocolCodec.headerLength(data);
            check("超长 v1 抛异常", false);
        } catch (ProxyProtocolCodec.InvalidProxyProtocolException e) {
            check("超长 v1 抛异常", true);
        }
    }

    // ---------- 工具 ----------

    private static PushbackInputStream pin(String s) {
        return new PushbackInputStream(new ByteArrayInputStream(s.getBytes(StandardCharsets.UTF_8)), 64);
    }

    private static PushbackInputStream pin(byte[] b) {
        return new PushbackInputStream(new ByteArrayInputStream(b), 64);
    }

    private static byte[] readAll(java.io.InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[64];
        int n;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static byte[] v2Header(int familyProto, byte[] src, byte[] dst, int srcPort, int dstPort) {
        int len = 4 + src.length + dst.length + 2 + 2;
        byte[] out = new byte[16 + len];
        byte[] sig = {0x0D, 0x0A, 0x0D, 0x0A, 0x00, 0x0D, 0x0A, 0x51, 0x55, 0x49, 0x54, 0x0A};
        System.arraycopy(sig, 0, out, 0, 12);
        out[12] = 0x21;                    // v2 + PROXY
        out[13] = (byte) familyProto;      // INET/INET6 + STREAM
        out[14] = (byte) ((len >> 8) & 0xFF);
        out[15] = (byte) (len & 0xFF);
        int off = 16;
        System.arraycopy(src, 0, out, off, src.length);
        off += src.length;
        System.arraycopy(dst, 0, out, off, dst.length);
        off += dst.length;
        out[off++] = (byte) ((srcPort >> 8) & 0xFF);
        out[off++] = (byte) (srcPort & 0xFF);
        out[off++] = (byte) ((dstPort >> 8) & 0xFF);
        out[off] = (byte) (dstPort & 0xFF);
        return out;
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    private static void check(String name, boolean ok) {
        if (ok) {
            passed++;
            System.out.println("  [PASS] " + name);
        } else {
            failed++;
            System.out.println("  [FAIL] " + name);
        }
    }
}