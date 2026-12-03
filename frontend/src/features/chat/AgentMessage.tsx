import { useState, type ReactNode } from "react";

type Segment = { kind: "text"; text: string } | { kind: "code"; lang: string; code: string };

type Props = {
  content: string;
  testId?: string;
  /** 覆盖根节点 class；产品文档卡等复用 Markdown 渲染时不再伪装成助手消息。 */
  className?: string;
  /** 正在流式输出：隐藏消息级操作，并在末尾显示光标 */
  streaming?: boolean;
  onInsert?: (code: string) => void;
  onReview?: (code: string) => void;
  onRegenerate?: () => void;
};

// 流式输出时闭合围栏可能还没到：未闭合的代码块先按代码渲染，避免露出 ``` 原文
const FENCE = /```([\w-]*)\r?\n([\s\S]*?)(?:```|$)/g;

/** 把助手回复拆成「正文 / 代码块」片段，代码块单独渲染并带复制、插入编辑器。 */
export function splitSegments(content: string): Segment[] {
  const segments: Segment[] = [];
  let cursor = 0;
  for (const match of content.matchAll(FENCE)) {
    const start = match.index ?? 0;
    if (start > cursor) {
      segments.push({ kind: "text", text: content.slice(cursor, start) });
    }
    segments.push({ kind: "code", lang: match[1] || "lua", code: match[2].replace(/\n$/, "") });
    cursor = start + match[0].length;
  }
  if (cursor < content.length) {
    segments.push({ kind: "text", text: content.slice(cursor) });
  }
  return segments;
}

const INLINE_TOKEN = /(!\[[^\]]*\]\([^)\s]+\)|\*\*[^*]+\*\*|`[^`\n]+`)/g;
const MARKDOWN_IMAGE = /^!\[([^\]]*)\]\(([^)\s]+)\)$/;

/** 只允许 http(s) 与 data:image，避免奇怪协议混进 img src。 */
function safeImageSrc(src: string): string | null {
  return /^(https?:\/\/|data:image\/)/i.test(src) ? src : null;
}

function renderInline(text: string, keyPrefix: string): ReactNode[] {
  return text.split(INLINE_TOKEN).map((part, index) => {
    const image = MARKDOWN_IMAGE.exec(part);
    if (image) {
      const src = safeImageSrc(image[2]);
      if (src) {
        return (
          <img
            key={`${keyPrefix}-img${index}`}
            className="agent-inline-image"
            src={src}
            alt={image[1] || "图片"}
            loading="lazy"
          />
        );
      }
      return <span key={`${keyPrefix}-img-alt${index}`}>{image[1]}</span>;
    }
    if (part.startsWith("**") && part.endsWith("**") && part.length > 4) {
      return <strong key={`${keyPrefix}-b${index}`}>{part.slice(2, -2)}</strong>;
    }
    if (part.startsWith("`") && part.endsWith("`") && part.length > 2) {
      return <code key={`${keyPrefix}-c${index}`}>{part.slice(1, -1)}</code>;
    }
    return <span key={`${keyPrefix}-t${index}`}>{part}</span>;
  });
}

type Block = { kind: "p"; lines: string[] } | { kind: "ul"; items: string[] } | { kind: "h"; text: string };

/** 助手回复里的轻量 Markdown（加粗 / 行内代码 / 无序列表 / 小标题）按结构渲染，避免原样露出 ** 和 -。 */
function toBlocks(paragraph: string): Block[] {
  const blocks: Block[] = [];
  let lines: string[] = [];
  let items: string[] | null = null;
  const flushParagraph = () => {
    if (lines.length > 0) {
      blocks.push({ kind: "p", lines });
      lines = [];
    }
  };
  const flushList = () => {
    if (items && items.length > 0) {
      blocks.push({ kind: "ul", items });
    }
    items = null;
  };
  for (const raw of paragraph.split("\n")) {
    const line = raw.trim();
    const bullet = /^[-*•]\s+(.*)$/.exec(line);
    const heading = /^#{1,4}\s+(.*)$/.exec(line);
    if (bullet) {
      flushParagraph();
      (items ??= []).push(bullet[1]);
      continue;
    }
    flushList();
    if (heading) {
      flushParagraph();
      blocks.push({ kind: "h", text: heading[1] });
      continue;
    }
    lines.push(raw);
  }
  flushList();
  flushParagraph();
  return blocks;
}

function renderBlock(block: Block, keyPrefix: string): ReactNode {
  if (block.kind === "ul") {
    return (
      <ul key={keyPrefix}>
        {block.items.map((item, index) => (
          <li key={`${keyPrefix}-li${index}`}>{renderInline(item, `${keyPrefix}-li${index}`)}</li>
        ))}
      </ul>
    );
  }
  if (block.kind === "h") {
    return <h4 key={keyPrefix}>{renderInline(block.text, keyPrefix)}</h4>;
  }
  return (
    <p key={keyPrefix}>
      {block.lines.map((line, index) => (
        <span key={`${keyPrefix}-l${index}`}>
          {index > 0 && <br />}
          {renderInline(line, `${keyPrefix}-${index}`)}
        </span>
      ))}
    </p>
  );
}

function renderText(text: string, keyPrefix: string): ReactNode[] {
  return text
    .split(/\n{2,}/)
    .filter((paragraph) => paragraph.trim().length > 0)
    .flatMap((paragraph, index) =>
      toBlocks(paragraph).map((block, blockIndex) => renderBlock(block, `${keyPrefix}-p${index}-b${blockIndex}`))
    );
}

async function copyText(text: string): Promise<boolean> {
  try {
    await navigator.clipboard.writeText(text);
    return true;
  } catch {
    return false;
  }
}

/** 助手消息：正文直排 + 代码块卡片 + 消息级操作（复制 / 重新生成）。 */
export function AgentMessage({ content, testId, className, streaming = false, onInsert, onReview, onRegenerate }: Props) {
  const [copied, setCopied] = useState(false);
  const [copiedCode, setCopiedCode] = useState<number | null>(null);
  const segments = splitSegments(content);

  async function handleCopy() {
    if (await copyText(content)) {
      setCopied(true);
      window.setTimeout(() => setCopied(false), 1500);
    }
  }

  async function handleCopyCode(code: string, index: number) {
    if (await copyText(code)) {
      setCopiedCode(index);
      window.setTimeout(() => setCopiedCode(null), 1500);
    }
  }

  return (
    <div className={className ?? "agent-msg assistant"} data-testid={testId}>
      <div className="agent-msg-body">
        {segments.map((segment, index) =>
          segment.kind === "code" ? (
            <div className="agent-code" key={`code-${index}`}>
              <div className="agent-code-head">
                <span>{segment.lang}</span>
                <div>
                  <button type="button" onClick={() => void handleCopyCode(segment.code, index)}>
                    {copiedCode === index ? "已复制" : "复制"}
                  </button>
                  {onReview && (
                    <button type="button" data-testid="agent-code-review" onClick={() => onReview(segment.code)}>
                      预览修改
                    </button>
                  )}
                  {onInsert && (
                    <button type="button" data-testid="agent-code-insert" onClick={() => onInsert(segment.code)}>
                      插入编辑器
                    </button>
                  )}
                </div>
              </div>
              <pre>
                <code>{segment.code}</code>
              </pre>
            </div>
          ) : (
            <div className="agent-msg-text" key={`text-${index}`}>
              {renderText(segment.text, `s${index}`)}
            </div>
          )
        )}
        {streaming && <span className="agent-cursor" aria-hidden="true" />}
      </div>
      {!streaming && (
        <div className="agent-msg-actions">
          <button type="button" title="复制" data-testid="agent-msg-copy" onClick={() => void handleCopy()}>
            {copied ? "已复制" : "复制"}
          </button>
          {onRegenerate && (
            <button type="button" title="重新生成" data-testid="agent-msg-regenerate" onClick={onRegenerate}>
              重新生成
            </button>
          )}
        </div>
      )}
    </div>
  );
}
