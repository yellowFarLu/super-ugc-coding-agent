import * as monaco from "monaco-editor";
import { loader } from "@monaco-editor/react";
import EditorWorker from "monaco-editor/editor/editor.worker?worker";
import TsWorker from "monaco-editor/language/typescript/ts.worker?worker";

// 本地打包 Monaco（不再依赖 jsdelivr CDN）：CDN 在国内网络下可能很慢或不可达，
// 会表现为编辑器长时间空白、无法选中代码，进而让分析/优化看起来「不可用」。
(self as unknown as { MonacoEnvironment?: unknown }).MonacoEnvironment = {
  getWorker(_moduleId: string, label: string) {
    if (label === "javascript" || label === "typescript") {
      return new TsWorker();
    }
    return new EditorWorker();
  }
};

loader.config({ monaco });

// 暴露到 window，便于工程集成与 e2e 通过 Monaco 公开 API 操作选区
(window as unknown as { monaco?: unknown }).monaco = monaco;
