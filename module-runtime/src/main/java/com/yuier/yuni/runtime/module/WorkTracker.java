package com.yuier.yuni.runtime.module;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 代际内已登记工作项的计数器。
 *
 * <p>是否接受新工作由模块和编排器决定：排空阶段可能仍需接受已建立连接
 * 产生的事件。宿主用这个计数器等待正常排空，并在期限到达时强制清理。</p>
 */
public final class WorkTracker {

    private final Object monitor = new Object();
    private int inFlight;

    /**
     * 进入一个工作项。返回的登记必须且只会释放一次；使用 try-with-resources 可避免泄漏计数。
     */
    public WorkRegistration enter() {
        synchronized (monitor) {
            inFlight++;
        }
        return new WorkRegistration(this);
    }

    public int inFlight() {
        synchronized (monitor) {
            return inFlight;
        }
    }

    /**
     * 等待在途工作数归零。超时或线程被中断时返回 false；中断标记会恢复。
     */
    public boolean awaitZero(Duration timeout) {
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isNegative()) {
            throw new IllegalArgumentException("timeout must not be negative");
        }
        long remainingNanos = timeout.toNanos();
        synchronized (monitor) {
            while (inFlight > 0) {
                if (remainingNanos <= 0) {
                    return false;
                }
                long before = System.nanoTime();
                try {
                    TimeUnit.NANOSECONDS.timedWait(monitor, remainingNanos);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
                remainingNanos -= Math.max(0, System.nanoTime() - before);
            }
            return true;
        }
    }

    private void release() {
        synchronized (monitor) {
            if (inFlight <= 0) {
                throw new IllegalStateException("在途工作计数不能小于零");
            }
            inFlight--;
            if (inFlight == 0) {
                monitor.notifyAll();
            }
        }
    }

    /**
     * 一个在途工作项的所有权；关闭即完成。
     */
    public static final class WorkRegistration implements AutoCloseable {

        private final WorkTracker tracker;
        private final AtomicBoolean closed = new AtomicBoolean(false);

        private WorkRegistration(WorkTracker tracker) {
            this.tracker = tracker;
        }

        @Override
        public void close() {
            if (closed.compareAndSet(false, true)) {
                tracker.release();
            }
        }
    }
}
