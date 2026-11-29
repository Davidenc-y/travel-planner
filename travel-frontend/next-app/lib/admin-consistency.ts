// CV 审计修复（浏览器实弹）：可靠性看板"三端对账"读数的格式化。
// CV-B5 起后端 consistencyCheck 是对账对象（{mysql,es,milvus,missingInEs,missingInMilvus,
// orphanInEs,orphanInMilvus,esError?,milvusError?}；knowledge 不可用时 {error}），而看板卡片
// 仍按字符串直接渲染=React "Objects are not valid as a React child"，数据一到整页跌入错误边界。

export interface ConsistencyCheckInfo {
  mysql?: number;
  es?: number;
  milvus?: number;
  /** 各封顶 200 条 */
  missingInEs?: unknown[];
  missingInMilvus?: unknown[];
  orphanInEs?: unknown[];
  orphanInMilvus?: unknown[];
  esError?: string | null;
  milvusError?: string | null;
  /** 代理层降级形态：knowledge 不可用/客户端缺席 */
  error?: string;
}

/** 早期形态（字符串）与现形态（对象）兼容。 */
export function consistencyText(
  v: string | ConsistencyCheckInfo | null | undefined
): string {
  if (v == null) return '—';
  if (typeof v === 'string') return v;
  if (typeof v.error === 'string') return `失败（${v.error}）`;
  const n = (x: unknown): string | number => {
    if (Array.isArray(x)) return x.length >= 200 ? `${x.length}+` : x.length;
    return typeof x === 'number' ? x : '—';
  };
  const storeErrors = [v.esError, v.milvusError].filter((e): e is string => typeof e === 'string' && e.length > 0);
  return (
    `mysql=${n(v.mysql)} / es=${n(v.es)} / milvus=${n(v.milvus)}` +
    `；ES 缺失 ${n(v.missingInEs)}、Milvus 缺失 ${n(v.missingInMilvus)}` +
    `、孤儿 ES ${n(v.orphanInEs)}/Milvus ${n(v.orphanInMilvus)}` +
    (storeErrors.length ? `；存储异常 ${storeErrors.length}` : '')
  );
}
