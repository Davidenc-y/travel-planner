'use client';

import { useCallback, useEffect, useRef, useState } from 'react';

/**
 * CV-D6b：轮询 hook（usePolling(fetcher, intervalMs, {enabled, until})）。
 * 语义：visibilitychange 隐藏时暂停（可见恢复即补一轮）；until(data) 返回真即停；
 * 卸载清理定时器；连续失败 ≥3 次停并置 error（fail-soft 不抛）。
 */
export function usePolling<T>(
  fetcher: () => Promise<T>,
  intervalMs: number,
  opts?: { enabled?: boolean; until?: (data: T) => boolean }
) {
  const { enabled = true, until } = opts ?? {};
  const [data, setData] = useState<T | null>(null);
  const [error, setError] = useState<string | null>(null);

  const fetcherRef = useRef(fetcher);
  const untilRef = useRef(until);
  fetcherRef.current = fetcher;
  untilRef.current = until;

  const stoppedRef = useRef(false);
  const failRef = useRef(0);
  const inFlightRef = useRef(false); // CW-D5a：在途守卫（上一请求未返回不发新请求）

  const run = useCallback(async () => {
    if (stoppedRef.current) return;
    if (inFlightRef.current) return; // CW-D5a：在途守卫
    if (typeof document !== 'undefined' && document.hidden) return; // 隐藏暂停（下轮 interval 再试）
    inFlightRef.current = true;
    try {
      const d = await fetcherRef.current();
      if (stoppedRef.current) return;
      setData(d);
      setError(null);
      failRef.current = 0;
      if (untilRef.current?.(d)) {
        stoppedRef.current = true; // until 真=停
      }
    } catch (e) {
      failRef.current += 1;
      if (failRef.current >= 3) {
        stoppedRef.current = true;
        setError(e instanceof Error ? e.message : 'polling_failed');
      }
    } finally {
      inFlightRef.current = false;
    }
  }, []);

  useEffect(() => {
    if (!enabled) return;
    stoppedRef.current = false;
    let alive = true;
    run();
    const id = setInterval(() => {
      if (!alive) return;
      void run();
    }, intervalMs);
    const onVisibility = () => {
      if (!document.hidden) {
        void run(); // 可见恢复即补一轮
      }
    };
    document.addEventListener('visibilitychange', onVisibility);
    return () => {
      alive = false;
      clearInterval(id);
      document.removeEventListener('visibilitychange', onVisibility);
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [enabled, intervalMs]);

  return { data, error };
}
