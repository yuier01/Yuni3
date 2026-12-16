package com.yuier.yuni.core.bot;

import com.yuier.yuni.core.model.message.MessageChain;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BotRegistryTest {

    @Test
    void keyNormalizesPlatformAndRejectsBlankParts() {
        assertEquals(new BotKey("onebot", "10001"), BotKey.of(" OneBot ", " 10001 "));
        assertThrows(IllegalArgumentException.class, () -> BotKey.of(" ", "10001"));
        assertThrows(IllegalArgumentException.class, () -> BotKey.of("onebot", ""));
        assertThrows(NullPointerException.class, () -> BotKey.of(null, "10001"));
    }

    @Test
    void registeredHandleKeepsIdentityWithoutABoundConnection() {
        BotRegistry registry = new BotRegistry();
        BotKey key = BotKey.of("onebot", "10001");
        BotRegistry.Registration registration = registry.register(key);
        BotHandle handle = registration.handle();

        assertEquals(key, handle.getKey());
        assertEquals("onebot", handle.getPlatform());
        assertEquals("10001", handle.getBotId());
        assertEquals(BotStatus.OFFLINE, handle.getStatus());
        BotUnavailableException error = assertThrows(BotUnavailableException.class, handle::getGroupList);
        assertTrue(error.getMessage().contains(key.toString()));
        assertSame(handle, registry.get(key));
        assertTrue(registry.find(key).isPresent());
        assertThrows(IllegalStateException.class, () -> registry.register(key));
    }

    @Test
    void boundCallsUseTheCurrentGenerationAndReplacementChangesOnlyLaterCalls() throws Exception {
        BotRegistry registry = new BotRegistry();
        BotRegistry.Registration registration = registry.register(BotKey.of("onebot", "10001"));
        BotHandle handle = registration.handle();
        YuniBot oldBot = mock(YuniBot.class);
        YuniBot newBot = mock(YuniBot.class);
        List<BotGroupInfo> oldGroups = List.of(mock(BotGroupInfo.class));
        List<BotGroupInfo> newGroups = List.of(mock(BotGroupInfo.class));
        CountDownLatch oldCallEntered = new CountDownLatch(1);
        CountDownLatch releaseOldCall = new CountDownLatch(1);

        when(oldBot.getStatus()).thenReturn(BotStatus.ONLINE);
        when(newBot.getStatus()).thenReturn(BotStatus.ERROR);
        when(oldBot.getGroupList()).thenAnswer(invocation -> {
            oldCallEntered.countDown();
            assertTrue(releaseOldCall.await(3, TimeUnit.SECONDS));
            return Optional.of(oldGroups);
        });
        when(newBot.getGroupList()).thenReturn(Optional.of(newGroups));
        when(newBot.getPlatform()).thenReturn("onebot");
        when(newBot.getBotId()).thenReturn("10001");

        registration.bind(oldBot);
        ExecutorService caller = Executors.newSingleThreadExecutor();
        try {
            Future<Optional<List<BotGroupInfo>>> inFlight = caller.submit(handle::getGroupList);
            assertTrue(oldCallEntered.await(2, TimeUnit.SECONDS));

            registration.bind(newBot);
            assertEquals(BotStatus.ERROR, handle.getStatus());
            assertEquals(Optional.of(newGroups), handle.getGroupList());
            assertFalse(inFlight.isDone(), "已选旧代际的调用不能在切换时被改道");

            releaseOldCall.countDown();
            assertEquals(Optional.of(oldGroups), inFlight.get(2, TimeUnit.SECONDS));
            assertEquals("onebot", handle.getPlatform());
            assertEquals("10001", handle.getBotId());
            verify(oldBot).getGroupList();
            verify(newBot).getGroupList();
        } finally {
            releaseOldCall.countDown();
            caller.shutdownNow();
        }
    }

    @Test
    void sendsAndLifecycleOperationsAreDelegated() {
        BotRegistry registry = new BotRegistry();
        BotRegistry.Registration registration = registry.register(BotKey.of("onebot", "10001"));
        YuniBot bot = mock(YuniBot.class);
        MessageTarget target = mock(MessageTarget.class);
        MessageChain chain = mock(MessageChain.class);
        MessageSentResult sent = MessageSentResult.ok("message-1");
        when(bot.sendMessage(target, chain)).thenReturn(sent);
        when(bot.disconnect()).thenReturn(java.util.concurrent.CompletableFuture.completedFuture(null));
        registration.bind(bot);

        assertSame(sent, registration.handle().sendMessage(target, chain));
        registration.handle().disconnect().join();
        verify(bot).sendMessage(target, chain);
        verify(bot).disconnect();
    }

    @Test
    void unbindOnlyRemovesTheExpectedBinding() {
        BotRegistry registry = new BotRegistry();
        BotRegistry.Registration registration = registry.register(BotKey.of("onebot", "10001"));
        YuniBot bound = mock(YuniBot.class);
        YuniBot other = mock(YuniBot.class);
        registration.bind(bound);

        assertFalse(registration.unbind(other));
        assertSame(bound, registration.boundBot().orElseThrow());
        assertTrue(registration.unbind(bound));
        assertEquals(BotStatus.OFFLINE, registration.handle().getStatus());
        assertThrows(BotUnavailableException.class, () -> registration.handle().getGroupList());
        verify(bound, never()).getGroupList();
    }

    @Test
    void removalMakesExistingHandlesUnavailableAndReleasesTheBotReference() {
        BotRegistry registry = new BotRegistry();
        BotRegistry.Registration registration = registry.register(BotKey.of("onebot", "10001"));
        YuniBot bot = mock(YuniBot.class);
        BotHandle handle = registration.handle();
        registration.bind(bot);

        assertTrue(registry.remove(registration));
        assertFalse(registry.remove(registration));
        assertTrue(registry.list().isEmpty());
        assertTrue(registry.find(BotKey.of("onebot", "10001")).isEmpty());
        assertTrue(registration.boundBot().isEmpty());
        assertFalse(registration.isActive());
        assertThrows(BotUnavailableException.class, handle::getGroupList);
        assertThrows(IllegalStateException.class, () -> registration.bind(mock(YuniBot.class)));
    }

    @Test
    void listIsSortedByStableBotKey() {
        BotRegistry registry = new BotRegistry();
        registry.register(BotKey.of("onebot", "200"));
        registry.register(BotKey.of("another", "100"));
        registry.register(BotKey.of("onebot", "100"));

        assertEquals(List.of("another:100", "onebot:100", "onebot:200"),
                registry.list().stream().map(handle -> handle.getKey().toString()).toList());
    }
}
