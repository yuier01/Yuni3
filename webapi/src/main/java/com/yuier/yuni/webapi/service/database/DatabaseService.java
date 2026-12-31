package com.yuier.yuni.webapi.service.database;

import com.yuier.yuni.webapi.dto.database.TableDataResp;
import com.yuier.yuni.webapi.dto.database.TableInfo;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 数据库查看服务。
 * 只读浏览 MySQL 业务表。仅允许查看固定白名单中的 Yuni3 表，不暴露
 * flyway_schema_history、information_schema 或账号数据。
 */
@Service
@RequiredArgsConstructor
public class DatabaseService {

    private final JdbcTemplate jdbcTemplate;

    static final Set<String> ALLOWED_TABLES = Set.of(
            "receive_message",
            "plugin_call",
            "group_plugin_ability",
            "group_user_plugin_permission",
            "user_steam_id",
            "group_mc_server",
            "daily_news_group_enable");

    /**
     * 列出所有用户表。
     * @return 表信息列表
     */
    public List<TableInfo> listTables() {
        List<String> tableNames = jdbcTemplate.queryForList(
                "SELECT table_name FROM information_schema.tables "
                        + "WHERE table_schema = DATABASE() AND table_type = 'BASE TABLE' "
                        + "ORDER BY table_name",
                String.class);

        List<TableInfo> result = new ArrayList<>();
        for (String name : tableNames) {
            if (!ALLOWED_TABLES.contains(name)) {
                continue;
            }
            Long count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM " + quoteIdentifier(name), Long.class);
            result.add(new TableInfo(name, count != null ? count : 0L));
        }
        return result;
    }

    /**
     * 分页查询表数据。
     * @param tableName 表名
     * @param page      页码
     * @param size      每页条数
     * @return 表数据
     */
    public TableDataResp queryTable(String tableName, int page, int size) {
        requireAllowedTable(tableName);
        // 1. 获取列信息
        List<String> columns = new ArrayList<>(new LinkedHashSet<>(jdbcTemplate.queryForList(
                "SELECT column_name FROM information_schema.columns "
                        + "WHERE table_schema = DATABASE() AND table_name = ? "
                        + "ORDER BY ordinal_position",
                String.class,
                tableName)));

        // 2. 查询数据
        int offset = (page - 1) * size;
        String quotedTable = quoteIdentifier(tableName);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT * FROM " + quotedTable + " ORDER BY `id` LIMIT ? OFFSET ?", size, offset);

        // 3. 总数
        Long total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + quotedTable, Long.class);

        return new TableDataResp(columns, rows, total != null ? total : 0L);
    }

    private static void requireAllowedTable(String tableName) {
        if (tableName == null || !ALLOWED_TABLES.contains(tableName)) {
            throw new IllegalArgumentException("不允许查看该数据表: " + tableName);
        }
    }

    private static String quoteIdentifier(String identifier) {
        return "`" + identifier.replace("`", "``") + "`";
    }
}
