package com.yuier.yuni.engine.bot;

import com.yuier.yuni.core.bot.BotRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 核心机器人目录的容器接入点。BotRegistry 本身不依赖 Spring。
 */
@Configuration
public class BotRegistryConfig {

    @Bean
    public BotRegistry botRegistry() {
        return new BotRegistry();
    }
}
