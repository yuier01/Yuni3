package com.yuier.yuni.core.bot;

/**
 * 宿主向适配器制品提供的通用 HTTP 入站能力。
 * 适配器只登记处理函数，监听器、路由和生命周期由宿主数据面持有。
 */
public interface AdapterHttpGateway {

    /**
     * @param protocolType 协议类型（如 onebot）
     * @param botId 机器人账号
     * @param handler 入站处理器
     * @return 关闭后撤销该路由的句柄
     */
    AutoCloseable register(String protocolType, String botId, Handler handler);

    @FunctionalInterface
    interface Handler {
        Response handle(String body, String authorization);
    }

    record Response(int status, String body) {

        public static Response noContent() {
            return new Response(204, "");
        }

        public static Response unauthorized() {
            return new Response(401, "");
        }

        public static Response notFound() {
            return new Response(404, "");
        }
    }
}
