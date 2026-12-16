package com.yuier.yuni.webapi.service.dashboard;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class DashboardMemoryTest {
    @Test
    void usesMemAvailableInsteadOfMemFree(@TempDir Path dir) throws Exception {
        Path meminfo = dir.resolve("meminfo");
        Files.writeString(meminfo, "MemTotal:       16272536 kB\n"
                + "MemFree:          718196 kB\n"
                + "MemAvailable:   11169020 kB\n");
        var usage = DashboardService.readLinuxMemory(meminfo);
        assertEquals(16272536L * 1024, usage.total());
        assertEquals((16272536L - 11169020L) * 1024, usage.used());
    }

    @Test
    void returnsNullForUnavailableCounters(@TempDir Path dir) {
        assertNull(DashboardService.readLinuxMemory(dir.resolve("missing")));
    }
}
