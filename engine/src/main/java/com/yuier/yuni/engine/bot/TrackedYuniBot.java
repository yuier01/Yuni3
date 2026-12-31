package com.yuier.yuni.engine.bot;

import com.yuier.yuni.core.bot.BotGroupInfo;
import com.yuier.yuni.core.bot.BotGroupMemberInfo;
import com.yuier.yuni.core.bot.BotMessageInfo;
import com.yuier.yuni.core.bot.BotStatus;
import com.yuier.yuni.core.bot.BotUserInfo;
import com.yuier.yuni.core.bot.MessageSentResult;
import com.yuier.yuni.core.bot.MessageTarget;
import com.yuier.yuni.core.bot.YuniBot;
import com.yuier.yuni.core.bot.MessageSendCapability;
import com.yuier.yuni.core.bot.GroupQueryCapability;
import com.yuier.yuni.core.bot.BotStatusCapability;
import com.yuier.yuni.core.bot.GroupMemberQueryCapability;
import com.yuier.yuni.core.bot.ImageUrlQueryCapability;
import com.yuier.yuni.core.event.BotEventCallback;
import com.yuier.yuni.core.model.message.MessageChain;
import com.yuier.yuni.runtime.module.WorkTracker;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * 给一个代际的对外操作加上在途计数。
 *
 * <p>句柄替换后，新调用进入新代际；已经进入旧包装器的调用仍由旧代际完成，
 * 同时旧代际的 {@link WorkTracker} 能观察到它们尚未结束。连接和断开等生命周期
 * 操作不属于业务在途调用，不参与计数。</p>
 */
public final class TrackedYuniBot implements YuniBot, MessageSendCapability, GroupQueryCapability,
        BotStatusCapability, GroupMemberQueryCapability, ImageUrlQueryCapability {

    private final YuniBot delegate;
    private final WorkTracker workTracker;

    public TrackedYuniBot(YuniBot delegate, WorkTracker workTracker) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.workTracker = Objects.requireNonNull(workTracker, "workTracker");
    }

    /**
     * 仅当被包装的适配器真正实现可选能力时才对外暴露，避免不支持图片查询的
     * 适配器也出现在能力注册表里。
     */
    public boolean supports(Class<?> capabilityType) {
        if (capabilityType == ImageUrlQueryCapability.class) {
            return delegate instanceof ImageUrlQueryCapability;
        }
        return capabilityType.isInstance(this);
    }

    @Override
    public String getPlatform() {
        return delegate.getPlatform();
    }

    @Override
    public String getBotId() {
        return delegate.getBotId();
    }

    @Override
    public BotStatus getStatus() {
        return delegate.getStatus();
    }

    @Override
    public CompletableFuture<Void> connect() {
        return delegate.connect();
    }

    @Override
    public CompletableFuture<Void> disconnect() {
        return delegate.disconnect();
    }

    @Override
    public void setEventCallback(BotEventCallback callback) {
        delegate.setEventCallback(callback);
    }

    @Override
    public MessageSentResult sendMessage(MessageTarget target, MessageChain message) {
        try (WorkTracker.WorkRegistration ignored = workTracker.enter()) {
            return delegate.sendMessage(target, message);
        }
    }

    @Override
    public void recallMessage(String messageId) {
        try (WorkTracker.WorkRegistration ignored = workTracker.enter()) {
            delegate.recallMessage(messageId);
        }
    }

    @Override
    public Optional<List<BotGroupInfo>> getGroupList() {
        try (WorkTracker.WorkRegistration ignored = workTracker.enter()) {
            return delegate.getGroupList();
        }
    }

    @Override
    public Optional<BotGroupInfo> getGroupInfo(String groupId) {
        try (WorkTracker.WorkRegistration ignored = workTracker.enter()) {
            return delegate.getGroupInfo(groupId);
        }
    }

    @Override
    public Optional<BotGroupInfo> getGroupInfo(String groupId, boolean noCache) {
        try (WorkTracker.WorkRegistration ignored = workTracker.enter()) {
            return delegate.getGroupInfo(groupId, noCache);
        }
    }

    @Override
    public Optional<List<BotGroupMemberInfo>> getGroupMemberList(String groupId) {
        try (WorkTracker.WorkRegistration ignored = workTracker.enter()) {
            return delegate.getGroupMemberList(groupId);
        }
    }

    @Override
    public Optional<List<BotGroupMemberInfo>> getGroupMemberList(String groupId, boolean noCache) {
        try (WorkTracker.WorkRegistration ignored = workTracker.enter()) {
            return delegate.getGroupMemberList(groupId, noCache);
        }
    }

    @Override
    public Optional<BotGroupMemberInfo> getGroupMemberInfo(String groupId, String userId) {
        try (WorkTracker.WorkRegistration ignored = workTracker.enter()) {
            return delegate.getGroupMemberInfo(groupId, userId);
        }
    }

    @Override
    public Optional<BotGroupMemberInfo> getGroupMemberInfo(String groupId, String userId, boolean noCache) {
        try (WorkTracker.WorkRegistration ignored = workTracker.enter()) {
            return delegate.getGroupMemberInfo(groupId, userId, noCache);
        }
    }

    @Override
    public Optional<BotUserInfo> getUserInfo(String userId) {
        try (WorkTracker.WorkRegistration ignored = workTracker.enter()) {
            return delegate.getUserInfo(userId);
        }
    }

    @Override
    public Optional<BotUserInfo> getUserInfo(String userId, boolean noCache) {
        try (WorkTracker.WorkRegistration ignored = workTracker.enter()) {
            return delegate.getUserInfo(userId, noCache);
        }
    }

    @Override
    public Optional<BotMessageInfo> getMessage(String messageId) {
        try (WorkTracker.WorkRegistration ignored = workTracker.enter()) {
            return delegate.getMessage(messageId);
        }
    }

    @Override
    public Optional<String> getImageUrl(String file) {
        try (WorkTracker.WorkRegistration ignored = workTracker.enter()) {
            if (delegate instanceof ImageUrlQueryCapability capability) {
                return capability.getImageUrl(file);
            }
            return Optional.empty();
        }
    }

    @Override
    public void kickMember(String groupId, String userId, boolean rejectAddRequest) {
        try (WorkTracker.WorkRegistration ignored = workTracker.enter()) {
            delegate.kickMember(groupId, userId, rejectAddRequest);
        }
    }

    @Override
    public void banMember(String groupId, String userId, long durationSeconds) {
        try (WorkTracker.WorkRegistration ignored = workTracker.enter()) {
            delegate.banMember(groupId, userId, durationSeconds);
        }
    }
}
