package com.panora.gate.fortress.vo;

import lombok.Data;

/** AES-256-GCM 凭证包，ciphertext 的末尾包含 128 位认证标签。 */
@Data
public class FortressApplicationEncryptedCredentialVO {
    private int version = 1;
    private String keyId;
    private long expiresAt;
    private String iv;
    private String ciphertext;
}
