package com.dimension.codeassistant.runtime;

import org.springframework.stereotype.Component;

/**
 * 记录最近一次「编辑器全文运行」的代码与结果。
 * 运行失败后用户把报错交给助手修复，插入修复代码时应替换这段代码而不是继续追加，
 * 因此这里保存真实运行快照供插入链路比对；文档已被改动时不会替换。
 */
@Component
public class RunSnapshotStore {

    private volatile Snapshot last;

    public void record(String code, boolean ok) {
        last = new Snapshot(code == null ? "" : code, ok);
    }

    public Snapshot get() {
        return last;
    }

    public record Snapshot(String code, boolean ok) {
    }
}
