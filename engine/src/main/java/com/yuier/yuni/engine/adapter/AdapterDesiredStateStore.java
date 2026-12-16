package com.yuier.yuni.engine.adapter;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

/**
 * 适配器实例期望状态的存储端口。
 */
public interface AdapterDesiredStateStore {

    /**
     * 返回 {@code Optional.empty()} 表示尚未初始化过期望状态；返回包含空列表的
     * Optional 表示用户已经明确删除了全部实例。两者启动语义不同。
     */
    Optional<List<AdapterDesiredState>> load() throws IOException;

    /**
     * 用完整快照替换已保存的期望状态。
     */
    void save(List<AdapterDesiredState> states) throws IOException;
}
