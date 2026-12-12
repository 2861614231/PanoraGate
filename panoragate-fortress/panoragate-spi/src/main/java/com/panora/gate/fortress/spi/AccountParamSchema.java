package com.panora.gate.fortress.spi;

import java.util.Collections;
import java.util.List;

/**
 * 某个协议的托管账号参数定义。
 *
 * @param protocol 协议标识（小写，如 mysql/redis/postgresql）
 * @param version  参数结构版本，保存账号时一起落库，便于后续兼容老数据
 * @param fields   字段列表，空列表表示该协议不需要额外登录参数（如 ssh/rdp/vnc）
 */
public record AccountParamSchema(String protocol, String version, List<AccountParamField> fields) {

    public static final String CURRENT_VERSION = "v1";

    public AccountParamSchema {
        fields = fields == null ? Collections.emptyList() : List.copyOf(fields);
    }

    public static AccountParamSchema of(String protocol, List<AccountParamField> fields) {
        return new AccountParamSchema(protocol, CURRENT_VERSION, fields);
    }

    /** 该协议是否需要登录参数。 */
    public boolean isEmpty() {
        return fields.isEmpty();
    }

    public AccountParamField field(String key) {
        return fields.stream().filter(f -> f.key().equals(key)).findFirst().orElse(null);
    }
}
