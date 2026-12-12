package com.panora.gate.fortress.spi;

/**
 * 协议服务器生命周期契约（spi 层）。
 * 各协议模块实现本接口提供协议入口服务器；core 启动时收集全部
 * ProtocolServerLifecycle bean，统一绑定端口（冲突检测）、统一释放、
 * 统一登记 bus_fortress_endpoint 与对外转发/放行清单。
 */
public interface ProtocolServerLifecycle {

    /** 协议标识（如 mongo、sqlserver），用于端口注册表与日志。 */
    String protocol();

    /** 内部监听端口（默认值 = 标准端口 + 10000，可被配置覆盖）。 */
    int defaultPort();

    /** 是否启用（默认启用，配置 enabled=false 时跳过绑定）。 */
    default boolean enabled() {
        return true;
    }

    /** 启动监听（core 负责在绑定时注入配置端口并做冲突检测）。 */
    void start();

    /** 停止监听、释放端口。 */
    void stop();
}