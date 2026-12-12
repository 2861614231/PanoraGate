package com.panora.gate.fortress.spi;

/**
 * 托管账号参数定义提供者。
 *
 * <p>协议模块通过 {@link FortressProtocol} 声明自己的登录参数。</p>
 */
public interface AccountParamSchemaProvider {

    /** 协议标识（小写）。 */
    String protocol();

    /** 该协议的参数定义。 */
    AccountParamSchema schema();
}
