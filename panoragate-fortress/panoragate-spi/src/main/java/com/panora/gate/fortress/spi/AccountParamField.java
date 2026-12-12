package com.panora.gate.fortress.spi;

import java.util.List;

/**
 * 托管账号「按协议的连接参数」字段描述。
 *
 * <p>字段定义跟随协议实现走：协议模块通过 {@link AccountParamSchemaProvider} 声明自己需要哪些
 * 登录参数，前端据此渲染动态表单，后端据此做校验与取值。</p>
 *
 * @param key          参数键（存进 param_json 的 key）
 * @param label        中文标签
 * @param type         控件类型：TEXT / NUMBER / SELECT / SWITCH / PASSWORD
 * @param required     是否必填
 * @param placeholder  输入提示
 * @param defaultValue 默认值
 * @param options      SELECT 的候选项（其他类型可为空）
 * @param regex        正则校验（可空）
 * @param secret       是否敏感值：true 时不进会话日志、不在列表摘要里展示原值
 * @param visibleWhen  联动显示条件，形如 "mode=cluster"，为空表示始终显示
 */
public record AccountParamField(
        String key,
        String label,
        String type,
        boolean required,
        String placeholder,
        Object defaultValue,
        List<Option> options,
        String regex,
        boolean secret,
        String visibleWhen
) {
    /** SELECT 候选项。 */
    public record Option(String value, String label) {
    }

    public static AccountParamField text(String key, String label) {
        return new AccountParamField(key, label, "TEXT", false, null, null, null, null, false, null);
    }

    public static AccountParamField text(String key, String label, String placeholder) {
        return new AccountParamField(key, label, "TEXT", false, placeholder, null, null, null, false, null);
    }

    public static AccountParamField requiredText(String key, String label, String placeholder) {
        return new AccountParamField(key, label, "TEXT", true, placeholder, null, null, null, false, null);
    }

    public static AccountParamField number(String key, String label, Object defaultValue) {
        return new AccountParamField(key, label, "NUMBER", false, null, defaultValue, null, null, false, null);
    }

    public static AccountParamField select(String key, String label, String defaultValue, List<Option> options) {
        return new AccountParamField(key, label, "SELECT", false, null, defaultValue, options, null, false, null);
    }

    public static AccountParamField selectWhen(String key, String label, String defaultValue,
                                               List<Option> options, String visibleWhen) {
        return new AccountParamField(key, label, "SELECT", false, null, defaultValue, options, null, false, visibleWhen);
    }

    public static AccountParamField numberWhen(String key, String label, Object defaultValue, String visibleWhen) {
        return new AccountParamField(key, label, "NUMBER", false, null, defaultValue, null, null, false, visibleWhen);
    }

    public static AccountParamField requiredTextWhen(String key, String label, String placeholder, String visibleWhen) {
        return new AccountParamField(key, label, "TEXT", true, placeholder, null, null, null, false, visibleWhen);
    }

    public static AccountParamField secretText(String key, String label, String placeholder) {
        return new AccountParamField(key, label, "PASSWORD", false, placeholder, null, null, null, true, null);
    }

    public static Option option(String value, String label) {
        return new Option(value, label);
    }
}
