package com.yuier.yuni.webapi.service.dashboard;

import com.yuier.yuni.core.bot.BotStatus;
import com.yuier.yuni.core.bot.YuniBot;
import com.yuier.yuni.core.bot.BotCapabilityRegistry;
import com.yuier.yuni.core.bot.BotStatusCapability;
import com.yuier.yuni.core.bot.GroupQueryCapability;
import com.yuier.yuni.core.model.bot.Bot;
import com.yuier.yuni.core.util.SpringContextUtil;
import com.yuier.yuni.event.service.ReceiveMessageService;
import com.yuier.yuni.webapi.dto.dashboard.BotStatusResp;
import com.yuier.yuni.webapi.dto.dashboard.DashboardStatsResp;
import com.yuier.yuni.webapi.dto.dashboard.SystemInfoResp;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.io.File;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * 首页 Dashboard 数据服务。
 * 负责组装 Bot 状态与统计卡片数据。
 */
@Service
@RequiredArgsConstructor
public class DashboardService {

    private final ReceiveMessageService receiveMessageService;
    private final BotCapabilityRegistry botCapabilities;

    /**
     * 获取 Bot 运行状态。
     * @return Bot 状态信息
     */
    public BotStatusResp getBotStatus() {
        var lease = botCapabilities.firstLease(BotStatusCapability.class).orElse(null);
        if (lease == null) {
            return new BotStatusResp("", "", false, "未接入适配器", "");
        }
        try {
            BotStatusCapability yuniBot = lease.capability();
            Bot bot = SpringContextUtil.getBean(Bot.class);
            BotStatus status = yuniBot.getStatus();
            return new BotStatusResp(
                    yuniBot.getBotId(),
                    bot.getNickName(),
                    status == BotStatus.ONLINE,
                    statusText(status),
                    yuniBot.getPlatform()
            );
        } finally {
            lease.close();
        }
    }

    /**
     * 获取首页统计卡片数据。
     * @return 统计数据
     */
    public DashboardStatsResp getStats() {
        return new DashboardStatsResp(
                getGroupCount(),
                formatUptime(ManagementFactory.getRuntimeMXBean().getUptime()),
                String.valueOf(receiveMessageService.countTodayMessages()),
                String.valueOf(receiveMessageService.countTodayActiveGroups())
        );
    }

    /**
     * 获取系统资源信息。
     * @return 系统资源数据
     */
    public SystemInfoResp getSystemInfo() {
        // 物理内存
        com.sun.management.OperatingSystemMXBean osBean =
                (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
        long totalRam;
        long usedRam;
        MemoryUsage linuxMemory = readLinuxMemory(Path.of("/proc/meminfo"));
        if (linuxMemory != null) {
            totalRam = linuxMemory.total();
            usedRam = linuxMemory.used();
        } else {
            totalRam = osBean.getTotalMemorySize();
            // getFreeMemorySize 在 Linux 上是 MemFree，不包含可回收页缓存，
            // 会把缓存误算为已用；Linux 优先使用 MemAvailable 计算真实占用。
            usedRam = totalRam - osBean.getFreeMemorySize();
        }

        // CPU
        double cpuLoad = osBean.getCpuLoad();
        String cpuStr = cpuLoad < 0 ? "--" : String.format("%.1f%%", cpuLoad * 100);

        // 磁盘（取工作目录所在分区）
        File workDir = new File("").getAbsoluteFile();
        long diskTotal = workDir.getTotalSpace();
        long diskFree = workDir.getFreeSpace();
        long diskUsed = diskTotal - diskFree;

        return new SystemInfoResp(
                formatBytes(usedRam),
                formatBytes(totalRam),
                formatBytes(diskUsed),
                formatBytes(diskTotal),
                cpuStr,
                "SQLite"
        );
    }

    // ==================== 私有辅助方法 ====================

    record MemoryUsage(long used, long total) {
    }

    /**
     * Linux 的 MemAvailable 已把可回收缓存计算在内，与 fastfetch 等系统工具口径一致。
     */
    static MemoryUsage readLinuxMemory(Path meminfo) {
        if (!Files.isRegularFile(meminfo)) {
            return null;
        }
        try {
            List<String> lines = Files.readAllLines(meminfo);
            long totalKb = -1;
            long availableKb = -1;
            for (String line : lines) {
                if (line.startsWith("MemTotal:")) {
                    totalKb = parseKb(line);
                } else if (line.startsWith("MemAvailable:")) {
                    availableKb = parseKb(line);
                }
            }
            if (totalKb > 0 && availableKb >= 0) {
                long total = totalKb * 1024;
                return new MemoryUsage(Math.max(0, total - availableKb * 1024), total);
            }
        } catch (Exception ignored) {
            // 非 Linux 或受限环境回退到 OperatingSystemMXBean
        }
        return null;
    }

    private static long parseKb(String line) {
        String value = line.substring(line.indexOf(':') + 1).trim().split("\\s+")[0];
        return Long.parseLong(value);
    }

    /**
     * 获取接入群组数。
     * 通过 YuniBot 接口查询群列表，不支持时返回 0。
     * @return 群组数量
     */
    private int getGroupCount() {
        var lease = botCapabilities.firstLease(GroupQueryCapability.class).orElse(null);
        if (lease == null) {
            return 0;
        }
        try {
            return lease.capability().getGroupList()
                    .map(list -> list.size())
                    .orElse(0);
        } finally {
            lease.close();
        }
    }

    /**
     * 格式化运行时长。
     * @param uptimeMillis JVM 启动以来的毫秒数
     * @return 格式化字符串，如 "4h 32m"
     */
    private String formatUptime(long uptimeMillis) {
        long totalSeconds = uptimeMillis / 1000;
        long hours = totalSeconds / 3600;
        long minutes = (totalSeconds % 3600) / 60;
        if (hours > 0) {
            return hours + "h " + minutes + "m";
        }
        return minutes + "m";
    }

    /**
     * BotStatus 枚举转中文描述。
     * @param status 连接状态枚举
     * @return 中文状态文字
     */
    /**
     * 字节转可读格式。
     */
    private String formatBytes(long bytes) {
        if (bytes < 1024) return bytes + "B";
        if (bytes < 1024L * 1024) return String.format("%.0fK", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return String.format("%.0fM", bytes / (1024.0 * 1024));
        if (bytes < 1024L * 1024 * 1024 * 1024) return String.format("%.2fG", bytes / (1024.0 * 1024 * 1024));
        return String.format("%.2fT", bytes / (1024.0 * 1024 * 1024 * 1024));
    }

    private String statusText(BotStatus status) {
        return switch (status) {
            case ONLINE -> "在线";
            case OFFLINE -> "离线";
            case CONNECTING -> "连接中";
            case ERROR -> "异常";
        };
    }
}
