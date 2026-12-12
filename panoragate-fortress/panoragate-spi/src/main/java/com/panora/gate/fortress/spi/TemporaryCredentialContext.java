package com.panora.gate.fortress.spi;

import lombok.Data;

/**
 * 客户端临时凭证绑定的服务端连接上下文（spi 层，纯数据）。
 * 由 core 的 ClientLauncher 实现在签发/认证时填充；协议模块只读使用。
 */
@Data
public class TemporaryCredentialContext {
    private Long userId;
    private String operatorUsername;
    private String endpointId;
    private String assetIpId;
    private String protocol;
    private String toolCode;
    private String toolVersionId;
    private String targetUsername;
    private String targetPassword;
    private String database;
    /** 已通过的登录审批工单 id；客户端真正建立目标连接后再消费。 */
    private Long approvalId;
    /** 托管账号 id（用于追溯本次连接使用的账号及其参数） */
    private String accountId;
    /** 本次连接生效的账号连接参数（按协议，已解密；键值对如 database/charset/mode/allowDatabases） */
    private java.util.Map<String, Object> accountParams;
    /** 连接参数摘要（审计落库用，不含敏感项） */
    private String paramSummary;
    private String sourceIp;
    private String passwordSalt;
    private String passwordHash;
    /** mysql_native_password 所需的 SHA-1(password)，不保存临时密码明文。 */
    private String mysqlPasswordHash;
    /** MongoDB SCRAM-SHA-256 服务端材料：salt（Base64）、迭代次数、StoredKey（Base64）、ServerKey（Base64）。 */
    private String scramSalt;
    private Integer scramIterations;
    private String scramStoredKey;
    private String scramServerKey;
    private long expireTime;
}
