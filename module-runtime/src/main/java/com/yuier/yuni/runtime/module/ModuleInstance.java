package com.yuier.yuni.runtime.module;

/**
 * 由具体角色实现的模块运行对象。适配器和插件各自由自己的编排器创建实例。
 *
 * <p>{@link #start()} 返回成功表示模块已经可以接收工作，宿主随后把它标记为 READY；
 * 是否允许接管真实流量由编排器调用宿主状态转换决定。</p>
 */
public interface ModuleInstance {

    /**
     * 获取资源并完成初始化。抛出异常时宿主会尝试关闭模块和已登记资源。
     */
    void start() throws Exception;

    /**
     * 进入排空时调用。模块应停止接受新工作，同时允许已接纳的工作按规则完成。
     */
    default void beginDrain() throws Exception {
    }

    /**
     * 释放模块自身持有的资源；随后宿主关闭它登记的资源作用域。
     */
    void close() throws Exception;
}
