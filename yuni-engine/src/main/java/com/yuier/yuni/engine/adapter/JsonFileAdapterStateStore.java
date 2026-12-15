package com.yuier.yuni.engine.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 以单个 JSON 文件保存适配器期望状态。
 *
 * <p>配置中可能包含上游令牌，文件按用户私有权限尽力设置，但不替代密钥管理服务。
 * 写入同目录临时文件后替换目标，避免进程中断留下半份配置；损坏的文件会报错，
 * 不会当成“没有实例”而悄悄启动默认配置。</p>
 */
public final class JsonFileAdapterStateStore implements AdapterDesiredStateStore {

    private static final int FORMAT_VERSION = 1;

    private final Path file;
    private final ObjectMapper objectMapper;

    public JsonFileAdapterStateStore(Path file, ObjectMapper objectMapper) {
        this.file = Objects.requireNonNull(file, "file").toAbsolutePath().normalize();
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
    }

    public Path file() {
        return file;
    }

    @Override
    public synchronized Optional<List<AdapterDesiredState>> load() throws IOException {
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        Document document;
        try {
            document = objectMapper.readValue(Files.readAllBytes(file), Document.class);
        } catch (RuntimeException e) {
            throw new IOException("适配器期望状态文件无法解析: " + file, e);
        }
        if (document == null || document.version() != FORMAT_VERSION) {
            throw new IOException("不支持的适配器期望状态格式版本: " + file);
        }
        if (document.instances() == null) {
            throw new IOException("适配器期望状态文件缺少 instances: " + file);
        }
        return Optional.of(List.copyOf(document.instances()));
    }

    @Override
    public synchronized void save(List<AdapterDesiredState> states) throws IOException {
        Objects.requireNonNull(states, "states");
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Document document = new Document(FORMAT_VERSION, List.copyOf(states));
        byte[] content = objectMapper.writeValueAsBytes(document);
        Path temp = file.resolveSibling(file.getFileName() + ".tmp-" + UUID.randomUUID());
        try {
            Files.write(temp, content);
            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            restrictPermissions(file);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static void restrictPermissions(Path file) {
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException | IOException ignored) {
            // 非 POSIX 文件系统由部署侧限制数据目录访问权限。
        }
    }

    public record Document(int version, List<AdapterDesiredState> instances) {
    }
}
