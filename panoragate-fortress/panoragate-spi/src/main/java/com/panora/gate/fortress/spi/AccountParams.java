package com.panora.gate.fortress.spi;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 某个托管账号的「按协议连接参数」值对象（已解密、已解析）。
 *
 * <p>只做类型化取值、校验与摘要，不做 JSON 序列化 —— 序列化由 core 的 AccountParamJsonCodec
 * 负责，这样 SPI/协议模块无需引入 Jackson。</p>
 */
public final class AccountParams {

    private static final AccountParams EMPTY = new AccountParams(Collections.emptyMap());

    private final Map<String, Object> values;

    private AccountParams(Map<String, Object> values) {
        this.values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    public static AccountParams empty() {
        return EMPTY;
    }

    public static AccountParams of(Map<String, Object> values) {
        return values == null || values.isEmpty() ? EMPTY : new AccountParams(values);
    }

    public boolean isEmpty() {
        return values.isEmpty();
    }

    public Map<String, Object> asMap() {
        return values;
    }

    public boolean has(String key) {
        Object value = values.get(key);
        return value != null && !(value instanceof String str && str.isBlank());
    }

    public String getString(String key, String defaultValue) {
        Object value = values.get(key);
        if (value == null) {
            return defaultValue;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? defaultValue : text;
    }

    public int getInt(String key, int defaultValue) {
        Object value = values.get(key);
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException ignored) {
            return defaultValue;
        }
    }

    public boolean getBoolean(String key, boolean defaultValue) {
        Object value = values.get(key);
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Boolean bool) {
            return bool;
        }
        return Boolean.parseBoolean(String.valueOf(value).trim());
    }

    /** 枚举取值：忽略大小写，取不到时回退默认值。 */
    public <E extends Enum<E>> E getEnum(String key, Class<E> type, E defaultValue) {
        String raw = getString(key, null);
        if (raw == null) {
            return defaultValue;
        }
        for (E candidate : type.getEnumConstants()) {
            if (candidate.name().equalsIgnoreCase(raw)) {
                return candidate;
            }
        }
        return defaultValue;
    }

    /**
     * 按 schema 校验。
     *
     * @return 错误信息列表，空列表表示通过；被 visibleWhen 隐藏的字段不参与校验
     */
    public List<String> validate(AccountParamSchema schema) {
        List<String> errors = new ArrayList<>();
        if (schema == null) {
            return errors;
        }
        for (AccountParamField field : schema.fields()) {
            if (!isVisible(field)) {
                continue;
            }
            Object value = values.get(field.key());
            boolean blank = value == null || String.valueOf(value).isBlank();
            if (field.required() && blank) {
                errors.add(field.label() + "不能为空");
                continue;
            }
            if (blank) {
                continue;
            }
            if ("NUMBER".equals(field.type())) {
                try {
                    Integer.parseInt(String.valueOf(value).trim());
                } catch (NumberFormatException e) {
                    errors.add(field.label() + "必须是整数");
                    continue;
                }
            }
            if (field.regex() != null && !String.valueOf(value).matches(field.regex())) {
                errors.add(field.label() + "格式不正确");
                continue;
            }
            if ("SELECT".equals(field.type()) && field.options() != null && !field.options().isEmpty()) {
                boolean matched = field.options().stream()
                        .anyMatch(option -> option.value().equals(String.valueOf(value)));
                if (!matched) {
                    errors.add(field.label() + "取值不受支持");
                }
            }
        }
        return errors;
    }

    /** 人可读摘要，用于列表展示与会话审计（跳过空值、掩码敏感值）。 */
    public String summary(AccountParamSchema schema) {
        if (values.isEmpty()) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, Object> entry : values.entrySet()) {
            Object value = entry.getValue();
            if (value == null || String.valueOf(value).isBlank()) {
                continue;
            }
            AccountParamField field = schema == null ? null : schema.field(entry.getKey());
            if (field != null && field.secret()) {
                continue;
            }
            String label = field == null ? entry.getKey() : field.label();
            parts.add(label + "=" + value);
        }
        return String.join(" · ", parts);
    }

    /** 会话审计用的参数摘要（同上，但用 key 而非中文标签，便于检索）。 */
    public Map<String, Object> auditValues(AccountParamSchema schema) {
        Map<String, Object> audit = new LinkedHashMap<>();
        values.forEach((key, value) -> {
            if (value == null || String.valueOf(value).isBlank()) {
                return;
            }
            AccountParamField field = schema == null ? null : schema.field(key);
            if (field != null && field.secret()) {
                return;
            }
            audit.put(key, value);
        });
        return audit;
    }

    private boolean isVisible(AccountParamField field) {
        String condition = field.visibleWhen();
        if (condition == null || condition.isBlank()) {
            return true;
        }
        int eq = condition.indexOf('=');
        if (eq <= 0) {
            return true;
        }
        String key = condition.substring(0, eq).trim();
        String expected = condition.substring(eq + 1).trim();
        return expected.equalsIgnoreCase(getString(key, ""));
    }
}
