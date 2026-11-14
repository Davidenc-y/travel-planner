import axios from 'axios';
import type { R } from '@/types';
import { planningApi, REFRESH_VIA_COOKIE_KEY } from './http';

// ==================== CK-E6：HttpOnly refresh cookie 通道（响应驱动模式标记） ====================
/** 模式标记键：refreshViaCookie=true=后端已下发 HttpOnly cookie，前端不持久化 refreshToken、
 *  刷新请求不带 body token（axios withCredentials 同站携带 cookie）。零构建期开关=响应驱动。 */
export { REFRESH_VIA_COOKIE_KEY }; // CK-E6：键常量单源于 http 层（re-export 保持既有导入面）

export function refreshViaCookieActive(): boolean {
  if (typeof window === 'undefined') return false;
  return localStorage.getItem(REFRESH_VIA_COOKIE_KEY) === 'true';
}

export function clearRefreshViaCookie(): void {
  if (typeof window === 'undefined') return;
  localStorage.removeItem(REFRESH_VIA_COOKIE_KEY);
}

/** 登录/刷新响应统一处理（CK-E6）：refreshViaCookie=true → 置模式标记+axios 携带凭据+
 *  抹掉 body refreshToken（调用方持久化面零改动=空串守卫跳过）。 */
export function applyAuthResponseMode<T extends { refreshViaCookie?: boolean; refreshToken?: string }>(data?: T): T | undefined {
  if (typeof window !== 'undefined' && data && data.refreshViaCookie === true) {
    localStorage.setItem(REFRESH_VIA_COOKIE_KEY, 'true');
    axios.defaults.withCredentials = true;
    data.refreshToken = '';
  }
  return data;
}

// ==================== Auth ====================
export const authApi = {
  login: async (username: string, password: string) => {
    // CK-audit3（2026-11-04 浏览器实弹）：跨源(3000→8081) Set-Cookie 需请求级 withCredentials——
    // login 响应才是 HttpOnly cookie 的下发点（tryRefresh 补带为时已晚）；flag-off 时无 cookie 面无害
    const res = await planningApi.post<R<{ accessToken: string; refreshToken: string; userId: number; username: string; refreshViaCookie?: boolean }>>('/api/v1/auth/login', { username, password }, { withCredentials: true });
    applyAuthResponseMode(res?.data?.data as { refreshViaCookie?: boolean; refreshToken?: string } | undefined);
    return res;
  },
  register: async (username: string, password: string, email?: string) => {
    const res = await planningApi.post<R<{ accessToken: string; refreshToken: string; userId: number; username: string; refreshViaCookie?: boolean }>>('/api/v1/auth/register', { username, password, email });
    applyAuthResponseMode(res?.data?.data as { refreshViaCookie?: boolean; refreshToken?: string } | undefined);
    return res;
  },
  /** F87：退出登录——通知后端注销 Redis refreshToken（best-effort，失败仅清本地） */
  logout: () => planningApi.post<R<void>>('/api/v1/auth/logout', undefined, { withCredentials: true }), // CK-audit3：Max-Age=0 清 cookie 需请求带 credentials
};
