package com.yuier.yuni.engine.adapter.artifact;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuier.yuni.core.bot.AdapterProvider;
import com.yuier.yuni.core.bot.BotKey;
import com.yuier.yuni.core.bot.BotMessageInfo;
import com.yuier.yuni.core.bot.BotRegistry;
import com.yuier.yuni.core.bot.MessageTarget;
import com.yuier.yuni.core.bot.YuniBot;
import com.yuier.yuni.core.model.message.MessageChain;
import com.yuier.yuni.engine.adapter.AdapterOperationException;
import com.yuier.yuni.engine.adapter.AdapterInstanceSpec;
import com.yuier.yuni.engine.adapter.AdapterSupervisor;
import com.yuier.yuni.engine.event.BotEventIngress;
import com.yuier.yuni.runtime.module.ModuleHost;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.mock;

class AdapterArtifactRegistryTest {

    @TempDir
    Path temporary;

    @Test
    void scansDropInDirectoryIdempotentlyAndSkipsBrokenArtifacts() throws Exception {
        Path dropIn = temporary.resolve("adapter");
        Files.createDirectories(dropIn);
        Files.copy(buildProviderJar("1.0.0", "dropin"), dropIn.resolve("onebot.zip.jar"),
                StandardCopyOption.REPLACE_EXISTING);
        Files.writeString(dropIn.resolve("broken.jar"), "not a jar");
        Files.writeString(dropIn.resolve("readme.txt"), "ignored");
        AdapterArtifactRegistry registry = new AdapterArtifactRegistry(
                temporary.resolve("artifacts"), new ObjectMapper(), List.of());
        try {
            registry.scanDirectory(dropIn);
            assertEquals(1, registry.list().size());
            assertTrue(registry.list().get(0).active());
            assertEquals("dropin", registry.resolve("echo").createBot(
                    BotKey.of("echo", "1"), Map.of())
                    .sendMessage(mock(MessageTarget.class), mock(MessageChain.class)).getMessageId());
            registry.scanDirectory(dropIn);
            assertEquals(1, registry.list().size(), "重复扫描不能重复安装同一制品");
        } finally {
            registry.close();
        }
    }

    @Test
    void installActivateUpgradeRollbackRestoreAndUninstallProviderArtifacts() throws Exception {
        Path v1 = buildProviderJar("1.0.0", "v1");
        Path v2 = buildProviderJar("2.0.0", "v2");
        Path artifactDir = temporary.resolve("artifacts");
        ObjectMapper mapper = new ObjectMapper();
        AdapterArtifactRegistry registry = new AdapterArtifactRegistry(artifactDir, mapper, List.of());
        AdapterSupervisor supervisor = null;
        BotEventIngress ingress = null;
        try {
            AdapterArtifactInfo first = registry.install(v1);
            assertTrue(first.active(), "协议没有内置实现时，首个安装版本自动启用");
            AdapterArtifactInfo second = registry.install(v2);
            assertFalse(second.active());
            YuniBot v1Bot = registry.resolve("echo").createBot(BotKey.of("echo", "10001"), Map.of());
            assertEquals("v1", v1Bot.sendMessage(mock(MessageTarget.class), mock(MessageChain.class)).getMessageId());
            registry.activate(second.digest());
            YuniBot v2Bot = registry.resolve("echo").createBot(BotKey.of("echo", "10001"), Map.of());
            assertEquals("v2", v2Bot.sendMessage(mock(MessageTarget.class), mock(MessageChain.class)).getMessageId());
            registry.activate(first.digest());
            assertEquals("v1", registry.resolve("echo").createBot(BotKey.of("echo", "1"), Map.of())
                    .sendMessage(mock(MessageTarget.class), mock(MessageChain.class)).getMessageId());

            ModuleHost host = new ModuleHost();
            BotRegistry bots = new BotRegistry();
            ingress = new BotEventIngress(event -> { }, 16, Duration.ofSeconds(1));
            supervisor = new AdapterSupervisor(host, bots, registry, ingress,
                    Duration.ofMillis(500), Duration.ofMillis(200), null);
            AdapterSupervisor activeSupervisor = supervisor;
            AdapterArtifactRegistry currentRegistry = registry;
            AdapterInstanceSpec spec = new AdapterInstanceSpec(
                    "echo-main", "echo", BotKey.of("echo", "10001"), new LinkedHashMap<>());
            supervisor.add(spec);
            var handle = bots.get(spec.botKey());
            assertEquals("v1", handle.sendMessage(mock(MessageTarget.class), mock(MessageChain.class)).getMessageId());

            registry.activate(second.digest());
            AdapterInstanceSpec newSpec = new AdapterInstanceSpec(
                    "echo-main", "echo", BotKey.of("echo", "10001"), Map.of("changed", true));
            supervisor.updateConfiguration("echo-main", newSpec.configuration(), 1);
            assertEquals("v2", handle.sendMessage(mock(MessageTarget.class), mock(MessageChain.class)).getMessageId());
            assertTrue(supervisor.hasLiveInstances("echo"));

            registry.activate(first.digest());
            AdapterArtifactInfo inactiveV2 = registry.list().stream()
                    .filter(info -> info.version().equals("2.0.0")).findFirst().orElseThrow();
            // 激活指针已切回 v1，但 echo-main 仍是 v2 代际，因此 v2 仍被占用。
            assertTrue(supervisor.isArtifactInUse(inactiveV2.digest()));
            assertThrows(AdapterOperationException.class,
                    () -> currentRegistry.uninstall(inactiveV2.digest(), activeSupervisor::isArtifactInUse));
            supervisor.updateConfiguration("echo-main", newSpec.configuration(), 2);
            assertEquals("v1", handle.sendMessage(mock(MessageTarget.class), mock(MessageChain.class)).getMessageId());
            assertFalse(supervisor.isArtifactInUse(inactiveV2.digest()));
            assertTrue(supervisor.hasLiveInstances("echo"));
            // 同协议的实例仍在使用 v1，也不再阻止卸载未被使用的旧版本 v2。
            registry.uninstall(inactiveV2.digest(), activeSupervisor::isArtifactInUse);
            assertFalse(registry.list().stream().anyMatch(info -> info.version().equals("2.0.0")));
            assertTrue(registry.list().stream().anyMatch(info -> info.version().equals("1.0.0") && info.active()));
            assertThrows(AdapterOperationException.class,
                    () -> currentRegistry.uninstall(first.digest(), activeSupervisor::isArtifactInUse),
                    "当前激活版本仍不能卸载");
            supervisor.delete("echo-main");
            assertFalse(supervisor.hasLiveInstances("echo"));

            registry.close();
            AdapterArtifactRegistry restored = new AdapterArtifactRegistry(artifactDir, mapper, List.of());
            registry = restored;
            assertEquals(1, restored.list().size());
            assertTrue(restored.list().get(0).active());
            assertEquals("v1", restored.resolve("echo").createBot(BotKey.of("echo", "1"), Map.of())
                    .sendMessage(mock(MessageTarget.class), mock(MessageChain.class)).getMessageId());
            assertThrows(AdapterOperationException.class,
                    () -> restored.uninstall(first.digest(), ignored -> false));
        } finally {
            if (supervisor != null) {
                supervisor.shutdown();
            }
            if (ingress != null) {
                ingress.close();
            }
            registry.close();
        }
    }

    private Path buildProviderJar(String version, String result) throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assumeTrue(compiler != null, "此测试需要 JDK 编译器");
        Path src = temporary.resolve("src-" + version);
        Path classes = temporary.resolve("classes-" + version);
        Files.createDirectories(src.resolve("fixture"));
        Files.createDirectories(classes);
        String source = """
                package fixture;
                import com.yuier.yuni.core.bot.*;
                import java.lang.reflect.*;
                import java.util.*;
                import java.util.concurrent.*;
                public final class EchoProvider implements AdapterProvider {
                    public String protocolType() { return "echo"; }
                    public YuniBot createBot(BotKey key, Map<String, Object> config) {
                        return (YuniBot) Proxy.newProxyInstance(YuniBot.class.getClassLoader(),
                            new Class[]{YuniBot.class}, (proxy, method, args) -> {
                                return switch (method.getName()) {
                                    case "getStatus" -> BotStatus.ONLINE;
                                    case "connect", "disconnect" -> CompletableFuture.completedFuture(null);
                                    case "getPlatform" -> "echo";
                                    case "getBotId" -> key.botId();
                                    case "sendMessage" -> MessageSentResult.ok("%s");
                                    case "getGroupList", "getGroupInfo", "getGroupMemberList",
                                         "getGroupMemberInfo", "getUserInfo", "getMessage" -> Optional.empty();
                                    default -> defaultValue(method.getReturnType());
                                };
                            });
                    }
                    private static Object defaultValue(Class<?> type) {
                        if (!type.isPrimitive()) return null;
                        if (type == boolean.class) return false;
                        if (type == int.class) return 0;
                        if (type == long.class) return 0L;
                        if (type == double.class) return 0d;
                        if (type == float.class) return 0f;
                        if (type == short.class) return (short) 0;
                        if (type == byte.class) return (byte) 0;
                        if (type == char.class) return '\\0';
                        return null;
                    }
                }
                """.formatted(result);
        Path sourceFile = src.resolve("fixture/EchoProvider.java");
        Files.writeString(sourceFile, source);
        URI location = AdapterProvider.class.getProtectionDomain().getCodeSource().getLocation().toURI();
        ByteArrayOutputStream diagnostics = new ByteArrayOutputStream();
        int code = compiler.run(null, diagnostics, diagnostics,
                "-d", classes.toString(), "-classpath", Path.of(location).toString(), sourceFile.toString());
        assertEquals(0, code, diagnostics.toString(StandardCharsets.UTF_8));
        Path jar = temporary.resolve("echo-" + version + ".jar");
        try (OutputStream output = Files.newOutputStream(jar);
             JarOutputStream archive = new JarOutputStream(output);
             Stream<Path> files = Files.walk(classes)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                archive.putNextEntry(new JarEntry(classes.relativize(file).toString().replace('\\', '/')));
                Files.copy(file, archive);
                archive.closeEntry();
            }
            archive.putNextEntry(new JarEntry(AdapterArtifactRegistry.MANIFEST_ENTRY));
            archive.write(("{\"id\":\"echo-adapter\",\"version\":\"" + version
                    + "\",\"protocol_type\":\"echo\",\"provider_class\":\"fixture.EchoProvider\"}")
                    .getBytes(StandardCharsets.UTF_8));
            archive.closeEntry();
        }
        return jar;
    }
}
