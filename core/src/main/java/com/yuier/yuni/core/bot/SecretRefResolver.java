package com.yuier.yuni.core.bot;

/**
 * 解析配置中的密钥引用；配置与状态文件只保存引用，不保存明文密钥。
 */
public interface SecretRefResolver {
    /**
     * 支持 env:变量名 与 file:文件路径。解析失败时必须抛出明确异常，
     * 不能静默回退为无令牌。
     */
    String resolve(String reference);
}
