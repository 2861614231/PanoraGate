package com.panora.gate.fortress.vo;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.panora.gate.common.core.domain.BaseEntity;
import com.panora.gate.common.core.domain.entity.SysDept;
import com.panora.gate.common.core.domain.entity.SysRole;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.util.List;
@Data
@EqualsAndHashCode(callSuper = true)
public class SysUserVO extends BaseEntity {

    private static final long serialVersionUID = 1L;
    /** 角色用户关联ID */
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long roleUserId;
    /** 用户ID */
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long userId;

    /** 部门ID */
    private Long deptId;
    private String deptName;

    /** 用户账号 */
    private String userName;

    /** 用户昵称 */
    private String nickName;

    /** 手机号码 */
    private String phonenumber;

    /** 用户性别 */
    private String sex;


    /** 帐号状态（0正常 1停用） */
    private String status;

    /** 角色名称 */
    private String roleNames;

    /** 部门对象 */
    private SysDept dept;


    /** 角色对象 */
    private List<SysRole> roles;

    /** 角色组 */
    private Long[] roleIds;

    /** 岗位组 */
    private Long[] postIds;

    /** 角色ID */
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long roleId;

}
