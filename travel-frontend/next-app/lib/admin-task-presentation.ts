// CW-D4：任务中心 presentation 层（标签映射 + 用户文案 + 技术细节脱敏；纯函数零依赖）。

export const STATUS_LABEL: Record<string, string> = {
  PENDING: '排队中',
  RUNNING: '执行中',
  SUCCESS: '已完成',
  PARTIAL: '部分成功',
  FAILED: '失败',
};

export const STAGE_LABEL: Record<string, string> = {
  QUEUED: '已入队',
  REINDEXING: '写入索引',
  DONE: '完成',
};

/** 键=TaskErrorCode.code，值=中文；与后端 userMessage 同口径（后端在场时优先用后端值）。 */
export const TASK_ERROR_TEXT: Record<string, string> = {
  ETL_TARGET_MISSING: '景点已不存在，任务已跳过',
  ETL_STORE_UNAVAILABLE: '搜索引擎或向量库暂不可用，请稍后重试',
  ETL_EMBED_TIMEOUT: '向量化超时，请稍后重试',
  ETL_RETRIES_EXCEEDED: '多次重试仍失败，已停止，请人工处理',
  ETL_UNKNOWN: '索引重建失败',
};

export function statusLabel(s?: string): string {
  return (s && STATUS_LABEL[s]) || '未知状态';
}

export function stageLabel(s?: string): string {
  return (s && STAGE_LABEL[s]) || '';
}

export function errorMessage(code?: string, userMessage?: string): string {
  return userMessage || (code && TASK_ERROR_TEXT[code]) || '处理失败，请稍后重试';
}

const IPV4_RE = /\b\d{1,3}(?:\.\d{1,3}){3}\b/g;
const HOST_PORT_RE = /\b[a-z0-9-]+(?:\.[a-z0-9-]+)*(?::\d{1,5})\b/gi;
const ABS_PATH_RE = /(?:[A-Za-z]:\\|\/)(?:[\w.-]+\/)+[\w.-]*/g;
const PKG_RE = /\b(?:com|org|io|java|net)\.[a-z]+(?:\.[a-z0-9]+)+\b/gi;
const SQL_RE = /\b(?:select|insert|update|delete|from|where|join)\b[^;]{0,80}/gi;

/** 技术细节脱敏：去 IPv4、host:port、绝对路径、包名、SQL 关键字片段；截 500 字；空→'无'。 */
export function sanitizeDetail(t?: string | null): string {
  if (!t || !t.trim()) return '无';
  let s = t;
  s = s.replace(ABS_PATH_RE, '<path>');
  s = s.replace(HOST_PORT_RE, '<host>');
  s = s.replace(IPV4_RE, '<ip>');
  s = s.replace(PKG_RE, '<cls>');
  s = s.replace(SQL_RE, '<sql>');
  s = s.slice(0, 500);
  return s;
}
