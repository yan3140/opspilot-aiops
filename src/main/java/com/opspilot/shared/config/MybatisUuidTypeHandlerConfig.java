package com.opspilot.shared.config;

import com.opspilot.shared.persistence.UuidTypeHandler;
import com.baomidou.mybatisplus.autoconfigure.ConfigurationCustomizer;
import java.util.UUID;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.type.JdbcType;
import org.springframework.context.annotation.Bean;

/**
 * 仅为 UUID 注册 JDBC 映射。不能扫描整个 persistence 包：其中 JSONB Handler 的泛型类型是 Object，
 * 一旦全局注册会抢占普通 String 参数的处理，造成 PostgreSQL 类型错误。
 */
@org.springframework.context.annotation.Configuration
public class MybatisUuidTypeHandlerConfig {

    @Bean
    ConfigurationCustomizer uuidTypeHandlerConfigurationCustomizer() {
        return configuration -> registerUuidTypeHandler(configuration);
    }

    private void registerUuidTypeHandler(Configuration configuration) {
        configuration.getTypeHandlerRegistry().register(UUID.class, JdbcType.OTHER, UuidTypeHandler.class);
    }
}
