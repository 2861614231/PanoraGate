package com.panora.gate.bootstrap;

import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class TokenSecretGuard {
    public TokenSecretGuard(@Value("${token.secret}") String secret) {
        if (secret.isBlank() || secret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException("PANORAGATE_TOKEN_SECRET must contain at least 32 UTF-8 bytes");
        }
    }
}
