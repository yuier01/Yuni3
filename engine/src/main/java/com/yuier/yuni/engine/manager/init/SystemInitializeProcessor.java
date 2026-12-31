package com.yuier.yuni.engine.manager.init;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * @Title: SystemInitializeProcessor
 * @Author yuier
 * @Package com.yuier.yuni.engine.manager.init
 * @Date 2025/12/24 15:19
 * @description: 系统初始化
 */

@Component
@Slf4j
@RequiredArgsConstructor
public class SystemInitializeProcessor {

    private final JdbcTemplate jdbcTemplate;

    /**
     * 确认 MySQL 已可连接且至少有一张业务表。
     *
     * <p>表结构由 Flyway 在应用上下文启动阶段创建和校验；这里不再创建本地
     * 数据库文件，避免数据源配置错误时“本地文件创建成功、实际库不可用”的假成功。</p>
     */
    public void verifyDatabase() {
        Integer result = jdbcTemplate.queryForObject("SELECT 1", Integer.class);
        if (result == null || result != 1) {
            throw new IllegalStateException("MySQL 连通性检查失败");
        }
        Integer tableCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM information_schema.tables "
                        + "WHERE table_schema = DATABASE() AND table_name IN "
                        + "('receive_message', 'plugin_call', 'group_plugin_ability', "
                        + "'group_user_plugin_permission', 'user_steam_id', "
                        + "'group_mc_server', 'daily_news_group_enable')",
                Integer.class);
        if (tableCount == null || tableCount < 7) {
            throw new IllegalStateException(
                    "MySQL Schema 不完整：期望至少 7 张业务表，实际 " + tableCount
                            + "。请先执行版本化迁移。");
        }
        log.info("MySQL 连接与 Schema 校验通过（{} 张业务表）", tableCount);
    }
}
