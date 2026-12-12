package com.panora.gate.fortress.config;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods=false)
@MapperScan("com.panora.gate.fortress.mapper")
public class FortressCoreConfiguration { }
