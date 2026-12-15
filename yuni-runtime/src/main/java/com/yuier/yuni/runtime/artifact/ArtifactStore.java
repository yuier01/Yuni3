package com.yuier.yuni.runtime.artifact;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;

/**
 * 内容寻址的模块制品库。
 *
 * <p>对外只保存字节副本并以 SHA-256 命名，不原地覆盖已有文件。这样同一模块
 * 的多个版本可以并存，运行中的代际也可以固定引用某个摘要，而不受后来安装行为影响。</p>
 */
public final class ArtifactStore {

    private static final int BUFFER_SIZE = 8192;

    private final Path root;

    public ArtifactStore(Path root) throws IOException {
        this.root = Objects.requireNonNull(root, "root").toAbsolutePath().normalize();
        Files.createDirectories(this.root);
    }

    public Path root() {
        return root;
    }

    /**
     * 把来源文件的字节复制进制品库。相同内容只保留一份；调用完成后临时文件会被清理。
     */
    public StoredArtifact store(Path source) throws IOException {
        Path sourceFile = Objects.requireNonNull(source, "source").toAbsolutePath().normalize();
        if (!Files.isRegularFile(sourceFile)) {
            throw new NoSuchFileException(sourceFile.toString(), null, "模块制品不是普通文件");
        }
        if (Files.size(sourceFile) == 0) {
            throw new IOException("模块制品不能为空: " + sourceFile);
        }

        Path temp = Files.createTempFile(root, ".artifact-", ".tmp");
        try {
            MessageDigest sha256 = sha256();
            long size = 0;
            try (InputStream in = Files.newInputStream(sourceFile);
                 OutputStream out = Files.newOutputStream(temp, StandardOpenOption.WRITE,
                         StandardOpenOption.TRUNCATE_EXISTING)) {
                byte[] buffer = new byte[BUFFER_SIZE];
                int read;
                while ((read = in.read(buffer)) >= 0) {
                    if (read == 0) {
                        continue;
                    }
                    sha256.update(buffer, 0, read);
                    out.write(buffer, 0, read);
                    size += read;
                }
            }
            if (size == 0) {
                throw new IOException("读取模块制品时没有得到内容: " + sourceFile);
            }
            String digest = HexFormat.of().formatHex(sha256.digest());
            Path target = root.resolve(digest + ".jar");
            moveIntoPlace(temp, target);
            return new StoredArtifact(digest, target, Files.size(target));
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /**
     * 按摘要查找一个已经存储的制品，不验证调用方的来源路径。
     */
    public Optional<StoredArtifact> find(String digest) throws IOException {
        if (digest == null || !digest.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("digest must be 64 lowercase hexadecimal characters");
        }
        Path path = root.resolve(digest + ".jar");
        if (!Files.isRegularFile(path)) {
            return Optional.empty();
        }
        return Optional.of(new StoredArtifact(digest, path, Files.size(path)));
    }

    private void moveIntoPlace(Path temp, Path target) throws IOException {
        if (Files.isRegularFile(target)) {
            return;
        }
        try {
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target);
            }
        } catch (FileAlreadyExistsException ignored) {
            // 另一个调用已经写入相同摘要，保留已有不可变文件。
        } catch (IOException moveError) {
            // Windows 上并发以原子移动覆盖已有目标时可能表现为访问被拒绝。
            if (!Files.isRegularFile(target)) {
                throw moveError;
            }
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM 不提供 SHA-256", e);
        }
    }
}
