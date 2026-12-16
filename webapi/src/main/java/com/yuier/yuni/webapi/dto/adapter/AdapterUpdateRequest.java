package com.yuier.yuni.webapi.dto.adapter;

import java.util.Map;

/**
 * 替换一个适配器实例的运行配置。
 */
public record AdapterUpdateRequest(String instanceId,
                                   Long expectedRevision,
                                   Map<String, Object> configuration) {
}
