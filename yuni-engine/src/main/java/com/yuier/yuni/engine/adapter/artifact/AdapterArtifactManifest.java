package com.yuier.yuni.engine.adapter.artifact;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 适配器实现制品内的 META-INF/yuni-adapter-provider.json 描述。
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record AdapterArtifactManifest(String id,
                                      String version,
                                      String protocolType,
                                      String providerClass) {

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");
    private static final Pattern CLASS_NAME = Pattern.compile(
            "[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)+");

    public AdapterArtifactManifest {
        if (id == null || !NAME.matcher(id).matches()) {
            throw new IllegalArgumentException("适配器制品 id 非法: " + id);
        }
        if (version == null || !NAME.matcher(version).matches()) {
            throw new IllegalArgumentException("适配器制品 version 非法: " + version);
        }
        if (protocolType == null || !NAME.matcher(protocolType).matches()) {
            throw new IllegalArgumentException("适配器制品 protocol_type 非法: " + protocolType);
        }
        protocolType = protocolType.toLowerCase(Locale.ROOT);
        if (providerClass == null || !CLASS_NAME.matcher(providerClass).matches()) {
            throw new IllegalArgumentException("适配器提供者类名非法: " + providerClass);
        }
    }
}
