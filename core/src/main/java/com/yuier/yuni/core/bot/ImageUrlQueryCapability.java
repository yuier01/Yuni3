package com.yuier.yuni.core.bot;

import java.util.Optional;

/**
 * 向当前机器人平台查询图片的最新可访问 URL。
 *
 * <p>聊天记录中保存的 QQ 图片 URL 带有会过期的 rkey，不能长期直接展示。
 * 支持该能力的适配器可以按 OneBot 的 {@code get_image} 语义，用消息中的
 * 图片文件名换取新的临时 URL。</p>
 */
public interface ImageUrlQueryCapability {

    /**
     * 查询图片的最新 URL。
     *
     * @param file OneBot 图片消息段中的文件名或标识
     * @return 最新 URL；平台不支持或查询失败时返回空
     */
    Optional<String> getImageUrl(String file);
}
