package com.panora.gate.fortress.vo;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;

import java.util.Map;

/** 已通过授权校验的应用启动参数。 */
@Data
public class FortressApplicationLaunchVO {
    private String fortressEndpointId;
    private String fortressAssetIpId;
    private String accountId;
    private String account;
    @JsonIgnore
    private String password;
    @JsonIgnore
    private String secretKey;
    private Integer proxyPort;
    private String loginPath;
    private String loginConfig;
    private String captchaType;
    private String publicScheme;
    private String publicHost;

    /**
     * 场景② 应用代填：登录表单需要按账号连接参数选择的项（如数据库名、实例类型）。
     * <p>只包含 loginConfig.extra 里显式声明要用的键，避免把全部参数下发到浏览器页面。</p>
     */
    @JsonIgnore
    private Map<String, Object> accountParams;
}
