package com.yuier.yuni.plugin.data.schema;

import lombok.Getter;

import java.lang.reflect.Field;

/**
 * 单个列的定义：持有 Field 引用，缓存列名与 SQL 类型。
 */
@Getter
public class ColumnDef {

    /** Java 字段引用 */
    private final Field field;

    /** 数据库列名（snake_case 或显式指定） */
    private final String columnName;

    /** MySQL 类型字面量，如 "BIGINT"、"VARCHAR(255)"、"DOUBLE"、"LONGBLOB" */
    private final String sqlType;

    /** 是否为主键 */
    private final boolean primaryKey;

    public ColumnDef(Field field, String columnName, boolean primaryKey) {
        this.field = field;
        this.columnName = columnName;
        this.primaryKey = primaryKey;
        this.sqlType = mapJavaTypeToSql(field);
        // 方便反射访问私有字段
        field.setAccessible(true);
    }

    // ---- 类型映射 ----

    private static String mapJavaTypeToSql(Field field) {
        Class<?> type = field.getType();
        if (type == Long.class || type == long.class) {
            return "BIGINT";
        }
        if (type == Integer.class || type == int.class
                || type == Short.class || type == short.class) {
            return "INT";
        }
        if (type == Boolean.class || type == boolean.class) {
            return "TINYINT(1)";
        }
        if (type == String.class) {
            return "VARCHAR(255)";
        }
        if (type == Double.class || type == double.class
                || type == Float.class || type == float.class) {
            return "DOUBLE";
        }
        if (type == byte[].class) {
            return "LONGBLOB";
        }
        throw new IllegalArgumentException(
                "不支持的字段类型: " + type.getName() + " (字段: " + field.getName() + ")");
    }
}
