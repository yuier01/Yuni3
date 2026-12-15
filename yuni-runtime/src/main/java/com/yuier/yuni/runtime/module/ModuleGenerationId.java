package com.yuier.yuni.runtime.module;

/**
 * 宿主内唯一的模块代际编号。
 */
public record ModuleGenerationId(long value) {

    public ModuleGenerationId {
        if (value <= 0) {
            throw new IllegalArgumentException("generation id must be positive");
        }
    }

    @Override
    public String toString() {
        return "generation-" + value;
    }
}
