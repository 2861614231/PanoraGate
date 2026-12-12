package com.panora.gate.fortress.account;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.panora.gate.fortress.service.FortressException;
import com.panora.gate.fortress.spi.AccountParams;

public record ManualLogin(String username, @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String password,
                          String database) {
    public static final String ACCOUNT_ID = "manual";

    public static void validateRequest(ManualLogin manual, String accountId, String accountPassword) {
        if (manual != null) manual.validate(accountId);
        if (accountPassword != null && (manual != null || accountId == null || accountId.isBlank()
                || ACCOUNT_ID.equals(accountId) || accountPassword.isEmpty() || accountPassword.length() > 8192))
            throw FortressException.invalid("请输入有效的账号密码，并选择一种登录方式");
    }

    public void validate(String accountId) {
        if (accountId != null || username == null || password == null || password.isEmpty() || password.length() > 8192)
            throw FortressException.invalid("请输入有效的手动登录凭据，且不要同时选择托管账号");
    }

    public static void validateUsername(String username, String protocol) {
        if (username == null || username.length() > 128 || username.chars().anyMatch(Character::isISOControl)
                || (username.isBlank() && !"vnc".equals(protocol)))
            throw FortressException.invalid("请输入有效的登录账号");
    }

    public static ResolvedCredential credential(String username, String password) {
        if (password == null) throw FortressException.denied();
        return new ResolvedCredential(username, password, AccountParams.empty());
    }

    public ResolvedCredential databaseCredential(boolean requiresDatabaseName) {
        if (!requiresDatabaseName) return credential(username, password);
        if (database == null || database.isBlank() || database.length() > 128 || database.chars().anyMatch(Character::isISOControl))
            throw FortressException.invalid("请输入有效的目标数据库名称");
        return new ResolvedCredential(username, password, AccountParams.of(java.util.Map.of("database", database)));
    }

    @Override public String toString() { return "ManualLogin[redacted]"; }
}
