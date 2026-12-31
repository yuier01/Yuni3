package com.yuier.yuni.engine.bot;

import com.yuier.yuni.core.bot.BotStatus;
import com.yuier.yuni.core.bot.YuniBot;
import com.yuier.yuni.core.event.BotEventCallback;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ManagedBotModuleTest {

    @Test
    void startupFailureKeepsTheOriginalCause() {
        YuniBot bot = mock(YuniBot.class);
        IOException failure = new IOException("upstream unavailable");
        when(bot.connect()).thenReturn(CompletableFuture.failedFuture(failure));
        BotEventCallback callback = event -> { };
        ManagedBotModule module = new ManagedBotModule(bot, callback, Duration.ofSeconds(1));

        IOException thrown = assertThrows(IOException.class, module::start);

        assertSame(failure, thrown);
        verify(bot).setEventCallback(callback);
    }

    @Test
    void startupTimeoutCancelsTheConnectFuture() {
        YuniBot bot = mock(YuniBot.class);
        CompletableFuture<Void> neverCompletes = new CompletableFuture<>();
        when(bot.connect()).thenReturn(neverCompletes);
        ManagedBotModule module = new ManagedBotModule(bot, event -> { }, Duration.ofMillis(20));

        assertThrows(IllegalStateException.class, module::start);
        assertTrue(neverCompletes.isCancelled());
    }

    @Test
    void closePropagatesDisconnectFailure() {
        YuniBot bot = mock(YuniBot.class);
        IllegalStateException failure = new IllegalStateException("disconnect failed");
        when(bot.disconnect()).thenReturn(CompletableFuture.failedFuture(failure));
        ManagedBotModule module = new ManagedBotModule(bot, event -> { }, Duration.ofSeconds(1));

        IllegalStateException thrown = assertThrows(IllegalStateException.class, module::close);

        assertSame(failure, thrown);
    }

    @Test
    void startRejectsACompletedConnectThatDidNotReachOnline() {
        YuniBot bot = mock(YuniBot.class);
        when(bot.connect()).thenReturn(CompletableFuture.completedFuture(null));
        when(bot.getStatus()).thenReturn(BotStatus.CONNECTING);
        ManagedBotModule module = new ManagedBotModule(bot, event -> { }, Duration.ofSeconds(1));

        assertThrows(IllegalStateException.class, module::start);
    }
}
