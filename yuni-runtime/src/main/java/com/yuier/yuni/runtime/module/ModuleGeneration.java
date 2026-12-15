package com.yuier.yuni.runtime.module;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * 一个模块实例及其代际生命周期。
 *
 * <p>生命周期转换和清理在这个对象上串行化。资源作用域总是由宿主在停止时关闭；
 * 模块的 {@link ModuleInstance#close()} 先释放自有状态，随后宿主按登记逆序释放资源。
 * 模块失败时保留原始异常，清理时的异常作为 suppressed 附加。</p>
 */
public final class ModuleGeneration {

    private final ModuleGenerationId id;
    private final ModuleDescriptor descriptor;
    private final ModuleContext context;
    private ModuleInstance module;
    private final Consumer<ModuleGeneration> onTerminal;
    private final Object lifecycleLock = new Object();

    private volatile ModuleState state = ModuleState.CREATED;
    private volatile Throwable failure;

    ModuleGeneration(ModuleGenerationId id,
                     ModuleDescriptor descriptor,
                     ModuleContext context,
                     ModuleInstance module,
                     Consumer<ModuleGeneration> onTerminal) {
        this.id = id;
        this.descriptor = descriptor;
        this.context = context;
        this.module = module;
        this.onTerminal = onTerminal;
    }

    public ModuleGenerationId id() {
        return id;
    }

    public ModuleDescriptor descriptor() {
        return descriptor;
    }

    public ModuleContext context() {
        return context;
    }

    public ModuleState state() {
        return state;
    }

    public Optional<Throwable> failure() {
        return Optional.ofNullable(failure);
    }

    /**
     * 启动模块。成功仅把状态改为 READY，不自动接管真实流量。
     */
    public void start() {
        synchronized (lifecycleLock) {
            if (state != ModuleState.CREATED) {
                throw new IllegalStateException("只有 CREATED 代际可以启动，当前: " + state);
            }
            state = ModuleState.STARTING;
            try {
                module.start();
                state = ModuleState.READY;
            } catch (Throwable startError) {
                Throwable combined = cleanupLocked(startError);
                failure = combined;
                markTerminal(ModuleState.FAILED);
                throw new ModuleLifecycleException("模块启动失败: " + descriptor + " (" + id + ")",
                        combined);
            }
        }
    }

    /**
     * 把新工作放行给这个已就绪的代际。重复激活当前代际是幂等的。
     */
    public void activate() {
        synchronized (lifecycleLock) {
            if (state == ModuleState.ACTIVE) {
                return;
            }
            if (state != ModuleState.READY) {
                throw new IllegalStateException("只有 READY 代际可以激活，当前: " + state);
            }
            state = ModuleState.ACTIVE;
        }
    }

    /**
     * 停止接受新工作并通知模块进入排空。该阶段可以继续处理已经接纳的工作。
     */
    public void beginDrain() {
        synchronized (lifecycleLock) {
            if (state == ModuleState.DRAINING) {
                return;
            }
            if (state != ModuleState.ACTIVE && state != ModuleState.READY) {
                throw new IllegalStateException("只有 READY 或 ACTIVE 代际可以开始排空，当前: " + state);
            }
            state = ModuleState.DRAINING;
            try {
                module.beginDrain();
            } catch (Throwable drainError) {
                Throwable combined = cleanupLocked(drainError);
                failure = combined;
                markTerminal(ModuleState.FAILED);
                throw new ModuleLifecycleException("模块进入排空失败: " + descriptor + " (" + id + ")",
                        combined);
            }
        }
    }

    /**
     * 等待登记的在途工作归零，并在等待结束后关闭模块和资源。
     *
     * <p>期限只约束等待，不把已经登记的工作从计数中删除。超时后仍会执行关闭，
     * 返回 {@link StopOutcome#DRAIN_TIMED_OUT}，让编排器知道这不是一次完整排空。</p>
     */
    public StopResult stop(Duration drainTimeout) {
        Objects.requireNonNull(drainTimeout, "drainTimeout");
        if (drainTimeout.isNegative()) {
            throw new IllegalArgumentException("drainTimeout must not be negative");
        }
        synchronized (lifecycleLock) {
            if (state == ModuleState.STOPPED || state == ModuleState.FAILED) {
                return new StopResult(StopOutcome.ALREADY_TERMINAL, context.work().inFlight());
            }
            if (state == ModuleState.CREATED) {
                Throwable closeError = cleanupLocked(null);
                if (closeError != null) {
                    failure = closeError;
                    markTerminal(ModuleState.FAILED);
                    throw new ModuleLifecycleException("模块资源关闭失败: " + descriptor, closeError);
                }
                markTerminal(ModuleState.STOPPED);
                return new StopResult(StopOutcome.STOPPED, 0);
            }

            Throwable primary = null;
            if (state == ModuleState.READY || state == ModuleState.ACTIVE) {
                state = ModuleState.DRAINING;
                try {
                    module.beginDrain();
                } catch (Throwable drainError) {
                    primary = drainError;
                }
            }

            int remaining = context.work().inFlight();
            boolean drainTimedOut = false;
            if (primary == null) {
                boolean drained = context.work().awaitZero(drainTimeout);
                remaining = context.work().inFlight();
                drainTimedOut = !drained && remaining > 0;
            }

            Throwable combined = cleanupLocked(primary);
            if (combined != null) {
                failure = combined;
                markTerminal(ModuleState.FAILED);
                throw new ModuleLifecycleException("模块停止失败: " + descriptor + " (" + id + ")",
                        combined);
            }
            markTerminal(ModuleState.STOPPED);
            return new StopResult(drainTimedOut ? StopOutcome.DRAIN_TIMED_OUT : StopOutcome.DRAINED,
                    remaining);
        }
    }

    /**
     * 运行期间报告不可恢复错误。宿主尽最大努力清理并保留 FAILED 状态。
     */
    public void fail(Throwable cause) {
        Objects.requireNonNull(cause, "cause");
        synchronized (lifecycleLock) {
            if (state == ModuleState.STOPPED || state == ModuleState.FAILED) {
                return;
            }
            Throwable combined = cleanupLocked(cause);
            failure = combined;
            markTerminal(ModuleState.FAILED);
        }
    }

    private void markTerminal(ModuleState terminal) {
        state = terminal;
        onTerminal.accept(this);
    }

    /**
     * 关闭模块自身状态和它登记的资源。两者都要尝试，错误合并到 primary。
     */
    private Throwable cleanupLocked(Throwable primary) {
        Throwable combined = primary;
        ModuleInstance toClose = module;
        module = null;
        if (toClose == null) {
            return combined;
        }
        try {
            toClose.close();
        } catch (Throwable error) {
            combined = combine(combined, error);
        }
        try {
            context.resources().close();
        } catch (Throwable error) {
            combined = combine(combined, error);
        }
        return combined;
    }

    private static Throwable combine(Throwable primary, Throwable extra) {
        if (primary == null) {
            return extra;
        }
        primary.addSuppressed(extra);
        return primary;
    }
}
