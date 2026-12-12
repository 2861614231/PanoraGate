package com.panora.gate.fortress.enums;

import com.panora.gate.common.exception.ServiceException;
import com.panora.gate.common.utils.StringUtils;

import java.util.Locale;

/** 应用登录验证码处理方式。新增类型时在此处登记并扩展识别服务分发逻辑。 */
public enum FortressCaptchaType {
    OCR("ocr"),
    ARITHMETIC("arithmetic");

    private final String value;

    FortressCaptchaType(String value) {
        this.value = value;
    }

    public String getValue() {
        return value;
    }

    public static FortressCaptchaType from(String value) {
        if (StringUtils.isBlank(value)) {
            return OCR;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        for (FortressCaptchaType type : values()) {
            if (type.value.equals(normalized)) {
                return type;
            }
        }
        throw new ServiceException("不支持的验证码类型: " + value);
    }
}
