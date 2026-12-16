package com.yuier.yuni.engine.bot;

import com.yuier.yuni.core.bot.BotKey;
import com.yuier.yuni.core.bot.BotCapabilityLease;
import com.yuier.yuni.core.bot.GroupQueryCapability;
import com.yuier.yuni.core.bot.ImageUrlQueryCapability;
import com.yuier.yuni.core.bot.MessageSendCapability;
import com.yuier.yuni.core.bot.YuniBot;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

class DefaultBotCapabilityRegistryTest {

    @Test
    void publishesByBotKeyAndOldGenerationCannotRevokeReplacement() {
        DefaultBotCapabilityRegistry registry = new DefaultBotCapabilityRegistry();
        BotKey key = BotKey.of("onebot", "10001");
        YuniBot oldBot = mock(YuniBot.class, withSettings()
                .extraInterfaces(MessageSendCapability.class, GroupQueryCapability.class));
        when(oldBot.getPlatform()).thenReturn("onebot");
        when(oldBot.getBotId()).thenReturn("10001");
        YuniBot newBot = mock(YuniBot.class, withSettings()
                .extraInterfaces(MessageSendCapability.class, GroupQueryCapability.class));
        when(newBot.getPlatform()).thenReturn("onebot");
        when(newBot.getBotId()).thenReturn("10001");

        registry.botAvailable(oldBot);
        assertTrue(registry.find(key, MessageSendCapability.class).orElseThrow() == oldBot);
        assertEquals(List.of(key), registry.keys(MessageSendCapability.class));
        BotCapabilityLease<MessageSendCapability> oldLease =
                registry.lease(key, MessageSendCapability.class).orElseThrow();
        assertTrue(oldLease.isValid());
        registry.botAvailable(newBot);
        assertFalse(oldLease.isValid(), "新代际替换后旧租约必须失效");
        assertTrue(oldLease.capability() == null);
        registry.botUnavailable(oldBot);
        assertTrue(registry.find(key, MessageSendCapability.class).orElseThrow() == newBot);
        assertTrue(registry.find(key, GroupQueryCapability.class).orElseThrow() == newBot);
        BotCapabilityLease<MessageSendCapability> currentLease =
                registry.lease(key, MessageSendCapability.class).orElseThrow();
        registry.botUnavailable(newBot);
        assertFalse(currentLease.isValid());
        assertTrue(registry.find(key, MessageSendCapability.class).isEmpty());
        assertFalse(registry.find(key, GroupQueryCapability.class).isPresent());
    }

    @Test
    void closingAConsumerLeaseDoesNotUnpublishTheCapability() {
        DefaultBotCapabilityRegistry registry = new DefaultBotCapabilityRegistry();
        BotKey key = BotKey.of("onebot", "10002");
        YuniBot bot = mock(YuniBot.class, withSettings().extraInterfaces(GroupQueryCapability.class));
        when(bot.getPlatform()).thenReturn("onebot");
        when(bot.getBotId()).thenReturn("10002");
        registry.botAvailable(bot);

        BotCapabilityLease<GroupQueryCapability> consumer =
                registry.firstLease(GroupQueryCapability.class).orElseThrow();
        assertTrue(consumer.isValid());
        consumer.close();

        assertFalse(consumer.isValid());
        assertTrue(registry.find(key, GroupQueryCapability.class).isPresent());
        BotCapabilityLease<GroupQueryCapability> another =
                registry.firstLease(GroupQueryCapability.class).orElseThrow();
        assertTrue(another.isValid());
        another.close();
    }

    @Test
    void publishesImageUrlQueryCapabilityForSupportingBots() {
        DefaultBotCapabilityRegistry registry = new DefaultBotCapabilityRegistry();
        BotKey key = BotKey.of("onebot", "10003");
        YuniBot bot = mock(YuniBot.class, withSettings().extraInterfaces(ImageUrlQueryCapability.class));
        when(bot.getPlatform()).thenReturn("onebot");
        when(bot.getBotId()).thenReturn("10003");

        registry.botAvailable(bot);

        assertTrue(registry.find(key, ImageUrlQueryCapability.class).orElseThrow() == bot);
        registry.botUnavailable(bot);
        assertTrue(registry.find(key, ImageUrlQueryCapability.class).isEmpty());
    }
}
