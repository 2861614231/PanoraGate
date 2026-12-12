package com.panora.gate.fortress.account;

import com.panora.gate.fortress.service.FortressException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.Provider;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Versioned, authenticated SM4 envelope. There is intentionally no legacy/plaintext fallback. */
@Component
public final class AccountCrypto {
    private static final Provider PROVIDER = new BouncyCastleProvider();
    private static final SecureRandom RANDOM = new SecureRandom();
    private final byte[] masterKey;
    public AccountCrypto(@Value("${PANORAGATE_CREDENTIAL_MASTER_KEY:}") String encodedKey) {
        try { masterKey = Base64.getDecoder().decode(encodedKey); }
        catch (IllegalArgumentException ex) { throw new IllegalStateException("PANORAGATE_CREDENTIAL_MASTER_KEY 必须为 16 随机字节的 Base64 编码"); }
        if (masterKey.length != 16) throw new IllegalStateException("PANORAGATE_CREDENTIAL_MASTER_KEY 必须为 16 随机字节的 Base64 编码");
    }
    public byte[] newDataKey() { byte[] key = new byte[16]; RANDOM.nextBytes(key); return key; }
    public String wrap(String accountId, byte[] dataKey) { return encrypt(accountId, "key", dataKey, masterKey); }
    public byte[] unwrap(String accountId, String envelope) {
        byte[] key = decrypt(accountId, "key", envelope, masterKey);
        if (key.length != 16) { Arrays.fill(key, (byte) 0); throw failure(); } return key;
    }
    /** Bind a database to its configured master key without storing the key or a plaintext credential. */
    public String createMasterKeyCheck(String keyId) {
        byte[] challenge = newDataKey();
        try { return encrypt(keyId, "master-key-check", challenge, masterKey); }
        finally { Arrays.fill(challenge, (byte) 0); }
    }
    public void verifyMasterKeyCheck(String keyId, String check) {
        byte[] challenge = decrypt(keyId, "master-key-check", check, masterKey);
        try { if (challenge.length != 16) throw failure(); }
        finally { Arrays.fill(challenge, (byte) 0); }
    }
    public void verifyAccount(String id, String wrappedKey, String password, String params) {
        byte[] key = unwrap(id, wrappedKey);
        try { verifyFields(id, password, params, key); }
        finally { Arrays.fill(key, (byte) 0); }
    }
    /** Offline KEK rotation; keep the DEK and existing credential ciphertexts unchanged. */
    public String rewrapAccount(String id, String wrappedKey, String password, String params, AccountCrypto next) {
        byte[] key = unwrap(id, wrappedKey);
        try {
            verifyFields(id, password, params, key);
            String replacement = next.wrap(id, key);
            byte[] verified = next.unwrap(id, replacement);
            try {
                if (!java.security.MessageDigest.isEqual(key, verified)) throw failure();
                return replacement;
            } finally { Arrays.fill(verified, (byte) 0); }
        } finally { Arrays.fill(key, (byte) 0); }
    }
    private void verifyFields(String id, String password, String params, byte[] key) {
        if (password != null && !password.isEmpty()) Arrays.fill(decrypt(id, "password", password, key), (byte) 0);
        if (params != null) Arrays.fill(decrypt(id, "params", params, key), (byte) 0);
    }
    public String seal(String accountId, String purpose, String value, byte[] dataKey) {
        byte[] plain = value.getBytes(StandardCharsets.UTF_8);
        try { return encrypt(accountId, purpose, plain, dataKey); }
        finally { Arrays.fill(plain, (byte) 0); }
    }
    public String open(String accountId, String purpose, String envelope, byte[] dataKey) {
        byte[] plain = decrypt(accountId, purpose, envelope, dataKey);
        try { return new String(plain, StandardCharsets.UTF_8); }
        finally { Arrays.fill(plain, (byte) 0); }
    }
    private String encrypt(String id, String purpose, byte[] plain, byte[] key) {
        try {
            byte[] nonce = new byte[12]; RANDOM.nextBytes(nonce);
            Cipher cipher = cipher(Cipher.ENCRYPT_MODE, id, purpose, key, nonce);
            byte[] encrypted = cipher.doFinal(plain);
            byte[] payload = new byte[nonce.length + encrypted.length];
            System.arraycopy(nonce, 0, payload, 0, nonce.length);
            System.arraycopy(encrypted, 0, payload, nonce.length, encrypted.length);
            return "pg1:" + Base64.getEncoder().encodeToString(payload);
        } catch (Exception ex) { throw failure(); }
    }
    private byte[] decrypt(String id, String purpose, String envelope, byte[] key) {
        try {
            if (envelope == null || !envelope.startsWith("pg1:")) throw failure();
            byte[] payload = Base64.getDecoder().decode(envelope.substring(4));
            if (payload.length < 28) throw failure();
            Cipher cipher = cipher(Cipher.DECRYPT_MODE, id, purpose, key, Arrays.copyOf(payload, 12));
            return cipher.doFinal(payload, 12, payload.length - 12);
        } catch (Exception ex) { throw failure(); }
    }
    private Cipher cipher(int mode, String id, String purpose, byte[] key, byte[] nonce) throws Exception {
        Cipher cipher = Cipher.getInstance("SM4/GCM/NoPadding", PROVIDER);
        cipher.init(mode, new SecretKeySpec(key, "SM4"), new GCMParameterSpec(128, nonce));
        cipher.updateAAD(("PanoraGate:pg1:" + id + ":" + purpose).getBytes(StandardCharsets.UTF_8));
        return cipher;
    }
    private FortressException failure() { return new FortressException(503, "托管凭据不可用，请联系管理员检查密钥与数据完整性"); }
}
