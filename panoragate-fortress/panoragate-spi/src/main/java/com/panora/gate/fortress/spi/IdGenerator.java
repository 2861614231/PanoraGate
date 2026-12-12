package com.panora.gate.fortress.spi;

/**
 * 分布式 ID 生成契约（spi 层）。
 * 协议模块（fortress-protocol-*）通过本接口生成会话/记录 ID，
 * 实现由 core 提供（Snowflake，workerId/datacenterId 在 core 统一配置，避免碰撞）。
 */
public interface IdGenerator {

    long nextId();
}