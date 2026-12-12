package com.panora.gate.fortress.spi.browser;

/** 验证码识别契约；模型加载与凭据治理仍由 core 承担。 */
public interface CaptchaRecognizer {

    String recognize(String base64Image, String captchaType);
}
