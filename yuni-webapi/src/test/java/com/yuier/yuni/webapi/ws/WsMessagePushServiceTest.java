package com.yuier.yuni.webapi.ws;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuier.yuni.core.event.ws.YuniMessagePushEvent;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class WsMessagePushServiceTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void extractsMessageSegmentsFromTheOneBotEventNotTheWholeEvent() throws Exception {
        ChatWebSocketHandler handler = mock(ChatWebSocketHandler.class);
        WsMessagePushService service = new WsMessagePushService(handler, objectMapper);
        String rawJson = """
                {"post_type":"message","message_type":"group","group_id":876900675,
                 "message_id":42,"raw_message":"[CQ:image,file=photo.png]",
                 "message":[
                   {"type":"image","data":{"file":"photo.png","url":"https://example.test/photo.png?rkey=fresh"}},
                   {"type":"text","data":{"text":"配文"}}
                 ]}
                """;
        YuniMessagePushEvent event = new YuniMessagePushEvent(
                new Object(), 876900675L, 42L, "测试用户", "[CQ:image,file=photo.png]", false, rawJson, false);

        service.onMessagePush(event);

        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(handler).pushToGroup(eq(876900675L), payloadCaptor.capture());
        JsonNode payload = objectMapper.readTree(payloadCaptor.getValue());
        JsonNode segments = payload.path("data").path("segments");
        assertEquals(2, segments.size());
        assertEquals("image", segments.get(0).path("type").asText());
        assertEquals("photo.png", segments.get(0).path("data").path("file").asText());
        assertTrue(segments.get(0).path("data").path("url").asText().startsWith("https://example.test/"));
        assertEquals("配文", segments.get(1).path("data").path("text").asText());
    }

    @Test
    void remainsCompatibleWithDirectSegmentArrays() throws Exception {
        ChatWebSocketHandler handler = mock(ChatWebSocketHandler.class);
        WsMessagePushService service = new WsMessagePushService(handler, objectMapper);
        String rawJson = """
                [{"type":"mface","data":{"url":"https://example.test/emoji.gif","summary":"[表情]"}}]
                """;
        YuniMessagePushEvent event = new YuniMessagePushEvent(
                new Object(), 1L, 2L, "测试用户", "[表情]", false, rawJson, false);

        service.onMessagePush(event);

        ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
        verify(handler).pushToGroup(eq(1L), payloadCaptor.capture());
        JsonNode segments = objectMapper.readTree(payloadCaptor.getValue()).path("data").path("segments");
        assertEquals(1, segments.size());
        assertEquals("mface", segments.get(0).path("type").asText());
    }
}
