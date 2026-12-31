package com.yuier.yuni.application;

import com.yuier.yuni.core.enums.UserPermission;
import com.yuier.yuni.engine.manager.init.SystemInitializeRunner;
import com.yuier.yuni.event.domain.entity.ReceiveMessageEntity;
import com.yuier.yuni.event.service.ReceiveMessageService;
import com.yuier.yuni.permission.domain.entity.GroupUserPluginPermissionEntity;
import com.yuier.yuni.permission.service.GroupUserPluginPermissionService;
import com.yuier.yuni.plugin.domain.entity.GroupPluginAbilityEntity;
import com.yuier.yuni.plugin.service.GroupPluginAbilityService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证 MyBatis-Plus 对真实 MySQL 的写入、查询、枚举和唯一约束行为。
 * 只允许在通过 YUNI_MYSQL_IT=true 显式启用的测试库上运行。
 */
@EnabledIfEnvironmentVariable(named = "YUNI_MYSQL_IT", matches = "true")
@SpringBootTest(classes = YuniApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class MybatisDataLayerIntegrationTest {

    @MockBean
    private SystemInitializeRunner systemInitializeRunner;

    @Autowired
    private ReceiveMessageService receiveMessageService;
    @Autowired
    private GroupPluginAbilityService abilityService;
    @Autowired
    private GroupUserPluginPermissionService permissionService;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @DynamicPropertySource
    static void isolatedTestDatabase(DynamicPropertyRegistry registry) {
        String host = env("MYSQL_HOST", "127.0.0.1");
        String port = env("MYSQL_PORT", "3306");
        String database = env("MYSQL_TEST_DATABASE", "yuni3_test");
        String jdbc = "jdbc:mysql://" + host + ":" + port + "/" + database
                + "?useSSL=false&allowPublicKeyRetrieval=true&characterEncoding=utf8"
                + "&connectionTimeZone=Asia/Shanghai";
        registry.add("spring.datasource.url", () -> jdbc);
        registry.add("spring.datasource.username", () -> env("MYSQL_USERNAME", "yuni3_app"));
        registry.add("spring.datasource.password", () -> env("MYSQL_PASSWORD", ""));
        registry.add("spring.flyway.url", () -> jdbc);
        registry.add("spring.flyway.user", () -> env("MYSQL_MIGRATOR_USERNAME", "yuni3_migrator"));
        registry.add("spring.flyway.password", () -> env("MYSQL_MIGRATOR_PASSWORD", ""));
        registry.add("spring.flyway.enabled", () -> "true");
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    @BeforeEach
    void removePreviousTestRows() {
        jdbcTemplate.update("DELETE FROM receive_message WHERE group_id = ?", 987_654_321_012L);
        jdbcTemplate.update("DELETE FROM group_plugin_ability WHERE group_id = 0 AND plugin_id = ?", "it-plugin");
        jdbcTemplate.update("DELETE FROM group_user_plugin_permission WHERE group_id = ?", 987_654_321_012L);
    }

    @Test
    void mybatisReadsAndWritesReceiveMessagesOnMysql() {
        long now = Instant.now().getEpochSecond();
        long groupId = 987_654_321_012L;
        long messageId = 2_147_393_001L;

        ReceiveMessageEntity entity = new ReceiveMessageEntity();
        entity.setTimeStamp(now);
        entity.setFormatTime("2026-12-31 21:00:00");
        entity.setSelfId(3_557_522_925L);
        entity.setMessageType("group");
        entity.setSubType("normal");
        entity.setMessageId(messageId);
        entity.setSenderId(3_572_049_291L);
        entity.setSenderName("集成测试");
        entity.setRole("member");
        entity.setToLogStr("集成测试日志");
        entity.setRawMessage("集成测试原始消息");
        entity.setGroupId(groupId);
        entity.setMessageFormat("array");
        entity.setRealId(messageId);
        entity.setIsPlainText(true);
        entity.setIsSelfSent(false);
        entity.setMessageSegments("[{\"type\":\"text\",\"data\":{\"text\":\"集成测试\"}}]");
        receiveMessageService.saveEvent(entity);
        assertNotNull(entity.getId());

        List<ReceiveMessageEntity> messages = receiveMessageService.listMessagesByGroup(groupId, 1, 10);
        assertEquals(1, messages.size());
        assertEquals(3_572_049_291L, messages.get(0).getSenderId());
        assertEquals(messageId, messages.get(0).getMessageId());
        assertEquals(1, receiveMessageService.countMessagesByGroup(groupId));
        assertTrue(receiveMessageService.countTodayMessages() >= 1);
        assertTrue(receiveMessageService.countTodayActiveGroups() >= 1);

        Long nullFlagRows = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM receive_message WHERE group_id = ? AND is_command IS NULL",
                Long.class, groupId);
        assertEquals(1L, nullFlagRows);
    }

    @Test
    void mybatisHandlesScopeBooleanAndUniqueConstraintOnMysql() {
        String pluginId = "it-plugin";
        abilityService.enablePlugin(0L, pluginId);
        assertEquals(Boolean.TRUE, abilityService.getPluginAbility(0L, pluginId));

        abilityService.disablePlugin(0L, pluginId);
        assertEquals(Boolean.FALSE, abilityService.getPluginAbility(0L, pluginId));
        // 同一 (group_id, plugin_id) 不能绕过唯一约束重复插入。
        Integer countBefore = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM group_plugin_ability WHERE group_id = 0 AND plugin_id = ?",
                Integer.class, pluginId);
        assertEquals(1, countBefore);
        GroupPluginAbilityEntity duplicate = new GroupPluginAbilityEntity(null, 0L, pluginId, true);
        boolean failed = false;
        try {
            abilityService.save(duplicate);
        } catch (RuntimeException ex) {
            failed = true;
        }
        assertTrue(failed);
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM group_plugin_ability WHERE group_id = 0 AND plugin_id = ?",
                Integer.class, pluginId));
    }

    @Test
    void mybatisMapsPermissionEnumOnMysql() {
        long groupId = 987_654_321_012L;
        long userId = 3_572_049_291L;
        String pluginId = "it-permission";
        permissionService.save(new GroupUserPluginPermissionEntity(
                null, groupId, pluginId, userId, UserPermission.MASTER));
        assertEquals(UserPermission.MASTER, permissionService.getUserPermission(userId, groupId, pluginId));
    }
}
