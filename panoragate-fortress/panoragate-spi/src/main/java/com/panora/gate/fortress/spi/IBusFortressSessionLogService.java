package com.panora.gate.fortress.spi;

import com.panora.gate.fortress.domain.BusFortressSessionLog;

import java.util.List;

/**
 * 会话日志契约（spi 层）。
 * 协议模块（fortress-protocol-*）通过本接口记录/查询会话日志，实现由 core 提供。
 */
public interface IBusFortressSessionLogService {
    BusFortressSessionLog selectBusFortressSessionLogById(Long id);
    BusFortressSessionLog selectBusFortressSessionLogBySessionId(String sessionId);
    List<BusFortressSessionLog> selectBusFortressSessionLogList(BusFortressSessionLog busFortressSessionLog);
    int insertBusFortressSessionLog(BusFortressSessionLog busFortressSessionLog);
    int updateBusFortressSessionLog(BusFortressSessionLog busFortressSessionLog);

    /**
     * 【业务约束】会话日志为审计数据，禁止删除。
     * 实现层（core）一律抛出 ServiceException 拒绝执行，调用方不应依赖删除行为。
     */
    int deleteBusFortressSessionLogByIds(Long[] ids);
}