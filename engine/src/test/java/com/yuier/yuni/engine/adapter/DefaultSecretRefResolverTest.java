package com.yuier.yuni.engine.adapter;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DefaultSecretRefResolverTest {

    @Test
    void readsRotatableFileSecretAndRejectsUnsupportedReference(@TempDir Path dir) throws Exception {
        Path secret = dir.resolve("token");
        Files.writeString(secret, "first-secret\n");
        DefaultSecretRefResolver resolver = new DefaultSecretRefResolver();
        assertEquals("first-secret", resolver.resolve("file:" + secret));
        Files.writeString(secret, "rotated-secret\n");
        assertEquals("rotated-secret", resolver.resolve("file:" + secret));
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve("plain:text"));
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve("file:" + dir.resolve("missing")));
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve("env:YUNI_TEST_MISSING_SECRET_VAR"));
    }
}
