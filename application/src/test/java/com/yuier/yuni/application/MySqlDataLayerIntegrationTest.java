package com.yuier.yuni.application;

import com.yuier.yuni.plugin.data.CrudRepository;
import com.yuier.yuni.plugin.data.PluginDataService;
import com.yuier.yuni.plugin.data.annotation.Id;
import com.yuier.yuni.plugin.data.annotation.Table;
import com.yuier.yuni.plugin.data.schema.TableSchema;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 使用真实 MySQL + Flyway 的集成测试。
 *
 * <p>默认跳过；设置 YUNI_MYSQL_IT=true 并提供测试库的迁移账号和应用账号后执行。
 * 测试只操作 yuni3_test，Flyway clean 会删除该库中的表，绝不能指向正式库。</p>
 */
@EnabledIfEnvironmentVariable(named = "YUNI_MYSQL_IT", matches = "true")
public class MySqlDataLayerIntegrationTest {

    private static String jdbcUrl;
    private static String migratorUser;
    private static String migratorPassword;
    private static String appUser;
    private static String appPassword;
    private static DriverManagerDataSource appDataSource;
    private static DriverManagerDataSource migratorDataSource;

    @BeforeAll
    static void migrateTestDatabase() {
        String host = env("MYSQL_HOST", "127.0.0.1");
        String port = env("MYSQL_PORT", "3306");
        String database = env("MYSQL_TEST_DATABASE", "yuni3_test");
        jdbcUrl = "jdbc:mysql://" + host + ":" + port + "/" + database
                + "?useSSL=false&allowPublicKeyRetrieval=true&characterEncoding=utf8"
                + "&connectionTimeZone=Asia/Shanghai";
        migratorUser = env("MYSQL_MIGRATOR_USERNAME", "yuni3_migrator");
        migratorPassword = env("MYSQL_MIGRATOR_PASSWORD", "");
        appUser = env("MYSQL_USERNAME", "yuni3_app");
        appPassword = env("MYSQL_PASSWORD", "");
        assertFalse(migratorPassword.isBlank(), "MYSQL_MIGRATOR_PASSWORD 不能为空");
        assertFalse(appPassword.isBlank(), "MYSQL_PASSWORD 不能为空");

        Flyway flyway = Flyway.configure()
                .dataSource(jdbcUrl, migratorUser, migratorPassword)
                .locations("classpath:db/migration")
                .cleanDisabled(false)
                .load();
        flyway.clean();
        flyway.migrate();

        appDataSource = new DriverManagerDataSource(jdbcUrl, appUser, appPassword);
        migratorDataSource = new DriverManagerDataSource(jdbcUrl, migratorUser, migratorPassword);
    }

    @Test
    void flywayBaselineStores64BitIdsAndLongMessages() {
        JdbcTemplate jdbc = new JdbcTemplate(appDataSource);
        Integer tableCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.tables "
                        + "WHERE table_schema = DATABASE() AND table_name IN "
                        + "('receive_message','plugin_call','group_plugin_ability',"
                        + "'group_user_plugin_permission','user_steam_id',"
                        + "'group_mc_server','daily_news_group_enable')",
                Integer.class);
        assertEquals(7, tableCount);

        String largeSegments = "[\"类😀\",\"" + "x".repeat(30_000) + "\"]";
        long senderId = 3_572_049_291L;
        long messageId = 2_147_392_617L;
        jdbc.update("""
                        INSERT INTO receive_message
                        (time_stamp, format_time, self_id, message_type, sub_type, message_id,
                         sender_id, sender_name, `role`, to_log_str, raw_message, group_id,
                         message_format, real_id, is_plain_text, is_self_sent, is_command,
                         message_segments)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                1_797_386_399L, "2026-12-16 09:59:59", 3_557_522_925L, "group", "normal",
                messageId, senderId, "测试昵称", "member", "测试输入", "测试原始消息", null,
                "array", null, 1, 0, null, largeSegments);

        Long storedSenderId = jdbc.queryForObject(
                "SELECT sender_id FROM receive_message WHERE message_id = ?", Long.class, messageId);
        String storedSegments = jdbc.queryForObject(
                "SELECT message_segments FROM receive_message WHERE message_id = ?", String.class, messageId);
        assertEquals(senderId, storedSenderId);
        assertEquals(largeSegments, storedSegments);
        assertEquals(30_000 + "[\"类😀\",\"".length() + 2, storedSegments.length());
    }

    @Test
    void pluginOrmUsesMysqlDialectGeneratedKeysAndUpdates() {
        new JdbcTemplate(migratorDataSource).execute("""
                CREATE TABLE `it_plugin_item` (
                    `id` BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
                    `user_id` BIGINT NULL,
                    `name` VARCHAR(255) NULL,
                    `enabled` TINYINT(1) NULL
                ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
                """);

        // 正式模式：应用账号无 DDL 权限，表由版本化迁移预建，注册实体不得再执行建表。
        PluginDataService dataService = new PluginDataService(appDataSource, false);
        TableSchema schema = dataService.registerEntity(ItPluginItem.class);
        assertTrue(schema.buildCreateTableSql().contains("`id` BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY"));
        assertTrue(schema.buildInsertSql().contains("INSERT INTO `it_plugin_item`"));
        assertTrue(schema.buildPageSql().contains("ORDER BY `id` LIMIT"));
        assertFalse(schema.buildCreateTableSql().contains("AUTOINCREMENT"));

        CrudRepository<ItPluginItem> repository = dataService.getRepository(ItPluginItem.class);
        ItPluginItem item = new ItPluginItem();
        item.setUserId(3_572_049_291L);
        item.setName("中文😀");
        item.setEnabled(true);
        repository.save(item);

        assertNotNull(item.getId());
        assertEquals(1, repository.count());
        ItPluginItem loaded = repository.findById(item.getId());
        assertNotNull(loaded);
        assertEquals(3_572_049_291L, loaded.getUserId());
        assertEquals("中文😀", loaded.getName());
        assertTrue(loaded.getEnabled());

        loaded.setName("updated");
        loaded.setEnabled(false);
        repository.save(loaded);
        assertEquals(1, repository.count());
        assertEquals("updated", repository.findById(item.getId()).getName());
        assertFalse(repository.findById(item.getId()).getEnabled());

        List<ItPluginItem> byUser = dataService.createQueryBuilder(ItPluginItem.class)
                .where("userId", 3_572_049_291L)
                .orderBy("id", "DESC")
                .limit(10)
                .list();
        assertEquals(1, byUser.size());
        assertEquals("updated", byUser.get(0).getName());
        assertEquals(1, repository.findPage(0, 10).size());
        assertEquals(1, dataService.createUpdateBuilder(ItPluginItem.class)
                .set("name", "updated-again")
                .where("userId", 3_572_049_291L)
                .execute());

        repository.deleteByField("userId", 3_572_049_291L);
        assertEquals(0, repository.count());
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    @Table("it_plugin_item")
    public static class ItPluginItem {
        @Id
        private Long id;
        private Long userId;
        private String name;
        private Boolean enabled;

        public Long getId() {
            return id;
        }

        public void setId(Long id) {
            this.id = id;
        }

        public Long getUserId() {
            return userId;
        }

        public void setUserId(Long userId) {
            this.userId = userId;
        }

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public Boolean getEnabled() {
            return enabled;
        }

        public void setEnabled(Boolean enabled) {
            this.enabled = enabled;
        }
    }
}
