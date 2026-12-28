package com.yuier.yuni.plugin.runtime;

import com.yuier.yuni.plugin.api.PluginDescriptor;
import com.yuier.yuni.plugin.api.YuniPlugin;
import com.yuier.yuni.plugin.runtime.load.PluginArtifactLoader;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 回归测试：插件从自己的处理器里重载自身所在 jar 时，不能在卸载排空阶段等待
 * 当前处理器释放工作登记，否则会固定等待 5 秒并报告“在途工作排空超时”。
 */
class SelfReloadTest {

    private static final long DRAIN_TIMEOUT_MILLIS = 5_000;

    @TempDir
    Path tempDir;

    @Test
    void selfReloadIsDeferredUntilCurrentExecutionReleasesWork() throws Exception {
        PluginRuntime runtime = new PluginRuntime(null);
        PluginArtifact artifact = artifact("self", "self.jar");
        runtime.registerArtifact(artifact);
        PluginFiber original = runtime.load(plugin(), artifact, PluginDescriptor.empty());
        String pluginId = original.getId();

        PluginArtifactLoader loader = mock(PluginArtifactLoader.class);
        AtomicInteger inFlightAtReload = new AtomicInteger(-1);
        AtomicReference<PluginFiber> replacement = new AtomicReference<>();
        when(loader.loadArtifact(any(File.class), any(Path.class))).thenAnswer(invocation -> {
            inFlightAtReload.set(original.getModuleGeneration().context().work().inFlight());
            runtime.registerArtifact(artifact);
            PluginFiber next = runtime.load(plugin(), artifact, PluginDescriptor.empty());
            replacement.set(next);
            return List.of(next);
        });
        runtime.bindArtifactLoader(loader);

        long started = System.nanoTime();
        PluginExecutionContext.run(original, () -> {
            List<PluginFiber> result = runtime.reload(pluginId);

            // 处理器还没返回，旧代际必须继续在位，只是把重载登记为延迟动作
            assertTrue(result.isEmpty(), "自重载应返回空列表表示已延迟");
            assertSame(original, runtime.getFibers().byId(pluginId).orElseThrow(),
                    "当前处理器返回前不应卸载旧代际");
        });
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

        assertTrue(elapsedMillis < DRAIN_TIMEOUT_MILLIS - 1_000,
                "自重载应立即返回，不应等满排空超时；实际耗时 " + elapsedMillis + "ms");
        assertEquals(0, inFlightAtReload.get(), "卸载旧代际前，当前调用的工作登记应已释放");
        assertEquals(FiberState.DISPOSED, original.getState());
        assertSame(replacement.get(), runtime.getFibers().byId(pluginId).orElseThrow());
        assertEquals(FiberState.ACTIVE, replacement.get().getState());
        assertEquals(1, runtime.getFibers().getPluginCount());
        verify(loader).loadArtifact(tempDir.resolve("self.jar").toFile(), tempDir);
    }

    @Test
    void reloadOutsidePluginExecutionRemainsSynchronous() throws Exception {
        PluginRuntime runtime = new PluginRuntime(null);
        PluginArtifact artifact = artifact("direct", "direct.jar");
        runtime.registerArtifact(artifact);
        PluginFiber original = runtime.load(plugin(), artifact, PluginDescriptor.empty());
        String pluginId = original.getId();

        PluginArtifactLoader loader = mock(PluginArtifactLoader.class);
        AtomicReference<PluginFiber> replacement = new AtomicReference<>();
        when(loader.loadArtifact(any(File.class), any(Path.class))).thenAnswer(invocation -> {
            runtime.registerArtifact(artifact);
            PluginFiber next = runtime.load(plugin(), artifact, PluginDescriptor.empty());
            replacement.set(next);
            return List.of(next);
        });
        runtime.bindArtifactLoader(loader);

        List<PluginFiber> result = runtime.reload(pluginId);

        assertEquals(1, result.size(), "非插件执行上下文中发起的重载仍应同步返回新 Fiber");
        assertSame(replacement.get(), result.get(0));
        assertNotSame(original, result.get(0));
        assertEquals(FiberState.DISPOSED, original.getState());
        assertEquals(FiberState.ACTIVE, result.get(0).getState());
        assertSame(result.get(0), runtime.getFibers().byId(pluginId).orElseThrow());
    }

    private PluginArtifact artifact(String artifactId, String jarName) throws Exception {
        Files.writeString(tempDir.resolve(jarName), "test placeholder");
        return PluginArtifact.jar(
                artifactId, artifactId, jarName, tempDir.toString(), getClass().getClassLoader());
    }

    private static YuniPlugin plugin() {
        return YuniPlugin.of("Self", ctx -> ctx.onMessage((event, reply) -> { }));
    }
}
