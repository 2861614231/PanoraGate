package com.panora.gate.fortress.domain;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

/** 角色应用绑定下的账号授权关系。 */
@Data
public class BusFortressRoleApplicationAccount {
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long id;

    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long roleApplicationId;

    private String accountId;
}
