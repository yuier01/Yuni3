package com.yuier.yuni.runtime.artifact;

import java.nio.file.Path;
import java.util.Objects;

/**
 * 已经按内容摘要存入制品的不可变文件。
 *
 * @param digest SHA-256 小写十六进制摘要
 * @param path   制品库中的文件位置
 * @param size   文件字节数
 */
public record StoredArtifact(String digest, Path path, long size) {

    public StoredArtifact {
        Objects.requireNonNull(digest, "digest");
        Objects.requireNonNull(path, "path");
        if (!digest.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("digest must be 64 lowercase hexadecimal characters");
        }
        if (!path.isAbsolute()) {
            throw new IllegalArgumentException("artifact path must be absolute");
        }
        if (size <= 0) {
            throw new IllegalArgumentException("artifact size must be positive");
        }
    }
}
