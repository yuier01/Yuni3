package com.yuier.yuni.event.util;

import com.yuier.yuni.core.bot.BotGroupInfo;
import com.yuier.yuni.core.bot.BotGroupMemberInfo;
import com.yuier.yuni.core.bot.BotUserInfo;
import com.yuier.yuni.core.bot.YuniBot;
import com.yuier.yuni.core.model.bot.Bot;
import com.yuier.yuni.core.util.LogStringUtil;
import com.yuier.yuni.core.util.SpringContextUtil;
import com.yuier.yuni.core.event.YuniMessageEvent;
import com.yuier.yuni.core.event.YuniMessageSentEvent;
import org.springframework.stereotype.Component;


/**
 * @Title: EventLogUtil
 * @Author yuier
 * @Package com.yuier.yuni.core.util
 * @Date 2025/12/24 18:07
 * @description:
 */

@Component
public class EventLogUtil {

    /**
     * 将消息事件转为日志
     * {群/私} -> {bot}|[群聊(群号)]{发送人(发送人QQ)}: {消息}
     * @param event 消息事件
     * @return 日志
     */
    public static String toLog(YuniMessageEvent event) {
        // 群/私->收丨[群聊(群号)]发送人(发送人QQ): 消息
        String receiveDescription = "";
        String groupInfoLog = "";
        String senderInfoLog = "";
        String messageLog = "";
        String senderName = event.getSender().getNickname();
        if (event.isGroup()) {
            receiveDescription = LogStringUtil.buildPurpleLog("群->收");
            Long groupId = event.getGroupId();
            String groupIdStr = String.valueOf(groupId);
            String groupName = safeGroupName(groupId);
            groupInfoLog = "[" + LogStringUtil.buildBrightRedLog(groupName) + "(" + groupIdStr + ")]";
            String card = event.getSender().getCard();
            senderName = card != null && !card.isEmpty() ? card : senderName;
        } else if (event.isPrivate()) {
            receiveDescription = LogStringUtil.buildPurpleLog("私->收");
        }
        senderInfoLog = LogStringUtil.buildCyanLog(senderName) + "(" + event.getUserId() + "): ";
        messageLog = LogStringUtil.buildBrightBlueLog(event.getMessageChain().toString());
        String logStr = receiveDescription + "丨" + groupInfoLog + senderInfoLog + messageLog;
        return LogStringUtil.escapeString(logStr);
    }

    public static String toPlainLog(YuniMessageEvent event) {
        // 群/私->收丨[群聊(群号)]发送人(发送人QQ): 纯文本消息
        String receiveDescription = "";
        String groupInfoLog = "";
        String senderInfoLog = "";
        String messageLog = "";
        String senderName = event.getSender().getNickname();
        if (event.isGroup()) {
            receiveDescription = "群->收";
            Long groupId = event.getGroupId();
            String groupIdStr = String.valueOf(groupId);
            String groupName = safeGroupName(groupId);
            groupInfoLog = "[" + groupName + "(" + groupIdStr + ")]";
            String card = event.getSender().getCard();
            senderName = card != null && !card.isEmpty() ? card : senderName;
        } else if (event.isPrivate()) {
            receiveDescription = "私->收";
        }
        senderInfoLog = senderName+ "(" + event.getUserId() + "): ";
        messageLog = event.getMessageChain().toString();
        String logStr = receiveDescription + "丨" + groupInfoLog + senderInfoLog + messageLog;
        return LogStringUtil.escapeString(logStr);
    }

    private static YuniBot getYuniBot() {
        return SpringContextUtil.getBean(YuniBot.class);
    }

    /**
     * 获取群成员信息
     * @param groupId 群号
     * @param userId 成员QQ号
     * @return 群成员信息
     */
    public static BotGroupMemberInfo getGroupMemberInfo(Long groupId, Long userId) {
        return getYuniBot().getGroupMemberInfo(String.valueOf(groupId), String.valueOf(userId)).orElse(null);
    }

    /**
     * 获取群成员名称
     * @param groupId 群号
     * @param userId 成员QQ号
     * @return 成员名称
     */
    public static String getGroupMemberName(Long groupId, Long userId) {
        BotGroupMemberInfo groupMemberInfo = getGroupMemberInfo(groupId, userId);
        return groupMemberInfo.getCard() != null && !groupMemberInfo.getCard().isEmpty() ? groupMemberInfo.getCard() : groupMemberInfo.getNickname();
    }

    public static BotGroupInfo getGroupInfo(Long groupId) {
        return getYuniBot().getGroupInfo(String.valueOf(groupId)).orElse(null);
    }

    public static String getGroupName(Long groupId) {
        BotGroupInfo groupInfo = getGroupInfo(groupId);
        return groupInfo.getGroupName();
    }

    /** null-safe：API 查询失败时回退到群号 */
    private static String safeGroupName(Long groupId) {
        try {
            BotGroupInfo gi = getYuniBot().getGroupInfo(String.valueOf(groupId)).orElse(null);
            return gi != null && gi.getGroupName() != null ? gi.getGroupName() : String.valueOf(groupId);
        } catch (RuntimeException e) {
            // Managed adapters no longer expose a global YuniBot bean. Logging must
            // never prevent an incoming event from being persisted or dispatched.
            return String.valueOf(groupId);
        }
    }

    /** null-safe：API 查询失败时回退到 QQ 号 */
    private static String safeUserName(Long userId) {
        try {
            BotUserInfo ui = getYuniBot().getUserInfo(String.valueOf(userId)).orElse(null);
            return ui != null && ui.getNickname() != null ? ui.getNickname() : String.valueOf(userId);
        } catch (RuntimeException e) {
            // Same rationale as safeGroupName: logging must not block persistence.
            return String.valueOf(userId);
        }
    }

    /**
     * 拼接 "用户: xxx(1234567) 在 群名yyy(7654321) " 的描述字符串
     * @param groupId 群号
     * @param userId 群成员QQ号
     * @return 群成员在群中的描述
     */
    public static String memberAtGroupLogString(Long groupId, Long userId) {
        return "用户: " + EventLogUtil.getGroupMemberName(groupId, userId) + "(" + userId + ") " +
                "在 " + EventLogUtil.getGroupName(groupId) + "(" + groupId + ") ";
    }

    /**
     * 拼接 "用户: xxx(1234567) " 的描述字符串
     * @param groupId 群号
     * @param userId 群成员QQ号
     * @return 群成员在群中的描述
     */
    public static String memberNameAndIdLogString(Long groupId, Long userId) {
        if (userId.equals(getBotId())) {
            return botNameAndIdLogString();
        }
        return "用户: " + EventLogUtil.getGroupMemberName(groupId, userId) + "(" + userId + ") ";
    }

    public static String groupNameAndIdLogString(Long groupId) {
        return "群: " + EventLogUtil.getGroupName(groupId) + "(" + groupId + ") ";
    }

    public static String userNameAndIdLogString(Long userId) {
        if (userId.equals(getBotId())) {
            return botNameAndIdLogString();
        }
        BotUserInfo strangerInfo = getYuniBot().getUserInfo(String.valueOf(userId)).orElse(null);
        return "好友: " + strangerInfo.getNickname() + "(" + userId + ") ";
    }

    public static Bot getBotModelConfig() {
        return SpringContextUtil.getBean(Bot.class);
    }

    public static Long getBotId() {
        return getBotModelConfig().getId();
    }

    public static String botNameAndIdLogString() {
        Bot botConfig = getBotModelConfig();
        return "Bot: " + botConfig.getNickName() + "(" + botConfig.getId() + ") ";
    }

    public static String toLog(YuniMessageSentEvent event) {
        // 发->群/私丨[群聊(群号)]/用户名(QQ号): 消息
        String sendDescription = "";
        String targetInfoLog = "";
        String messageLog = "";
        if (event.isGroup()) {
            sendDescription = LogStringUtil.buildPurpleLog("发->群");
            Long groupId = event.getGroupId();
            String groupIdStr = String.valueOf(groupId);
            String groupName = safeGroupName(groupId);
            targetInfoLog = "[" + LogStringUtil.buildBrightRedLog(groupName) + "(" + groupIdStr + ")]: ";
        } else if (event.isPrivate()) {
            sendDescription = LogStringUtil.buildPurpleLog("发->私");
            Long userId = event.getUserId();
            String userIdStr = String.valueOf(userId);
            String userName = safeUserName(userId);
            targetInfoLog = "[" + LogStringUtil.buildBrightRedLog(userName) + "(" + userIdStr + ")]: ";
        }
        messageLog = LogStringUtil.buildBrightBlueLog(event.getMessageChain().toString());
        String logStr = sendDescription + "丨" + targetInfoLog + messageLog;
        return LogStringUtil.escapeString(logStr);
    }

    public static String toPlainLog(YuniMessageSentEvent event) {
        // 发->群/私丨[群聊(群号)]/用户名(QQ号): 消息
        String sendDescription = "";
        String targetInfoLog = "";
        String messageLog = "";
        if (event.isGroup()) {
            sendDescription = "发->群";
            Long groupId = event.getGroupId();
            String groupIdStr = String.valueOf(groupId);
            String groupName = safeGroupName(groupId);
            targetInfoLog = "[" + groupName + "(" + groupIdStr + ")]: ";
        } else if (event.isPrivate()) {
            sendDescription = "发->私";
            Long userId = event.getUserId();
            String userIdStr = String.valueOf(userId);
            String userName = safeUserName(userId);
            targetInfoLog = "[" + userName + "(" + userIdStr + ")]: ";
        }
        messageLog = event.getMessageChain().toString();
        String logStr = sendDescription + "丨" + targetInfoLog + messageLog;
        return LogStringUtil.escapeString(logStr);
    }
}
