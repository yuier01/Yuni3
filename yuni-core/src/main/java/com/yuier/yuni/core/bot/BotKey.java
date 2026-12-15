package com.yuier.yuni.core.bot;

import java.util.Locale;
import java.util.Objects;

/**
 * 核心分配的稳定机器人标识。
 *
 * @param platform 平台标识，例如 onebot
 * @param botId    该平台上的机器人账号
 */
public record BotKey(String platform, String botId) implements Comparable<BotKey> {

    public BotKey {
        platform = requireText(platform, "platform").toLowerCase(Locale.ROOT);
        botId = requireText(botId, "botId");
    }

    public static BotKey of(String platform, String botId) {
        return new BotKey(platform, botId);
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value.trim();
    }

    @Override
    public String toString() {
        return platform + ":" + botId;
    }

    @Override
    public int compareTo(BotKey other) {
        int byPlatform = platform.compareTo(other.platform);
        return byPlatform != 0 ? byPlatform : botId.compareTo(other.botId);
    }
}
