import type { CSSProperties } from "react";
import type { PsdLayer, PsdParseResult } from "../../api";

const PSD_TYPES = ["BACKGROUND", "BUTTON", "TEXT", "IMAGE", "INPUT", "UNKNOWN"] as const;
const REGION_COLORS = ["#2b6cf6", "#e05299", "#12a182", "#e8830c", "#8358d7", "#d64747"];

type PsdPanelProps = {
  result: PsdParseResult;
  selected: Set<number>;
  typeOverrides: Record<number, string>;
  assetDirectory: string;
  generating: boolean;
  onToggle: (index: number) => void;
  onSelectAll: () => void;
  onSelectNone: () => void;
  onTypeChange: (index: number, value: string) => void;
  onAssetDirectoryChange: (value: string) => void;
  onGenerate: () => void;
};

export function isPsdLayerExportable(layer: PsdLayer): boolean {
  return layer.kind !== "GROUP" && layer.bounds.width > 0 && layer.bounds.height > 0;
}

export function PsdPanel({
  result,
  selected,
  typeOverrides,
  assetDirectory,
  generating,
  onToggle,
  onSelectAll,
  onSelectNone,
  onTypeChange,
  onAssetDirectoryChange,
  onGenerate
}: PsdPanelProps) {
  const previews = new Map(result.previews.map((preview) => [preview.index, preview]));

  return (
    <div data-testid="psd-result" className="agent-card psd-panel">
      <h3>PSD 逐层解析与切图确认</h3>
      <p className="muted">
        画布 {result.width}×{result.height}，共 {result.layerCount} 层，真实预览 {result.previews.length} 张，耗时 {result.elapsedMs}ms
      </p>
      {result.degraded && <p className="error">解析降级：{result.degradedReason}</p>}

      <div className="psd-workspace">
        <div
          className="psd-canvas-preview"
          data-testid="psd-canvas-preview"
          style={{ aspectRatio: `${result.width} / ${result.height}` }}
        >
          {result.previews.map((preview) => (
            <img
              key={preview.index}
              src={preview.url}
              alt=""
              className="psd-canvas-slice"
              style={regionStyle(preview.x, preview.y, preview.width, preview.height, result)}
            />
          ))}
          {result.layers.filter((layer) => layer.bounds.width > 0 && layer.bounds.height > 0).map((layer) => (
            <div
              key={layer.index}
              data-testid={`psd-region-${layer.index}`}
              className="psd-region-box"
              style={{
                ...regionStyle(layer.bounds.x, layer.bounds.y, layer.bounds.width, layer.bounds.height, result),
                borderColor: REGION_COLORS[layer.index % REGION_COLORS.length]
              }}
              title={`#${layer.index} ${layer.name}`}
            >
              <span style={{ background: REGION_COLORS[layer.index % REGION_COLORS.length] }}>#{layer.index}</span>
            </div>
          ))}
        </div>

        <div className="psd-layer-tree">
          <div className="actions psd-selection-actions">
            <button type="button" data-testid="psd-select-all" onClick={onSelectAll}>全选可导出层</button>
            <button type="button" data-testid="psd-select-none" onClick={onSelectNone}>全不选</button>
          </div>
          {result.layers.map((layer) => {
            const preview = previews.get(layer.index);
            const exportable = isPsdLayerExportable(layer);
            const reason = layer.kind === "GROUP"
              ? "分组仅保留层级，不导出 PNG"
              : !exportable
                ? "空图层无像素区域，不导出 PNG"
                : null;
            return (
              <div
                key={layer.index}
                data-testid={`psd-layer-${layer.index}-row`}
                className={`psd-layer-row ${selected.has(layer.index) ? "selected" : ""}`}
                style={{ paddingLeft: 8 + layer.depth * 16 }}
              >
                <input
                  type="checkbox"
                  aria-label={`选用图层 ${layer.index}`}
                  data-testid={`psd-layer-${layer.index}`}
                  checked={selected.has(layer.index)}
                  disabled={!exportable}
                  onChange={() => onToggle(layer.index)}
                />
                <div className="psd-layer-thumbnail">
                  {preview
                    ? <img data-testid={`psd-preview-${layer.index}`} src={preview.url} alt={`图层 ${layer.index} ${layer.name}`} />
                    : <span>无图像</span>}
                </div>
                <div className="psd-layer-info">
                  <strong>#{layer.index} {layer.name || "（未命名）"}</strong>
                  <span>{layer.kind} · {layer.visible ? "可见" : "隐藏"} · 不透明度 {layer.opacity}</span>
                  <span>{layer.bounds.x},{layer.bounds.y} · {layer.bounds.width}×{layer.bounds.height}</span>
                  {layer.text !== null && <span className="psd-layer-text">文本：{layer.text || "（空）"}</span>}
                  {!layer.decoded && <span className="psd-layer-warning">本次预览像素未解码，可重新尝试导出</span>}
                  {layer.parseWarnings.map((warning) => <span key={warning} className="psd-layer-warning">{warning}</span>)}
                  {reason && <span className="psd-layer-warning">{reason}</span>}
                </div>
                <select
                  aria-label={`图层 ${layer.index} 类型`}
                  data-testid={`psd-type-${layer.index}`}
                  value={typeOverrides[layer.index] ?? layer.classification}
                  disabled={!exportable}
                  onChange={(event) => onTypeChange(layer.index, event.target.value)}
                >
                  {PSD_TYPES.map((type) => <option key={type} value={type}>{type}</option>)}
                </select>
              </div>
            );
          })}
        </div>
      </div>

      <label className="psd-directory-label">
        切图目录（相对于编辑器工程）
        <input
          data-testid="psd-asset-directory"
          value={assetDirectory}
          onChange={(event) => onAssetDirectoryChange(event.target.value)}
          placeholder="assets/my_ui"
          spellCheck={false}
        />
      </label>
      <div className="actions">
        <button
          data-testid="psd-generate-ui"
          disabled={generating || selected.size === 0 || !assetDirectory.trim()}
          onClick={onGenerate}
        >
          {generating ? "正在切图、生成并注册…" : `生成 UI 并写入编辑器（${selected.size}）`}
        </button>
        <span className="muted">新目录必须不存在，避免覆盖已有切图</span>
      </div>
    </div>
  );
}

function regionStyle(x: number, y: number, width: number, height: number, result: PsdParseResult): CSSProperties {
  return {
    left: `${(x / result.width) * 100}%`,
    top: `${(y / result.height) * 100}%`,
    width: `${(width / result.width) * 100}%`,
    height: `${(height / result.height) * 100}%`
  };
}
