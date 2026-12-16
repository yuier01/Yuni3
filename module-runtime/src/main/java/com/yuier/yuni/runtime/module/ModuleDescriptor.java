package com.yuier.yuni.runtime.module;

import java.util.Objects;

/**
 * 一次加载的模块描述，用于日志、状态和代际标识；不包含角色专属配置。
 */
public record ModuleDescriptor(String moduleId, String version) {

    public ModuleDescriptor {
        moduleId = requireText(moduleId, "moduleId");
        version = requireText(version, "version");
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value.trim();
    }

    @Override
    public String toString() {
        return moduleId + "@" + version;
    }
}
