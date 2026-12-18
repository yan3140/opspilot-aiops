package com.opspilot.alert.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** 注册告警接入与异步统计刷库配置属性。 */
@Configuration
@EnableConfigurationProperties({AlertSuppressionProperties.class, AlertStatsFlushProperties.class})
public class AlertConfiguration {
}
