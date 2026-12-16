package com.yuier.yuni.webapi.service.group;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuier.yuni.core.bot.BotCapabilityLease;
import com.yuier.yuni.core.bot.BotCapabilityRegistry;
import com.yuier.yuni.core.bot.ImageUrlQueryCapability;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.net.HttpURLConnection;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * QQ 图片 URL 刷新服务。
 *
 * <p>历史消息里保存的 QQ 图片 URL 带有会过期的 rkey。优先通过当前在线
 * OneBot 实现的 {@code get_image} 按文件名换新 URL；平台不支持或查询失败时，
 * 再回退到第三方 group_rkey 替换方案。刷新结果短时缓存，避免同一批消息重复请求。</p>
 */
@Slf4j
@Service
public class ImageRkeyService {

    private static final String RKEY_SERVICE_URL = "https://llob.linyuchen.net/rkey";
    private static final Pattern RKEY_PARAM = Pattern.compile("([?&]rkey=)[^&#]*");

    private static final long GROUP_RKEY_TTL_MS = 60_000L;
    private static final long GROUP_RKEY_FAILURE_BACKOFF_MS = 30_000L;
    private static final long IMAGE_URL_TTL_MS = 5 * 60_000L;
    private static final int MAX_IMAGE_URL_CACHE_SIZE = 512;

    private final ObjectMapper objectMapper;
    private final BotCapabilityRegistry botCapabilities;
    private final Map<String, CachedUrl> refreshedImageUrls = new ConcurrentHashMap<>();
    /** 曾成功查询过图片的机器人；用于区分“单张图片不存在”和“平台不支持 get_image” */
    private final Set<String> imageQueryWorkingBots = ConcurrentHashMap.newKeySet();
    private final Map<String, Long> imageQueryRetryAfter = new ConcurrentHashMap<>();

    /** 缓存刷新后的 group_rkey，避免同一批次消息重复请求 */
    private volatile String cachedRkey;
    private volatile long cachedAt;
    /** 第三方 rkey 服务失败后的退避截止时间，避免一张图超时一次 */
    private volatile long rkeyRetryAfter;

    public ImageRkeyService(ObjectMapper objectMapper, BotCapabilityRegistry botCapabilities) {
        this.objectMapper = objectMapper;
        this.botCapabilities = botCapabilities;
    }

    /**
     * 刷新消息段中图片、视频、语音的临时 URL。
     *
     * <p>图片优先使用 OneBot {@code get_image} 获取的新 URL；失败时回退到
     * group_rkey 替换。其余媒体只做 rkey 替换。</p>
     */
    public void refreshSegments(List<Map<String, Object>> segments) {
        if (segments == null) return;
        for (Map<String, Object> seg : segments) {
            if (seg == null) continue;
            Object type = seg.get("type");
            if ("image".equals(type)) {
                refreshImageSegment(seg);
            } else if ("video".equals(type) || "record".equals(type)) {
                refreshMediaSegment(seg);
            }
        }
    }

    /**
     * 刷新单张图片的 URL。提取为包内可见方法，便于单测验证兼容字段处理。
     */
    @SuppressWarnings("unchecked")
    void refreshImageSegment(Map<String, Object> seg) {
        Object rawData = seg.get("data");
        if (!(rawData instanceof Map<?, ?>)) return;
        Map<String, Object> data = (Map<String, Object>) rawData;

        String file = firstNonBlank(asString(data.get("file")), asString(seg.get("file")));
        if (file != null) {
            Optional<String> freshUrl = queryOneBotImageUrl(file);
            if (freshUrl.isPresent()) {
                putUrl(seg, data, freshUrl.get());
                return;
            }
        }

        String originalUrl = firstNonBlank(asString(data.get("url")), asString(seg.get("url")));
        if (originalUrl != null) {
            putUrl(seg, data, refreshImageUrl(originalUrl));
        }
    }

    @SuppressWarnings("unchecked")
    private void refreshMediaSegment(Map<String, Object> seg) {
        Object rawData = seg.get("data");
        if (!(rawData instanceof Map<?, ?>)) return;
        Map<String, Object> data = (Map<String, Object>) rawData;
        String originalUrl = firstNonBlank(asString(data.get("url")), asString(seg.get("url")));
        if (originalUrl != null) {
            putUrl(seg, data, refreshImageUrl(originalUrl));
        }
    }

    private void putUrl(Map<String, Object> seg, Map<String, Object> data, String url) {
        data.put("url", url);
        // MessageSegment 的旧序列化结果在顶层也带一份 url，保持两处一致以兼容旧前端。
        if (seg.containsKey("url")) {
            seg.put("url", url);
        }
    }

    private Optional<String> queryOneBotImageUrl(String file) {
        if (file.startsWith("base64://")) return Optional.empty();
        BotCapabilityLease<ImageUrlQueryCapability> lease =
                botCapabilities.firstLease(ImageUrlQueryCapability.class).orElse(null);
        if (lease == null) return Optional.empty();

        String botKey = String.valueOf(lease.botKey());
        String cacheKey = botKey + "\n" + file;
        CachedUrl cached = refreshedImageUrls.get(cacheKey);
        long now = System.currentTimeMillis();
        if (cached != null && cached.expiresAt > now) {
            lease.close();
            return Optional.of(cached.url);
        }
        if (now < imageQueryRetryAfter.getOrDefault(botKey, 0L)) {
            lease.close();
            return Optional.empty();
        }
        if (cached != null) {
            refreshedImageUrls.remove(cacheKey, cached);
        }
        try {
            ImageUrlQueryCapability capability = lease.capability();
            if (capability == null) return Optional.empty();
            Optional<String> result = capability.getImageUrl(file);
            if (result == null || result.isEmpty() || result.get().isBlank()) {
                // 平台不支持或本次查询失败时短暂退避，避免历史页每张图片都等一次超时。
                if (!imageQueryWorkingBots.contains(botKey)) {
                    imageQueryRetryAfter.put(botKey, now + GROUP_RKEY_FAILURE_BACKOFF_MS);
                }
                return Optional.empty();
            }
            String freshUrl = result.get();
            imageQueryWorkingBots.add(botKey);
            imageQueryRetryAfter.remove(botKey);
            if (refreshedImageUrls.size() >= MAX_IMAGE_URL_CACHE_SIZE) {
                refreshedImageUrls.clear();
            }
            refreshedImageUrls.put(cacheKey, new CachedUrl(freshUrl, now + IMAGE_URL_TTL_MS));
            return Optional.of(freshUrl);
        } catch (Exception e) {
            imageQueryRetryAfter.put(botKey, now + GROUP_RKEY_FAILURE_BACKOFF_MS);
            log.debug("通过 OneBot 刷新图片 URL 失败: {}", e.getMessage());
            return Optional.empty();
        } finally {
            lease.close();
        }
    }

    /**
     * 刷新图片 URL 中过期的 rkey 参数。
     * @param url 原始图片 URL
     * @return 刷新后的 URL，失败时返回原 URL
     */
    public String refreshImageUrl(String url) {
        if (url == null || !RKEY_PARAM.matcher(url).find()) {
            return url;
        }
        try {
            String newRkey = getGroupRkey();
            if (newRkey == null) return url;
            return RKEY_PARAM.matcher(url).replaceAll("$1" + Matcher.quoteReplacement(newRkey));
        } catch (Exception e) {
            log.debug("刷新 rkey 失败: {}", e.getMessage());
            return url;
        }
    }

    /**
     * 获取新的 group_rkey，带内存缓存与失败退避。
     */
    private String getGroupRkey() {
        long now = System.currentTimeMillis();
        if (cachedRkey != null && now - cachedAt < GROUP_RKEY_TTL_MS) {
            return cachedRkey;
        }
        if (now < rkeyRetryAfter) {
            return null;
        }
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) URI.create(RKEY_SERVICE_URL).toURL().openConnection();
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(5000);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0");
            if (conn.getResponseCode() != 200) {
                rkeyRetryAfter = now + GROUP_RKEY_FAILURE_BACKOFF_MS;
                return null;
            }

            JsonNode root = objectMapper.readTree(conn.getInputStream());
            String rkey = root.path("group_rkey").asText(null);
            if (rkey != null && !rkey.isEmpty()) {
                cachedRkey = rkey;
                cachedAt = System.currentTimeMillis();
                rkeyRetryAfter = 0;
                return rkey;
            }
            rkeyRetryAfter = now + GROUP_RKEY_FAILURE_BACKOFF_MS;
            return null;
        } catch (Exception e) {
            rkeyRetryAfter = now + GROUP_RKEY_FAILURE_BACKOFF_MS;
            log.debug("获取 rkey 失败: {}", e.getMessage());
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static String asString(Object value) {
        return value instanceof String s && !s.isBlank() ? s : null;
    }

    private static String firstNonBlank(String first, String second) {
        return first != null ? first : second;
    }

    private record CachedUrl(String url, long expiresAt) {
    }
}
