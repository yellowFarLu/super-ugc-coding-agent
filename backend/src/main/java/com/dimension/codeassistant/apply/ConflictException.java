package com.dimension.codeassistant.apply;

/**
 * 写入前检测到冲突，未执行任何写操作。
 */
public class ConflictException extends RuntimeException {

    private final ConflictReport report;

    public ConflictException(ConflictReport report) {
        super("patch blocked by conflicts: " + report.messages());
        this.report = report;
    }

    public ConflictReport report() {
        return report;
    }
}
