package com.yuier.yuni.webapi.service.group;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuier.yuni.core.bot.BotCapabilityLease;
import com.yuier.yuni.core.bot.BotCapabilityRegistry;
import com.yuier.yuni.core.bot.BotKey;
import com.yuier.yuni.core.bot.ImageUrlQueryCapability;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ImageRkeyServiceTest {

    @Test
    @SuppressWarnings("unchecked")
    void replacesImageUrlWithFreshOneBotUrlAndCachesIt() {
        BotCapabilityRegistry registry = mock(BotCapabilityRegistry.class);
        BotCapabilityLease<ImageUrlQueryCapability> lease = mock(BotCapabilityLease.class);
        ImageUrlQueryCapability capability = mock(ImageUrlQueryCapability.class);
        when(registry.firstLease(ImageUrlQueryCapability.class)).thenReturn(Optional.of(lease));
        when(lease.botKey()).thenReturn(BotKey.of("onebot", "10001"));
        when(lease.capability()).thenReturn(capability);
        when(capability.getImageUrl("photo.png"))
                .thenReturn(Optional.of("https://multimedia.nt.qq.com.cn/download?fileid=x&rkey=fresh"));

        ImageRkeyService service = new ImageRkeyService(new ObjectMapper(), registry);
        Map<String, Object> data = new HashMap<>();
        data.put("file", "photo.png");
        data.put("url", "https://multimedia.nt.qq.com.cn/download?fileid=x&rkey=expired");
        Map<String, Object> segment = new HashMap<>();
        segment.put("type", "image");
        segment.put("data", data);
        segment.put("url", data.get("url"));
        List<Map<String, Object>> segments = new ArrayList<>(List.of(segment));

        service.refreshSegments(segments);
        service.refreshSegments(segments);

        assertEquals("https://multimedia.nt.qq.com.cn/download?fileid=x&rkey=fresh", data.get("url"));
        assertEquals(data.get("url"), segment.get("url"), "旧客户端读取的顶层 url 也要同步");
        verify(capability, times(1)).getImageUrl("photo.png");
        verify(lease, times(2)).close();
    }

    @Test
    @SuppressWarnings("unchecked")
    void suppliesUrlWhenStoredImageOnlyHasFileName() {
        BotCapabilityRegistry registry = mock(BotCapabilityRegistry.class);
        BotCapabilityLease<ImageUrlQueryCapability> lease = mock(BotCapabilityLease.class);
        ImageUrlQueryCapability capability = mock(ImageUrlQueryCapability.class);
        when(registry.firstLease(ImageUrlQueryCapability.class)).thenReturn(Optional.of(lease));
        when(lease.botKey()).thenReturn(BotKey.of("onebot", "10001"));
        when(lease.capability()).thenReturn(capability);
        when(capability.getImageUrl("only-file.jpg"))
                .thenReturn(Optional.of("https://example.test/fresh.jpg"));

        ImageRkeyService service = new ImageRkeyService(new ObjectMapper(), registry);
        Map<String, Object> data = new HashMap<>();
        data.put("file", "only-file.jpg");
        Map<String, Object> segment = Map.of("type", "image", "data", data);

        service.refreshSegments(List.of(segment));

        assertEquals("https://example.test/fresh.jpg", data.get("url"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void keepsOriginalUrlWhenNoFreshUrlIsAvailable() {
        BotCapabilityRegistry registry = mock(BotCapabilityRegistry.class);
        when(registry.firstLease(ImageUrlQueryCapability.class)).thenReturn(Optional.empty());
        ImageRkeyService service = new ImageRkeyService(new ObjectMapper(), registry);
        Map<String, Object> data = new HashMap<>();
        data.put("file", "no-rkey.jpg");
        data.put("url", "https://example.test/no-rkey.jpg");
        Map<String, Object> segment = Map.of("type", "image", "data", data);

        service.refreshSegments(List.of(segment));

        assertEquals("https://example.test/no-rkey.jpg", data.get("url"));
        assertEquals("https://example.test/no-rkey.jpg", service.refreshImageUrl("https://example.test/no-rkey.jpg"));
        assertFalse(service.refreshImageUrl("data:image/png;base64,abc").contains("rkey="));
    }

    @Test
    @SuppressWarnings("unchecked")
    void backsOffInsteadOfQueryingUnsupportedUpstreamForEveryImage() {
        BotCapabilityRegistry registry = mock(BotCapabilityRegistry.class);
        BotCapabilityLease<ImageUrlQueryCapability> lease = mock(BotCapabilityLease.class);
        ImageUrlQueryCapability capability = mock(ImageUrlQueryCapability.class);
        when(registry.firstLease(ImageUrlQueryCapability.class)).thenReturn(Optional.of(lease));
        when(lease.botKey()).thenReturn(BotKey.of("onebot", "10001"));
        when(lease.capability()).thenReturn(capability);
        when(capability.getImageUrl(anyString())).thenReturn(Optional.empty());

        ImageRkeyService service = new ImageRkeyService(new ObjectMapper(), registry);
        Map<String, Object> first = Map.of("type", "image", "data", new HashMap<>(Map.of("file", "a.jpg")));
        Map<String, Object> second = Map.of("type", "image", "data", new HashMap<>(Map.of("file", "b.jpg")));

        service.refreshSegments(List.of(first, second));

        verify(capability, times(1)).getImageUrl(anyString());
        verify(lease, times(2)).close();
    }

    @Test
    void ignoresNullOrNonMediaSegments() {
        BotCapabilityRegistry registry = mock(BotCapabilityRegistry.class);
        ImageRkeyService service = new ImageRkeyService(new ObjectMapper(), registry);
        Map<String, Object> textData = new HashMap<>(Map.of("text", "hello"));
        Map<String, Object> segment = new HashMap<>(Map.of("type", "text", "data", textData));

        service.refreshSegments(null);
        service.refreshSegments(List.of(segment));

        assertEquals(Map.of("text", "hello"), textData);
        assertTrue(textData.containsKey("text"));
    }
}
