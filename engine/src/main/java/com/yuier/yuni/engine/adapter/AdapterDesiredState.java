package com.yuier.yuni.engine.adapter;

import java.util.Objects;

/**
 * 可持久化的实例期望状态。
 *
 * @param spec     固定实例标识、机器人键和配置
 * @param enabled  是否希望实例处于运行状态；启动失败时仍保留 true 以便重启后重试
 * @param revision 管理操作产生的配置修订号
 */
public record AdapterDesiredState(AdapterInstanceSpec spec, boolean enabled, long revision) {

    public AdapterDesiredState {
        Objects.requireNonNull(spec, "spec");
        if (revision <= 0) {
            throw new IllegalArgumentException("revision must be positive");
        }
    }
}
