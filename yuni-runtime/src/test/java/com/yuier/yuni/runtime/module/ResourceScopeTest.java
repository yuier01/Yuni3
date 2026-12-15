package com.yuier.yuni.runtime.module;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResourceScopeTest {

    @Test
    void closesResourcesInReverseOrderExactlyOnce() {
        ResourceScope scope = new ResourceScope();
        List<String> closed = new ArrayList<>();
        scope.add(closing(closed, "first"));
        scope.add(closing(closed, "second"));
        scope.onClose(() -> closed.add("action"));
        assertEquals(3, scope.size());

        scope.close();
        assertEquals(List.of("action", "second", "first"), closed);
        assertTrue(scope.isClosed());
        assertEquals(0, scope.size());

        scope.close();
        assertEquals(List.of("action", "second", "first"), closed);
    }

    @Test
    void attemptsEveryResourceAndAggregatesCloseErrors() {
        ResourceScope scope = new ResourceScope();
        List<String> closed = new ArrayList<>();
        scope.add(() -> {
            closed.add("first");
            throw new IllegalStateException("first failed");
        });
        scope.add(() -> closed.add("middle"));
        scope.add(() -> {
            closed.add("last");
            throw new IllegalStateException("last failed");
        });

        RuntimeException failure = assertThrows(RuntimeException.class, scope::close);
        assertEquals(List.of("last", "middle", "first"), closed);
        assertEquals(2, failure.getSuppressed().length);
        assertTrue(failure.getSuppressed()[0].getCause().getMessage().contains("last failed"));
        assertTrue(failure.getSuppressed()[1].getCause().getMessage().contains("first failed"));
    }

    @Test
    void refusesRegistrationsAfterCloseAndClosesALateResource() {
        ResourceScope scope = new ResourceScope();
        scope.close();

        AtomicBoolean lateClosed = new AtomicBoolean(false);
        AutoCloseable late = () -> lateClosed.set(true);
        assertThrows(IllegalStateException.class, () -> scope.add(late));
        assertTrue(lateClosed.get());
        assertThrows(IllegalStateException.class, () -> scope.onClose(() -> {
        }));
        assertEquals(0, scope.size());
    }

    private static AutoCloseable closing(List<String> closed, String name) {
        return () -> closed.add(name);
    }
}
