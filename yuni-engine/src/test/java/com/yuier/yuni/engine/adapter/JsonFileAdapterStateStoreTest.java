package com.yuier.yuni.engine.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.yuier.yuni.core.bot.BotKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsonFileAdapterStateStoreTest {

    @TempDir
    Path temporary;

    private final ObjectMapper mapper = new ObjectMapper()
            .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);

    @Test
    void roundTripsDesiredStatesAndDistinguishesUninitializedFromEmpty() throws Exception {
        Path file = temporary.resolve("state/adapter-instances.json");
        JsonFileAdapterStateStore store = new JsonFileAdapterStateStore(file, mapper);
        assertTrue(store.load().isEmpty(), "文件不存在表示尚未初始化");

        Map<String, Object> configuration = new LinkedHashMap<>();
        configuration.put("url", "ws://127.0.0.1:1");
        configuration.put("token", "secret-token");
        configuration.put("heartbeat_interval", 5000);
        configuration.put("nested", Map.of("option", true));
        AdapterInstanceSpec spec = new AdapterInstanceSpec(
                "main", "onebot", BotKey.of("onebot", "10001"), configuration);
        AdapterDesiredState enabled = new AdapterDesiredState(spec, true, 3);
        AdapterDesiredState disabled = new AdapterDesiredState(
                new AdapterInstanceSpec("backup", "onebot", BotKey.of("onebot", "10002"), Map.of("url", "ws://b")),
                false, 1);

        store.save(List.of(enabled, disabled));
        assertEquals(Optional.of(List.of(enabled, disabled)), store.load());
        try (Stream<Path> files = Files.list(file.getParent())) {
            assertEquals(List.of(file), files.toList(), "原子写入后不应留下临时文件");
        }

        store.save(List.of());
        assertEquals(Optional.of(List.of()), store.load());
        assertTrue(Files.isRegularFile(file));
    }

    @Test
    void malformedOrUnsupportedFilesFailLoudlyInsteadOfLookingEmpty() throws Exception {
        Path file = temporary.resolve("adapter-instances.json");
        JsonFileAdapterStateStore store = new JsonFileAdapterStateStore(file, mapper);
        Files.writeString(file, "{not-json");
        assertThrows(IOException.class, store::load);

        Files.writeString(file, "{\"version\":99,\"instances\":[]}");
        IOException versionError = assertThrows(IOException.class, store::load);
        assertTrue(versionError.getMessage().contains("版本"));

        Files.writeString(file, "{\"version\":1}");
        assertThrows(IOException.class, store::load);
    }
}
