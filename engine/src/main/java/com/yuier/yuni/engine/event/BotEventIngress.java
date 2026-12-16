package com.yuier.yuni.engine.event;

import com.yuier.yuni.core.event.BotEventCallback;
import com.yuier.yuni.core.event.YuniEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 受管适配器到核心事件分发之间的入站接纳层。
 *
 * <p>每个机器人接入实例拥有一个通道和一条工作线程。适配器线程只负责把已经翻译、
 * 且通过活动代际闸门的事件非阻塞地放入有界队列，后续的事件发布和插件处理在通道
 * 线程上按接纳顺序执行。队列满时立即拒绝，不阻塞网络读取线程。</p>
 *
 * <p>实例停止或删除只撤销适配器入口，已经接纳到通道中的事件仍会处理完。整个
 * 运行时关闭时先停用全部通道，再在期限内等待已接纳事件排空；超时后中断等待中的
 * 工作线程，未处理数量保留在统计中并可观察。</p>
 */
public final class BotEventIngress implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(BotEventIngress.class);

    private final BotEventCallback downstream;
    private final int queueCapacity;
    private final Duration closeTimeout;
    private final Duration dedupeWindow;
    private final int dedupeCapacity;
    private final Set<Channel> channels = ConcurrentHashMap.newKeySet();
    private final Object lifecycleLock = new Object();
    private final AtomicBoolean closed = new AtomicBoolean(false);

    public BotEventIngress(BotEventCallback downstream, int queueCapacity, Duration closeTimeout) {
        this(downstream, queueCapacity, closeTimeout, Duration.ofMinutes(5), 4096);
    }

    public BotEventIngress(BotEventCallback downstream,
                           int queueCapacity,
                           Duration closeTimeout,
                           Duration dedupeWindow,
                           int dedupeCapacity) {
        this.downstream = Objects.requireNonNull(downstream, "downstream");
        if (queueCapacity <= 0) {
            throw new IllegalArgumentException("queueCapacity must be positive");
        }
        this.queueCapacity = queueCapacity;
        this.closeTimeout = Objects.requireNonNull(closeTimeout, "closeTimeout");
        if (closeTimeout.isNegative()) {
            throw new IllegalArgumentException("closeTimeout must not be negative");
        }
        this.dedupeWindow = Objects.requireNonNull(dedupeWindow, "dedupeWindow");
        if (dedupeWindow.isNegative()) {
            throw new IllegalArgumentException("dedupeWindow must not be negative");
        }
        if (dedupeCapacity <= 0) {
            throw new IllegalArgumentException("dedupeCapacity must be positive");
        }
        this.dedupeCapacity = dedupeCapacity;
    }

    /**
     * 为一个适配器实例创建独立的有序接纳通道。
     */
    public Channel openChannel(String name) {
        Objects.requireNonNull(name, "name");
        if (name.isBlank()) {
            throw new IllegalArgumentException("channel name must not be blank");
        }
        synchronized (lifecycleLock) {
            if (closed.get()) {
                throw new IllegalStateException("入站接纳器已经关闭");
            }
            Channel channel = new Channel(name, queueCapacity);
            channels.add(channel);
            channel.start();
            return channel;
        }
    }

    /**
     * 停用全部通道并排空已接纳事件。该方法可重复调用。
     */
    @Override
    public void close() {
        List<Channel> snapshot;
        synchronized (lifecycleLock) {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            snapshot = new ArrayList<>(channels);
        }
        for (Channel channel : snapshot) {
            channel.retire();
        }
        long deadline = System.nanoTime() + closeTimeout.toNanos();
        for (Channel channel : snapshot) {
            long remaining = Math.max(0, deadline - System.nanoTime());
            if (!channel.awaitDrained(Duration.ofNanos(remaining))) {
                ChannelStats stats = channel.stats();
                log.warn("入站通道 {} 在关闭期限内未排空，剩余 {} 条，已拒绝 {} 条；将中断等待中的工作线程",
                        channel.name, stats.pending(), stats.rejected());
                channel.interruptWorker();
            }
        }
    }

    /**
     * 一个机器人实例的有界 FIFO 通道。
     */
    public final class Channel implements BotEventCallback {

        private final String name;
        private final ReentrantLock lock = new ReentrantLock();
        private final Condition changed = lock.newCondition();
        private final Deque<YuniEvent> queue = new ArrayDeque<>();
        private final Thread worker;
        private final long capacity;
        private final Map<String, Long> recentPayloads = new LinkedHashMap<>(64, 0.75f, true);

        private boolean accepting = true;
        private boolean terminated;
        private long accepted;
        private long rejected;
        private long duplicates;

        private Channel(String name, long capacity) {
            this.name = name;
            this.capacity = capacity;
            this.worker = new Thread(this::run, "yuni-ingress-" + name);
            this.worker.setDaemon(true);
        }

        private void start() {
            worker.start();
        }

        /**
         * 仅在当前通道仍在接纳且队列未满时入队。调用不会等待下游处理完成。
         */
        @Override
        public void onEvent(YuniEvent event) {
            Objects.requireNonNull(event, "event");
            long rejectedNow = 0;
            lock.lock();
            try {
                if (!accepting || queue.size() >= capacity) {
                    rejectedNow = ++rejected;
                } else if (isDuplicate(event)) {
                    duplicates++;
                } else {
                    queue.addLast(event);
                    accepted++;
                    changed.signal();
                }
            } finally {
                lock.unlock();
            }
            if (rejectedNow > 0 && (rejectedNow == 1 || rejectedNow % 1000 == 0)) {
                log.warn("入站通道 {} 拒绝事件（未接纳或队列已满），累计拒绝 {} 条", name, rejectedNow);
            }
        }

        /**
         * 停止接受新事件；已经接纳的事件留给工作线程继续处理。
         */
        public void retire() {
            lock.lock();
            try {
                accepting = false;
                changed.signalAll();
            } finally {
                lock.unlock();
            }
        }

        /**
         * 等待已接纳事件处理完并且工作线程退出。
         */
        public boolean awaitDrained(Duration timeout) {
            Objects.requireNonNull(timeout, "timeout");
            long remaining = timeout.toNanos();
            lock.lock();
            try {
                while (!terminated) {
                    if (remaining <= 0) {
                        return false;
                    }
                    try {
                        remaining = changed.awaitNanos(remaining);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return false;
                    }
                }
                return true;
            } finally {
                lock.unlock();
            }
        }

        public ChannelStats stats() {
            lock.lock();
            try {
                return new ChannelStats(name, queue.size(), accepted, rejected, duplicates,
                        accepting, terminated, worker.isAlive());
            } finally {
                lock.unlock();
            }
        }

        public String name() {
            return name;
        }

        private boolean isDuplicate(YuniEvent event) {
            String rawJson = event.getRawJson();
            if (rawJson == null || rawJson.isBlank() || dedupeWindow.isZero()) {
                return false;
            }
            long now = System.nanoTime();
            long windowNanos = dedupeWindow.toNanos();
            Iterator<Map.Entry<String, Long>> iterator = recentPayloads.entrySet().iterator();
            while (iterator.hasNext()) {
                Map.Entry<String, Long> eldest = iterator.next();
                if (now - eldest.getValue() <= windowNanos) {
                    break;
                }
                iterator.remove();
            }
            String digest = digest(rawJson);
            Long lastSeen = recentPayloads.get(digest);
            if (lastSeen != null) {
                if (now - lastSeen <= windowNanos) {
                    recentPayloads.put(digest, now);
                    return true;
                }
                recentPayloads.remove(digest);
            }
            recentPayloads.put(digest, now);
            while (recentPayloads.size() > dedupeCapacity) {
                Iterator<String> oldest = recentPayloads.keySet().iterator();
                oldest.next();
                oldest.remove();
            }
            return false;
        }

        private void interruptWorker() {
            worker.interrupt();
        }

        private void run() {
            lock.lock();
            try {
                while (true) {
                    if (Thread.currentThread().isInterrupted()) {
                        accepting = false;
                        terminated = true;
                        channels.remove(this);
                        changed.signalAll();
                        return;
                    }
                    while (queue.isEmpty() && accepting) {
                        try {
                            changed.await();
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            accepting = false;
                            terminated = true;
                            channels.remove(this);
                            changed.signalAll();
                            return;
                        }
                    }
                    if (queue.isEmpty()) {
                        terminated = true;
                        channels.remove(this);
                        changed.signalAll();
                        return;
                    }
                    YuniEvent event = queue.removeFirst();
                    lock.unlock();
                    try {
                        downstream.onEvent(event);
                    } catch (Throwable error) {
                        log.error("入站通道 {} 分发事件失败，继续处理后续事件", name, error);
                    } finally {
                        lock.lock();
                    }
                }
            } finally {
                if (lock.isHeldByCurrentThread()) {
                    lock.unlock();
                }
            }
        }
    }

    private static String digest(String rawJson) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(rawJson.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM 不提供 SHA-256", e);
        }
    }

    public record ChannelStats(String name,
                               int pending,
                               long accepted,
                               long rejected,
                               long duplicates,
                               boolean accepting,
                               boolean terminated,
                               boolean workerAlive) {
    }
}
