package com.yuier.yuni.engine.manager.init;

import com.yuier.yuni.core.bot.BotHandle;
import com.yuier.yuni.core.bot.BotKey;
import com.yuier.yuni.core.bot.BotRegistry;
import com.yuier.yuni.core.bot.BotStatus;
import com.yuier.yuni.core.bot.BotUnavailableException;
import com.yuier.yuni.core.bot.YuniBot;
import com.yuier.yuni.core.bot.YuniBotFactory;
import com.yuier.yuni.core.event.BotEventCallback;
import com.yuier.yuni.core.event.YuniEvent;
import com.yuier.yuni.engine.event.EventBridge;
import com.yuier.yuni.runtime.module.ModuleHost;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BotManagerTest {

    @Test
    void registersAStableHandleInsteadOfTheAdapterInstance() {
        YuniBot adapterBot = mock(YuniBot.class);
        when(adapterBot.getPlatform()).thenReturn("onebot");
        when(adapterBot.getBotId()).thenReturn("10001");
        when(adapterBot.getStatus()).thenReturn(BotStatus.ONLINE);
        when(adapterBot.connect()).thenReturn(CompletableFuture.completedFuture(null));
        when(adapterBot.disconnect()).thenReturn(CompletableFuture.completedFuture(null));
        YuniBotFactory factory = mock(YuniBotFactory.class);
        when(factory.getProtocolType()).thenReturn("onebot");
        when(factory.createBot()).thenReturn(adapterBot);
        EventBridge eventBridge = mock(EventBridge.class);
        ConfigurableApplicationContext applicationContext = mock(ConfigurableApplicationContext.class);
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        when(applicationContext.getBeanFactory()).thenReturn(beanFactory);
        BotRegistry registry = new BotRegistry();
        BotManager manager = new BotManager();
        ReflectionTestUtils.setField(manager, "protocolType", "onebot");
        ReflectionTestUtils.setField(manager, "botFactories", List.of(factory));
        ReflectionTestUtils.setField(manager, "eventBridge", eventBridge);
        ReflectionTestUtils.setField(manager, "applicationContext", applicationContext);
        ReflectionTestUtils.setField(manager, "botRegistry", registry);
        ReflectionTestUtils.setField(manager, "moduleHost", new ModuleHost());

        manager.startBot();

        BotHandle handle = manager.getBot();
        assertSame(handle, registry.get(BotKey.of("onebot", "10001")));
        assertSame(handle, beanFactory.getSingleton("yuniBot"));
        assertTrue(handle != adapterBot, "容器不能直接持有适配器对象");
        assertSame(BotStatus.ONLINE, handle.getStatus());
        ArgumentCaptor<BotEventCallback> callbackCaptor = ArgumentCaptor.forClass(BotEventCallback.class);
        verify(adapterBot).setEventCallback(callbackCaptor.capture());
        YuniEvent event = mock(YuniEvent.class);
        callbackCaptor.getValue().onEvent(event);
        verify(eventBridge).publish(event);
        verify(adapterBot).connect();

        manager.startBot();
        verify(factory).createBot();

        manager.shutdown();
        verify(adapterBot).disconnect();
        assertTrue(registry.find(BotKey.of("onebot", "10001")).isEmpty());
    }

    @Test
    void failedBotStartDoesNotBindTheHandleOrStopApplicationStartup() {
        YuniBot adapterBot = mock(YuniBot.class);
        when(adapterBot.getPlatform()).thenReturn("onebot");
        when(adapterBot.getBotId()).thenReturn("10002");
        when(adapterBot.getStatus()).thenReturn(BotStatus.ERROR);
        when(adapterBot.connect()).thenReturn(CompletableFuture.completedFuture(null));
        when(adapterBot.disconnect()).thenReturn(CompletableFuture.completedFuture(null));
        YuniBotFactory factory = mock(YuniBotFactory.class);
        when(factory.getProtocolType()).thenReturn("onebot");
        when(factory.createBot()).thenReturn(adapterBot);
        ConfigurableApplicationContext applicationContext = mock(ConfigurableApplicationContext.class);
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        when(applicationContext.getBeanFactory()).thenReturn(beanFactory);
        BotRegistry registry = new BotRegistry();
        BotManager manager = new BotManager();
        ReflectionTestUtils.setField(manager, "protocolType", "onebot");
        ReflectionTestUtils.setField(manager, "botFactories", List.of(factory));
        ReflectionTestUtils.setField(manager, "eventBridge", mock(EventBridge.class));
        ReflectionTestUtils.setField(manager, "applicationContext", applicationContext);
        ReflectionTestUtils.setField(manager, "botRegistry", registry);
        ReflectionTestUtils.setField(manager, "moduleHost", new ModuleHost());

        manager.startBot();

        BotHandle handle = manager.getBot();
        assertSame(handle, beanFactory.getSingleton("yuniBot"));
        assertEquals(BotStatus.OFFLINE, handle.getStatus());
        assertThrows(BotUnavailableException.class, handle::getGroupList);
        verify(adapterBot).disconnect();
        assertEquals(1, registry.list().size(), "注册存在但当前没有可调用的接入代际");
        manager.shutdown();
        assertTrue(registry.find(BotKey.of("onebot", "10002")).isEmpty());
    }
}
