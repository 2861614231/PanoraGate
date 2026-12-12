package com.panora.gate.fortress.domain;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 连接信息（从 core utlis 下沉，2026-08）。
 * Web 终端（webops）与 core 业务共用的传输对象。
 */
@Builder
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ConnectionInfo {
    private Long sessionLogId;
    private Long userId;
    /** 新接口使用堡垒机本地连接入口ID。 */
    private String endpointId;
    /** 新接口使用堡垒机本地资产IP ID。 */
    private String assetIpId;
    /** 兼容旧前端的资产组件关联ID，后端会解析成本地连接入口。 */
    private String assetCompappId;
    private String protocol;  // ssh/rdp/mysql/redis/...
    private String host;
    private int    port;
    private String username;
    private String password;   // 仅手工账号/托管账号未配置密码时提交临时明文
    /** @deprecated 托管账号不再向前端下发密钥；保留字段仅兼容旧请求，服务端忽略。 */
    @Deprecated
    private String secretKey;
    private String version;
    private List<String> allowCommands; // 允许执行的命令，仅 SSH 用，别的协议可忽略
    /* 可选扩展 */
    private String database;  // JDBC 数据库协议使用

    /** 本次连接生效的托管账号连接参数（按协议，已解密；后端解析后回填，前端无需提交） */
    private java.util.Map<String, Object> accountParams;
    /** 连接参数摘要（审计落库用，不含敏感项） */
    private String paramSummary;
    /** 命中的托管账号 id（可追溯） */
    private String accountId;

    private String domain;    // RDP 用
    private int    width;     // RDP 分辨率
    private int    height;
    /** 登录前审批工单ID（审批通过后重试连接时携带，后端校验放行）。 */
    private Long approvalId;
    /** 纯授权申请模式：只判断授权状态（拦截/已授权），不继续账号校验（授权弹窗申请用）。 */
    private Boolean approvalOnly;

    /* ===== 授权申请参数（命中审批需拦截时，随申请一并提交；申请授权弹窗表单） ===== */

    /** 申请授权的托管账号ID；为空 = 不指定账号（目标级，该目标下任意账号可用） */
    private String approvalAccountId;

    /** 是否指定账号（前端单选结果）；为空时按 approvalAccountId 是否非空推断 */
    private Boolean approvalAccountSpecified;

    /** 使用方式：once=单次审批 / window=时间段审批 */
    private String approvalUsageMode;

    /** 使用时间段起（早于此时间不可使用） */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private java.util.Date approvalWindowStart;

    /** 使用时间段止（晚于此时间授权作废） */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private java.util.Date approvalWindowEnd;
}
