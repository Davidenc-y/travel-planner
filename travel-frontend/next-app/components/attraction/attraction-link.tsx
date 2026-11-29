'use client';
// CR-A5：回答内景点链接（hover 弹窗懒取+点击跳转；href=/attractions?focus=enc 由后端 CR-A4 标注器构造=安全面闭环）。
// 修订③：显示名以 href 的 focus 参数解码为单源（markdown children 仅兜底）；
// 修订⑥：解码统一走 URLSearchParams（后端 URLEncoder 的 '+' 与 %20 双兼容）。
import { useRouter } from 'next/navigation';
import { useCallback, useRef, useState } from 'react';
import { attractionApi } from '@/lib/api/attraction'; // CR-A4b lookup 封装（实名适配：house 对象方法形制，非方案骨架的具名函数）
import { SmartImage } from '@/components/ui/smart-image'; // 核验实名：具名导出（方案 default import 形笔误）

interface PopoverData {
  name: string;
  imageUrl?: string;
  city?: string;
  type?: string;
  rating?: number;
  snippet?: string;
}

/** 模块级 hover 缓存（键=景点名；null=查无/失败负缓存防抖） */
const CACHE = new Map<string, PopoverData | null>();

export default function AttractionLink({ name: nameProp, href }: { name: string; href: string }) {
  const router = useRouter();
  const focusName = (() => {
    try {
      return new URLSearchParams(href.split('?')[1] || '').get('focus') || '';
    } catch {
      return '';
    }
  })();
  const name = focusName || nameProp || '';

  const [open, setOpen] = useState(false);
  const [data, setData] = useState<PopoverData | null>(null);
  const [loading, setLoading] = useState(false);
  const [flip, setFlip] = useState(false);
  const timerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const linkRef = useRef<HTMLAnchorElement | null>(null);

  const onEnter = useCallback(() => {
    if (timerRef.current) {
      clearTimeout(timerRef.current);
    }
    timerRef.current = setTimeout(async () => {
      // 修订④：右侧视口空间不足时翻转到链接左侧显示（240px 卡+16px 间距余量）
      setFlip(false);
      if (linkRef.current && linkRef.current.getBoundingClientRect().right + 248 > window.innerWidth) {
        setFlip(true);
      }
      setOpen(true);
      if (CACHE.has(name)) {
        setData(CACHE.get(name) ?? null);
        return;
      }
      setLoading(true);
      try {
        const resp = await attractionApi.lookup({ name, limit: 3 });
        // audit3（CR 审计段实弹抓修，E-168 同族第 10 例）：axios 无解包拦截器——resp.data=R 信封、
        // 真列表在 resp.data.data（A6 页 :231 同款惯例）；原 `resp.data ?? []` 使 list=对象→
        // find 抛 TypeError→catch 负缓存→"暂无详情"。vitest mock 形态 {data:[...]} 掩盖了信封双层结构。
        const list = resp.data?.data ?? [];
        // name 全等或 startsWith 最优项（首项=后端 CR-A4b 全等优先排序保证）
        const best = list.find((item) => item.name === name) ?? null; // CV-F8（op2）：无同名项回落 list[0] 退役（防错链）
        const popover: PopoverData | null = best
          ? {
              name: best.name,
              imageUrl: best.imageUrl,
              city: best.city,
              type: best.type,
              rating: best.rating,
              snippet: best.description,
            }
          : null;
        CACHE.set(name, popover);
        setData(popover);
      } catch {
        CACHE.set(name, null);
        setData(null);
      } finally {
        setLoading(false);
      }
    }, 150); // 150ms 防抖
  }, [name]);

  const onLeave = useCallback(() => {
    if (timerRef.current) {
      clearTimeout(timerRef.current);
      timerRef.current = null;
    }
    setOpen(false);
  }, []);

  return (
    <span className="relative inline-block" onMouseLeave={onLeave}>
      <a
        ref={linkRef}
        href={href}
        className="rounded-sm text-brand-600 underline decoration-dotted underline-offset-2 hover:text-brand-500 focus-ring"
        onMouseEnter={onEnter}
        onClick={(e) => {
          e.preventDefault();
          router.push(href);
        }}
      >
        {name || nameProp}
      </a>
      {open && (
        <div
          className={`pointer-events-auto absolute top-0 z-50 w-60 rounded-lg border border-line bg-surface p-2 shadow-lg ${
            flip ? 'right-full' : 'left-full'
          }`}
        >
          {loading ? (
            <p className="text-xs text-ink-faint">加载中…</p>
          ) : data ? (
            <>
              {data.imageUrl && (
                <SmartImage
                  src={data.imageUrl}
                  alt={data.name}
                  className="h-[120px] w-full rounded"
                  imgClassName="object-cover"
                />
              )}
              <p className="mt-1 text-sm font-medium text-ink-primary">{data.name}</p>
              <p className="mt-0.5 flex items-center gap-1 text-xs text-ink-faint">
                {data.city && (
                  <span className="rounded bg-brand-50 px-1 py-0.5 text-[10px] text-brand-700">{data.city}</span>
                )}
                {data.type && (
                  <span className="rounded bg-line px-1 py-0.5 text-[10px] text-ink-secondary">{data.type}</span>
                )}
                {typeof data.rating === 'number' && <span>⭐ {data.rating.toFixed(1)}</span>}
              </p>
              {data.snippet && <p className="mt-1 line-clamp-2 text-xs text-ink-secondary">{data.snippet}</p>}
            </>
          ) : (
            <p className="text-xs text-ink-faint">暂无详情</p>
          )}
        </div>
      )}
    </span>
  );
}
