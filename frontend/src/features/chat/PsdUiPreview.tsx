import { useEffect, useState, type CSSProperties } from "react";
import type { PsdGenerateResult, PsdParseResult } from "../../api";

type AcOptions = {
  name?: string;
  content?: string;
  index: number;
  resId?: string;
  nResId?: string;
  sResId?: string;
  pos: { x: number; y: number };
  size?: { width: number; height: number };
  opacity?: number;
  visible?: boolean;
};

export type AcElement = {
  index: number;
  acCall: "createImage" | "createOption";
  name: string;
  content: string;
  src: string;
  x: number;
  y: number;
  width: number;
  height: number;
  opacity: number;
  visible: boolean;
};

type AcApi = {
  createImage: (options: AcOptions) => Promise<void>;
  createOption: (options: AcOptions) => Promise<void>;
};

export function PsdUiPreview({ result, parsed }: { result: PsdGenerateResult; parsed: PsdParseResult }) {
  const [elements, setElements] = useState<AcElement[]>([]);
  const [status, setStatus] = useState<"running" | "ready" | "error">("running");
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    let cancelled = false;
    setElements([]);
    setError(null);
    setStatus("running");
    void executePsdUi(result.generatedCode, result, parsed)
      .then((created) => {
        if (!cancelled) {
          setElements(created);
          setStatus("ready");
        }
      })
      .catch((ex) => {
        if (!cancelled) {
          setError(ex instanceof Error ? ex.message : String(ex));
          setStatus("error");
        }
      });

    return () => {
      cancelled = true;
    };
  }, [result, parsed]);

  return (
    <section data-testid="psd-ui-preview" className="psd-ui-preview">
      <h4>生成 UI 的本地运行效果</h4>
      <p className="muted">本地 ac 兼容渲染，非易次元官方引擎</p>
      <div
        data-testid="psd-ui-runtime"
        data-runtime-status={status}
        className="psd-ui-runtime"
        style={{ aspectRatio: `${result.width} / ${result.height}` }}
      >
        {elements.filter((element) => element.visible).map((element) => {
          const style = elementStyle(element, result);
          return element.acCall === "createOption" ? (
            <button
              key={`${element.acCall}-${element.index}`}
              type="button"
              data-testid={`psd-runtime-element-${element.index}`}
              data-ac-call={element.acCall}
              className="psd-runtime-option"
              style={style}
              title={element.content}
            >
              <img src={element.src} alt={element.name} />
            </button>
          ) : (
            <img
              key={`${element.acCall}-${element.index}`}
              data-testid={`psd-runtime-element-${element.index}`}
              data-ac-call={element.acCall}
              className="psd-runtime-image"
              style={style}
              src={element.src}
              alt={element.name}
            />
          );
        })}
      </div>
      <p className={status === "error" ? "error" : "muted"}>
        {status === "running" && "正在执行生成的 ac.* JavaScript…"}
        {status === "ready" && `已真实执行生成的 JavaScript，收到 ${elements.length} 个 ac.* 创建调用`}
        {status === "error" && `本地 ac 执行失败：${error ?? "未知错误"}`}
      </p>
    </section>
  );
}

export async function executePsdUi(
  code: string,
  result: PsdGenerateResult,
  parsed: PsdParseResult
): Promise<AcElement[]> {
  const created: AcElement[] = [];
  const pending: Promise<void>[] = [];
  const slicesByPath = new Map(result.slices.map((slice) => [slice.path, slice]));
  const previewsByIndex = new Map(parsed.previews.map((preview) => [preview.index, preview]));

  const append = async (acCall: AcElement["acCall"], options: AcOptions, resId: string | undefined) => {
    const slice = resId ? slicesByPath.get(resId) : undefined;
    const preview = slice ? previewsByIndex.get(slice.index) : undefined;
    if (!slice || !preview) {
      throw new Error(`ac.${acCall} 找不到图层 ${options.index} 对应的真实切图或解析预览`);
    }
    await loadPreview(preview.url);
    created.push({
      index: options.index,
      acCall,
      name: options.name ?? slice.name,
      content: options.content ?? options.name ?? slice.name,
      src: preview.url,
      x: options.pos.x,
      y: options.pos.y,
      width: options.size?.width ?? slice.width,
      height: options.size?.height ?? slice.height,
      opacity: (options.opacity ?? 255) / 255,
      visible: options.visible ?? true
    });
  };

  const ac: AcApi = {
    createImage: (options) => {
      const task = append("createImage", options, options.resId);
      pending.push(task);
      return task;
    },
    createOption: (options) => {
      const task = append("createOption", options, options.nResId ?? options.sResId);
      pending.push(task);
      return task;
    }
  };

  const execute = new Function(
    "ac",
    `"use strict";\nreturn (async () => {\n${code}\n})();`
  ) as (api: AcApi) => Promise<void>;
  await execute(ac);
  await Promise.all(pending);
  return created;
}

function loadPreview(src: string): Promise<void> {
  return new Promise((resolve, reject) => {
    const image = new Image();
    image.onload = () => resolve();
    image.onerror = () => reject(new Error(`真实解析预览加载失败：${src}`));
    image.src = src;
  });
}

function elementStyle(element: AcElement, result: PsdGenerateResult): CSSProperties {
  return {
    left: `${(element.x / result.width) * 100}%`,
    top: `${(element.y / result.height) * 100}%`,
    width: `${(element.width / result.width) * 100}%`,
    height: `${(element.height / result.height) * 100}%`,
    opacity: element.opacity
  };
}
