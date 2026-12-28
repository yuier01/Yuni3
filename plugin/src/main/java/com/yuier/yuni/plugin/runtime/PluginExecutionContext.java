package com.yuier.yuni.plugin.runtime;

import com.yuier.yuni.runtime.module.WorkTracker;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import lombok.extern.slf4j.Slf4j;

/**
 * 以插件类加载器作为线程上下文类加载器执行插件代码。
 *
 * <p>插件处理器通常运行在 {@code ForkJoinPool.commonPool} 上，该线程的 TCCL 是
 * 应用类加载器。fat jar 部署时它看不到 {@code BOOT-INF/lib} 中嵌套 jar 的资源，
 * 例如 Playwright 的 {@code driver/linux-amd64}，最终表现为驱动包资源
 * {@code getResource(...)} 返回 {@code null}。</p>
 *
 * <p>插件代码执行期间临时切换 TCCL，结束后恢复原值；异常路径也必须恢复，
 * 避免污染 ForkJoinPool 的复用线程。</p>
 */
@Slf4j
public final class PluginExecutionContext {

    /**
     * 当前线程上的插件执行帧。嵌套调用用 {@link #previous} 串成链，
     * 延迟动作统一挂到最外层帧，确保在最外层工作登记释放后才执行。
     */
    private static final ThreadLocal<Execution> CURRENT = new ThreadLocal<>();

    private PluginExecutionContext() {
    }

    /**
     * 以插件类加载器执行一段代码。
     *
     * @param fiber  插件 Fiber；可为 {@code null}，此时不切换 TCCL
     * @param action 待执行代码
     * @throws Exception 代码抛出的异常
     */
    public static void run(PluginFiber fiber, ThrowingRunnable action) throws Exception {
        if (action == null) {
            throw new IllegalArgumentException("执行体不能为 null");
        }
        WorkTracker.WorkRegistration work = fiber == null ? null : fiber.enterWork();
        Execution outer = CURRENT.get();
        Execution root = outer == null ? new Execution(fiber) : outermost(outer);
        Execution execution = outer == null ? root : new Execution(fiber, outer);
        CURRENT.set(execution);
        ClassLoader target = fiber == null ? null : fiber.getClassLoader();
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        if (target != null) {
            thread.setContextClassLoader(target);
        }
        try {
            action.run();
        } finally {
            if (target != null) {
                thread.setContextClassLoader(previous);
            }
            try {
                if (work != null) {
                    work.close();
                }
            } finally {
                if (outer == null) {
                    CURRENT.remove();
                    root.runAfterCompletion();
                } else {
                    CURRENT.set(outer);
                }
            }
        }
    }

    /**
     * 当前线程是否正在执行指定加载单元的插件代码。
     *
     * <p>用于识别「插件在自己的处理器里重载自己所在的 jar」。运行时会据此把
     * 重载推迟到本次调用返回后，避免卸载流程等待当前调用释放工作登记而超时。</p>
     *
     * @param artifactId 加载单元标识
     * @return 当前调用栈属于该加载单元时返回 {@code true}
     */
    public static boolean isExecutingArtifact(String artifactId) {
        if (artifactId == null) {
            return false;
        }
        for (Execution execution = CURRENT.get(); execution != null; execution = execution.previous) {
            PluginFiber fiber = execution.fiber;
            if (fiber != null && artifactId.equals(fiber.getArtifactId())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 把动作推迟到当前线程最外层插件调用返回、且其工作登记已释放之后执行。
     *
     * <p>仅供框架在识别到插件自我重载后使用。动作仍在发起调用的线程上执行，
     * 但此时插件处理器已经返回，类加载器关闭不会影响仍在执行的插件代码，
     * 在途工作计数也已经释放。</p>
     *
     * @param action 延迟动作
     * @return 当前线程存在插件执行帧并已登记时返回 {@code true}
     */
    public static boolean deferAfterExecution(Runnable action) {
        Objects.requireNonNull(action, "action");
        Execution current = CURRENT.get();
        if (current == null) {
            return false;
        }
        outermost(current).afterCompletion.add(action);
        return true;
    }

    private static Execution outermost(Execution execution) {
        Execution current = execution;
        while (current.previous != null) {
            current = current.previous;
        }
        return current;
    }

    /**
     * 一次插件调用的线程局部信息；只在执行线程上访问。
     */
    private static final class Execution {

        private final PluginFiber fiber;
        private final Execution previous;
        private final List<Runnable> afterCompletion = new ArrayList<>();

        private Execution(PluginFiber fiber) {
            this(fiber, null);
        }

        private Execution(PluginFiber fiber, Execution previous) {
            this.fiber = fiber;
            this.previous = previous;
        }

        private void runAfterCompletion() {
            if (afterCompletion.isEmpty()) {
                return;
            }
            List<Runnable> actions = new ArrayList<>(afterCompletion);
            afterCompletion.clear();
            for (Runnable action : actions) {
                try {
                    action.run();
                } catch (Throwable error) {
                    log.error("插件调用结束后的延迟动作执行失败", error);
                }
            }
        }
    }

    /**
     * 可抛异常的 Runnable。
     */
    @FunctionalInterface
    public interface ThrowingRunnable {

        /**
         * 执行。
         *
         * @throws Exception 执行失败
         */
        void run() throws Exception;
    }
}
