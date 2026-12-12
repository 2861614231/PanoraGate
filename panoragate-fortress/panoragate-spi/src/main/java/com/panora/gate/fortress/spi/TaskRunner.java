package com.panora.gate.fortress.spi;

import java.util.concurrent.Future;

/**
 * 异步任务执行契约（spi 层）。
 * 协议模块（fortress-protocol-*）通过本接口提交 accept 循环/连接处理任务，
 * 实现由 core 提供（FortressTaskExecutor，隔离线程池与生命周期管理）。
 */
public interface TaskRunner {

    Future<?> submit(Runnable task);

    void execute(Runnable task);
}