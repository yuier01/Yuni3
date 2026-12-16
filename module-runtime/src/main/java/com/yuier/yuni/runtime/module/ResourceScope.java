package com.yuier.yuni.runtime.module;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;

/**
 * 一个代际拥有的资源集合，按登记逆序关闭，且只关闭一次。
 *
 * <p>它只管理释放顺序和错误汇总，不理解 socket、线程池或订阅等具体资源。</p>
 */
public final class ResourceScope implements AutoCloseable {

    private final Deque<CloseEntry> entries = new ArrayDeque<>();
    private boolean closed;

    /**
     * 登记一个可关闭资源，返回同一个对象便于赋值使用。
     */
    public <T extends AutoCloseable> T add(T resource) {
        Objects.requireNonNull(resource, "resource");
        boolean late;
        synchronized (this) {
            late = closed;
            if (!late) {
                entries.addLast(new CloseEntry(resource::close, resource));
            }
        }
        if (late) {
            closeLate(resource);
            throw new IllegalStateException("资源作用域已经关闭，不能再登记资源");
        }
        return resource;
    }

    /**
     * 登记一个不可抛受检异常的清理动作。
     */
    public void onClose(Runnable action) {
        Objects.requireNonNull(action, "action");
        synchronized (this) {
            if (closed) {
                throw new IllegalStateException("资源作用域已经关闭，不能再登记清理动作");
            }
            entries.addLast(new CloseEntry(action::run, action));
        }
    }

    public synchronized int size() {
        return entries.size();
    }

    public synchronized boolean isClosed() {
        return closed;
    }

    @Override
    public void close() {
        List<CloseEntry> toClose;
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            toClose = new ArrayList<>(entries);
            entries.clear();
        }

        RuntimeException failure = null;
        for (int i = toClose.size() - 1; i >= 0; i--) {
            CloseEntry entry = toClose.get(i);
            try {
                entry.action.run();
            } catch (Throwable error) {
                if (failure == null) {
                    failure = new RuntimeException("关闭模块资源时发生错误");
                }
                failure.addSuppressed(new ResourceCloseException(entry.resource, error));
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    private static void closeLate(AutoCloseable resource) {
        try {
            resource.close();
        } catch (Exception ignored) {
            // 无法再交给调用方关闭；保留原始 IllegalStateException 作为主要错误。
        }
    }

    @FunctionalInterface
    private interface CloseAction {
        void run() throws Exception;
    }

    private record CloseEntry(CloseAction action, Object resource) {
    }

    /**
     * 指出是哪一个资源关闭失败，避免只看到被抑制异常的堆栈。
     */
    public static final class ResourceCloseException extends RuntimeException {

        private ResourceCloseException(Object resource, Throwable cause) {
            super("资源关闭失败: " + resource.getClass().getName(), cause);
        }
    }
}
