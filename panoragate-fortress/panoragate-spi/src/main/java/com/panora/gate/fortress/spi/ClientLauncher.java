package com.panora.gate.fortress.spi;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 客户端启动/认证门面契约（spi 层）。
 * 协议模块（fortress-protocol-*）通过本接口完成临时凭据的认证与连接配额释放，
 * 实现由 core 提供（FortressClientLaunchService）。
 * <p>协议专用认证方法（authenticateMySql 等）供对应协议服务器调用；
 * 通用 authenticate 供 SSH/其他场景使用。
 */
public interface ClientLauncher {

    boolean isTemporaryUsername(String username);

    /** 通用认证（SSH 等场景）。 */
    TemporaryCredentialContext authenticate(String username, String password, String sourceIp);

    TemporaryCredentialContext authenticateMySql(String username, byte[] authResponse, byte[] scramble, String sourceIp);

    void releaseMySqlConnection(String username);

    TemporaryCredentialContext authenticatePostgreSql(String username, String password, String sourceIp);

    void releasePostgreSqlConnection(String username);

    TemporaryCredentialContext authenticateRedis(String username, String password, String sourceIp);

    void releaseRedisConnection(String username);

    TemporaryCredentialContext authenticateElasticsearch(String username, String password, String sourceIp);

    void releaseElasticsearchConnection(String username);

    /**
     * 加载 MongoDB 临时凭证（SCRAM-SHA-256 服务端校验材料随签发预存，不保存临时密码明文）。
     * 只加载不消费；SCRAM proof 校验通过后由 {@link #consumeMongodbCredential} 一次性消费。
     */
    TemporaryCredentialContext loadMongodbCredential(String username, String sourceIp);

    /** MongoDB SCRAM 校验通过后的凭证消费（一次性，同 SSH 单次消费语义） */
    TemporaryCredentialContext consumeMongodbCredential(String username, String sourceIp,
                                                        TemporaryCredentialContext credential);

    /**
     * IP 规范化（纯工具，协议模块直接调用）：
     * XFF 多级取第一段、IPv6 括号/::ffff: 前缀去化、loopback 归一为 127.0.0.1。
     */
    static String normalizeIp(String value) {
        if (value == null) {
            return "";
        }
        String ip = value.trim().toLowerCase(Locale.ROOT);
        int comma = ip.indexOf(',');
        if (comma >= 0) {
            ip = ip.substring(0, comma).trim();
        }
        if (ip.startsWith("[")) {
            int closing = ip.indexOf(']');
            if (closing > 0) {
                ip = ip.substring(1, closing);
            }
        }
        if (ip.startsWith("::ffff:")) {
            ip = ip.substring("::ffff:".length());
        }
        if ("0:0:0:0:0:0:0:1".equals(ip) || "::1".equals(ip)) {
            return "127.0.0.1";
        }
        if (!IP_LITERAL_PATTERN.matcher(ip).matches()) {
            return "";
        }
        try {
            return InetAddress.getByName(ip).getHostAddress().toLowerCase(Locale.ROOT);
        } catch (UnknownHostException ignored) {
            return ip;
        }
    }

    Pattern IP_LITERAL_PATTERN = Pattern.compile("^[0-9a-f:.]+$");
}