package com.yuier.yuni.runtime.artifact;

import com.yuier.yuni.runtime.module.ModuleContext;
import com.yuier.yuni.runtime.module.ModuleDescriptor;
import com.yuier.yuni.runtime.module.ModuleGeneration;
import com.yuier.yuni.runtime.module.ModuleHost;
import com.yuier.yuni.runtime.module.ModuleInstance;
import com.yuier.yuni.runtime.module.ModuleState;
import fixtures.isolated.Dep;
import fixtures.shared.HostContract;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ArtifactIsolationTest {

    @TempDir
    Path temporary;

    @Test
    void sharedContractComesFromParentPrivateDependencyComesFromModuleAndStopsCloseLoader() throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assumeTrue(compiler != null, "此测试需要 JDK 编译器");
        Path sourceDir = temporary.resolve("src");
        Path classesDir = temporary.resolve("classes");
        Files.createDirectories(sourceDir);
        Files.createDirectories(classesDir);
        write(sourceDir, "fixtures/shared/HostContract.java", """
                package fixtures.shared;
                public class HostContract {
                    public String origin() { return "module-copy"; }
                }
                """);
        write(sourceDir, "fixtures/isolated/Dep.java", """
                package fixtures.isolated;
                public class Dep {
                    public String origin() { return "module"; }
                }
                """);
        write(sourceDir, "fixtures/sample/LateClass.java", """
                package fixtures.sample;
                public final class LateClass {}
                """);
        write(sourceDir, "fixtures/sample/ArtifactModule.java", """
                package fixtures.sample;
                import com.yuier.yuni.runtime.module.ModuleInstance;
                import fixtures.shared.HostContract;
                import fixtures.isolated.Dep;
                public final class ArtifactModule implements ModuleInstance {
                    private boolean closed;
                    public String contractOrigin() { return new HostContract().origin(); }
                    public String dependencyOrigin() { return new Dep().origin(); }
                    public boolean isClosed() { return closed; }
                    @Override public void start() {}
                    @Override public void beginDrain() {}
                    @Override public void close() { closed = true; }
                }
                """);
        compile(compiler, sourceDir, classesDir);
        Path jar = temporary.resolve("module-v1.jar");
        packageJar(classesDir, jar);

        ArtifactStore store = new ArtifactStore(temporary.resolve("store"));
        StoredArtifact stored = store.store(jar);
        ModuleClassLoader loader = ModuleClassLoaderFactory.create(stored.path(),
                List.of("fixtures.shared", "com.yuier.yuni.runtime.module"));

        AtomicReference<Object> instance = new AtomicReference<>();
        ModuleHost host = new ModuleHost();
        ModuleGeneration generation = host.create(new ModuleDescriptor("fixture", "1"),
                (ModuleContext context) -> {
                    context.resources().add(loader);
                    Class<?> moduleClass = loader.loadClass("fixtures.sample.ArtifactModule");
                    Object created = moduleClass.getConstructor().newInstance();
                    instance.set(created);
                    return assertInstanceOf(ModuleInstance.class, created);
                });
        Class<?> moduleClass = instance.get().getClass();
        assertSame(loader, moduleClass.getClassLoader());

        generation.start();
        assertEquals(ModuleState.READY, generation.state());
        Method contractOrigin = moduleClass.getMethod("contractOrigin");
        Method dependencyOrigin = moduleClass.getMethod("dependencyOrigin");
        assertEquals("host", contractOrigin.invoke(instance.get()), "共享契约必须使用宿主加载的类");
        assertEquals("module", dependencyOrigin.invoke(instance.get()), "私有依赖必须先查模块自己的 jar");
        assertSame(HostContract.class, loader.loadClass("fixtures.shared.HostContract"));
        assertNotSame(Dep.class, loader.loadClass("fixtures.isolated.Dep"));
        assertEquals("host-parent", new Dep().origin());

        generation.stop(java.time.Duration.ofSeconds(1));
        assertEquals(ModuleState.STOPPED, generation.state());
        assertTrue((Boolean) moduleClass.getMethod("isClosed").invoke(instance.get()));
        assertThrows(ClassNotFoundException.class, () -> loader.loadClass("fixtures.sample.LateClass"));
    }

    private static void write(Path root, String relative, String content) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private void compile(JavaCompiler compiler, Path sourceDir, Path classesDir) throws Exception {
        URI location = ModuleInstance.class.getProtectionDomain().getCodeSource().getLocation().toURI();
        String classpath = Path.of(location).toString();
        List<String> arguments = new ArrayList<>();
        arguments.add("-d");
        arguments.add(classesDir.toString());
        arguments.add("-classpath");
        arguments.add(classpath);
        try (Stream<Path> files = Files.walk(sourceDir)) {
            files.filter(path -> path.toString().endsWith(".java"))
                    .forEach(path -> arguments.add(path.toString()));
        }
        ByteArrayOutputStream diagnostics = new ByteArrayOutputStream();
        int exitCode = compiler.run(null, diagnostics, diagnostics, arguments.toArray(String[]::new));
        assertEquals(0, exitCode, diagnostics.toString(StandardCharsets.UTF_8));
    }

    private static void packageJar(Path classesDir, Path jarFile) throws IOException {
        try (OutputStream output = Files.newOutputStream(jarFile);
             JarOutputStream jar = new JarOutputStream(output);
             Stream<Path> files = Files.walk(classesDir)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                String entryName = classesDir.relativize(file).toString().replace('\\', '/');
                jar.putNextEntry(new JarEntry(entryName));
                Files.copy(file, jar);
                jar.closeEntry();
            }
        }
    }
}
