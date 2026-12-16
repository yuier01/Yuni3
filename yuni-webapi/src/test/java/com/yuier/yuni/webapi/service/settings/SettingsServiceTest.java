package com.yuier.yuni.webapi.service.settings;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SettingsServiceTest {
    @Test
    void mergesExternalSpringConfigAndMasksSecrets(@TempDir Path dir) throws Exception {
        Path config = dir.resolve("application-prod.yml");
        Files.writeString(config, "bot:\n  qq: 123456\n  nickname: Yuni\nyuni:\n  protocol:\n    onebot:\n      token: super-secret-value\n");
        SettingsService service = new SettingsService();
        ReflectionTestUtils.setField(service, "activeProfile", "prod");
        ReflectionTestUtils.setField(service, "configLocation", config.toString());
        Map<String, Object> result = service.getConfig();
        Map<?, ?> bot = (Map<?, ?>) result.get("bot");
        assertEquals(123456, bot.get("qq"));
        assertEquals("Yuni", bot.get("nickname"));
        Map<?, ?> yuni = (Map<?, ?>) result.get("yuni");
        Map<?, ?> protocol = (Map<?, ?>) yuni.get("protocol");
        Map<?, ?> onebot = (Map<?, ?>) protocol.get("onebot");
        assertEquals("su****ue", onebot.get("token"));
        String rendered = result.toString();
        assertTrue(rendered.contains("su****ue"), rendered);
        assertTrue(!rendered.contains("super-secret-value"));
    }
}
