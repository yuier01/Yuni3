package com.yuier.yuni.engine.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuier.yuni.core.bot.AdapterProvider;
import com.yuier.yuni.core.bot.BotRegistry;
import com.yuier.yuni.engine.event.EventBridge;
import com.yuier.yuni.engine.event.BotEventIngress;
import com.yuier.yuni.runtime.module.ModuleHost;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Path;
import java.time.Duration;

/**
 * 适配器编排器的容器装配点。编排器本身不依赖 Spring。
 */
@Configuration
public class AdapterRuntimeConfig {

    @Bean
    public AdapterDesiredStateStore adapterDesiredStateStore(
            ObjectMapper objectMapper,
            @Value("${yuni.adapter.state-file:data/adapter-instances.json}") String stateFile) {
        return new JsonFileAdapterStateStore(Path.of(stateFile), objectMapper);
    }

    @Bean(destroyMethod = "close")
    public BotEventIngress botEventIngress(
            EventBridge eventBridge,
            @Value("${yuni.ingress.queue-capacity:1024}") int queueCapacity,
            @Value("${yuni.ingress.close-timeout-ms:5000}") long closeTimeoutMs,
            @Value("${yuni.ingress.dedupe-window-ms:300000}") long dedupeWindowMs,
            @Value("${yuni.ingress.dedupe-capacity:4096}") int dedupeCapacity) {
        return new BotEventIngress(eventBridge, queueCapacity, Duration.ofMillis(closeTimeoutMs),
                Duration.ofMillis(dedupeWindowMs), dedupeCapacity);
    }

    @Bean(destroyMethod = "shutdown")
    public AdapterSupervisor adapterSupervisor(ModuleHost moduleHost,
                                               BotRegistry botRegistry,
                                               ObjectProvider<AdapterProvider> providers,
                                               BotEventIngress eventIngress,
                                               AdapterDesiredStateStore stateStore) {
        return new AdapterSupervisor(moduleHost, botRegistry, providers.orderedStream().toList(), eventIngress,
                Duration.ofSeconds(15), Duration.ofSeconds(2), stateStore);
    }
}
