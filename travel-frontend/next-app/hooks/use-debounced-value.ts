'use client';

import { useEffect, useState } from 'react';

/** CX-D2：输入防抖小 hook——value 连续变化时，仅在静默 delayMs 后透出最新值。
 *  用于管理页关键字筛选（输入即时回显、查询按防抖值发起，筛选语义不变）。 */
export function useDebouncedValue<T>(value: T, delayMs: number): T {
  const [debounced, setDebounced] = useState(value);
  useEffect(() => {
    const timer = setTimeout(() => setDebounced(value), delayMs);
    return () => clearTimeout(timer);
  }, [value, delayMs]);
  return debounced;
}
