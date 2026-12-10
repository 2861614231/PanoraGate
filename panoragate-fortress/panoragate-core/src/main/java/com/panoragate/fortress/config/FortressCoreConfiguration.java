package com.panoragate.fortress.config;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods=false)
@MapperScan("com.panoragate.fortress.mapper")
public class FortressCoreConfiguration { }
