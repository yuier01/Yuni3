package com.yuier.yuni.engine.adapter;

import com.yuier.yuni.core.bot.SecretRefResolver;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 默认密钥引用解析器。密钥在每次创建代际时重新读取，更新实例配置即可轮换。
 */
public final class DefaultSecretRefResolver implements SecretRefResolver {

    @Override
    public String resolve(String reference) {
        if (reference == null || reference.isBlank()) {
            throw new IllegalArgumentException("密钥引用不能为空");
        }
        if (reference.startsWith("env:")) {
            String variable = reference.substring(4).trim();
            String value = System.getenv(variable);
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException("密钥环境变量未设置或为空: " + variable);
            }
            return value.trim();
        }
        if (reference.startsWith("file:")) {
            Path file = Path.of(reference.substring(5).trim());
            try {
                String value = Files.readString(file).trim();
                if (value.isEmpty()) {
                    throw new IllegalArgumentException("密钥文件为空: " + file);
                }
                return value;
            } catch (IOException e) {
                throw new IllegalArgumentException("读取密钥文件失败: " + file, e);
            }
        }
        throw new IllegalArgumentException("不支持的密钥引用协议: " + reference);
    }
}
