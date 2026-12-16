package com.yuier.yuni.engine.adapter;

import com.yuier.yuni.core.bot.BotKey;
import com.yuier.yuni.runtime.module.ModuleGenerationId;
import com.yuier.yuni.runtime.module.ModuleState;

/**
 * 适配器实例当前实际运行状态的只读投影。
 */
public record AdapterStatus(String instanceId,
                            String protocolType,
                            BotKey botKey,
                            ModuleGenerationId generationId,
                            ModuleState state,
                            boolean enabled,
                            long revision,
                            int pendingEvents,
                            long rejectedEvents,
                            long duplicateEvents,
                            String lastError) {
}
