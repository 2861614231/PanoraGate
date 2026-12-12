package com.panora.gate.fortress.domain;

import com.panora.gate.common.core.domain.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;
import java.util.List;

/** 可复用的应用登录配置，不包含资源地址或凭据。 */
@Data
@EqualsAndHashCode(callSuper = true)
public class BusFortressApplicationTemplate extends BaseEntity {
    private String id;
    private String name;
    private String captchaType;
    private String loginConfig;
    /** 查询条件及列表展示字段，不入模板表。 */
    private String groupId;
    private List<String> groupNames;
}
