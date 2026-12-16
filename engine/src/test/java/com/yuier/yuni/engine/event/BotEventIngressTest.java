package com.yuier.yuni.engine.event;

import com.yuier.yuni.core.event.BotEventCallback;
import com.yuier.yuni.core.event.YuniEvent;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BotEventIngressTest {

    @Test
    void perBotChannelOffersWithoutBlockingAndDispatchesInFifoOrderOnItsOwnThread() throws Exception {
        BotEventCallback downstream = mock(BotEventCallback.class);
        List<YuniEvent> received = Collections.synchronizedList(new ArrayList<>());
        List<String> threads = Collections.synchronizedList(new ArrayList<>());
        List<YuniEvent> offered = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            offered.add(mock(YuniEvent.class));
        }
        CountDownLatch firstEntered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            YuniEvent event = invocation.getArgument(0);
            threads.add(Thread.currentThread().getName());
            if (event == offered.get(0)) {
                firstEntered.countDown();
                assertTrue(release.await(2, TimeUnit.SECONDS));
            }
            received.add(event);
            return null;
        }).when(downstream).onEvent(any());

        BotEventIngress ingress = new BotEventIngress(downstream, 10, Duration.ofSeconds(1));
        BotEventIngress.Channel channel = ingress.openChannel("alpha");
        channel.onEvent(offered.get(0));
        assertTrue(firstEntered.await(1, TimeUnit.SECONDS));

        long started = System.nanoTime();
        for (int i = 1; i < offered.size(); i++) {
            channel.onEvent(offered.get(i));
        }
        long offerMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        assertTrue(offerMillis < 500, "入队不能等待下游处理完成");
        assertTrue(received.isEmpty());

        release.countDown();
        assertTrue(await(() -> received.size() == offered.size()));
        assertEquals(offered, received);
        assertTrue(threads.stream().allMatch(name -> name.equals("yuni-ingress-alpha")));
        ingress.close();
    }

    @Test
    void fullQueueRejectsWithoutBlockingAndRetireStillDrainsAcceptedEvents() throws Exception {
        BotEventCallback downstream = mock(BotEventCallback.class);
        List<YuniEvent> received = Collections.synchronizedList(new ArrayList<>());
        YuniEvent first = mock(YuniEvent.class);
        YuniEvent second = mock(YuniEvent.class);
        YuniEvent third = mock(YuniEvent.class);
        YuniEvent fourth = mock(YuniEvent.class);
        YuniEvent fifth = mock(YuniEvent.class);
        YuniEvent late = mock(YuniEvent.class);
        CountDownLatch firstEntered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            YuniEvent event = invocation.getArgument(0);
            if (event == first) {
                firstEntered.countDown();
                assertTrue(release.await(2, TimeUnit.SECONDS));
            }
            received.add(event);
            return null;
        }).when(downstream).onEvent(any());

        BotEventIngress ingress = new BotEventIngress(downstream, 2, Duration.ofSeconds(1));
        BotEventIngress.Channel channel = ingress.openChannel("bounded");
        channel.onEvent(first);
        assertTrue(firstEntered.await(1, TimeUnit.SECONDS));
        channel.onEvent(second);
        channel.onEvent(third);
        channel.onEvent(fourth);
        channel.onEvent(fifth);

        BotEventIngress.ChannelStats full = channel.stats();
        assertEquals(2, full.pending());
        assertEquals(3, full.accepted());
        assertEquals(2, full.rejected());

        channel.retire();
        channel.onEvent(late);
        release.countDown();
        assertTrue(channel.awaitDrained(Duration.ofSeconds(2)));
        assertEquals(List.of(first, second, third), received);
        BotEventIngress.ChannelStats drained = channel.stats();
        assertFalse(drained.accepting());
        assertTrue(drained.terminated());
        assertEquals(3, drained.rejected());
        assertEquals(0, drained.pending());
        ingress.close();
        assertThrows(IllegalStateException.class, () -> ingress.openChannel("closed"));
    }

    @Test
    void exceptionalDownstreamHandlerDoesNotKillTheChannel() throws Exception {
        BotEventCallback downstream = mock(BotEventCallback.class);
        YuniEvent broken = mock(YuniEvent.class);
        YuniEvent healthy = mock(YuniEvent.class);
        CountDownLatch secondHandled = new CountDownLatch(1);
        doAnswer(invocation -> {
            if (invocation.getArgument(0) == broken) {
                throw new IllegalStateException("plugin blew up");
            }
            secondHandled.countDown();
            return null;
        }).when(downstream).onEvent(any());
        BotEventIngress ingress = new BotEventIngress(downstream, 4, Duration.ofSeconds(1));
        BotEventIngress.Channel channel = ingress.openChannel("resilient");

        channel.onEvent(broken);
        channel.onEvent(healthy);

        assertTrue(secondHandled.await(1, TimeUnit.SECONDS));
        assertTrue(await(() -> channel.stats().pending() == 0));
        assertEquals(2, channel.stats().accepted());
        ingress.close();
    }

    @Test
    void closeTimeoutInterruptsWorkerAndLeavesPendingCountObservable() throws Exception {
        BotEventCallback downstream = mock(BotEventCallback.class);
        CountDownLatch entered = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean(false);
        doAnswer(invocation -> {
            entered.countDown();
            try {
                Thread.sleep(5000);
            } catch (InterruptedException e) {
                interrupted.set(true);
                Thread.currentThread().interrupt();
            }
            return null;
        }).when(downstream).onEvent(any());
        BotEventIngress ingress = new BotEventIngress(downstream, 2, Duration.ofMillis(60));
        BotEventIngress.Channel channel = ingress.openChannel("slow");
        channel.onEvent(mock(YuniEvent.class));
        assertTrue(entered.await(1, TimeUnit.SECONDS));
        channel.onEvent(mock(YuniEvent.class));

        long started = System.nanoTime();
        ingress.close();
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

        assertTrue(elapsed < 2000, "关闭期限必须最终中断阻塞的处理线程");
        assertTrue(channel.awaitDrained(Duration.ofSeconds(1)));
        assertTrue(interrupted.get());
        BotEventIngress.ChannelStats stats = channel.stats();
        assertEquals(2, stats.accepted());
        assertEquals(1, stats.pending(), "被强制中断时队列里剩余的事件仍然可观察");
        assertTrue(stats.terminated());
    }

    @Test
    void duplicateRawPayloadsAreDroppedWithinTheWindowAndAcceptedAgainAfterExpiry() throws Exception {
        BotEventCallback downstream = mock(BotEventCallback.class);
        List<YuniEvent> received = Collections.synchronizedList(new ArrayList<>());
        doAnswer(invocation -> received.add(invocation.getArgument(0))).when(downstream).onEvent(any());
        YuniEvent first = mock(YuniEvent.class);
        YuniEvent duplicate = mock(YuniEvent.class);
        YuniEvent different = mock(YuniEvent.class);
        when(first.getRawJson()).thenReturn("{\"post_type\":\"message\",\"message_id\":1}");
        when(duplicate.getRawJson()).thenReturn("{\"post_type\":\"message\",\"message_id\":1}");
        when(different.getRawJson()).thenReturn("{\"post_type\":\"message\",\"message_id\":2}");
        BotEventIngress ingress = new BotEventIngress(downstream, 10, Duration.ofSeconds(1),
                Duration.ofMillis(80), 8);
        BotEventIngress.Channel channel = ingress.openChannel("dedupe");

        channel.onEvent(first);
        channel.onEvent(duplicate);
        channel.onEvent(different);
        assertTrue(await(() -> received.size() == 2));
        assertEquals(List.of(first, different), received);
        BotEventIngress.ChannelStats beforeExpiry = channel.stats();
        assertEquals(2, beforeExpiry.accepted());
        assertEquals(1, beforeExpiry.duplicates());
        assertEquals(0, beforeExpiry.rejected());

        Thread.sleep(110);
        channel.onEvent(duplicate);
        assertTrue(await(() -> received.size() == 3));
        assertEquals(List.of(first, different, duplicate), received);
        ingress.close();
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
}
