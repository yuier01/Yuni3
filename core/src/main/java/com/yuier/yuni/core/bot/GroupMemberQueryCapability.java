package com.yuier.yuni.core.bot;

import java.util.List;
import java.util.Optional;

/**
 * 查询机器人指定群成员列表的能力。
 */
public interface GroupMemberQueryCapability {
    Optional<List<BotGroupMemberInfo>> getGroupMemberList(String groupId);
}
