package com.yuier.yuni.adapter.onebot;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuier.yuni.adapter.config.OneBotProperties;
import com.yuier.yuni.adapter.onebot.transport.OneBotTransport;
import com.yuier.yuni.core.bot.JsonCodec;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OneBotBotImageTest {

    @Test
    void callsGetImageAndReturnsFreshUrl() {
        RecordingTransport transport = new RecordingTransport(
                "{\"status\":\"ok\",\"retcode\":0,\"data\":{\"file\":\"photo.png\",\"url\":\"https://example.test/fresh.png\"}}");
        OneBotBot bot = bot(transport);

        Optional<String> url = bot.getImageUrl("photo.png");

        assertEquals(Optional.of("https://example.test/fresh.png"), url);
        assertEquals("get_image", transport.action);
        assertEquals("photo.png", transport.params.get("file"));
    }

    @Test
    void returnsEmptyForBlankFileWithoutCallingUpstream() {
        RecordingTransport transport = new RecordingTransport("{}");
        OneBotBot bot = bot(transport);

        assertTrue(bot.getImageUrl(" ").isEmpty());
        assertTrue(transport.action == null);
    }

    @Test
    void returnsEmptyWhenUpstreamHasNoUrl() {
        RecordingTransport transport = new RecordingTransport(
                "{\"status\":\"ok\",\"retcode\":0,\"data\":{\"file\":\"/tmp/photo.png\"}}");
        OneBotBot bot = bot(transport);

        assertTrue(bot.getImageUrl("photo.png").isEmpty());
        assertEquals("get_image", transport.action);
    }

    private static OneBotBot bot(OneBotTransport transport) {
        ObjectMapper objectMapper = new ObjectMapper();
        JsonCodec jsonCodec = new JsonCodec(objectMapper);
        OneBotProperties properties = new OneBotProperties();
        properties.getRetry().setMaxRetries(0);
        return new OneBotBot(properties, new OneBotProtocolHandler(objectMapper, jsonCodec),
                transport, jsonCodec, "3557522925");
    }

    private static final class RecordingTransport implements OneBotTransport {
        private final String responseJson;
        private String action;
        private Map<String, Object> params;

        private RecordingTransport(String responseJson) {
            this.responseJson = responseJson;
        }

        @Override
        public CompletableFuture<Void> connect() {
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletableFuture<Void> disconnect() {
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public String sendApiRequest(String action, Map<String, Object> params) {
            this.action = action;
            this.params = new HashMap<>(params);
            return responseJson;
        }

        @Override
        public void setMessageConsumer(Consumer<String> callback) {
        }

        @Override
        public boolean isConnected() {
            return true;
        }
    }
}
