package com.dimension.codeassistant.agent.runtime;

/**
 * 一次数据库认领得到的执行所有权：owner 唯一，version 单调递增用于 fencing。
 */
public record ExecutionLease(String owner, long version) {
}
