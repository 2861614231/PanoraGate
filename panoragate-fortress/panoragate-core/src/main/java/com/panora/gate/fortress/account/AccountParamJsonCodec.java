package com.panora.gate.fortress.account;

import com.panora.gate.fortress.service.FortressException;
import com.panora.gate.fortress.spi.AccountParams;
import com.panora.gate.fortress.spi.AccountParamSchema;
import java.util.LinkedHashMap;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.core.StreamReadFeature;
import org.springframework.stereotype.Component;

@Component
public final class AccountParamJsonCodec {
    private final JsonMapper json = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
    public AccountParams decode(String value, AccountParamSchema schema) {
        return decode(value, schema, false);
    }
    public AccountParams decodeStored(String value, AccountParamSchema schema) {
        return decode(value, schema, true);
    }
    private AccountParams decode(String value, AccountParamSchema schema, boolean stored) {
        if (value == null || value.isBlank()) return AccountParams.empty();
        try {
            var tree = json.readTree(value);
            if (!tree.isObject()) throw FortressException.invalid("连接参数必须是 JSON 对象");
            var values = new LinkedHashMap<String, Object>();
            for (var entry : tree.properties()) {
                var field = schema.field(entry.getKey());
                if (field == null && stored && "redis".equals(schema.protocol()) && "passwordChangeMode".equals(entry.getKey())) continue;
                if (field == null) throw FortressException.invalid("连接参数包含未支持的字段");
                var node = entry.getValue();
                if (!node.isNull()) {
                    boolean valid = switch (field.type()) {
                        case "NUMBER" -> node.isIntegralNumber() && node.canConvertToInt();
                        case "SWITCH" -> node.isBoolean();
                        default -> node.isString();
                    };
                    if (!valid) throw FortressException.invalid("连接参数类型与字段定义不符");
                }
                values.put(entry.getKey(), json.treeToValue(node, Object.class));
            }
            return AccountParams.of(values);
        } catch (FortressException ex) { throw ex; }
        catch (Exception ex) { throw FortressException.invalid("连接参数 JSON 格式错误"); }
    }
    public String encode(AccountParams params) { return json.writeValueAsString(params.asMap()); }
}
