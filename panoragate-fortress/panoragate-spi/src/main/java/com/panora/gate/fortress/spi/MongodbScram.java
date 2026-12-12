package com.panora.gate.fortress.spi;

import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;

/**
 * MongoDB SCRAM-SHA-256 认证工具（RFC 5802/7677 的 HMAC-SHA-256 变体）。
 * <p>用于：
 * <ul>
 *   <li>签发临时凭证时预计算 StoredKey（不保存临时密码明文）</li>
 *   <li>协议入口服务端校验客户端（Navicat/驱动）的 SCRAM proof</li>
 *   <li>协议入口客户端认证目标 MongoDB（堡垒机 → 目标）</li>
 * </ul>
 * 纯 JDK 实现，无外部依赖，供 core 与协议模块共用。
 */
public final class MongodbScram {

    public static final String MECHANISM = "SCRAM-SHA-256";
    /** MongoDB 默认迭代次数 */
    public static final int DEFAULT_ITERATIONS = 15000;

    private static final String HMAC_SHA256 = "HmacSHA256";
    private static final String PBKDF2_SHA256 = "PBKDF2WithHmacSHA256";
    private static final String SHA256 = "SHA-256";
    private static final String CLIENT_KEY = "Client Key";
    private static final String SERVER_KEY = "Server Key";
    private static final SecureRandom RANDOM = new SecureRandom();

    private MongodbScram() {
    }

    /** PBKDF2-HMAC-SHA256 派生加盐密码（saltedPassword） */
    public static byte[] pbkdf2(byte[] password, byte[] salt, int iterations) {
        try {
            PBEKeySpec spec = new PBEKeySpec(
                    new String(password, StandardCharsets.UTF_8).toCharArray(),
                    salt, iterations, 256);
            SecretKeyFactory factory = SecretKeyFactory.getInstance(PBKDF2_SHA256);
            return factory.generateSecret(spec).getEncoded();
        } catch (Exception e) {
            throw new IllegalStateException("SCRAM PBKDF2 计算失败", e);
        }
    }

    /** 签发时预计算 StoredKey = H(HMAC(SaltedPassword, "Client Key"))，供服务端校验使用 */
    public static byte[] storedKey(byte[] saltedPassword) {
        return sha256(hmac(saltedPassword, CLIENT_KEY));
    }

    /** 签发时预计算 ServerKey = HMAC(SaltedPassword, "Server Key")，供服务端 final 校验使用 */
    public static byte[] serverKey(byte[] saltedPassword) {
        return hmac(saltedPassword, SERVER_KEY);
    }

    /** 客户端 proof 计算：ClientKey XOR ClientSignature */
    public static byte[] clientProof(byte[] saltedPassword, byte[] clientFirstBare,
                                     byte[] serverFirst, byte[] clientFinalWithoutProof) {
        byte[] clientKey = hmac(saltedPassword, CLIENT_KEY);
        byte[] authMessage = authMessage(clientFirstBare, serverFirst, clientFinalWithoutProof);
        byte[] clientSignature = hmac(clientKey, authMessage);
        return xor(clientKey, clientSignature);
    }

    /** 服务端校验客户端 proof：由 proof 还原 ClientKey 并与 StoredKey 比对 */
    public static boolean verifyClientProof(byte[] storedKey, byte[] clientFirstBare,
                                            byte[] serverFirst, byte[] clientFinalWithoutProof,
                                            byte[] proof) {
        byte[] authMessage = authMessage(clientFirstBare, serverFirst, clientFinalWithoutProof);
        byte[] clientSignature = hmac(sha256(hmac(storedKey, CLIENT_KEY)), authMessage);
        byte[] recoveredClientKey = xor(proof, clientSignature);
        return MessageDigest.isEqual(storedKey, sha256(recoveredClientKey));
    }

    /** 服务端 final 校验值：ServerSignature = HMAC(HMAC(SaltedPassword, "Server Key"), authMessage) */
    public static byte[] serverSignature(byte[] saltedPassword, byte[] clientFirstBare,
                                         byte[] serverFirst, byte[] clientFinalWithoutProof) {
        byte[] serverKey = hmac(saltedPassword, SERVER_KEY);
        byte[] authMessage = authMessage(clientFirstBare, serverFirst, clientFinalWithoutProof);
        return hmac(serverKey, authMessage);
    }

    /** 服务端 final 校验值（直接使用签发时预存的 ServerKey，无需再持有 SaltedPassword） */
    public static byte[] serverSignatureFromKey(byte[] serverKey, byte[] clientFirstBare,
                                                byte[] serverFirst, byte[] clientFinalWithoutProof) {
        byte[] authMessage = authMessage(clientFirstBare, serverFirst, clientFinalWithoutProof);
        return hmac(serverKey, authMessage);
    }

    /** 随机 nonce（Base64 字符集） */
    public static String randomNonce(int bytes) {
        byte[] buf = new byte[bytes];
        RANDOM.nextBytes(buf);
        StringBuilder sb = new StringBuilder();
        for (byte b : buf) {
            sb.append((char) ('a' + (b & 0x1f)));
        }
        return sb.toString();
    }

    /** 解析 client-first-message：返回不带 gs2 头的 bare 部分（去掉 "n,," 前缀） */
    public static String clientFirstBareOf(String clientFirst) {
        if (clientFirst == null) {
            return "";
        }
        int idx = clientFirst.indexOf(",,");
        return idx >= 0 ? clientFirst.substring(idx + 2) : clientFirst;
    }

    /** 解析 client-final-message 的 proof（不含 "p=" 前缀） */
    public static byte[] proofOf(String clientFinal) {
        if (clientFinal == null) {
            return new byte[0];
        }
        String[] parts = clientFinal.split(",");
        for (String part : parts) {
            if (part.startsWith("p=")) {
                return java.util.Base64.getDecoder().decode(part.substring(2));
            }
        }
        return new byte[0];
    }

    /** client-final-message 去掉 proof 后的部分（不含 ",p=..."），用于 authMessage */
    public static String clientFinalWithoutProofOf(String clientFinal) {
        if (clientFinal == null) {
            return "";
        }
        int idx = clientFinal.indexOf(",p=");
        return idx >= 0 ? clientFinal.substring(0, idx) : clientFinal;
    }

    /** authMessage = clientFirstBare + "," + serverFirst + "," + clientFinalWithoutProof */
    private static byte[] authMessage(byte[] clientFirstBare, byte[] serverFirst,
                                      byte[] clientFinalWithoutProof) {
        byte[] cfb = clientFirstBare == null ? new byte[0] : clientFirstBare;
        byte[] sf = serverFirst == null ? new byte[0] : serverFirst;
        byte[] cfwp = clientFinalWithoutProof == null ? new byte[0] : clientFinalWithoutProof;
        byte[] result = new byte[cfb.length + sf.length + cfwp.length + 2];
        int pos = 0;
        System.arraycopy(cfb, 0, result, pos, cfb.length);
        pos += cfb.length;
        result[pos++] = ',';
        System.arraycopy(sf, 0, result, pos, sf.length);
        pos += sf.length;
        result[pos++] = ',';
        System.arraycopy(cfwp, 0, result, pos, cfwp.length);
        return result;
    }

    private static byte[] hmac(byte[] key, String data) {
        return hmac(key, data.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] hmac(byte[] key, byte[] data) {
        try {
            Mac mac = Mac.getInstance(HMAC_SHA256);
            mac.init(new SecretKeySpec(key, HMAC_SHA256));
            return mac.doFinal(data);
        } catch (Exception e) {
            throw new IllegalStateException("SCRAM HMAC 计算失败", e);
        }
    }

    private static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance(SHA256).digest(data);
        } catch (Exception e) {
            throw new IllegalStateException("SCRAM SHA-256 计算失败", e);
        }
    }

    private static byte[] xor(byte[] a, byte[] b) {
        int len = Math.min(a.length, b.length);
        byte[] result = new byte[len];
        for (int i = 0; i < len; i++) {
            result[i] = (byte) (a[i] ^ b[i]);
        }
        return result;
    }
}
