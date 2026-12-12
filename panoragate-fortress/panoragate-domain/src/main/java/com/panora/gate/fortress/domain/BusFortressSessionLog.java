package com.panora.gate.fortress.domain;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.panora.gate.common.core.domain.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;
import java.util.Date;

/**
 * 堡垒机会话连接日志主对象 bus_fortress_session_log
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class BusFortressSessionLog extends BaseEntity {
    private static final long serialVersionUID = 1L;

    /** 物理主键ID */
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long id;

    /** 会话流水号 (业务主键) */
    private String sessionId;

    /** 系统用户ID */
    @JsonFormat(shape = JsonFormat.Shape.STRING)
    private Long userId;

    /** 资产与组件关联ID */
    private String assetComponentAssocId;

    /** 堡垒机本地资产ID */
    private String fortressAssetId;

    /** 堡垒机本地连接入口ID */
    private String fortressEndpointId;

    /** 实际连接的堡垒机资产IP ID */
    private String fortressAssetIpId;

    /** 连接协议 */
    private String protocol;

    /** 目标登录账号 */
    private String accountUsername;

    /** 本次会话生效的连接参数摘要（如「数据库=app_db · 字符集=utf8mb4」），用于审计回溯连的是哪个库 / 哪种模式 */
    private String paramSummary;

    /** 操作人昵称快照（冗余，避免关联查询） */
    private String nickNameSnapshot;

    /** 以下字段保存连接发生时的审计快照。 */
    private String assetNameSnapshot;
    private String remoteIpSnapshot;
    private Integer remotePortSnapshot;
    private String componentNameSnapshot;

    /** 状态: 0-请求连接, 1-已连接, 2-中断, 3-已关闭, 4-异常 */
    private Integer status;

    /** 创建时间 */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private Date createTime;

    /** 底层实际建立连接的时间 */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private Date connectTime;


    /** 会话释放/断开时间 */
    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private Date disconnectTime;

    /* ================= 业务扩展显示字段（不参与Insert/Update） ================= */
    /** 操作人账号 */
    private String userName;
    /** 操作人昵称 */
    private String nickName;
    /** 目标资产IP */
    private String assetIp;
    /** 目标资产名称 */
    private String assetName;
    /** 组件名称 (如 MySQL, Redis) */
    private String componentName;
}
