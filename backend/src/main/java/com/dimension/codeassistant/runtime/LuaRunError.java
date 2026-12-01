package com.dimension.codeassistant.runtime;

/**
 * 一次 Lua 运行的结构化错误。kind 取值：syntax / runtime / timeout / editor_unavailable。
 */
public record LuaRunError(String kind, String message, Integer line) {
}
