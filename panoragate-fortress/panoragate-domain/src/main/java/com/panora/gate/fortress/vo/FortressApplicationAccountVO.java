package com.panora.gate.fortress.vo;

import lombok.Data;

/** 应用账号及其在指定角色应用绑定中的授权状态。 */
@Data
public class FortressApplicationAccountVO {
    private String id;
    private String account;
    private Boolean authorized;
    /** 仅标识是否已保存密码，绝不返回密码本身。 */
    private Boolean passwordConfigured;
}
