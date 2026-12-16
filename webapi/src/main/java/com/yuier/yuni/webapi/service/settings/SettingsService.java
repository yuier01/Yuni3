package com.yuier.yuni.webapi.service.settings;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.yaml.snakeyaml.Yaml;

import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * 系统设置服务。
 * 直接读取 application.yml 文件内容，返回结构化配置树。
 */
@Slf4j
@Service
public class SettingsService {

    @Value("${spring.profiles.active:}")
    private String activeProfile;

    /** Spring Boot 实际使用的外部配置文件或目录，例如 ./config/application-prod.yml。 */
    @Value("${spring.config.location:}")
    private String configLocation;

    /**
     * 获取 application.yml 配置内容（已脱敏）。
     * @return 嵌套的配置树
     */
    public Map<String, Object> getConfig() {
        Map<String, Object> merged = new LinkedHashMap<>();
        merged.putAll(loadYaml("application.yml"));

        // 如果有激活的 profile，合并对应配置文件
        if (activeProfile != null && !activeProfile.isBlank()) {
            for (String profile : activeProfile.split(",")) {
                String profileFile = "application-" + profile.trim() + ".yml";
                try {
                    merge(merged, loadYaml(profileFile));
                } catch (Exception e) {
                    log.debug("无 profile 配置文件: {}", profileFile);
                }
            }
        }

        // 生产镜像通过 --spring.config.location 使用挂载的外部 YAML；
        // 它不在 classpath 中，必须单独读取，否则设置页只能看到空对象。
        if (configLocation != null && !configLocation.isBlank()) {
            for (String location : configLocation.split(",")) {
                merge(merged, loadLocation(location.trim()));
            }
        }

        maskSensitive(merged);
        return merged;
    }

    private Map<String, Object> loadLocation(String raw) {
        String location = raw;
        if (location.startsWith("optional:")) {
            location = location.substring("optional:".length());
        }
        if (location.isBlank()) {
            return Map.of();
        }
        try {
            if (location.startsWith("classpath:")) {
                return loadYaml(location.substring("classpath:".length()).replaceFirst("^/+", ""));
            }
            Path path = location.startsWith("file:")
                    ? Path.of(URI.create(location))
                    : Path.of(location);
            if (Files.isDirectory(path)) {
                Map<String, Object> merged = new LinkedHashMap<>();
                merge(merged, loadPath(path.resolve("application.yml")));
                if (activeProfile != null) {
                    for (String profile : activeProfile.split(",")) {
                        merge(merged, loadPath(path.resolve("application-" + profile.trim() + ".yml")));
                    }
                }
                return merged;
            }
            return loadPath(path);
        } catch (Exception e) {
            log.debug("读取外部配置失败: {}", raw, e);
            return Map.of();
        }
    }

    private Map<String, Object> loadPath(Path path) {
        if (!Files.isRegularFile(path)) {
            return Map.of();
        }
        try (InputStream in = Files.newInputStream(path)) {
            Map<String, Object> data = new Yaml().load(in);
            return data != null ? data : Map.of();
        } catch (Exception e) {
            log.debug("读取配置文件失败: {}", path, e);
            return Map.of();
        }
    }

    @SuppressWarnings("unchecked")
    private void merge(Map<String, Object> target, Map<String, Object> source) {
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            Object incoming = entry.getValue();
            Object existing = target.get(entry.getKey());
            if (incoming instanceof Map<?, ?> incomingMap && existing instanceof Map<?, ?> existingMap) {
                merge((Map<String, Object>) existingMap, (Map<String, Object>) incomingMap);
            } else {
                target.put(entry.getKey(), incoming);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> loadYaml(String filename) {
        try (InputStream in = new ClassPathResource(filename).getInputStream()) {
            Yaml yaml = new Yaml();
            Map<String, Object> data = yaml.load(in);
            return data != null ? data : Map.of();
        } catch (Exception e) {
            log.debug("读取配置文件失败: {}", filename, e);
            return Map.of();
        }
    }

    /**
     * 递归脱敏 password / token / secret 字段。
     */
    @SuppressWarnings("unchecked")
    private void maskSensitive(Map<String, Object> map) {
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();
            if (value instanceof Map) {
                maskSensitive((Map<String, Object>) value);
            } else if (value instanceof String str) {
                if (key.contains("password") || key.contains("token") || key.contains("secret")) {
                    entry.setValue(mask(str));
                }
            }
        }
    }

    private String mask(String value) {
        if (value == null || value.length() <= 4) return "****";
        return value.substring(0, 2) + "****" + value.substring(value.length() - 2);
    }
}
