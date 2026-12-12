package com.panora.gate.fortress.domain;

import com.panora.gate.common.core.domain.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 用户维护的第三方客户端工具绝对路径。 */
@Data
@EqualsAndHashCode(callSuper = true)
public class BusFortressUserTool extends BaseEntity {
    private static final long serialVersionUID = 1L;

    private String id;
    private Long userId;

    @NotBlank(message = "工具路径不能为空")
    @Size(max = 1000, message = "工具路径不能超过1000个字符")
    private String toolPath;

    @NotBlank(message = "请选择工具版本")
    private String toolVersionId;

    /** 字典和版本字段，仅用于“我的工具”列表展示。 */
    private Long toolDictCode;
    private Long protocolDictCode;
    private String toolCode;
    private String toolName;
    private String protocol;
    private String protocolName;
    private String versionName;
    private Integer sort;
    private String toolStatus;
    private String versionStatus;
}
