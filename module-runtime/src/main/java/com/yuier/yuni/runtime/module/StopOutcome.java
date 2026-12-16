package com.yuier.yuni.runtime.module;

/**
 * 一次停止请求的结果。
 */
public enum StopOutcome {
    /** 从未启动的代际在创建后被直接清理。 */
    STOPPED,
    /** 已就绪或已激活的代际在排空期限内完成了停止。 */
    DRAINED,
    /** 排空期限内仍有登记的工作；宿主随后执行了强制关闭。 */
    DRAIN_TIMED_OUT,
    /** 调用前代际已经处于停止或失败状态。 */
    ALREADY_TERMINAL
}
