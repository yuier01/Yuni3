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
import java.util.function.Consumer;

/**
 * 受管适配器到 Spring 事件总线之间的入站接纳层。
 *
 * <h2>多实例与并发模型</h2>
 * <p>一个 {@code BotEventIngress} 可以同时管理多个通道：
 * {@code AdapterSupervisor} 为每个受管适配器实例调用一次 {@link #openChannel(String)}。
 * 每个通道拥有独立的有界 FIFO 队列、去重历史、锁和一条专属 worker 线程
 * （线程名为 {@code yuni-ingress-<实例 ID>}），不同实例之间不共享队列、去重窗口或
 * 消费进度。同一实例可能由多个网络线程同时调用 {@link Channel#onEvent}，但入队与去重
 * 在通道锁内串行化；下游始终由该通道自己的 worker 按接纳顺序逐个调用。</p>
 *
 * <h2>接纳与消费</h2>
 * <p>{@code onEvent} 只负责：检查接纳状态与容量、做载荷去重、追加到队尾并唤醒 worker；
 * 不执行下游处理或插件代码。worker 在锁内取出队首，随后释放锁调用注入的下游
 * {@code Consumer<YuniEvent>}（生产环境为 {@code EventBridge::publish}）。因此慢消费
 * 只阻塞当前通道的后续事件，不会阻塞网络 I/O 线程，也不会占用其他实例的 worker。
 * 下游抛出的异常会被记录，worker 继续处理后续事件。</p>
 *
 * <p>注意：{@code downstream} 在入站 worker 上同步调用的部分（事件发布、落库、插件匹配等）
 * 才属于本类的排空等待范围。如果下游把插件处理器提交到 {@code CompletableFuture}
 * 或会话线程池，那些异步任务不由本类等待；{@code onEvent} 返回即视为本通道完成该事件。</p>
 *
 * <h2>去重语义</h2>
 * <p>在每个 Channel 内，以 {@code rawJson} 的 SHA-256 摘要为键，维护“最近一次见到”的
 * 滑动窗口（默认 5 分钟、最多 4096 个摘要）。窗口内同一摘要再次到达时不入队，并把
 * 最近时间向后滑动；超时未再出现的条目在后续判定中惰性清除；键数超过上限时淘汰
 * 最久未见的摘要。没有 rawJson 或窗口时长为 0 时不做去重。去重表是通道本地内存状态，
 * 不跨实例、不跨进程，重启后清空；它比较的是载荷文本本身而非 QQ 消息 ID，所以 JSON
 * 文本不同（包括空白或字段顺序变化）会被视为不同载荷。</p>
 *
 * <h2>生命周期</h2>
 * <p>实例停止或删除时只撤销适配器入口，已接纳到该实例通道中的事件仍会尽力处理完。
 * {@link #close()} 先停用全部通道，再在一个统一的截止时间内等待排空；超时后中断
 * worker。被中断时尚未处理的事件不从队列移除，仍可通过
 * {@link ChannelStats#pending()} 观察。满队/停止接纳与重复载荷都会计数，但重复事件
 * 不占用队列容量。</p>
 */
public final class BotEventIngress implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(BotEventIngress.class);

    /**
     * 出队后的下游处理动作；生产环境注入 {@code EventBridge::publish}，由通道 worker
     * 在锁外按 FIFO 调用。这里使用标准 Consumer，而不是适配器侧的 BotEventCallback：
     * 入队前的适配器回调与出队后的 Spring 发布是两个不同职责。
     */
    private final Consumer<YuniEvent> downstream;

    /** 每个通道的队列容量；满队时拒绝新事件，不阻塞生产者。 */
    private final int queueCapacity;

    /** 关闭时等待所有通道排空的总期限。 */
    private final Duration closeTimeout;

    /** 去重滑动窗口时长；0 表示关闭去重。 */
    private final Duration dedupeWindow;

    /** 每个通道去重表最多保留的摘要数。 */
    private final int dedupeCapacity;

    /**
     * 当前存活的通道。
     *
     * <p>打开通道与整体关闭时的快照由 {@link #lifecycleLock} 串行；worker 正常终止后
     * 从该并发集合中自行移除自己。</p>
     */
    private final Set<Channel> channels = ConcurrentHashMap.newKeySet();

    /**
     * 打开通道与整体关闭之间的互斥锁。
     *
     * <p>它保证 close 做完“置关闭标志 + 取快照”后不会再有新通道漏网；不保护单个
     * Channel 的队列状态（那是 {@link Channel#lock} 的职责）。</p>
     */
    private final Object lifecycleLock = new Object();

    /** 整体接纳器是否已关闭；只允许 close 从 false 成功切到 true 一次。 */
    private final AtomicBoolean closed = new AtomicBoolean(false);

    /**
     * 使用默认去重设置构造：5 分钟窗口、最多 4096 个摘要。
     *
     * @param downstream    出队后的事件消费者，不能为 null
     * @param queueCapacity 单个通道的队列容量，必须为正数
     * @param closeTimeout 全部通道关闭时等待排空的总期限，不能为负数
     */
    public BotEventIngress(Consumer<YuniEvent> downstream, int queueCapacity, Duration closeTimeout) {
        this(downstream, queueCapacity, closeTimeout, Duration.ofMinutes(5), 4096);
    }

    /**
     * 创建入站接纳器并保存所有通道共享的限额与去重配置。
     *
     * @param downstream    出队后的事件消费者，不能为 null
     * @param queueCapacity 单个通道的队列容量（不含 worker 正在处理的那一条），必须为正数
     * @param closeTimeout  关闭时等待全部通道排空的总期限，不能为负数
     * @param dedupeWindow  去重滑动窗口，不能为负数；0 表示关闭去重
     * @param dedupeCapacity 每个通道最多保留的去重摘要数，必须为正数
     */
    public BotEventIngress(Consumer<YuniEvent> downstream,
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
     * 为一个受管适配器实例创建独立的有序接纳通道，并立即启动它的专属 worker。
     *
     * <p>每个返回的通道都有自己的队列、去重表、锁和线程；一个实例满队或下游阻塞
     * 不会直接阻塞其他实例的通道。{@code name} 只用于线程名
     * （{@code yuni-ingress-<name>}）、日志和状态展示，本方法不要求它唯一，也不按它
     * 去重，调用方应传入可区分的实例 ID。</p>
     *
     * @param name 通道/适配器实例标识，不能为 null 或空白
     * @return 已启动的独立通道
     * @throws IllegalStateException 接纳器已整体关闭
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
     * 停用全部通道，并在统一的关闭期限内等待已接纳事件处理完。
     *
     * <p>先对通道快照逐个 {@link Channel#retire()}，让它们停止接纳并唤醒 worker；
     * 所有通道共享同一个截止时间，而不是每条通道各等 {@code closeTimeout}。
     * 到期仍有通道未排空时，逐个中断其 worker；尚未处理的事件保留在队列中，
     * {@link ChannelStats#pending()} 仍可观察。方法可重复调用，仅首次调用会执行排空。</p>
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
     * 一个受管适配器实例的有界 FIFO 接纳通道。
     *
     * <h2>锁与状态</h2>
     * <p>{@link #lock} 保护队列、接纳/终止标志、统计计数、去重表和 worker 的等待状态；
     * {@link #changed} 在“有新事件入队 / retire / worker 终止”时唤醒等待方。只有出队
     * 受锁保护，{@link #downstream} 的调用始终在锁外执行，避免慢下游卡住入队和关停观察。</p>
     *
     * <h2>排队与背压</h2>
     * <p>{@link #onEvent(YuniEvent)} 的判断顺序固定为：是否仍接纳且队列未满 → 是否重复
     * → 追加队尾。被拒绝的事件立即返回并累计 {@link #rejected}，因此不会阻塞上游；
     * 重复事件只累计 {@link #duplicates}，不进入队列。{@link #capacity} 只限制等待队列，
     * 不包含 worker 正在处理的那一条。</p>
     *
     * <h2>退出</h2>
     * <p>{@link #retire()} 不再接纳新事件，但允许 worker 处理完已入队事件；只有队列为空
     * 且不再接纳时 worker 才正常退出并从 {@link #channels} 移除自己。因关闭超时被中断时，
     * 队列中剩余事件保持不变。</p>
     */
    public final class Channel implements BotEventCallback {

        /** 通道/实例标识，用于线程名与日志。 */
        private final String name;

        /** 保护队列、计数、去重表与关闭标志；也用于条件等待与唤醒。 */
        private final ReentrantLock lock = new ReentrantLock();

        /** worker 在队列空且仍在接纳时等待的条件；入队、retire、终止时发出信号。 */
        private final Condition changed = lock.newCondition();

        /** 等待消费的事件队列；仅在 lock 内访问，队尾入、队首出。 */
        private final Deque<YuniEvent> queue = new ArrayDeque<>();

        /** 该通道唯一的消费线程，在 openChannel 返回前启动。 */
        private final Thread worker;

        /** 队列容量；不包含 worker 已经取出、正在锁外执行下游回调的事件。 */
        private final long capacity;

        /**
         * 去重历史：SHA-256 摘要 → 最近一次接纳或命中的 {@link System#nanoTime()}。
         *
         * <p>构造参数 {@code accessOrder = true} 使迭代顺序按最近一次 put/get 排列：
         * 每次新写入或重复命中都会把键移到尾部，所以头部是最久未见的条目。此表只在
         * {@link #lock} 内访问，不是并发 Map。</p>
         */
        private final Map<String, Long> recentPayloads = new LinkedHashMap<>(64, 0.75f, true);

        /** 是否仍在接纳新事件；由 lock 保护。retire 后为 false。 */
        private boolean accepting = true;

        /** worker 是否已经退出；由 lock 保护，用于 awaitDrained 的完成通知。 */
        private boolean terminated;

        /** 累计成功进入队列的事件数（含已被消费和仍在排队的）。 */
        private long accepted;

        /** 累计因未接纳或队列已满而被拒绝的事件数。 */
        private long rejected;

        /** 累计因窗口内重复而被丢弃的事件数；这些事件不占用队列容量。 */
        private long duplicates;

        private Channel(String name, long capacity) {
            this.name = name;
            this.capacity = capacity;
            // daemon：停止应用时不因一条未能退出的入站线程而阻止 JVM 退出；
            // 正常关闭仍由 BotEventIngress.close() 的排空/中断流程负责。
            this.worker = new Thread(this::run, "yuni-ingress-" + name);
            this.worker.setDaemon(true);
        }

        private void start() {
            worker.start();
        }

        /**
         * 尝试以非阻塞方式接纳一条事件。
         *
         * <p>本方法在网络回调线程（WebSocket）或 Spring MVC 请求线程（HTTP）上执行：
         * 只在通道锁内完成短临界区，不调用下游、不等待 worker，也不会因为下游处理慢
         * 而阻塞。被接受的事件按调用取得锁的顺序追加到队尾；真正的下游处理由 worker
         * 稍后在锁外完成。</p>
         *
         * <p>判定优先级：先看接纳状态与队列容量，再看是否重复。因此：</p>
         * <ul>
         *   <li>停止接纳或队列已满：立即拒绝并累计 {@code rejected}，不查询去重表；</li>
         *   <li>未满且是窗口内重复：累计 {@code duplicates} 并丢弃，不占队列位置；</li>
         *   <li>其他：追加队尾、累计 {@code accepted}、唤醒 worker。</li>
         * </ul>
         *
         * @param event 已经翻译完成、准备进入该实例队列的事件，不能为 null
         */
        @Override
        public void onEvent(YuniEvent event) {
            Objects.requireNonNull(event, "event");
            long rejectedNow = 0;
            lock.lock();
            try {
                // 先判断背压，再做去重：满队时没有空闲位置，无论是否重复都按拒绝计数。
                if (!accepting || queue.size() >= capacity) {
                    rejectedNow = ++rejected;
                } else if (isDuplicate(event)) {
                    duplicates++;
                } else {
                    queue.addLast(event);
                    accepted++;
                    // 仅在有新元素时唤醒；worker 被唤醒后会重新检查中断、队列和接纳标志。
                    changed.signal();
                }
            } finally {
                lock.unlock();
            }
            // 日志放在锁外，避免日志 I/O 拉长生产者之间的串行区；按 1、1000、2000... 采样。
            if (rejectedNow > 0 && (rejectedNow == 1 || rejectedNow % 1000 == 0)) {
                log.warn("入站通道 {} 拒绝事件（未接纳或队列已满），累计拒绝 {} 条", name, rejectedNow);
            }
        }

        /**
         * 停止接纳新事件，但保留队列让 worker 继续处理已接纳的事件。
         *
         * <p>幂等；重复调用只再次发出唤醒信号。调用后新到事件在 {@link #onEvent} 中
         * 直接按拒绝计数，不会入队。</p>
         */
        public void retire() {
            lock.lock();
            try {
                accepting = false;
                // 可能 worker 正在空队列上 await；唤醒后它会走“队列为空且不再接纳”的退出分支。
                changed.signalAll();
            } finally {
                lock.unlock();
            }
        }

        /**
         * 在给定期限内等待 worker 排空队列并退出。
         *
         * <p>“完成”指 worker 已经退出、队列中没有待取事件；不包含下游自行提交到其他
         * 线程池、且没有等待其完成的异步工作。等待期间释放 {@link #lock}，不阻碍入队或
         * retire。若当前线程在等待中被中断，会恢复中断标志并返回 false。</p>
         *
         * @param timeout 本次等待的最长时长，必须非空
         * @return true 表示 worker 已终止；false 表示等待超时/被中断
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

        /**
         * 返回当前通道的一致性统计快照。
         *
         * <p>计数器在队列锁内读取，避免单个字段分别读取导致组合状态不一致。{@code pending}
         * 只表示仍在 queue 中等待的事件；正在锁外调用下游的那一条已不在集合中。</p>
         */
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

        /**
         * 判断一条载荷是否落在该通道的滑动去重窗口内；必须持有 {@link #lock} 调用。
         *
         * <p>实现是按“最近一次见到”排序的滑动窗口：</p>
         * <ol>
         *   <li>从最久未见的表头开始清理：{@code now - lastSeen > window} 的条目过期，
         *       惰性移除；遇到第一条仍在窗口内的条目即可停止，因为后面只会更新。</li>
         *   <li>对载荷原文求 SHA-256 摘要并查找历史。</li>
         *   <li>命中的摘要仍在窗口内：刷新其时间戳（向后滑动窗口），返回 true 表示重复；
         *       即使之后反复命中，也会持续延长该载荷的抑制时间。</li>
         *   <li>未命中（或已过期）：写入当前时间戳；若摘要数超过容量，按最久未见淘汰，
         *       最后返回 false 表示应接纳入队。</li>
         * </ol>
         *
         * <p>边界：无 rawJson、空白 rawJson 或窗口为 0 时直接放行且不写去重表。窗口内
         * 仅保留“曾见过”的消息，不保存原始 JSON，也不根据 message_id 关联；因此内存
         * 上限由 {@link #dedupeCapacity} 决定，重启和跨实例都不共享该历史。</p>
         *
         * @param event 待接纳事件，其 rawJson 可空
         * @return true 表示窗口内重复，调用方不应入队；false 表示应按新事件接纳
         */
        private boolean isDuplicate(YuniEvent event) {
            String rawJson = event.getRawJson();
            // 快速路径：没有可比较的原始载荷，或显式关闭了去重（窗口为 0）。
            if (rawJson == null || rawJson.isBlank() || dedupeWindow.isZero()) {
                return false;
            }
            long now = System.nanoTime();
            long windowNanos = dedupeWindow.toNanos();
            // accessOrder=true 保证迭代顺序就是“最近一次写入/访问”的顺序。
            // 移除表头所有过期项；一旦遇到未过期项，后面的条目更新，无需继续扫描。
            Iterator<Map.Entry<String, Long>> iterator = recentPayloads.entrySet().iterator();
            while (iterator.hasNext()) {
                Map.Entry<String, Long> eldest = iterator.next();
                if (now - eldest.getValue() <= windowNanos) {
                    break;
                }
                iterator.remove();
            }
            String digest = digest(rawJson);
            // get() 对 accessOrder 表也会把命中项移到尾部；下面 put() 再刷新时间戳。
            Long lastSeen = recentPayloads.get(digest);
            if (lastSeen != null) {
                if (now - lastSeen <= windowNanos) {
                    // 滑动窗口的关键：不是从首次出现开始固定过期，而是每次命中都续期。
                    recentPayloads.put(digest, now);
                    return true;
                }
                recentPayloads.remove(digest);
            }
            // 新载荷：记下当前纳秒时间；容量淘汰发生在写入之后、下一次读取之前。
            recentPayloads.put(digest, now);
            while (recentPayloads.size() > dedupeCapacity) {
                // 表头最久未见；容量满后每新增一个摘要，最多淘汰一个表头摘要。
                Iterator<String> oldest = recentPayloads.keySet().iterator();
                oldest.next();
                oldest.remove();
            }
            return false;
        }

        private void interruptWorker() {
            worker.interrupt();
        }

        /**
         * 通道唯一的消费循环：等待事件、取出队首、在锁外调用下游。
         *
         * <p>循环在 {@link #lock} 内等待/取事件，进入下游调用前释放锁并在 finally 中
         * 重新取得，因此下游阻塞期间生产者仍可入队或调用 retire。退出条件：</p>
         * <ul>
         *   <li>检测到 worker 被中断：立即终止并保留队列中尚未处理的事件供统计观察；</li>
         *   <li>已被 retire 且队列为空：正常终止，移除通道并唤醒 awaitDrained 的等待者；</li>
         *   <li>队列为空但仍在接纳：继续在 {@link #changed} 上等待新事件。</li>
         * </ul>
         *
         * <p>下游调用抛出的任何 {@link Throwable} 只影响当前事件：记录异常后继续取下一条，
         * 不会杀死 worker；队列中的后续事件不会因前一条业务失败而被丢弃。</p>
         */
        private void run() {
            lock.lock();
            try {
                while (true) {
                    // 关闭超时触发 interrupt 时，在下一次循环起点尽快退出，不继续取队列。
                    if (Thread.currentThread().isInterrupted()) {
                        accepting = false;
                        terminated = true;
                        channels.remove(this);
                        changed.signalAll();
                        return;
                    }
                    // 队列空且仍接纳：释放锁并等待。只有 onEvent / retire 会 signal；
                    // 被中断时走与上面相同的终止清理路径。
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
                    // 不再接纳且队列已空：worker 正常完成排空并退出。
                    if (queue.isEmpty()) {
                        terminated = true;
                        channels.remove(this);
                        changed.signalAll();
                        return;
                    }
                    // 只把队列的取出动作放在锁内；当前事件不在 queue 中，因此 capacity 统计的是等待量。
                    YuniEvent event = queue.removeFirst();
                    lock.unlock();
                    try {
                        // 锁外调用下游：下游可能做数据库写入、插件匹配等较慢的工作；
                        // 这里只保证本通道内同一时间只有一条事件进入下游，不保证跨通道顺序。
                        downstream.accept(event);
                    } catch (Throwable error) {
                        log.error("入站通道 {} 分发事件失败，继续处理后续事件", name, error);
                    } finally {
                        // 无论下游是否抛错都重新持锁，进入下一轮等待/取事件。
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

    /**
     * 计算载荷原文的 SHA-256 摘要，并以小写十六进制字符串作为去重键。
     *
     * <p>摘要固定为 64 个字符，因此去重表内存只与条目数有关，而不与消息长度有关。
     * 摘要针对 {@code rawJson} 的 UTF-8 字节计算：只改 JSON 空白、字段顺序或转义形式
     * 也会得到不同摘要，不被视为同一条载荷。</p>
     */
    private static String digest(String rawJson) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(rawJson.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM 不提供 SHA-256", e);
        }
    }

    /**
     * 某个通道在某一时刻的统计快照。
     *
     * <ul>
     *   <li>{@code pending}：仍在队列中、尚未被 worker 取走的事件数（不含正在处理的一条）；</li>
     *   <li>{@code accepted}/{@code rejected}/{@code duplicates}：进程内累计计数；</li>
     *   <li>{@code accepting}/{@code terminated}/{@code workerAlive}：接纳与退出状态。</li>
     * </ul>
     */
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
