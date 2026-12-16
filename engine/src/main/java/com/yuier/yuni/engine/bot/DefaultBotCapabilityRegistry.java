package com.yuier.yuni.engine.bot;

import com.yuier.yuni.core.bot.BotAvailabilityListener;
import com.yuier.yuni.core.bot.BotCapabilityRegistry;
import com.yuier.yuni.core.bot.BotCapabilityLease;
import com.yuier.yuni.core.bot.BotKey;
import com.yuier.yuni.core.bot.GroupQueryCapability;
import com.yuier.yuni.core.bot.MessageSendCapability;
import com.yuier.yuni.core.bot.YuniBot;
import com.yuier.yuni.core.bot.BotStatusCapability;
import com.yuier.yuni.core.bot.GroupMemberQueryCapability;
import com.yuier.yuni.core.bot.ImageUrlQueryCapability;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 随适配器代际上下线发布/撤销细粒度能力。同一 BotKey 的新代际覆盖旧代际，
 * 旧代际下线只移除仍然由它提供的能力，不会误删新代际。
 */
public final class DefaultBotCapabilityRegistry implements BotCapabilityRegistry, BotAvailabilityListener {

    private static final List<Class<?>> CAPABILITIES = List.of(
            MessageSendCapability.class, GroupQueryCapability.class, BotStatusCapability.class,
            GroupMemberQueryCapability.class, ImageUrlQueryCapability.class, YuniBot.class);

    private final class Lease implements BotCapabilityLease<Object> {
        private final Key key;
        private final Object instance;
        private final Object capability;
        /** Non-null for consumer views; the registry owns the actual entry. */
        private final Lease entry;
        private final AtomicBoolean closed = new AtomicBoolean(false);

        private Lease(Key key, Object instance, Object capability, Lease entry) {
            this.key = key;
            this.instance = instance;
            this.capability = capability;
            this.entry = entry;
        }

        @Override public BotKey botKey() { return key.botKey(); }
        @Override public Class<Object> capabilityType() { return (Class<Object>) key.type(); }
        @Override public Object capability() { return isValid() ? capability : null; }
        @Override public boolean isValid() {
            return !closed.get() && (entry == null || entry.isValid());
        }
        @Override public void close() {
            closed.set(true);
            // Closing a consumer's lease must not unpublish the bot capability.
            // Only the registry-owned entry itself is removed here.
            if (entry == null) entries.remove(key, this);
        }
    }

    private final Map<Key, Lease> entries = new ConcurrentHashMap<>();

    /**
     * 实例上下文动态登记能力的入口；同一键/类型的新能力使旧租约失效。
     */
    public <T> BotCapabilityLease<T> register(BotKey botKey, Class<T> capabilityType, T capability) {
        Key key = new Key(botKey, capabilityType);
        Lease lease = new Lease(key, capability, capability, null);
        Lease previous = entries.put(key, lease);
        if (previous != null) {
            previous.close();
        }
        @SuppressWarnings("unchecked")
        BotCapabilityLease<T> typed = (BotCapabilityLease<T>) lease;
        return typed;
    }

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public void botAvailable(YuniBot bot) {
        BotKey key = BotKey.of(bot.getPlatform(), bot.getBotId());
        for (Class<?> type : CAPABILITIES) {
            if (bot instanceof TrackedYuniBot tracked && !tracked.supports(type)) {
                continue;
            }
            if (type.isInstance(bot)) {
                register(key, (Class) type, bot);
            }
        }
    }

    @Override
    public void botUnavailable(YuniBot bot) {
        BotKey key = BotKey.of(bot.getPlatform(), bot.getBotId());
        entries.forEach((entryKey, lease) -> {
            if (entryKey.botKey().equals(key) && lease.instance == bot) {
                lease.close();
                entries.remove(entryKey, lease);
            }
        });
    }

    @Override
    public <T> Optional<T> find(BotKey botKey, Class<T> capabilityType) {
        BotCapabilityLease<T> lease = leaseInternal(new Key(botKey, capabilityType), capabilityType);
        return lease == null ? Optional.empty() : Optional.of(lease.capability());
    }

    @Override
    public <T> Optional<BotCapabilityLease<T>> lease(BotKey botKey, Class<T> capabilityType) {
        return Optional.ofNullable(leaseInternal(new Key(botKey, capabilityType), capabilityType));
    }

    @SuppressWarnings("unchecked")
    private <T> BotCapabilityLease<T> leaseInternal(Key key, Class<T> capabilityType) {
        Lease entry = entries.get(key);
        return entry == null || !entry.isValid()
                ? null
                : (BotCapabilityLease<T>) new Lease(key, entry.instance, entry.capability, entry);
    }

    @Override
    public <T> List<BotKey> keys(Class<T> capabilityType) {
        return entries.keySet().stream()
                .filter(key -> key.type() == capabilityType)
                .map(Key::botKey)
                .distinct()
                .toList();
    }

    private record Key(BotKey botKey, Class<?> type) {
    }
}
