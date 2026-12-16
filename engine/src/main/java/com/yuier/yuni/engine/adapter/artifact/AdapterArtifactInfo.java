package com.yuier.yuni.engine.adapter.artifact;

/**
 * 已安装适配器实现制品的可序列化描述。
 */
public record AdapterArtifactInfo(String id,
                                  String version,
                                  String protocolType,
                                  String providerClass,
                                  String digest,
                                  long size,
                                  boolean active) {
}
