package com.yuier.yuni.engine.bot;

import com.yuier.yuni.core.bot.BotAvailabilityListener;
import com.yuier.yuni.core.bot.BotCapabilityRegistry;
import com.yuier.yuni.core.bot.BotKey;
import com.yuier.yuni.core.bot.GroupQueryCapability;
import com.yuier.yuni.core.bot.MessageSendCapability;
import com.yuier.yuni.core.bot.YuniBot;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 随适配器代际上下线发布/撤销细粒度能力。同一 BotKey 的新代际覆盖旧代际，
 * 旧代际下线只移除仍然由它提供的能力，不会误删新代际。
 */
public final class DefaultBotCapabilityRegistry implements BotCapabilityRegistry, BotAvailabilityListener {

    private static final List<Class<?>> CAPABILITIES = List.of(
            MessageSendCapability.class, GroupQueryCapability.class, YuniBot.class);

    private record Entry(Object instance, Object capability) {
    }

    private final Map<Key, Entry> entries = new ConcurrentHashMap<>();

    @Override
    public void botAvailable(YuniBot bot) {
        BotKey key = BotKey.of(bot.getPlatform(), bot.getBotId());
        for (Class<?> type : CAPABILITIES) {
            if (type.isInstance(bot)) {
                entries.put(new Key(key, type), new Entry(bot, bot));
            }
        }
    }

    @Override
    public void botUnavailable(YuniBot bot) {
        BotKey key = BotKey.of(bot.getPlatform(), bot.getBotId());
        entries.entrySet().removeIf(entry -> entry.getKey().botKey().equals(key)
                && entry.getValue().instance() == bot);
    }

    @Override
    public <T> Optional<T> find(BotKey botKey, Class<T> capabilityType) {
        Entry entry = entries.get(new Key(botKey, capabilityType));
        return entry == null ? Optional.empty() : Optional.of(capabilityType.cast(entry.capability()));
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
