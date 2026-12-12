package com.panora.gate.fortress.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.util.Date;

/** 当前用户发起应用密码代填登录。 */
@Data
public class FortressApplicationLaunchRequest {
    private String applicationConfigId;
    private String accountId;
    /** 未配置授权账号时临时使用的登录账号，不会写入账号表。 */
    private String account;
    /** 授权账号未保存密码时由用户临时输入的密码，不会写入账号表。 */
    private String password;
    /** 本次应用代填的临时 RSA 密钥标识。 */
    private String keyId;
    /** 由注入脚本使用临时公钥加密的 AES-256 密钥（Base64）。 */
    private String encryptedKey;
    /** 登录前审批工单ID（审批通过后重试登录时携带，后端校验放行）。 */
    private Long approvalId;

    /** 纯授权申请模式：只判断/创建审批工单，不在申请阶段强制选择账号（授权弹窗「申请授权」用）。 */
    private Boolean approvalOnly;

    /* ===== 授权申请参数（命中审批需拦截时，随申请一并提交；沿用 RequestMapper 提取） ===== */

    /** 是否指定账号（前端单选结果）；为空时按 accountId 是否非空推断 */
    private Boolean approvalAccountSpecified;

    /** 使用方式：once=单次审批 / window=时间段审批 */
    private String approvalUsageMode;

    /** 使用时间段起（早于此时间不可使用） */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private Date approvalWindowStart;

    /** 使用时间段止（晚于此时间授权作废） */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private Date approvalWindowEnd;
}
