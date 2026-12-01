package com.dimension.codeassistant.runtime;

import java.util.List;

/**
 * 一次真实 Lua 执行的结果。ok=true 表示脚本跑完且未抛出错误。
 *
 * stubbedSymbols 记录为脚本注入的工程符号桩（如 {@code hp(variable:number)}），
 * 便于前端向用户说明「这些是工程声明、由运行时以桩模拟」。
 */
public record LuaRunResult(
        boolean ok,
        String stdout,
        LuaRunError error,
        long durationMs,
        boolean timedOut,
        List<String> stubbedSymbols) {

    public LuaRunResult {
        stdout = stdout == null ? "" : stdout;
        stubbedSymbols = stubbedSymbols == null ? List.of() : List.copyOf(stubbedSymbols);
    }
}
