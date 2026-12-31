package com.yuier.yuni.engine.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuier.yuni.core.bot.AdapterProvider;
import com.yuier.yuni.core.bot.BotAvailabilityListener;
import com.yuier.yuni.core.bot.AdapterHostServices;
import com.yuier.yuni.core.bot.AdapterHttpGateway;
import com.yuier.yuni.core.bot.SecretRefResolver;
import com.yuier.yuni.core.bot.BotRegistry;
import com.yuier.yuni.core.bot.JsonCodec;
import com.yuier.yuni.engine.event.EventBridge;
import com.yuier.yuni.engine.event.BotEventIngress;
import com.yuier.yuni.engine.adapter.artifact.AdapterArtifactRegistry;
import com.yuier.yuni.engine.bot.DefaultBotCapabilityRegistry;
import com.yuier.yuni.runtime.module.ModuleHost;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Path;
import java.time.Duration;
import java.io.IOException;

/**
 * 适配器编排器的容器装配点。编排器本身不依赖 Spring。
 */
@Configuration
public class AdapterRuntimeConfig {

    @Bean
    public DefaultBotCapabilityRegistry botCapabilityRegistry() {
        return new DefaultBotCapabilityRegistry();
    }

    @Bean
    public AdapterHttpGatewayService adapterHttpGatewayService() {
        return new AdapterHttpGatewayService();
    }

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
        return new BotEventIngress(eventBridge::publish, queueCapacity, Duration.ofMillis(closeTimeoutMs),
                Duration.ofMillis(dedupeWindowMs), dedupeCapacity);
    }

    @Bean(destroyMethod = "close")
    public AdapterArtifactRegistry adapterArtifactRegistry(
            ObjectMapper objectMapper,
            JsonCodec jsonCodec,
            AdapterHostServices hostServices,
            ObjectProvider<AdapterProvider> builtinProviders,
            @Value("${yuni.adapter.artifact-directory:data/adapter-artifacts}") String artifactDirectory,
            @Value("${yuni.adapter.directory:adapter}") String dropInDirectory)
            throws IOException {
        AdapterArtifactRegistry registry = new AdapterArtifactRegistry(Path.of(artifactDirectory), objectMapper,
                builtinProviders.orderedStream().toList(), hostServices);
        registry.scanDirectory(Path.of(dropInDirectory));
        return registry;
    }

    @Bean
    public AdapterHostServices adapterHostServices(ObjectMapper objectMapper, JsonCodec jsonCodec,
                                                   AdapterHttpGatewayService httpGateway) {
        return new SimpleAdapterHostServices()
                .register(ObjectMapper.class, objectMapper)
                .register(JsonCodec.class, jsonCodec)
                .register(AdapterHttpGateway.class, httpGateway)
                .register(SecretRefResolver.class, new DefaultSecretRefResolver());
    }

    @Bean(destroyMethod = "shutdown")
    public AdapterSupervisor adapterSupervisor(ModuleHost moduleHost,
                                               BotRegistry botRegistry,
                                               AdapterArtifactRegistry artifactRegistry,
                                               BotEventIngress eventIngress,
                                               AdapterDesiredStateStore stateStore,
                                               ObjectProvider<BotAvailabilityListener> availabilityListeners) {
        return new AdapterSupervisor(moduleHost, botRegistry, artifactRegistry, eventIngress,
                Duration.ofSeconds(15), Duration.ofSeconds(2), stateStore,
                availabilityListeners.orderedStream().toList());
    }
}
