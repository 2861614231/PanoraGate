package com.panora.gate.fortress.domain;

import com.panora.gate.common.core.domain.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** 第三方客户端工具版本及其加密明文模板。 */
@Data
@EqualsAndHashCode(callSuper = true)
public class BusFortressClientToolVersion extends BaseEntity {
    private static final long serialVersionUID = 1L;

    private String id;

    /** 二级工具字典编码。 */
    private Long toolDictCode;

    /** 一级协议字典编码，仅用于查询和展示。 */
    private Long protocolDictCode;

    /** 字典字段，仅用于列表展示和服务端校验。 */
    private String toolCode;
    private String toolName;
    private String toolStatus;
    private String protocol;
    private String protocolName;
    private String protocolStatus;

    @NotBlank(message = "版本名称不能为空")
    @Size(max = 64, message = "版本名称不能超过64个字符")
    private String versionName;

    @NotBlank(message = "加密明文模板不能为空")
    @Size(max = 2000, message = "加密明文模板不能超过2000个字符")
    private String argumentTemplate;

    private Integer sort;

    @Pattern(regexp = "^[01]$", message = "版本状态不正确")
    private String status;
}
