package com.yuier.yuni.runtime.module;

/**
 * @param outcome       停止结果
 * @param remainingWork 返回时仍登记为在途的工作数；正常排空时应为零
 */
public record StopResult(StopOutcome outcome, int remainingWork) {
}
