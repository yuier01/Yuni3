package com.yuier.yuni.runtime.artifact;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArtifactStoreTest {

    @TempDir
    Path temporary;

    @Test
    void storesContentByDigestDeduplicatesAndNeverOverwrites() throws Exception {
        ArtifactStore store = new ArtifactStore(temporary.resolve("store"));
        byte[] content = "first-artifact-content".getBytes(StandardCharsets.UTF_8);
        Path firstSource = temporary.resolve("first.jar");
        Path secondSource = temporary.resolve("second.jar");
        Files.write(firstSource, content);
        Files.write(secondSource, content);

        String expectedDigest = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(content));
        StoredArtifact first = store.store(firstSource);
        StoredArtifact second = store.store(secondSource);

        assertEquals(expectedDigest, first.digest());
        assertEquals(content.length, first.size());
        assertEquals(first.digest(), second.digest());
        assertEquals(first.path(), second.path());
        assertEquals(expectedDigest + ".jar", first.path().getFileName().toString());
        assertTrue(first.path().startsWith(store.root()));
        assertEquals(content.length, Files.size(first.path()));
        try (Stream<Path> files = Files.list(store.root())) {
            assertEquals(1, files.count(), "相同内容只保留一份，临时文件必须清理");
        }
        assertEquals(first, store.find(first.digest()).orElseThrow());

        byte[] changed = "second-artifact-content".getBytes(StandardCharsets.UTF_8);
        Files.write(firstSource, changed);
        StoredArtifact third = store.store(firstSource);
        assertNotEquals(expectedDigest, third.digest());
        assertEquals(content.length, store.find(first.digest()).orElseThrow().size());
        assertEquals(changed.length, Files.size(third.path()));
        assertEquals(content.length, Files.size(store.root().resolve(expectedDigest + ".jar")));
    }

    @Test
    void rejectsMissingEmptyAndPathLikeLookupsWithoutCreatingFiles() throws Exception {
        ArtifactStore store = new ArtifactStore(temporary.resolve("store"));
        assertThrows(NoSuchFileException.class, () -> store.store(temporary.resolve("missing.jar")));
        Path empty = temporary.resolve("empty.jar");
        Files.createFile(empty);
        assertThrows(IOException.class, () -> store.store(empty));
        assertTrue(store.find("0".repeat(64)).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> store.find("../" + "0".repeat(61)));
        assertThrows(IllegalArgumentException.class, () -> store.find("ABCDEF"));
        try (Stream<Path> files = Files.list(store.root())) {
            assertEquals(0, files.count());
        }
    }
}
