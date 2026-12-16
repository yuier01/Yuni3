package com.yuier.yuni.runtime.transport.ws;

import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 一条宿主管理的 WebSocket 客户端的连接策略。
 *
 * <p>设置对象不可变。头字段可以包含鉴权信息，因此 {@link #toString()} 不输出其值。</p>
 */
public final class WsClientSettings {

    private final URI uri;
    private final Map<String, String> headers;
    private final Duration pingInterval;
    private final Duration connectTimeout;
    private final Duration startupTimeout;
    private final Duration reconnectInitialDelay;
    private final Duration reconnectMaxDelay;
    private final double reconnectMultiplier;
    private final Duration closeTimeout;

    private WsClientSettings(Builder builder) {
        this.uri = builder.uri;
        this.headers = Map.copyOf(builder.headers);
        this.pingInterval = builder.pingInterval;
        this.connectTimeout = builder.connectTimeout;
        this.startupTimeout = builder.startupTimeout;
        this.reconnectInitialDelay = builder.reconnectInitialDelay;
        this.reconnectMaxDelay = builder.reconnectMaxDelay;
        this.reconnectMultiplier = builder.reconnectMultiplier;
        this.closeTimeout = builder.closeTimeout;
    }

    public static Builder builder(String uri) {
        return builder(URI.create(uri));
    }

    public static Builder builder(URI uri) {
        return new Builder(uri);
    }

    public URI uri() {
        return uri;
    }

    public Map<String, String> headers() {
        return headers;
    }

    public Duration pingInterval() {
        return pingInterval;
    }

    public Duration connectTimeout() {
        return connectTimeout;
    }

    public Duration startupTimeout() {
        return startupTimeout;
    }

    public Duration reconnectInitialDelay() {
        return reconnectInitialDelay;
    }

    public Duration reconnectMaxDelay() {
        return reconnectMaxDelay;
    }

    public double reconnectMultiplier() {
        return reconnectMultiplier;
    }

    public Duration closeTimeout() {
        return closeTimeout;
    }

    @Override
    public String toString() {
        return "WsClientSettings{" +
                "uri=" + uri +
                ", headerNames=" + headers.keySet() +
                ", pingInterval=" + pingInterval +
                ", connectTimeout=" + connectTimeout +
                ", startupTimeout=" + startupTimeout +
                ", reconnectInitialDelay=" + reconnectInitialDelay +
                ", reconnectMaxDelay=" + reconnectMaxDelay +
                ", reconnectMultiplier=" + reconnectMultiplier +
                ", closeTimeout=" + closeTimeout +
                '}';
    }

    public static final class Builder {

        private final URI uri;
        private final Map<String, String> headers = new LinkedHashMap<>();
        private Duration pingInterval = Duration.ofSeconds(30);
        private Duration connectTimeout = Duration.ofSeconds(10);
        private Duration startupTimeout = Duration.ofSeconds(15);
        private Duration reconnectInitialDelay = Duration.ofMillis(500);
        private Duration reconnectMaxDelay = Duration.ofSeconds(10);
        private double reconnectMultiplier = 2.0;
        private Duration closeTimeout = Duration.ofSeconds(2);

        private Builder(URI uri) {
            URI checked = Objects.requireNonNull(uri, "uri");
            String scheme = checked.getScheme();
            if (!"ws".equalsIgnoreCase(scheme) && !"wss".equalsIgnoreCase(scheme)) {
                throw new IllegalArgumentException("WebSocket URI must use ws or wss: " + checked);
            }
            if (checked.getHost() == null || checked.getHost().isBlank()) {
                throw new IllegalArgumentException("WebSocket URI must contain a host: " + checked);
            }
            this.uri = checked;
        }

        public Builder header(String name, String value) {
            headers.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(value, "value"));
            return this;
        }

        public Builder headers(Map<String, String> values) {
            Objects.requireNonNull(values, "values").forEach(this::header);
            return this;
        }

        public Builder pingInterval(Duration value) {
            this.pingInterval = positive(value, "pingInterval");
            return this;
        }

        public Builder connectTimeout(Duration value) {
            this.connectTimeout = positive(value, "connectTimeout");
            return this;
        }

        public Builder startupTimeout(Duration value) {
            this.startupTimeout = positive(value, "startupTimeout");
            return this;
        }

        public Builder reconnectInitialDelay(Duration value) {
            this.reconnectInitialDelay = nonNegative(value, "reconnectInitialDelay");
            return this;
        }

        public Builder reconnectMaxDelay(Duration value) {
            this.reconnectMaxDelay = positive(value, "reconnectMaxDelay");
            return this;
        }

        public Builder reconnectMultiplier(double value) {
            if (!Double.isFinite(value) || value < 1.0) {
                throw new IllegalArgumentException("reconnectMultiplier must be finite and at least 1.0");
            }
            this.reconnectMultiplier = value;
            return this;
        }

        public Builder closeTimeout(Duration value) {
            this.closeTimeout = positive(value, "closeTimeout");
            return this;
        }

        public WsClientSettings build() {
            if (reconnectMaxDelay.compareTo(reconnectInitialDelay) < 0) {
                throw new IllegalArgumentException("reconnectMaxDelay must not be shorter than reconnectInitialDelay");
            }
            return new WsClientSettings(this);
        }

        private static Duration positive(Duration value, String name) {
            Objects.requireNonNull(value, name);
            if (value.isZero() || value.isNegative()) {
                throw new IllegalArgumentException(name + " must be positive");
            }
            return value;
        }

        private static Duration nonNegative(Duration value, String name) {
            Objects.requireNonNull(value, name);
            if (value.isNegative()) {
                throw new IllegalArgumentException(name + " must not be negative");
            }
            return value;
        }
    }
}
