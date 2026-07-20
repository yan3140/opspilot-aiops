package com.opspilot.shared.persistence;

import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import java.lang.reflect.Field;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.MappedJdbcTypes;
import org.apache.ibatis.type.MappedTypes;
import org.postgresql.util.PGobject;

/**
 * PostgreSQL JSONB 与 Java Map/List 的统一转换器。
 * 写入时必须显式构造 jsonb 类型，否则 PostgreSQL 会把 JSON 文本视为 varchar 并拒绝赋值。
 */
@MappedTypes(Object.class)
@MappedJdbcTypes(value = JdbcType.OTHER, includeNullJdbcType = true)
public class JsonbTypeHandler extends JacksonTypeHandler {

    public JsonbTypeHandler(Class<?> type) {
        super(type);
    }

    /** MyBatis-Plus 需要这个构造器保留字段的泛型信息，例如 Map<String, String>。 */
    public JsonbTypeHandler(Class<?> type, Field field) {
        super(type, field);
    }

    @Override
    public void setNonNullParameter(
        PreparedStatement statement,
        int index,
        Object parameter,
        JdbcType jdbcType
    ) throws SQLException {
        PGobject jsonb = new PGobject();
        jsonb.setType("jsonb");
        jsonb.setValue(toJson(parameter));
        statement.setObject(index, jsonb);
    }
}
