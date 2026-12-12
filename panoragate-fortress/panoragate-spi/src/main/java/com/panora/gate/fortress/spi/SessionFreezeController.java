package com.panora.gate.fortress.spi;

/**
 * 会话冻结控制契约（spi 层，供 SSH 等协议模块检查/操作"审计员冻结"状态）。
 * 冻结语义：被审计用户终端的输入被挂起（敲了不执行），输出回显/录像/审计照常；
 * 实现由 core 提供（内存注册表，单实例）。
 */
public interface SessionFreezeController {

    /** 当前会话是否被冻结（冻结时输入不透传） */
    boolean isFrozen(String sessionId);

    /** 冻结会话（审计员手动冻结 / 命令审批命中后自动冻结） */
    void freeze(String sessionId);

    /** 解除冻结（审计员恢复 / 命令审批出结果后自动解冻） */
    void unfreeze(String sessionId);
}
