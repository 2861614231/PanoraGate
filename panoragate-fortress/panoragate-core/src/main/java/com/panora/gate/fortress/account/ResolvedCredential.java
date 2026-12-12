package com.panora.gate.fortress.account;

import com.panora.gate.fortress.spi.AccountParams;
import tools.jackson.databind.annotation.JsonSerialize;

/** In-process only. Never return this object from a web endpoint or place it in an audit event. */
@JsonSerialize(using=SecretSerializationDenied.class)
public final class ResolvedCredential {
    private final String username;
    private final String password;
    private final AccountParams params;
    ResolvedCredential(String username,String password,AccountParams params) { this.username=username; this.password=password; this.params=params; }
    public String username() { return username; }
    public String password() { return password; }
    public AccountParams params() { return params; }
    @Override public String toString() { return "ResolvedCredential[redacted]"; }
}
