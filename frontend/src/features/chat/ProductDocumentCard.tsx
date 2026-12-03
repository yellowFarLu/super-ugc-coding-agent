import { AgentMessage } from "./AgentMessage";
import type { ProductDocument } from "./agentTask";

type Props = {
  document: ProductDocument;
  busy?: boolean;
  error?: string | null;
  onConfirm: (version: number) => void;
};

function sourceLabel(source: ProductDocument["sources"][number], index: number): string {
  const name = source.filename || source.docId || `来源 ${index + 1}`;
  const version = source.versionNo == null ? "" : ` v${source.versionNo}`;
  const page = source.pageNo == null ? "" : ` · 第 ${source.pageNo} 页`;
  return `${name}${version}${page}`;
}

/** 产品文档卡：复用助手 Markdown 渲染，展示来源、版本、未验证假设和确认门。 */
export function ProductDocumentCard({ document, busy = false, error, onConfirm }: Props) {
  const confirmed = Boolean(document.confirmedBy);
  return (
    <div data-testid="product-document-card" className="agent-card product-document-card">
      <div className="product-document-head">
        <h3>产品文档</h3>
        <span data-testid="document-version" className="product-document-version">
          版本 v{document.version}
        </span>
        {confirmed && <span className="product-document-confirmed">已确认</span>}
      </div>

      <div className="product-document-markdown">
        <AgentMessage content={document.markdown} className="product-document-markdown-body" />
      </div>

      <div className="product-document-sources">
        <strong>来源</strong>
        {document.sources.length > 0 ? (
          <ul>
            {document.sources.map((source, index) => (
              <li key={`${source.docId ?? "source"}-${index}`}>
                <span>{sourceLabel(source, index)}</span>
                {source.snippet && <p className="muted">{source.snippet}</p>}
              </li>
            ))}
          </ul>
        ) : (
          <p className="muted">无（检索未返回可验证来源）</p>
        )}
      </div>

      <div className="product-document-assumptions">
        <strong>未验证假设</strong>
        {document.assumptions.length > 0 ? (
          <ul>
            {document.assumptions.map((assumption, index) => (
              <li key={`assumption-${index}`}>{assumption}</li>
            ))}
          </ul>
        ) : (
          <p className="muted">无</p>
        )}
      </div>

      <div className="actions">
        <button
          type="button"
          data-testid="document-confirm"
          disabled={busy || confirmed}
          onClick={() => onConfirm(document.version)}
        >
          {busy ? "确认中…" : confirmed ? "已确认" : "确认并继续"}
        </button>
      </div>

      {error && (
        <p data-testid="document-confirm-error" className="agent-error">
          {error}
        </p>
      )}
    </div>
  );
}
