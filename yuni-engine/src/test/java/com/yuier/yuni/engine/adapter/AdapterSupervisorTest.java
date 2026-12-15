package com.yuier.yuni.engine.adapter;

import com.yuier.yuni.core.bot.AdapterProvider;
import com.yuier.yuni.core.bot.BotGroupInfo;
import com.yuier.yuni.core.bot.BotHandle;
import com.yuier.yuni.core.bot.BotKey;
import com.yuier.yuni.core.bot.BotRegistry;
import com.yuier.yuni.core.bot.BotStatus;
import com.yuier.yuni.core.bot.BotUnavailableException;
import com.yuier.yuni.core.bot.YuniBot;
import com.yuier.yuni.core.event.BotEventCallback;
import com.yuier.yuni.core.event.YuniEvent;
import com.yuier.yuni.engine.event.BotEventIngress;
import com.yuier.yuni.runtime.module.ModuleGenerationId;
import com.yuier.yuni.runtime.module.ModuleHost;
import com.yuier.yuni.runtime.module.ModuleState;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AdapterSupervisorTest {

    @Test
    void managesMultipleActiveInstancesAndRestartsThemWithNewGenerations() {
        FakeProvider provider = new FakeProvider();
        Fixture fixture = new Fixture(provider);
        AdapterInstanceSpec first = spec("first", "10001", Map.of("config", "a"));
        AdapterInstanceSpec second = spec("second", "10002", Map.of("config", "b"));

        AdapterStatus firstStatus = fixture.supervisor.add(first);
        AdapterStatus secondStatus = fixture.supervisor.add(second);
        assertEquals(ModuleState.ACTIVE, firstStatus.state());
        assertEquals(ModuleState.ACTIVE, secondStatus.state());
        assertEquals(2, fixture.supervisor.list().size());
        BotHandle firstHandle = fixture.registry.get(BotKey.of("fake", "10001"));
        BotHandle secondHandle = fixture.registry.get(BotKey.of("fake", "10002"));
        assertEquals(BotStatus.ONLINE, firstHandle.getStatus());
        assertEquals(BotStatus.ONLINE, secondHandle.getStatus());
        YuniBot firstBot = provider.created.get(0);
        verify(firstBot).setEventCallback(fixture.callback);
        firstHandle.getGroupList();
        verify(firstBot).getGroupList();

        AdapterStatus stopped = fixture.supervisor.stop("first");
        assertEquals(ModuleState.STOPPED, stopped.state());
        assertEquals(BotStatus.OFFLINE, firstHandle.getStatus());
        assertThrows(BotUnavailableException.class, firstHandle::getGroupList);
        assertEquals(BotStatus.ONLINE, secondHandle.getStatus());
        verify(firstBot).disconnect();
        assertEquals(ModuleState.STOPPED,
                fixture.host.generations().stream().filter(g -> g.id().equals(firstStatus.generationId()))
                        .findFirst().orElseThrow().state());

        AdapterStatus restarted = fixture.supervisor.start("first");
        assertEquals(ModuleState.ACTIVE, restarted.state());
        assertEquals(firstStatus.revision(), restarted.revision());
        assertNotEquals(firstStatus.generationId(), restarted.generationId());
        assertEquals(BotStatus.ONLINE, firstHandle.getStatus());
        assertEquals(3, provider.created.size(), "重启用的是新的 Bot 实例");
        assertEquals(2, fixture.supervisor.list().size());
        assertSame(fixture.registry.get(BotKey.of("fake", "10001")), firstHandle, "稳定句柄不随重启改变");
        fixture.supervisor.shutdown();
        assertTrue(fixture.registry.list().isEmpty());
    }

    @Test
    void successfulUpdateActivatesCandidateBeforeStoppingTheOldGeneration() {
        FakeProvider provider = new FakeProvider();
        Fixture fixture = new Fixture(provider);
        AdapterStatus before = fixture.supervisor.add(spec("first", "10001", Map.of("value", 1)));
        YuniBot oldBot = provider.created.get(0);

        AdapterStatus after = fixture.supervisor.updateConfiguration("first", Map.of("value", 2));

        assertEquals(ModuleState.ACTIVE, after.state());
        assertEquals(before.revision() + 1, after.revision());
        assertNotEquals(before.generationId(), after.generationId());
        assertEquals(2, provider.created.size());
        YuniBot newBot = provider.created.get(1);
        assertEquals(Map.of("value", 2), provider.configurations.get(1));
        verify(newBot).setEventCallback(fixture.callback);
        verify(oldBot).disconnect();
        BotHandle handle = fixture.registry.get(BotKey.of("fake", "10001"));
        assertEquals(BotStatus.ONLINE, handle.getStatus());
        handle.getGroupList();
        verify(newBot).getGroupList();
        verify(oldBot, never()).getGroupList();
        assertEquals(ModuleState.STOPPED, generation(fixture, before.generationId()).state());
        assertEquals(ModuleState.ACTIVE, generation(fixture, after.generationId()).state());
        fixture.supervisor.shutdown();
    }

    @Test
    void failedUpdateCandidateLeavesTheActiveGenerationUntouched() {
        FakeProvider provider = new FakeProvider();
        Fixture fixture = new Fixture(provider);
        AdapterStatus before = fixture.supervisor.add(spec("first", "10001", Map.of("value", 1)));
        YuniBot oldBot = provider.created.get(0);
        YuniBot failingCandidate = provider.botReturning(BotStatus.ERROR);
        provider.scripted.add(failingCandidate);

        assertThrows(AdapterOperationException.class,
                () -> fixture.supervisor.updateConfiguration("first", Map.of("value", 2)));

        AdapterStatus afterFailure = fixture.supervisor.statusOf("first");
        assertEquals(ModuleState.ACTIVE, afterFailure.state());
        assertEquals(before.revision(), afterFailure.revision());
        assertEquals(before.generationId(), afterFailure.generationId());
        fixture.registry.get(BotKey.of("fake", "10001")).getGroupList();
        verify(oldBot).getGroupList();
        verify(failingCandidate, never()).getGroupList();
        verify(oldBot, never()).disconnect();
        verify(failingCandidate).disconnect();
        assertEquals(ModuleState.FAILED, generation(fixture, fixture.host.generations().stream()
                .filter(g -> !g.id().equals(before.generationId())).findFirst().orElseThrow().id()).state());

        AdapterStatus afterSuccess = fixture.supervisor.updateConfiguration("first", Map.of("value", 3));
        assertEquals(ModuleState.ACTIVE, afterSuccess.state());
        assertEquals(before.revision() + 1, afterSuccess.revision());
        verify(oldBot).disconnect();
        fixture.supervisor.shutdown();
    }

    @Test
    void failedNewInstanceIsObservableAndCanBeRetriedWithTheSameStableHandle() {
        FakeProvider provider = new FakeProvider();
        Fixture fixture = new Fixture(provider);
        provider.scripted.add(provider.botReturning(BotStatus.ERROR));
        AdapterInstanceSpec spec = spec("first", "10001", Map.of());

        assertThrows(AdapterOperationException.class, () -> fixture.supervisor.add(spec));

        AdapterStatus failed = fixture.supervisor.statusOf("first");
        assertEquals(ModuleState.FAILED, failed.state());
        assertNotNull(failed.lastError());
        BotHandle handle = fixture.registry.get(BotKey.of("fake", "10001"));
        assertEquals(BotStatus.OFFLINE, handle.getStatus());
        assertThrows(BotUnavailableException.class, handle::getGroupList);

        AdapterStatus restarted = fixture.supervisor.start("first");
        assertEquals(ModuleState.ACTIVE, restarted.state());
        assertNotNull(failed.generationId());
        assertNotEquals(failed.generationId(), restarted.generationId());
        assertEquals(BotStatus.ONLINE, handle.getStatus());
        assertSame(handle, fixture.registry.get(BotKey.of("fake", "10001")));
        fixture.supervisor.shutdown();
    }

    @Test
    void rejectsDuplicateInstanceOrBotKeyAndSupportsDeletion() {
        FakeProvider provider = new FakeProvider();
        Fixture fixture = new Fixture(provider);
        AdapterInstanceSpec first = spec("first", "10001", Map.of());
        fixture.supervisor.add(first);

        assertThrows(AdapterOperationException.class, () -> fixture.supervisor.add(first));
        assertThrows(AdapterOperationException.class,
                () -> fixture.supervisor.add(spec("second", "10001", Map.of())));
        assertThrows(AdapterOperationException.class,
                () -> new Fixture(provider).supervisor.add(new AdapterInstanceSpec(
                        "unknown", "other", BotKey.of("other", "1"), Map.of())));

        BotHandle handle = fixture.registry.get(first.botKey());
        fixture.supervisor.delete("first");

        assertTrue(fixture.supervisor.list().isEmpty());
        assertTrue(fixture.registry.find(first.botKey()).isEmpty());
        assertThrows(BotUnavailableException.class, handle::getGroupList);
        assertThrows(AdapterOperationException.class, () -> fixture.supervisor.statusOf("first"));
        verify(provider.created.get(0)).disconnect();
    }

    @Test
    void configurationSwitchWaitsForAnInflightCallThatAlreadySelectedTheOldGeneration() throws Exception {
        FakeProvider provider = new FakeProvider();
        Fixture fixture = new Fixture(provider, Duration.ofSeconds(2));
        AdapterStatus before = fixture.supervisor.add(spec("first", "10001", Map.of("value", 1)));
        YuniBot oldBot = provider.created.get(0);
        CountDownLatch callEntered = new CountDownLatch(1);
        CountDownLatch releaseCall = new CountDownLatch(1);
        when(oldBot.getGroupList()).thenAnswer(invocation -> {
            callEntered.countDown();
            assertTrue(releaseCall.await(3, TimeUnit.SECONDS));
            return Optional.<List<BotGroupInfo>>empty();
        });
        ExecutorService callers = Executors.newFixedThreadPool(2);
        try {
            Future<Optional<List<BotGroupInfo>>> inflight =
                    callers.submit(fixture.registry.get(before.botKey())::getGroupList);
            assertTrue(callEntered.await(1, TimeUnit.SECONDS));

            Future<AdapterStatus> updating = callers.submit(
                    () -> fixture.supervisor.updateConfiguration("first", Map.of("value", 2)));
            assertTrue(await(() -> generation(fixture, before.generationId()).state() == ModuleState.DRAINING));
            Thread.sleep(30);
            assertFalse(updating.isDone(), "切换必须等待旧代际已经承接的调用完成");
            releaseCall.countDown();

            assertTrue(inflight.get(1, TimeUnit.SECONDS).isEmpty());
            AdapterStatus after = updating.get(1, TimeUnit.SECONDS);
            assertEquals(ModuleState.ACTIVE, after.state());
            assertEquals(before.revision() + 1, after.revision());
            assertEquals(ModuleState.STOPPED, generation(fixture, before.generationId()).state());
        } finally {
            releaseCall.countDown();
            callers.shutdownNow();
            fixture.supervisor.shutdown();
        }
    }

    @Test
    void persistsDesiredStateAndRestoresActiveAndDisabledInstancesOnNextRun() {
        InMemoryStateStore store = new InMemoryStateStore();
        FakeProvider firstProvider = new FakeProvider();
        Fixture firstRun = new Fixture(firstProvider, Duration.ofMillis(100), store);
        firstRun.supervisor.add(spec("first", "10001", Map.of("value", 1)));
        firstRun.supervisor.add(spec("second", "10002", Map.of("value", 1)));
        firstRun.supervisor.updateConfiguration("first", Map.of("value", 2));
        firstRun.supervisor.stop("second");
        List<AdapterDesiredState> savedBeforeShutdown = store.states;

        firstRun.supervisor.shutdown();

        assertEquals(savedBeforeShutdown, store.states, "应用关闭不能删除用户期望配置");
        assertTrue(firstRun.registry.list().isEmpty());

        FakeProvider secondProvider = new FakeProvider();
        Fixture secondRun = new Fixture(secondProvider, Duration.ofMillis(100), store);
        Optional<List<AdapterStatus>> restored = secondRun.supervisor.restoreDesired();
        assertTrue(restored.isPresent());
        assertEquals(2, restored.get().size());
        AdapterStatus first = secondRun.supervisor.statusOf("first");
        AdapterStatus second = secondRun.supervisor.statusOf("second");
        assertEquals(ModuleState.ACTIVE, first.state());
        assertTrue(first.enabled());
        assertEquals(2, first.revision());
        assertEquals(ModuleState.STOPPED, second.state());
        assertFalse(second.enabled());
        assertEquals(Map.of("value", 2), secondProvider.configurations.get(0));
        verify(secondProvider.created.get(0)).connect();
        verify(secondProvider.created.get(1), never()).connect();
        verify(secondProvider.created.get(1)).disconnect();
        assertEquals(BotStatus.ONLINE, secondRun.registry.get(BotKey.of("fake", "10001")).getStatus());
        assertEquals(BotStatus.OFFLINE, secondRun.registry.get(BotKey.of("fake", "10002")).getStatus());

        secondRun.supervisor.delete("first");
        secondRun.supervisor.delete("second");
        assertTrue(store.states.isEmpty());
        secondRun.supervisor.shutdown();

        Fixture thirdRun = new Fixture(new FakeProvider(), Duration.ofMillis(100), store);
        assertEquals(Optional.of(List.of()), thirdRun.supervisor.restoreDesired(),
                "已明确删除全部实例后，空列表仍是一个有效的初始化结果");
        thirdRun.supervisor.shutdown();
    }

    @Test
    void eventGateDropsLateEventsFromTheOldGenerationAfterConfigurationSwitch() {
        FakeProvider provider = new FakeProvider();
        BotEventCallback downstream = mock(BotEventCallback.class);
        Fixture fixture = new Fixture(provider, Duration.ofMillis(100), null, downstream);
        fixture.supervisor.add(spec("first", "10001", Map.of("value", 1)));
        ArgumentCaptor<Object> oldCallbackCaptor = ArgumentCaptor.forClass(Object.class);
        verify(provider.created.get(0)).setEventCallback(oldCallbackCaptor.capture());
        BotEventCallback oldCallback =
                assertInstanceOf(BotEventCallback.class, oldCallbackCaptor.getValue());
        YuniEvent event = mock(YuniEvent.class);
        oldCallback.onEvent(event);
        verify(downstream, times(1)).onEvent(event);

        fixture.supervisor.updateConfiguration("first", Map.of("value", 2));
        ArgumentCaptor<Object> newCallbackCaptor = ArgumentCaptor.forClass(Object.class);
        verify(provider.created.get(1)).setEventCallback(newCallbackCaptor.capture());
        BotEventCallback newCallback =
                assertInstanceOf(BotEventCallback.class, newCallbackCaptor.getValue());

        oldCallback.onEvent(event);
        verify(downstream, times(1)).onEvent(event);
        newCallback.onEvent(event);
        verify(downstream, times(2)).onEvent(event);

        fixture.supervisor.stop("first");
        newCallback.onEvent(event);
        verify(downstream, times(2)).onEvent(event);
        fixture.supervisor.shutdown();
    }

    @Test
    void activeInstancesHaveIndependentGatesAndFeedTheCoreIngressAsynchronously() throws Exception {
        FakeProvider provider = new FakeProvider();
        BotEventCallback downstream = mock(BotEventCallback.class);
        BotEventIngress ingress = new BotEventIngress(downstream, 16, Duration.ofSeconds(1));
        Fixture fixture = new Fixture(provider, Duration.ofMillis(100), null, ingress);
        try {
            fixture.supervisor.add(spec("first", "10001", Map.of("value", 1)));
            fixture.supervisor.add(spec("second", "10002", Map.of("value", 1)));
            ArgumentCaptor<Object> firstCaptor = ArgumentCaptor.forClass(Object.class);
            ArgumentCaptor<Object> secondCaptor = ArgumentCaptor.forClass(Object.class);
            verify(provider.created.get(0)).setEventCallback(firstCaptor.capture());
            verify(provider.created.get(1)).setEventCallback(secondCaptor.capture());
            BotEventCallback firstRoute = assertInstanceOf(BotEventCallback.class, firstCaptor.getValue());
            BotEventCallback secondRoute = assertInstanceOf(BotEventCallback.class, secondCaptor.getValue());
            YuniEvent firstEvent = mock(YuniEvent.class);
            YuniEvent secondEvent = mock(YuniEvent.class);
            firstRoute.onEvent(firstEvent);
            secondRoute.onEvent(secondEvent);
            verify(downstream, timeout(1000).times(1)).onEvent(firstEvent);
            verify(downstream, timeout(1000).times(1)).onEvent(secondEvent);

            fixture.supervisor.updateConfiguration("first", Map.of("value", 2));
            ArgumentCaptor<Object> newFirstCaptor = ArgumentCaptor.forClass(Object.class);
            verify(provider.created.get(2)).setEventCallback(newFirstCaptor.capture());
            BotEventCallback newFirstRoute = assertInstanceOf(BotEventCallback.class, newFirstCaptor.getValue());
            YuniEvent lateOldEvent = mock(YuniEvent.class);
            YuniEvent newEvent = mock(YuniEvent.class);
            YuniEvent secondAfterUpdate = mock(YuniEvent.class);
            firstRoute.onEvent(lateOldEvent);
            newFirstRoute.onEvent(newEvent);
            secondRoute.onEvent(secondAfterUpdate);
            verify(downstream, timeout(1000).times(1)).onEvent(newEvent);
            verify(downstream, timeout(1000).times(1)).onEvent(secondAfterUpdate);
            verify(downstream, never()).onEvent(lateOldEvent);
        } finally {
            fixture.supervisor.shutdown();
            ingress.close();
        }
    }

    @Test
    void rejectsConfigurationUpdateBasedOnAStaleRevisionBeforeCreatingACandidate() {
        FakeProvider provider = new FakeProvider();
        Fixture fixture = new Fixture(provider);
        AdapterStatus before = fixture.supervisor.add(spec("first", "10001", Map.of("value", 1)));

        AdapterOperationException conflict = assertThrows(AdapterOperationException.class,
                () -> fixture.supervisor.updateConfiguration("first", Map.of("value", 2), before.revision() + 1));
        assertTrue(conflict.getMessage().contains("修订号冲突"));
        assertEquals(1, provider.created.size(), "冲突请求不能创建候选 Bot");
        assertEquals(before.generationId(), fixture.supervisor.statusOf("first").generationId());

        AdapterStatus updated = fixture.supervisor.updateConfiguration(
                "first", Map.of("value", 2), before.revision());
        assertEquals(before.revision() + 1, updated.revision());
        assertEquals(2, provider.created.size());
        assertThrows(AdapterOperationException.class,
                () -> fixture.supervisor.updateConfiguration("first", Map.of("value", 3), before.revision()));
        fixture.supervisor.shutdown();
    }

    @Test
    void persistenceFailureDuringStopOrDeleteLeavesTheRunningInstanceUntouched() {
        InMemoryStateStore store = new InMemoryStateStore();
        FakeProvider provider = new FakeProvider();
        Fixture fixture = new Fixture(provider, Duration.ofMillis(100), store);
        fixture.supervisor.add(spec("first", "10001", Map.of("value", 1)));
        YuniBot bot = provider.created.get(0);
        BotHandle handle = fixture.registry.get(BotKey.of("fake", "10001"));

        store.failNextSave = true;
        assertThrows(AdapterOperationException.class, () -> fixture.supervisor.stop("first"));
        AdapterStatus afterStopFailure = fixture.supervisor.statusOf("first");
        assertEquals(ModuleState.ACTIVE, afterStopFailure.state());
        assertTrue(afterStopFailure.enabled());
        assertEquals(BotStatus.ONLINE, handle.getStatus());
        verify(bot, never()).disconnect();

        store.failNextSave = true;
        assertThrows(AdapterOperationException.class, () -> fixture.supervisor.delete("first"));
        assertEquals(1, fixture.supervisor.list().size());
        assertTrue(fixture.registry.find(BotKey.of("fake", "10001")).isPresent());
        assertEquals(BotStatus.ONLINE, handle.getStatus());
        verify(bot, never()).disconnect();

        assertEquals(ModuleState.STOPPED, fixture.supervisor.stop("first").state());
        assertFalse(fixture.supervisor.statusOf("first").enabled());
        verify(bot).disconnect();
        fixture.supervisor.shutdown();
    }

    private static AdapterInstanceSpec spec(String id, String botId, Map<String, Object> config) {
        return new AdapterInstanceSpec(id, "fake", BotKey.of("fake", botId), config);
    }

    private static boolean await(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(5);
        }
        return condition.getAsBoolean();
    }

    private static com.yuier.yuni.runtime.module.ModuleGeneration generation(Fixture fixture, ModuleGenerationId id) {
        return fixture.host.generations().stream().filter(g -> g.id().equals(id)).findFirst().orElseThrow();
    }

    private static final class Fixture {

        private final ModuleHost host = new ModuleHost();
        private final BotRegistry registry = new BotRegistry();
        private final Object callback;
        private final AdapterSupervisor supervisor;

        private Fixture(FakeProvider provider) {
            this(provider, Duration.ofMillis(100), null, new Object());
        }

        private Fixture(FakeProvider provider, Duration drainTimeout) {
            this(provider, drainTimeout, null, new Object());
        }

        private Fixture(FakeProvider provider, Duration drainTimeout, AdapterDesiredStateStore store) {
            this(provider, drainTimeout, store, new Object());
        }

        private Fixture(FakeProvider provider, Duration drainTimeout,
                        AdapterDesiredStateStore store, Object callback) {
            this.callback = callback;
            supervisor = new AdapterSupervisor(host, registry, List.of(provider), callback,
                    Duration.ofMillis(500), drainTimeout, store);
        }

    }

    private static final class FakeProvider implements AdapterProvider {

        private final List<YuniBot> created = new ArrayList<>();
        private final List<Map<String, Object>> configurations = new ArrayList<>();
        private final Deque<YuniBot> scripted = new ArrayDeque<>();

        @Override
        public String protocolType() {
            return "fake";
        }

        @Override
        public YuniBot createBot(BotKey botKey, Map<String, Object> configuration) {
            configurations.add(configuration);
            YuniBot bot = scripted.isEmpty() ? botReturning(BotStatus.ONLINE) : scripted.removeFirst();
            created.add(bot);
            return bot;
        }

        private YuniBot botReturning(BotStatus status) {
            YuniBot bot = mock(YuniBot.class);
            when(bot.getStatus()).thenReturn(status);
            when(bot.connect()).thenReturn(CompletableFuture.completedFuture(null));
            when(bot.disconnect()).thenReturn(CompletableFuture.completedFuture(null));
            return bot;
        }
    }

    private static final class InMemoryStateStore implements AdapterDesiredStateStore {

        private boolean initialized;
        private List<AdapterDesiredState> states = List.of();
        private boolean failNextSave;

        @Override
        public Optional<List<AdapterDesiredState>> load() {
            return initialized ? Optional.of(states) : Optional.empty();
        }

        @Override
        public void save(List<AdapterDesiredState> states) {
            if (failNextSave) {
                failNextSave = false;
                throw new java.io.UncheckedIOException(new IOException("simulated save failure"));
            }
            this.states = List.copyOf(states);
            this.initialized = true;
        }
    }
}
