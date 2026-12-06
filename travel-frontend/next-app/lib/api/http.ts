/**
 * 前端 API 集中管理模块（F87 重构）。
 *
 * 架构：单一 axios 客户端工厂（planning/knowledge 双 baseURL）+ 领域 API 对象
 * （auth/itinerary/chat/attraction）集中于此，页面禁止直接拼 URL；
 * 401 时单飞刷新 accessToken 并重放原请求。
 *
 * 端点边界（F87 明确）：
 *  - 前端只允许调用下列"用户面端点"；
 *  - ETL（/api/v1/etl/*）、RAG 调试（/api/v1/rag/*）、会话知识（/api/v1/memory/*）
 *    为后端集成与接口测试专用，前端【不】提供任何调用封装，页面也不得使用。
 */

import axios, { AxiosInstance, AxiosResponse, InternalAxiosRequestConfig } from 'axios';
import type { AuthResponse, R } from '@/types';
import { backoffDelay } from '@/lib/backoff';

export const PLANNING_BASE = process.env.NEXT_PUBLIC_API_PLANNING || 'http://localhost:8081';
export const KNOWLEDGE_BASE = process.env.NEXT_PUBLIC_API_KNOWLEDGE || 'http://localhost:8082';

// ==================== GET 在途去重（FE-P2） ====================
// 仅 GET 且"method+url+序列化 params"同键的并发请求共享同一在途 Promise；响应以浅拷贝
// 分发给各等待者。错误不缓存（键即释放）；非 GET 或携带自定义头（Authorization/Accept/
// Content-Type 之外）的请求不去重；在途键上限 32，LRU 淘汰。开关 NEXT_PUBLIC_HTTP_DEDUPE
// （默认开，置 'false' 关闭）。
//
// 响应对象不可变性约定：去重分发与共享均为浅拷贝（{...res}），data 载荷仍为同引用——
// 消费端不得就地修改响应对象或 data（如需变更请自行克隆），否则可能污染并发等待者。
const HTTP_DEDUPE_ENABLED = process.env.NEXT_PUBLIC_HTTP_DEDUPE !== 'false';
const DEDUPE_MAX_KEYS = 32;
const DEDUPE_HIT = '__dedupe_hit__';
const BENIGN_HEADER_KEYS = new Set(['authorization', 'accept', 'content-type']);

interface DedupeMeta {
  key: string;
  resolveShared: (res: AxiosResponse) => void;
  rejectShared: (err: unknown) => void;
}

/** params 确定性序列化（键排序），保证同参不同序生成同键 */
function stableParamsValue(params: unknown): string {
  if (params == null) return '';
  if (typeof URLSearchParams !== 'undefined' && params instanceof URLSearchParams) {
    return params.toString();
  }
  if (typeof params !== 'object') return String(params);
  return JSON.stringify(params, (_k, v) => {
    if (v && typeof v === 'object' && !Array.isArray(v)) {
      return Object.keys(v as Record<string, unknown>)
        .sort()
        .reduce<Record<string, unknown>>((acc, key) => {
          acc[key] = (v as Record<string, unknown>)[key];
          return acc;
        }, {});
    }
    return v;
  });
}

function dedupeKey(config: InternalAxiosRequestConfig): string {
  return `${(config.method || 'get').toUpperCase()} ${config.url || ''} ${stableParamsValue(config.params)}`;
}

function flattenHeaders(headers: unknown): Record<string, unknown> {
  if (!headers) return {};
  const h = headers as { toJSON?: () => Record<string, unknown> };
  return typeof h.toJSON === 'function' ? h.toJSON() : (headers as Record<string, unknown>);
}

/** 去重资格：仅 GET，且未携带白名单（Authorization/Accept/Content-Type）之外的自定义头 */
function isDedupeEligible(config: InternalAxiosRequestConfig): boolean {
  if ((config.method || '').toUpperCase() !== 'GET') return false;
  const flat = flattenHeaders(config.headers);
  return !Object.keys(flat).some((k) => !BENIGN_HEADER_KEYS.has(k.toLowerCase()));
}

// ==================== 认证辅助（F87） ====================

/** M5-1：显式登出期间抑制 401 自动跳登录——登出统一回首页，避免被在途 401 覆盖 */
// CK-E6：HttpOnly refresh cookie 通道模式标记（键定义于 http 层=auth→http 既有依赖方向，
// 禁 auth 反向 import 成环；auth.ts re-export 同键常量）
import { ACCESS_TOKEN_KEY, REFRESH_TOKEN_KEY, REFRESH_VIA_COOKIE_KEY } from '../storage-keys';

export { REFRESH_VIA_COOKIE_KEY }; // CX-D6a：单源转 storage-keys

function refreshViaCookieActive(): boolean {
  if (typeof window === 'undefined') return false;
  return localStorage.getItem(REFRESH_VIA_COOKIE_KEY) === 'true';
}

let suppressAuthRedirect = false;

export function setSuppressAuthRedirect(value: boolean): void {
  suppressAuthRedirect = value;
}

function clearAuth(): void {
  if (typeof window === 'undefined') return;
  setAccessTokenMemory(null); // CN-K6a：内存清态
  localStorage.removeItem(ACCESS_TOKEN_KEY); // CN-K6a：旧会话遗留清理
  localStorage.removeItem(REFRESH_TOKEN_KEY);
  localStorage.removeItem('userId');
  localStorage.removeItem('username');
  // F94：401 清凭据时同步清理 cookie（否则 middleware 仍放行，页面与守卫状态分裂）
  document.cookie = 'accessToken=; path=/; max-age=0; SameSite=Lax';
}

function redirectToLogin(): void {
  if (typeof window === 'undefined' || suppressAuthRedirect) return;
  if (window.location.pathname !== '/login') {
    window.location.href = '/login';
  }
}

// CN-K6a：accessToken 模块级内存单源（不再写 localStorage——XSS 窃取面闭合；
// cookie 双写保留=middleware 路由守卫读取面；刷新链 401 单飞照旧；
// 多标签语义披露：内存 token 每标签一份——跨标签登出经 logout-sentinel storage 广播收敛）
let accessTokenMemory: string | null = null;

/** 内存 token 写入口（http 层单源；auth-context 登录/挂载恢复/登出复用）。 */
export function setAccessTokenMemory(token: string | null): void {
  accessTokenMemory = token;
}

/** 内存 token 读取面（挂载恢复用）。 */
export function getAccessTokenMemory(): string | null {
  return accessTokenMemory;
}

let refreshPromise: Promise<string | null> | null = null;

/** CN-K6b：静默刷新出口——内存无 token 且 refresh 通道在场时由 auth-context 挂载流调用；
 *  复用既有 tryRefresh 单飞（cookie 通道=无 body withCredentials；失败=clearAuth 清态）。
 *  导出面=单测直连（静默两态锁）。 */
export async function silentRefresh(): Promise<string | null> {
  return tryRefresh();
}

/** 单飞刷新：并发 401 只触发一次 refresh；成功更新 localStorage 并返回新 token。
 *  CK-E6 双模式：refreshViaCookie 标记=无 body token（HttpOnly cookie 同站携带，
 *  withCredentials=true）+不持久化 refreshToken（cookie 轮换由后端 Set-Cookie 承载）；
 *  标记缺省=原 body token 面（flag-off 兼容）。 */
async function tryRefresh(): Promise<string | null> {
  if (typeof window === 'undefined') return null;
  const viaCookie = refreshViaCookieActive();
  const refreshToken = viaCookie ? 'cookie-channel' : localStorage.getItem(REFRESH_TOKEN_KEY);
  if (!refreshToken) return null;
  try {
    const res = await axios.post<R<AuthResponse>>(
      `${PLANNING_BASE}/api/v1/auth/refresh`,
      viaCookie ? {} : { refreshToken },
      { timeout: 15000, withCredentials: viaCookie || undefined },
    );
    const data = res.data.data;
    setAccessTokenMemory(data.accessToken); // CN-K6a：内存单源（localStorage 写退役）
    // CK-audit3（2026-11-04 浏览器实弹，CV-I1⑩ 合并被其推翻的 CK-E6 旧句）：后端刷新响应
    // =兼容面仍携带 body refreshToken（非"已抹空"），cookie 模式下同样禁持久化
    // （否则 XSS 目标复燃——登录面已抹空、刷新面回写=半实现）
    if (data.refreshToken && !viaCookie) {
      localStorage.setItem(REFRESH_TOKEN_KEY, data.refreshToken);
    }
    localStorage.setItem('userId', String(data.userId));
    localStorage.setItem('username', data.username);
    if (typeof document !== 'undefined') {
      document.cookie = `accessToken=${encodeURIComponent(data.accessToken)}; path=/; max-age=86400; SameSite=Lax`;
    }
    return data.accessToken;
  } catch {
    clearAuth();
    return null;
  }
}

export function createClient(baseURL: string): AxiosInstance {
  const client = axios.create({ baseURL, timeout: 120000 });

  // ---- FE-P2：GET 在途去重拦截器（先注册：响应链先于 401 处理器执行）。
  // 命中在途键的请求在请求链抛 sentinel，由响应错误拦截器回收并复用同一 Promise。
  const inflightGets = new Map<string, { promise: Promise<AxiosResponse> }>();
  const dedupeMetaByConfig = new WeakMap<InternalAxiosRequestConfig, DedupeMeta>();

  client.interceptors.request.use((config) => {
    if (!HTTP_DEDUPE_ENABLED || !isDedupeEligible(config)) return config;
    const key = dedupeKey(config);
    const existing = inflightGets.get(key);
    if (existing) {
      inflightGets.delete(key);
      inflightGets.set(key, existing); // LRU touch
      throw { [DEDUPE_HIT]: key };
    }
    let resolveShared!: (res: AxiosResponse) => void;
    let rejectShared!: (err: unknown) => void;
    const promise = new Promise<AxiosResponse>((resolve, reject) => {
      resolveShared = resolve;
      rejectShared = reject;
    });
    // 二次审批修复（2026-09-14）：单调用者错误路径下 rejectShared 会打到无消费者的
    // 共享 Promise（unhandled rejection 噪音）；挂一个 no-op catch 标记已处理，
    // 真实等待者仍各自经 promise 感知拒绝（附加 handler 不影响他人订阅）。
    promise.catch(() => {});
    if (inflightGets.size >= DEDUPE_MAX_KEYS) {
      const oldest = inflightGets.keys().next().value;
      if (oldest !== undefined) inflightGets.delete(oldest);
    }
    inflightGets.set(key, { promise });
    dedupeMetaByConfig.set(config, { key, resolveShared, rejectShared });
    return config;
  });

  client.interceptors.response.use(
    (res) => {
      const meta = dedupeMetaByConfig.get(res.config);
      if (!meta) return res;
      dedupeMetaByConfig.delete(res.config);
      inflightGets.delete(meta.key);
      meta.resolveShared({ ...res }); // 共享者独立浅拷贝（响应对象不可变性约定见文件头注释）
      return { ...res }; // 发起者亦为独立浅拷贝
    },
    (error) => {
      const hitKey = (error as Record<string, unknown> | null)?.[DEDUPE_HIT];
      if (typeof hitKey === 'string') {
        const entry = inflightGets.get(hitKey);
        return entry ? entry.promise : Promise.reject(error);
      }
      const errConfig = error?.config as InternalAxiosRequestConfig | undefined;
      const meta = errConfig ? dedupeMetaByConfig.get(errConfig) : undefined;
      if (meta && errConfig) {
        dedupeMetaByConfig.delete(errConfig);
        inflightGets.delete(meta.key);
        meta.rejectShared(error); // 错误穿透全部等待者；键即释放（错误不缓存）
      }
      return Promise.reject(error);
    }
  );

  client.interceptors.request.use((config) => {
    if (typeof window !== 'undefined') {
      const token = accessTokenMemory; // CN-K6a：内存单源读取
      if (token) {
        config.headers.Authorization = `Bearer ${token}`;
      }
      // M16-1：身份仅认 Bearer token（后端已移除 X-User-Id 显式回退）
    }
    return config;
  });
  client.interceptors.response.use(
    (res) => res,
    (error) => {
      const status = error.response?.status;
      const original = error.config as { _retried?: boolean } | undefined;
      // F87：401 先尝试单飞刷新，成功后重放原请求；刷新失败才清本地并跳登录
      if (status === 401 && original && !original._retried && typeof window !== 'undefined') {
        original._retried = true;
        refreshPromise = refreshPromise ?? tryRefresh();
        return refreshPromise.then((token) => {
          refreshPromise = null;
          if (token) {
            error.config.headers = {
              ...error.config.headers,
              Authorization: `Bearer ${token}`,
            };
            return client(error.config);
          }
          clearAuth();
          redirectToLogin();
          return Promise.reject(error);
        });
      }
      if (status === 401) {
        clearAuth();
        redirectToLogin();
      }
      return Promise.reject(error);
    }
  );

  client.interceptors.response.use(
    (res) => {
      // CW-D4：R 信封统一校验——code 存在且非成功码按失败处理（不再依赖 http-status-aligned；
      // 失败信封转 reject，response.data 保持原信封供 getErrorMessage 取 message）。
      // code=0 为既有测试夹具的旧成功约定（真实后端成功=200），一并放行（如实登记状态文件）。
      const body = res.data as { code?: unknown; message?: unknown } | undefined;
      if (body && body.code != null && typeof body.code === 'number'
          && body.code !== 200 && body.code !== 0) {
        // CW 审计修复：项目业务码为 5 位数（4xxxx=客户端/业务拒、5xxxx=服务端错），原 `body.code >= 500`
        // 将所有 4xxxx 业务码误判为 HTTP 500，触发下方 FE-C2 重试拦截器将 GET 失败放大 3 倍。
        const isServerErr = (body.code >= 500 && body.code < 600)
          || (body.code >= 50000 && body.code < 60000);
        return Promise.reject({
          response: {
            status: isServerErr ? 500 : (res.status >= 400 ? res.status : 400),
            data: { code: body.code, message: body.message },
          },
          config: res.config,
        });
      }
      return res;
    },
    (error) => Promise.reject(error) // 错误必须保持 rejected（返回值会被 axios 当 fulfilled）
  );

  // ---- FE-C2：5xx/网络错误指数退避重试（上限 2 次；401 单飞刷新既有语义优先且不走此环）。
  // 二次审批裁决（2026-09-14，FE-C2-fix）：自动重试收窄为 GET-only——非 GET（如 POST
  // /itineraries/generate 创建行程、POST /resume）在网络错误下重放存在重复提交风险；
  // 已知幂等的写操作未来可经请求级 header 'X-Retry-Idempotent: true' 显式 opt-in。
  client.interceptors.response.use(
    (res) => res,
    (error) => {
      const status = error?.response?.status;
      if (status === 401) return Promise.reject(error); // 交给上一环单飞刷新/清凭据
      if (error?.code === 'ERR_CANCELED' || isAbortError(error)) return Promise.reject(error);
      const cfg = error?.config as (InternalAxiosRequestConfig & { _netRetries?: number }) | undefined;
      if (!cfg) return Promise.reject(error);
      const method = (cfg.method || 'get').toLowerCase();
      const idempotentOptIn = cfg.headers?.['X-Retry-Idempotent'] === 'true';
      if (method !== 'get' && !idempotentOptIn) return Promise.reject(error);
      const retryable = status == null || status >= 500; // 网络错误（无响应）或 5xx
      if (!retryable) return Promise.reject(error);
      const retries = cfg._netRetries ?? 0;
      if (retries >= 2) return Promise.reject(error);
      cfg._netRetries = retries + 1;
      const delay = backoffDelay(retries); // 首次 0ms 立即，第二次 300±j
      return new Promise((resolve, reject) => {
        setTimeout(() => {
          client(cfg).then(resolve, reject);
        }, delay);
      });
    }
  );

  return client;
}

export const planningApi = createClient(PLANNING_BASE);
// CV-F6（op2）：knowledgeApi 实例退役（knowledge 全面内部化=前端零直连；
// attractions 面经 planningApi 代理）。KNOWLEDGE_BASE 常量保留（环境自检面引用）。

/**
 * 统一错误信息提取（F87）：优先后端 message，其次 axios 错误文本。
 * R2/S5：40301 限流统一为固定友好文案（后端 message 可能含内部细节）。
 * G-3：安全白名单——已知友好文案直接透传，未知 50000+ 统一兜底不暴露内部细节。
 * 页面 toast 一律使用本函数，避免重复拼装。
 */
export function getErrorMessage(err: unknown): string {
  const e = err as { response?: { data?: { message?: string; code?: number } }; message?: string } | undefined;
  if (e?.response?.data?.code === 40301) {
    return '操作过于频繁，请稍后再试';
  }
  // CW-D7：RBAC 权限拒绝（40313）——固定文案不回显权限码语义
  if (e?.response?.data?.code === 40313) {
    return '当前账号无权执行该操作';
  }
  // M8-9h：模型额度不足——明确提示用户切换模型或检查账户额度
  if (e?.response?.data?.code === 40303) {
    // 优先后端消息（已动态携带模型名），缺失时才用通用兜底
    return e?.response?.data?.message
      || '模型额度不足：当前模型不可用，请切换其他可用模型，或在 DashScope 控制台充值/关闭”仅免费额度”后重试';
  }
  // S-A4/A-5（P1-②）：模型不可用/无权限（403 无额度码）——与额度不足区分的独立文案
  // （CK-B3/B4：40302 语义唯一化后仅剩 MODEL_UNAVAILABLE）
  if (e?.response?.data?.code === 40302) {
    return e?.response?.data?.message || '该模型当前不可用，请切换模型';
  }
  // CK-B4：注入防线阻断（40308）——透传后端 message
  if (e?.response?.data?.code === 40308) {
    return e?.response?.data?.message || '输入包含不安全指令，请调整后重试';
  }
  // CA-4a：内容安全拦截（40305 毒性防线 deny）——透传后端 message
  if (e?.response?.data?.code === 40305) {
    return e?.response?.data?.message || '输入包含不安全内容，请调整后重试';
  }
  // CT-A3：会话/资源归属拒绝（40306）——透传后端 message（不做登录跳转：
  // 会话拒绝在本系统语义=资源归属拒绝而非登录态失效）
  if (e?.response?.data?.code === 40306) {
    return e?.response?.data?.message || '无权访问该资源';
  }
  // CT-A3：管理功能访问拒绝（40307）——透传后端 message
  if (e?.response?.data?.code === 40307) {
    return e?.response?.data?.message || '无权访问管理功能';
  }
  // CV-B4（op2）：管理编辑乐观并发冲突（40908）——toast 后端 message（提示刷新重试）
  if (e?.response?.data?.code === 40908) {
    return e?.response?.data?.message || '数据已被他人修改，请刷新后重试';
  }
  // CV-D2：账号禁用/令牌版本不符（40310）——清登录态跳登录（旧令牌按版本失效面）
  if (e?.response?.data?.code === 40310) {
    clearAuth();
    redirectToLogin();
    return e?.response?.data?.message || '账号已被禁用或密码已重置，请重新登录';
  }
  // CV-D3：管理用户守卫（40311 最后管理员 409 / 40312 自操作 403）——透传后端 message
  if (e?.response?.data?.code === 40311) {
    return e?.response?.data?.message || '不能移除或禁用最后一个活跃管理员';
  }
  if (e?.response?.data?.code === 40312) {
    return e?.response?.data?.message || '不能对自己执行该操作';
  }
  const msg = e?.response?.data?.message || e?.message || '';
  const code = e?.response?.data?.code;
  // G-3：已知友好文案白名单（正则匹配前缀，覆盖后端各业务异常消息）
  const KNOWN_SAFE = [
    /^提示内容为空或超长/, /^查询内容/, /^会话不存在/, /^无权访问/,
    /^请求过于频繁/, /^登录已过期/, /^消息过长/, /^消息内容为空/,
    /^模型不存在/, /^模型额度不足/, /^该模型当前不可用/, /^行程/, /^用户名/, /^邮箱/,
    /^知识库无相关/, /^非法控制字符/, /^暂停/, /^无权/,
  ];
  if (msg && KNOWN_SAFE.some((re) => re.test(msg))) {
    return msg;
  }
  // G-3：50000+（系统异常）或空消息统一兜底——不暴露后端内部细节
  if (!msg || (code !== undefined && code >= 50000)) {
    return '系统繁忙，请稍后重试';
  }
  return msg; // 4xxxx 业务码保留原文（业务语义）
}

/** R4：从未知错误中安全提取 HTTP/业务错误码（兼容 axios 双形态：HTTP 对齐 / 业务码双轨） */
export function httpErrorCode(err: unknown): number | undefined {
  const e = err as { response?: { data?: { code?: number } }; code?: number } | undefined;
  return e?.response?.data?.code ?? e?.code;
}

/** R4：请求是否被主动中止（AbortController） */
export function isAbortError(err: unknown): boolean {
  return (err as { name?: string } | null)?.name === 'AbortError';
}
