package com.panora.gate.fortress.domain;

import com.panora.gate.common.core.domain.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;
import java.util.List;

@Data
@EqualsAndHashCode(callSuper = true)
public class BusFortressApplicationTemplateGroup extends BaseEntity {
    private String id;
    private String name;
    private Integer templateCount;
    /** 新增组时可同时绑定选中的模板；编辑组不隐式修改绑定。 */
    private List<String> templateIds;
}
