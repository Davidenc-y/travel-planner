'use client';

import ReactMarkdown, { type Components } from 'react-markdown';
import { safeHref } from '@/lib/safeHref';
import { safeImgSrc } from '@/lib/safeImgSrc';

/**
 * F92：聊天消息 Markdown 渲染（助手消息）。
 * FE-S1a（20260912 前端专项）：链接协议白名单覆写——href 非 http(s)/mailto/# 开头
 * （safeHref 返回 null）时降级为纯文本 span，不再输出 <a>；白名单内保持默认锚点
 * 行为（不加 target/rel 等未授权属性）。
 * CM-C3：img 域白名单覆写——src 非 MinIO 图床/data:/相对路径（safeImgSrc 返回 null）
 * 时降级为纯链接文本（外泄面：markdown img 可指向任意 https: 外域=外传探测通道），
 * 不再输出 <img>。
 */
const markdownComponents: Components = {
  a: ({ href, children }) => {
    const safe = safeHref(href);
    if (safe == null) {
      return <span className="break-all">{children}</span>;
    }
    return <a href={safe}>{children}</a>;
  },
  img: ({ src, alt }) => {
    const safe = safeImgSrc(typeof src === 'string' ? src : undefined);
    if (safe == null) {
      // 外域/协议伪装 img → 降级纯链接文本（外泄通道闭合）
      return <span className="break-all">{typeof src === 'string' ? src : (alt ?? '')}</span>;
    }
    return <img src={safe} alt={alt ?? ''} />;
  },
};

/** F92：聊天消息 Markdown 渲染（助手消息） */
export function ChatMessageContent({ content }: { content: string }) {
  return (
    <div className="prose prose-sm dark:prose-invert max-w-none prose-p:my-1 prose-ul:my-1">
      <ReactMarkdown components={markdownComponents}>{content}</ReactMarkdown>
    </div>
  );
}
