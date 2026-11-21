'use client';

import ReactMarkdown, { type Components } from 'react-markdown';
import { safeHref } from '@/lib/safeHref';
import { safeImgSrc } from '@/lib/safeImgSrc';
import AttractionLink from '@/components/attraction/attraction-link'; // CR-A5：内部景点链接（hover 弹窗）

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
    // CR-A5：内部景点链接拦截（最前）——href=/attractions 前缀=后端 CR-A4 标注器构造
    // （安全面闭环：内部路径不经 safeHref 外链白名单）；StreamingBubble 复用本组件
    // =单点拦截同时覆盖历史态与流式态（修订②核验实证，无第二 ReactMarkdown 实例化面）。
    if (typeof href === 'string' && href.startsWith('/attractions')) {
      return <AttractionLink name={children?.toString() || ''} href={href} />;
    }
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
