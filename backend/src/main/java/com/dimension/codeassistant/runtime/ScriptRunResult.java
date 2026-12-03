package com.dimension.codeassistant.runtime;

import java.util.List;

/** 一次脚本试运行的完整返回：language 如实标注实际使用的运行器（lua / js）。 */
public record ScriptRunResult(
        String language,
        boolean ok,
        String stdout,
        LuaRunError error,
        long durationMs,
        boolean timedOut,
        List<String> stubbedSymbols) {

    public static ScriptRunResult of(String language, LuaRunResult result) {
        return new ScriptRunResult(language, result.ok(), result.stdout(), result.error(),
                result.durationMs(), result.timedOut(), result.stubbedSymbols());
    }
}
