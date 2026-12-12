package com.panora.gate.fortress.domain;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonProperty.Access;
import tools.jackson.databind.annotation.JsonDeserialize;
import com.panora.gate.common.core.domain.BaseEntity;
import com.panora.gate.fortress.config.StrictIntegerDeserializer;
import lombok.Data;
import lombok.EqualsAndHashCode;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** HTTP/HTTPS 应用密码代填配置。 */
@Data
@EqualsAndHashCode(callSuper = true)
public class BusFortressApplicationConfig extends BaseEntity {
    private static final long serialVersionUID = 1L;

    private String id;
    private String fortressEndpointId;
    private String fortressAssetIpId;

    @NotBlank(message = "应用名称不能为空")
    @Size(max = 128, message = "应用名称不能超过128个字符")
    private String applicationName;

    @NotNull(message = "代理端口不能为空")
    @Min(value = 1, message = "代理端口范围应为1-65535")
    @Max(value = 65535, message = "代理端口范围应为1-65535")
    @JsonDeserialize(using = StrictIntegerDeserializer.class)
    private Integer proxyPort;
    /** 对外代理访问协议，默认兼容历史配置使用 HTTP。 */
    private String publicScheme;
    private String loginPath;
    private String loginConfig;
    private String captchaType;
    private Boolean enabled;

    /** HTTPS 证书 PEM 内容，仅允许写入，不通过查询接口返回。 */
    @JsonProperty(access = Access.WRITE_ONLY)
    private String sslCertificate;

    /** HTTPS 私钥 PEM 内容，仅允许写入，不通过查询接口返回。 */
    @JsonProperty(access = Access.WRITE_ONLY)
    @lombok.ToString.Exclude
    private String sslCertificateKey;

    /** 查询时仅返回是否已配置证书，避免把私钥回传到浏览器。 */
    private Boolean certificateConfigured;
}
