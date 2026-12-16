package com.yuier.yuni.runtime.module;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModuleHostTest {

    private static final ModuleDescriptor DESCRIPTOR = new ModuleDescriptor("demo-module", "1.0.0");

    @Test
    void normalLifecycleTransitionsAndClosesResourcesInReverseOrder() {
        List<String> events = events();
        AtomicReference<TestModule> held = new AtomicReference<>();
        ModuleHost host = new ModuleHost();
        ModuleGeneration generation = host.create(DESCRIPTOR, context -> {
            TestModule module = new TestModule(context, events);
            module.onStart = ctx -> {
                ctx.resources().add(closeAction(events, "resource-b"));
                ctx.resources().add(closeAction(events, "resource-a"));
            };
            held.set(module);
            return module;
        });

        assertEquals(1, generation.id().value());
        assertEquals(DESCRIPTOR, generation.descriptor());
        assertEquals(ModuleState.CREATED, generation.state());

        generation.start();
        assertEquals(ModuleState.READY, generation.state());
        generation.activate();
        assertEquals(ModuleState.ACTIVE, generation.state());
        generation.activate();
        assertEquals(ModuleState.ACTIVE, generation.state());

        StopResult result = generation.stop(Duration.ofSeconds(1));
        assertEquals(StopOutcome.DRAINED, result.outcome());
        assertEquals(0, result.remainingWork());
        assertEquals(ModuleState.STOPPED, generation.state());
        assertEquals(List.of("start", "begin-drain", "close-module", "resource-a", "resource-b"), events);
        assertEquals(1, held.get().closeCalls);

        assertEquals(StopOutcome.ALREADY_TERMINAL,
                generation.stop(Duration.ofSeconds(1)).outcome());
        assertEquals(1, held.get().closeCalls);
        assertThrows(IllegalStateException.class, generation::activate);
        assertThrows(IllegalStateException.class, generation::start);
        assertTrue(host.generations().isEmpty(), "终止代际不能被宿主继续强引用");
    }

    @Test
    void startFailureClosesModuleAndResourcesWhileKeepingTheOriginalError() {
        List<String> events = events();
        IllegalStateException startFailure = new IllegalStateException("start failed");
        AtomicReference<TestModule> held = new AtomicReference<>();
        ModuleHost host = new ModuleHost();
        ModuleGeneration generation = host.create(DESCRIPTOR, context -> {
            TestModule module = new TestModule(context, events);
            module.onStart = ctx -> {
                ctx.resources().add(closeAction(events, "resource-ok"));
                ctx.resources().add(() -> {
                    events.add("resource-fail");
                    throw new IllegalStateException("resource close failed");
                });
                throw startFailure;
            };
            module.closeFailure = new IllegalStateException("module close failed");
            held.set(module);
            return module;
        });

        ModuleLifecycleException thrown = assertThrows(ModuleLifecycleException.class, generation::start);
        assertSame(startFailure, thrown.getCause());
        assertSame(startFailure, generation.failure().orElseThrow());
        assertTrue(startFailure.getSuppressed().length >= 2);
        assertEquals(ModuleState.FAILED, generation.state());
        assertEquals(List.of("start", "close-module", "resource-fail", "resource-ok"), events);
        assertThrows(IllegalStateException.class, generation::start);
        assertEquals(1, held.get().closeCalls);

        StopResult terminal = generation.stop(Duration.ZERO);
        assertEquals(StopOutcome.ALREADY_TERMINAL, terminal.outcome());
        assertEquals(1, held.get().closeCalls);
    }

    @Test
    void creationFailureClosesResourcesAlreadyRegisteredByTheFactory() {
        ModuleHost host = new ModuleHost();
        AtomicBoolean resourceClosed = new AtomicBoolean(false);
        IOException creationFailure = new IOException("factory failed");

        ModuleLifecycleException thrown = assertThrows(ModuleLifecycleException.class,
                () -> host.create(DESCRIPTOR, context -> {
                    context.resources().add(() -> resourceClosed.set(true));
                    throw creationFailure;
                }));

        assertSame(creationFailure, thrown.getCause());
        assertTrue(resourceClosed.get());
        assertTrue(host.generations().isEmpty());
        ModuleLifecycleException nullFailure = assertThrows(ModuleLifecycleException.class,
                () -> host.create(DESCRIPTOR, context -> null));
        assertInstanceOf(ModuleLifecycleException.class, nullFailure);
        assertTrue(host.generations().isEmpty());
    }

    @Test
    void stopWaitsForRegisteredWorkAndReturnsOnlyAfterItCompletes() throws Exception {
        List<String> events = events();
        AtomicReference<TestModule> held = new AtomicReference<>();
        ModuleHost host = new ModuleHost();
        ModuleGeneration generation = host.create(DESCRIPTOR, context -> {
            TestModule module = new TestModule(context, events);
            held.set(module);
            return module;
        });
        generation.start();
        generation.activate();
        CountDownLatch drainEntered = new CountDownLatch(1);
        held.get().onDrain = drainEntered::countDown;
        WorkTracker.WorkRegistration work = generation.context().work().enter();
        ExecutorService stopper = Executors.newSingleThreadExecutor();
        try {
            Future<StopResult> stopping = stopper.submit(() -> generation.stop(Duration.ofSeconds(3)));
            assertTrue(drainEntered.await(1, TimeUnit.SECONDS));
            Thread.sleep(30);
            assertFalse(stopping.isDone(), "在途工作未完成时不能完成停止");
            assertEquals(ModuleState.DRAINING, generation.state());
            assertFalse(events.contains("close-module"));

            work.close();
            StopResult result = stopping.get(1, TimeUnit.SECONDS);
            assertEquals(StopOutcome.DRAINED, result.outcome());
            assertEquals(0, result.remainingWork());
            assertEquals(ModuleState.STOPPED, generation.state());
            assertEquals(1, held.get().closeCalls);
        } finally {
            work.close();
            stopper.shutdownNow();
        }
    }

    @Test
    void stopTimeoutStillForcesCleanupAndReportsRemainingWork() {
        List<String> events = events();
        AtomicReference<TestModule> held = new AtomicReference<>();
        ModuleHost host = new ModuleHost();
        ModuleGeneration generation = host.create(DESCRIPTOR, context -> {
            TestModule module = new TestModule(context, events);
            module.onStart = ctx -> ctx.resources().add(closeAction(events, "resource"));
            held.set(module);
            return module;
        });
        generation.start();
        generation.activate();
        WorkTracker.WorkRegistration work = generation.context().work().enter();
        try {
            StopResult result = generation.stop(Duration.ofMillis(25));
            assertEquals(StopOutcome.DRAIN_TIMED_OUT, result.outcome());
            assertEquals(1, result.remainingWork());
            assertEquals(1, generation.context().work().inFlight());
            assertEquals(ModuleState.STOPPED, generation.state());
            assertEquals(1, held.get().closeCalls);
            assertTrue(events.contains("resource"), "强制停止也必须释放已登记资源");
        } finally {
            work.close();
        }
        assertEquals(0, generation.context().work().inFlight());
    }

    @Test
    void drainOrCloseFailureEndsInFailedStateWithTheCausePreserved() {
        ModuleHost host = new ModuleHost();
        IllegalStateException drainFailure = new IllegalStateException("drain failed");
        AtomicReference<TestModule> first = new AtomicReference<>();
        ModuleGeneration firstGeneration = host.create(DESCRIPTOR, context -> {
            TestModule module = new TestModule(context, events());
            module.drainFailure = drainFailure;
            first.set(module);
            return module;
        });
        firstGeneration.start();
        firstGeneration.activate();

        ModuleLifecycleException drainThrown = assertThrows(ModuleLifecycleException.class,
                () -> firstGeneration.stop(Duration.ofSeconds(1)));
        assertSame(drainFailure, drainThrown.getCause());
        assertEquals(ModuleState.FAILED, firstGeneration.state());
        assertEquals(1, first.get().closeCalls);

        IllegalStateException closeFailure = new IllegalStateException("close failed");
        AtomicReference<TestModule> second = new AtomicReference<>();
        ModuleGeneration secondGeneration = host.create(DESCRIPTOR, context -> {
            TestModule module = new TestModule(context, events());
            module.closeFailure = closeFailure;
            second.set(module);
            return module;
        });
        secondGeneration.start();
        ModuleLifecycleException closeThrown = assertThrows(ModuleLifecycleException.class,
                () -> secondGeneration.stop(Duration.ofSeconds(1)));
        assertSame(closeFailure, closeThrown.getCause());
        assertEquals(ModuleState.FAILED, secondGeneration.state());
        assertSame(closeFailure, secondGeneration.failure().orElseThrow());
        assertEquals(1, second.get().closeCalls);
    }

    @Test
    void reportedRuntimeFailureIsRetainedAndCleanupIsAttemptedOnce() {
        ModuleHost host = new ModuleHost();
        AtomicReference<TestModule> held = new AtomicReference<>();
        ModuleGeneration generation = host.create(DESCRIPTOR, context -> {
            TestModule module = new TestModule(context, events());
            module.onStart = ctx -> ctx.resources().add(() -> {
            });
            held.set(module);
            return module;
        });
        generation.start();
        RuntimeException cause = new RuntimeException("connection broke");
        generation.fail(cause);
        generation.fail(new RuntimeException("late duplicate"));

        assertEquals(ModuleState.FAILED, generation.state());
        assertSame(cause, generation.failure().orElseThrow());
        assertEquals(1, held.get().closeCalls);
        assertTrue(generation.context().resources().isClosed());
        assertEquals(StopOutcome.ALREADY_TERMINAL,
                generation.stop(Duration.ZERO).outcome());
        assertEquals(1, held.get().closeCalls);
    }

    @Test
    void hostStopAllContinuesStoppingOtherGenerationsAfterAFailure() {
        ModuleHost host = new ModuleHost();
        ModuleGeneration first = host.create(new ModuleDescriptor("first", "1"), context -> {
            TestModule module = new TestModule(context, events());
            module.closeFailure = new IllegalStateException("cannot close");
            return module;
        });
        ModuleGeneration second = host.create(new ModuleDescriptor("second", "1"),
                context -> new TestModule(context, events()));
        first.start();
        second.start();

        assertThrows(ModuleLifecycleException.class, () -> host.stopAll(Duration.ofSeconds(1)));
        assertEquals(ModuleState.FAILED, first.state());
        assertEquals(ModuleState.STOPPED, second.state());
        assertTrue(host.generations().isEmpty());
    }

    private static List<String> events() {
        return Collections.synchronizedList(new ArrayList<>());
    }

    private static AutoCloseable closeAction(List<String> events, String name) {
        return () -> events.add(name);
    }

    private static final class TestModule implements ModuleInstance {

        private final ModuleContext context;
        private final List<String> events;
        private Consumer<ModuleContext> onStart = ignored -> {
        };
        private Runnable onDrain = () -> {
        };
        private RuntimeException startFailure;
        private RuntimeException drainFailure;
        private RuntimeException closeFailure;
        private int closeCalls;

        private TestModule(ModuleContext context, List<String> events) {
            this.context = context;
            this.events = events;
        }

        @Override
        public void start() {
            events.add("start");
            onStart.accept(context);
            if (startFailure != null) {
                throw startFailure;
            }
        }

        @Override
        public void beginDrain() {
            events.add("begin-drain");
            onDrain.run();
            if (drainFailure != null) {
                throw drainFailure;
            }
        }

        @Override
        public void close() {
            closeCalls++;
            events.add("close-module");
            if (closeFailure != null) {
                throw closeFailure;
            }
        }
    }
}
