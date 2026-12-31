package com.yuier.yuni.core.bot;

import com.yuier.yuni.core.event.BotEventCallback;
import com.yuier.yuni.core.model.message.MessageChain;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 核心的机器人目录与稳定句柄注册表。
 *
 * <p>注册表不知道适配器如何建连。适配器编排器通过 {@link Registration}
 * 绑定或解除某个接入代际，业务调用通过 {@link BotHandle} 按当前绑定执行。
 * 旧调用已经选中的代际不会被强制改变；新调用使用绑定更新后的代际。</p>
 */
public final class BotRegistry {

    private final ConcurrentMap<BotKey, Registration> registrations = new ConcurrentHashMap<>();

    /**
     * 注册一个机器人标识，并创建对应的稳定句柄。重复注册同一标识会被拒绝。
     */
    public Registration register(BotKey key) {
        Objects.requireNonNull(key, "key");
        Registration created = new Registration(key);
        Registration previous = registrations.putIfAbsent(key, created);
        if (previous != null) {
            throw new IllegalStateException("机器人标识已注册: " + key);
        }
        return created;
    }

    public Optional<BotHandle> find(BotKey key) {
        Objects.requireNonNull(key, "key");
        Registration registration = registrations.get(key);
        return registration == null ? Optional.empty() : Optional.of(registration.handle());
    }

    /**
     * 返回已注册的句柄。句柄存在不代表当前有可用连接，没有绑定时调用操作会抛
     * {@link BotUnavailableException}。
     */
    public BotHandle get(BotKey key) {
        Objects.requireNonNull(key, "key");
        Registration registration = registrations.get(key);
        if (registration == null) {
            throw new BotUnavailableException("机器人标识未注册: " + key);
        }
        return registration.handle();
    }

    public List<BotHandle> list() {
        return registrations.values().stream()
                .map(Registration::handle)
                .sorted(Comparator.comparing(BotHandle::getKey))
                .toList();
    }

    /**
     * 移除注册并使旧句柄不再接受新调用。已经开始的调用仍由调用时选中的对象完成。
     */
    public boolean remove(Registration registration) {
        Objects.requireNonNull(registration, "registration");
        if (registrations.remove(registration.key, registration)) {
            registration.deactivate();
            return true;
        }
        return false;
    }

    /**
     * 一个机器人标识的生命周期入口。只有适配器编排器持有绑定权限，
     * 业务方只拿到 {@link #handle()}。
     */
    public static final class Registration {

        private final BotKey key;
        private final RoutingBotHandle handle;
        private final AtomicReference<YuniBot> delegate = new AtomicReference<>();
        private final AtomicBoolean active = new AtomicBoolean(true);

        private Registration(BotKey key) {
            this.key = key;
            this.handle = new RoutingBotHandle(key, delegate);
        }

        public BotHandle handle() {
            return handle;
        }

        /**
         * 把后续调用切换到给定接入代际。绑定是引用替换，不会连接或修改旧代际。
         */
        public void bind(YuniBot bot) {
            Objects.requireNonNull(bot, "bot");
            synchronized (this) {
                ensureActive();
                delegate.set(bot);
            }
        }

        /**
         * 仅在当前绑定仍是给定对象时解除，避免延迟清理误删后来绑定的新代际。
         */
        public boolean unbind(YuniBot expected) {
            Objects.requireNonNull(expected, "expected");
            synchronized (this) {
                return active.get() && delegate.compareAndSet(expected, null);
            }
        }

        /** 当前绑定仅供编排和测试观测，业务代码不应持有返回值。 */
        public Optional<YuniBot> boundBot() {
            return Optional.ofNullable(delegate.get());
        }

        public boolean isActive() {
            return active.get();
        }

        private synchronized void deactivate() {
            active.set(false);
            delegate.set(null);
        }

        private void ensureActive() {
            if (!active.get()) {
                throw new IllegalStateException("机器人注册已移除: " + key);
            }
        }
    }

    private static final class RoutingBotHandle implements BotHandle {

        private final BotKey key;
        private final AtomicReference<YuniBot> delegate;

        private RoutingBotHandle(BotKey key, AtomicReference<YuniBot> delegate) {
            this.key = key;
            this.delegate = delegate;
        }

        @Override
        public BotKey getKey() {
            return key;
        }

        @Override
        public BotStatus getStatus() {
            YuniBot bot = delegate.get();
            return bot == null ? BotStatus.OFFLINE : bot.getStatus();
        }

        @Override
        public java.util.concurrent.CompletableFuture<Void> connect() {
            return current().connect();
        }

        @Override
        public java.util.concurrent.CompletableFuture<Void> disconnect() {
            return current().disconnect();
        }

        @Override
        public void setEventCallback(BotEventCallback callback) {
            current().setEventCallback(callback);
        }

        @Override
        public MessageSentResult sendMessage(MessageTarget target, MessageChain message) {
            return current().sendMessage(target, message);
        }

        @Override
        public void recallMessage(String messageId) {
            current().recallMessage(messageId);
        }

        @Override
        public Optional<List<BotGroupInfo>> getGroupList() {
            return current().getGroupList();
        }

        @Override
        public Optional<BotGroupInfo> getGroupInfo(String groupId) {
            return current().getGroupInfo(groupId);
        }

        @Override
        public Optional<BotGroupInfo> getGroupInfo(String groupId, boolean noCache) {
            return current().getGroupInfo(groupId, noCache);
        }

        @Override
        public Optional<List<BotGroupMemberInfo>> getGroupMemberList(String groupId) {
            return current().getGroupMemberList(groupId);
        }

        @Override
        public Optional<List<BotGroupMemberInfo>> getGroupMemberList(String groupId, boolean noCache) {
            return current().getGroupMemberList(groupId, noCache);
        }

        @Override
        public Optional<BotGroupMemberInfo> getGroupMemberInfo(String groupId, String userId) {
            return current().getGroupMemberInfo(groupId, userId);
        }

        @Override
        public Optional<BotGroupMemberInfo> getGroupMemberInfo(String groupId, String userId, boolean noCache) {
            return current().getGroupMemberInfo(groupId, userId, noCache);
        }

        @Override
        public Optional<BotUserInfo> getUserInfo(String userId) {
            return current().getUserInfo(userId);
        }

        @Override
        public Optional<BotUserInfo> getUserInfo(String userId, boolean noCache) {
            return current().getUserInfo(userId, noCache);
        }

        @Override
        public Optional<BotMessageInfo> getMessage(String messageId) {
            return current().getMessage(messageId);
        }

        @Override
        public void kickMember(String groupId, String userId, boolean rejectAddRequest) {
            current().kickMember(groupId, userId, rejectAddRequest);
        }

        @Override
        public void banMember(String groupId, String userId, long durationSeconds) {
            current().banMember(groupId, userId, durationSeconds);
        }

        private YuniBot current() {
            YuniBot bot = delegate.get();
            if (bot == null) {
                throw new BotUnavailableException("机器人当前没有可用连接: " + key);
            }
            return bot;
        }
    }
}
