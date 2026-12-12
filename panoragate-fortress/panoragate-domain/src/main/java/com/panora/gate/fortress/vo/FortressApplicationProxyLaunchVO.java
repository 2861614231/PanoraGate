package com.panora.gate.fortress.vo;

import lombok.Data;

/** 应用代理路由和临时公钥；真实凭证只通过加密接口返回。 */
@Data
public class FortressApplicationProxyLaunchVO {
    private Integer proxyPort;
    private String loginPath;
    private String publicScheme;
    private String publicHost;
    /** 门禁启用时的首次导航路径；浏览器先用一次性票据换取代理会话，再跳转 loginPath。 */
    private String entryPath;
    private int version = 1;
    private String keyId;
    /** X.509 SubjectPublicKeyInfo 编码的 RSA 公钥（Base64）。 */
    private String publicKey;
    private long expiresAt;

    public static FortressApplicationProxyLaunchVO from(FortressApplicationLaunchVO launch) {
        FortressApplicationProxyLaunchVO response = new FortressApplicationProxyLaunchVO();
        response.setProxyPort(launch.getProxyPort());
        response.setLoginPath(launch.getLoginPath());
        response.setPublicScheme(launch.getPublicScheme());
        response.setPublicHost(launch.getPublicHost());
        return response;
    }
}
