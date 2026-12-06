/**
 * CX-D6a：storage 键常量单源——所有 localStorage/sessionStorage 键在此声明，
 * 使用点一律引本模块（键值逐字不变，只换引用；使用点禁再写字面量）。
 */

// ===== 鉴权（原 storage-hygiene.ts 定义，本文件为单源，原处 re-export 兼容） =====
export const ACCESS_TOKEN_KEY = 'accessToken';
export const REFRESH_TOKEN_KEY = 'refreshToken';
/** CN-K6a：跨标签登出广播哨兵键（logout 写入后立即清除=storage 事件瞬时面）。 */
export const LOGOUT_SENTINEL_KEY = 'logout-sentinel';
/** CK-E6：cookie 通道模式标记（原 lib/api/http.ts 定义，原处 re-export 兼容）。 */
export const REFRESH_VIA_COOKIE_KEY = 'refreshViaCookie';

// ===== 偏好/会话 =====
export const MODEL_PREF_KEY = 'travel.model';
export const SESSION_PINNED_KEY = 'travel.chat.pinned';
export const SESSION_PREFS_KEY = 'travel.chat.prefs';
/** 流式 Markdown 渲染偏好（原 lib/constants.ts 定义，原处 re-export 兼容）。 */
export const STREAM_MARKDOWN_PREF_KEY = 'travel.chat.stream-markdown';
export const ACTIVE_SESSION_KEY = 'travel.chat.activeSession';
export const LAST_SENT_MODEL_KEY = 'travel.chat.lastSentModel';
export const LAST_SENT_ANCHOR_KEY = 'travel.chat.lastSentAnchor';

// ===== 管理任务 =====
export const ADMIN_TASKS_KEY = 'admin:tasks:v1';
