'use client';

import { useCallback, useEffect, useRef, useState } from 'react';

type StorageLike = Pick<Storage, 'getItem' | 'setItem' | 'removeItem'>;

type Options<T> = {
  /** 反序列化（默认 JSON.parse；原实现存裸串的键传恒等保形） */
  parse?: (raw: string) => T;
  /** 序列化（默认 JSON.stringify；原实现存裸串的键传恒等保形——键值形态判例） */
  stringify?: (value: T) => string;
  storage?: StorageLike;
  onWriteError?: 'silent' | 'throw';
  /** render 期同步回读（惰性初始化形态；仅客户端组件可用，SSR 回 initial） */
  lazy?: boolean;
};

/**
 * CX-D6b：通用持久化状态——挂载回读 + 写时持久化 + 损坏/配额异常静默
 * （错误语义以选项保真）。SSR 安全：任何 storage 访问都在 effect 内或
 * `typeof window !== 'undefined'` 守卫后。
 */
export function useStorageStore<T>(key: string, initial: T, options: Options<T> = {}) {
  const parse = options.parse ?? ((raw: string) => JSON.parse(raw) as T);
  const stringify = options.stringify ?? ((value: T) => JSON.stringify(value));
  const [state, setState] = useState<T>(() => {
    if (!options.lazy || typeof window === 'undefined') return initial;
    try {
      // 审计补做：lazy 路径同样尊重 options.storage（原先写死 window.localStorage）
      const st0: StorageLike | null = options.storage ?? window.localStorage;
      const raw = st0 ? st0.getItem(key) : null;
      return raw != null ? parse(raw) : initial;
    } catch {
      return initial; // 损坏/不可用静默回落初值
    }
  });
  const hydrated = useRef(false);
  const storageRef = useRef<StorageLike | null | undefined>(undefined);
  const getStorage = (): StorageLike | null => {
    if (typeof window === 'undefined') return null; // SSR：无存储
    if (storageRef.current === undefined) storageRef.current = options.storage ?? window.localStorage;
    return storageRef.current;
  };
  useEffect(() => {
    // 挂载后回读（仅客户端；lazy=render 期已回读，不重复）
    if (hydrated.current || options.lazy) return;
    hydrated.current = true;
    const st = getStorage();
    if (!st) return;
    try { const raw = st.getItem(key); if (raw != null) setState(parse(raw)); } catch { /* 损坏静默丢弃 */ }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [key]);
  // 最新值镜像：函数式更新在 updater 外求值——updater 必须是纯函数（React 可能在渲染期重放），
  // 写盘与 throw 不能放在里面（审计补做；原先 'throw' 模式的异常会从渲染期抛出而非 set 调用点）
  const stateRef = useRef(state);
  stateRef.current = state;
  const set = useCallback((next: T | ((prev: T) => T)) => {
    const value = typeof next === 'function' ? (next as (p: T) => T)(stateRef.current) : next;
    const st = getStorage();
    if (st) {
      try { st.setItem(key, stringify(value)); }
      catch { if (options.onWriteError === 'throw') throw new Error('storage_write_failed'); }
    }
    stateRef.current = value;
    setState(value);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [key]);
  // CX-D6b：显式移除（状态回初值+同步删键）——"清除偏好不落空串残留"语义
  //（set 的 updater 延迟执行，select('') 场景 removeItem 会先于空串写执行而失序）
  const remove = useCallback(() => {
    setState(initial);
    const st = getStorage();
    if (st) {
      try { st.removeItem(key); }
      catch { if (options.onWriteError === 'throw') throw new Error('storage_write_failed'); }
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [key]);
  return [state, set, remove] as const;
}
