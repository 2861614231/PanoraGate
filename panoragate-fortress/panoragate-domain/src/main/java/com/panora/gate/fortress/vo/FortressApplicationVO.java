package com.panora.gate.fortress.vo;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

/** 应用配置、授权与登录列表的统一展示对象。 */
@Data
public class FortressApplicationVO {
    private String id;
    private String fortressAssetId;
    private String sourceAssocId;
    private String assetId;
    private String assetName;
    private String assetGroupId;
    private String assetGroupName;
    private String componentName;
    private String protocol;
    private String version;
    private Integer port;
    private String defaultIp;
    private String assetIpId;
    private String assetIp;
    private String ipType;
    private String sourceStatus;
    private Boolean enabled;

    private String configId;
    private String applicationName;
    private Integer proxyPort;
    private String publicScheme;
    private String loginPath;
    private String loginConfig;
    private String captchaType;
    private Boolean configEnabled;

    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long roleApplicationId;
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long roleId;
    private Integer authorizedAccountCount;

    /** 绑定状态快速筛选：bound=已绑定 / unbound=未绑定 / 空=全部 */
    private String bindState;
}
