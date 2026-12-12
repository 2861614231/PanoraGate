package com.panora.gate.fortress.spi.browser;

import java.util.Map;

/**
 * HTTP/HTTPS 浏览器执行层所需的最小启动参数。
 *
 * 不携带账号 ID、密钥 ID、授权或审批信息，避免协议模块依赖 core 的业务上下文。
 */
public final class BrowserLaunchRequest {

    private final String account;
    private final String password;
    private final Integer proxyPort;
    private final String loginPath;
    private final String loginConfig;
    private final String captchaType;
    private final String publicScheme;
    private final String publicHost;
    /** 场景② 应用代填：登录表单需要按账号连接参数选择的项（只含 loginConfig.extra 声明的键） */
    private final Map<String, Object> accountParams;

    public BrowserLaunchRequest(String account, String password, Integer proxyPort,
                                String loginPath, String loginConfig, String captchaType,
                                String publicScheme, String publicHost) {
        this(account, password, proxyPort, loginPath, loginConfig, captchaType, publicScheme, publicHost, null);
    }

    public BrowserLaunchRequest(String account, String password, Integer proxyPort,
                                String loginPath, String loginConfig, String captchaType,
                                String publicScheme, String publicHost,
                                Map<String, Object> accountParams) {
        this.account = account;
        this.password = password;
        this.proxyPort = proxyPort;
        this.loginPath = loginPath;
        this.loginConfig = loginConfig;
        this.captchaType = captchaType;
        this.publicScheme = publicScheme;
        this.publicHost = publicHost;
        this.accountParams = accountParams;
    }

    public Map<String, Object> getAccountParams() {
        return accountParams;
    }

    public String getAccount() {
        return account;
    }

    public String getPassword() {
        return password;
    }

    public Integer getProxyPort() {
        return proxyPort;
    }

    public String getLoginPath() {
        return loginPath;
    }

    public String getLoginConfig() {
        return loginConfig;
    }

    public String getCaptchaType() {
        return captchaType;
    }

    public String getPublicScheme() {
        return publicScheme;
    }

    public String getPublicHost() {
        return publicHost;
    }
}
