package com.panora.gate.fortress.vo;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

@Data
public class BusFortressAccountVO {
    private static final long serialVersionUID = 1L;

    /** 账户Id */
    private String id;

    /** 账户 */
    private String account;

    private String assetCompAppId;
    /** 角色与资产组件关系id*/
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long roleCompappId;

    /** 场景④：该绑定的连接参数范围（JSON，空=不限制） */
    private String paramScope;

    /** 展示用：账号所属入口的协议（不落库） */
    private String protocol;

}
