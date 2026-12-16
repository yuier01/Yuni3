package com.yuier.yuni.core.bot;

import java.util.List;
import java.util.Optional;

/**
 * 查询机器人已加入群列表的细粒度能力。
 */
public interface GroupQueryCapability {
    Optional<List<BotGroupInfo>> getGroupList();
}
