package com.yuier.yuni.webapi.dto.adapter;

import java.util.Map;

/**
 * 新增适配器实例的请求。配置内容由对应协议的提供者解释。
 */
public record AdapterInstanceRequest(String instanceId,
                                     String protocolType,
                                     String botId,
                                     Map<String, Object> configuration) {
}
