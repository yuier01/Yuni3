package com.yuier.yuni.runtime.module;

/**
 * 宿主可见的模块代际状态。就绪不等于已经接管流量；ACTIVE 才表示编排器已放行。
 */
public enum ModuleState {
    /** 实例对象已经创建，还没有进入启动流程。 */
    CREATED,
    /** 正在获取资源、绑定连接或登记效果。 */
    STARTING,
    /** 模块报告可用，尚未接收新工作。 */
    READY,
    /** 编排器已把对应工作放行给本代际。 */
    ACTIVE,
    /** 不再接收新工作，等待在途工作结束并关闭资源。 */
    DRAINING,
    /** 已正常释放资源。 */
    STOPPED,
    /** 启动、运行或清理失败。 */
    FAILED
}
