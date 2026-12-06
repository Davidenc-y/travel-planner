'use client';

import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, ReactNode } from 'react';
import { useRouter } from 'next/navigation';
import { authApi, setSuppressAuthRedirect } from './api';
import { setAccessTokenMemory, getAccessTokenMemory, silentRefresh } from './api/http';
import { userApi } from './api';
import { toast } from 'sonner';
import { isTokenExpired } from './token';
import { sweepExpired, watchLogout } from './storage-hygiene';
import { ACCESS_TOKEN_KEY, REFRESH_TOKEN_KEY, LOGOUT_SENTINEL_KEY } from './storage-keys';

// F91：cookie 与 localStorage 双写，供 middleware.ts 路由守卫读取
function setAuthCookie(token: string) {
  document.cookie = `accessToken=${encodeURIComponent(token)}; path=/; max-age=86400; SameSite=Lax`;
}

function clearAuthCookie() {
  document.cookie = 'accessToken=; path=/; max-age=0; SameSite=Lax';
}

function clearLocalAuth() {
  localStorage.removeItem(ACCESS_TOKEN_KEY);
  localStorage.removeItem(REFRESH_TOKEN_KEY);
  localStorage.removeItem('userId');
  localStorage.removeItem('username');
  // CK-E6：登出清 cookie 通道模式标记（HttpOnly cookie 本体由后端 Set-Cookie Max-Age=0 清除）
  localStorage.removeItem('refreshViaCookie');
}

interface AuthContextType {
  userId: number | null;
  username: string | null;
  avatar: string | null;
  isAdmin: boolean;
  /** CV 审计修复：登录态下 /users/me 首次返回前为 false（isAdmin 初值 false=角色未知）——
   *  依赖 isAdmin 的守卫须先等它，否则硬刷新直达管理页会把管理员误判为非管理员弹回首页 */
  roleLoaded: boolean;
  /** CW-D7：权限码列表（/users/me permissions；缺省 []——rbac 关时回退 isAdmin） */
  permissions: string[];
  token: string | null;
  isAuthenticated: boolean;
  /** BX-1f（F-6）：token 恢复进行中标记——恢复完成前页面守卫不得判定（整页直达首帧误判回落修复） */
  authLoading: boolean;
  /** PE-02（F-23）：挂载标记——Provider 不再拦截渲染，消费方用它渲染中性占位 */
  mounted: boolean;
  login: (token: string, refreshToken: string, userId: number, username: string) => void;
  refreshUser: () => Promise<void>;
  logout: () => void;
}

const AuthContext = createContext<AuthContextType | undefined>(undefined);

export function AuthProvider({ children }: { children: ReactNode }) {
  const [userId, setUserId] = useState<number | null>(null);
  const [username, setUsername] = useState<string | null>(null);
  const [avatar, setAvatar] = useState<string | null>(null);
  const [isAdmin, setIsAdmin] = useState(false);
  const [permissions, setPermissions] = useState<string[]>([]);
  const [roleLoaded, setRoleLoaded] = useState(false);
  const [token, setToken] = useState<string | null>(null);
  const [mounted, setMounted] = useState(false);
  // BX-1f（F-6）：初始 true=恢复未完成；恢复 effect 末尾（含无 token/过期分支）置 false
  const [authLoading, setAuthLoading] = useState(true);
  const router = useRouter();

  // HF-1（2026-11-17 用户实报"登录后偶发停留登录页/登录↔首页来回跳"）：
  // React 挂载 effect 按子→父顺序执行——整页加载时页面子组件的数据请求 effect 先于
  // 本 Provider 的恢复 effect，首批请求携带空 Authorization → 401 → 单飞刷新竞态
  // （偶发刷新失败=clearAuth 清 cookie+跳登录 ↔ 挂载恢复回跳=来回跳；败即停留登录页）。
  // 修复=渲染体同步引导：父组件函数体先于子组件渲染执行，此处一次性把 cookie 中的
  // 有效 token 直写 http 层内存单源——子组件首批 effect 发请求时拦截器必然读到 token。
  // 不调用 setState（无重渲染/无水合不匹配）；完整状态恢复仍由下方挂载 effect 承担。
  const bootstrappedRef = useRef(false);
  if (typeof window !== 'undefined' && !bootstrappedRef.current) {
    bootstrappedRef.current = true;
    try {
      const m = document.cookie.match(/(?:^|; )accessToken=([^;]*)/);
      const saved = m ? decodeURIComponent(m[1]) : null;
      if (saved && !isTokenExpired(saved)) {
        setAccessTokenMemory(saved);
      }
    } catch {
      // cookie 读取异常（decode 失败等）交由挂载 effect 兜底
    }
  }

  useEffect(() => {
    setMounted(true);
    // FE-S2：启动过期清扫——access 过期且 refresh 在场 → 仅移除 access（并清过期 cookie），
    // 保留 refresh 走既有 401 单飞刷新流；无 refresh 时不动，沿用下方 F95 全清口径。
    if (sweepExpired() === 'swept') {
      clearAuthCookie();
    }
    // CN-K6a：挂载恢复=cookie 读取面（内存 token 刷新即失，cookie 双写承载恢复+middleware
    // 守卫双职责）；旧会话遗留 localStorage accessToken/refreshToken 同步清理（K6a 清理面）
    const m = document.cookie.match(/(?:^|; )accessToken=([^;]*)/);
    // CP-D3⑤：cookie 值可能含非法百分号转义（旧会话残留/手工篡改）——decode 失败回退原值（不抛）
    let savedToken = getAccessTokenMemory();
    if (m) {
      try {
        savedToken = decodeURIComponent(m[1]);
      } catch {
        savedToken = m[1];
      }
    }
    const savedUserId = localStorage.getItem('userId');
    const savedUsername = localStorage.getItem('username');
    localStorage.removeItem(ACCESS_TOKEN_KEY); // CN-K6a：旧会话遗留清理（降级面 cookie 缺时=未登录）
    localStorage.removeItem(REFRESH_TOKEN_KEY); // CN-K6a：legacy refreshToken 存储退役清理
    if (!savedToken && typeof window !== 'undefined' && localStorage.getItem('refreshViaCookie') === 'true') {
      // CN-K6b：静默刷新——内存/cookie 均无 access 且 refresh cookie 通道在场（CK-E6 标记）
      // →复用 tryRefresh 单飞静默拉新（成功=cookie 同步+userId/username 落盘恢复登录态；
      // 失败=clearAuth 清态，未认证面交页面守卫；authLoading 期间页面守卫不判定）
      silentRefresh()
        .then((tok) => {
          if (tok) {
            setToken(tok);
            const uid = localStorage.getItem('userId');
            const uname = localStorage.getItem('username');
            if (uid) setUserId(Number(uid));
            if (uname) setUsername(uname);
            applyMe();
          }
        })
        .catch(() => {})
        .finally(() => setAuthLoading(false));
      return; // 静默分支独立收尾 authLoading（不走下方同步收尾）
    }
    if (savedToken && savedUserId) {
      // F95：进入任意页面先校验 accessToken 是否过期；过期则清理并回首页未登录态
      if (isTokenExpired(savedToken)) {
        clearLocalAuth();
        clearAuthCookie();
        // CV-direct（遗留 #60）：直达 /login、/register 时的过期清理静默——不弹过期提示、不重定向
        const onAuthPage = window.location.pathname === '/login' || window.location.pathname === '/register';
        if (!onAuthPage) {
        toast.error('登录已过期，请重新登录');
        if (window.location.pathname !== '/') {
          router.replace('/');
        }
        }
      } else {
        setToken(savedToken);
        setUserId(Number(savedUserId));
        setUsername(savedUsername);
        // F121：登录态下异步拉取用户资料（含头像），失败静默（保持首字占位）
        applyMe();
        // F93：老会话（cookie 双写前登录）只有 localStorage，无 accessToken cookie，
        // middleware 读不到 cookie 会把 /itinerary 等 307 到登录页；挂载时同步补写 cookie。
        setAuthCookie(savedToken);
      }
    }
    // BX-1f（F-6）：恢复流程收尾（含无 token 与过期清理分支）——此后页面守卫方可判定
    setAuthLoading(false);
  }, []);

  // FE-S2：跨标签登出广播——其他标签页移除 refreshToken 时，复用既有登出清理函数收敛本标签
  useEffect(() => {
    return watchLogout(() => logout());
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  // CX-D1（审计补做）：三函数 useCallback 化——原为普通箭头函数，下方 useMemo 的依赖每次渲染都是新引用，
  // Provider value 每渲染必变；它们只依赖稳定的 setter 与模块函数，空依赖成立。
  const login = useCallback((token: string, refreshToken: string, userId: number, username: string) => {
    setAccessTokenMemory(token); // CN-K6a：内存单源（localStorage accessToken 写退役——XSS 窃取面闭合）
    // CK-E6：cookie 通道（applyAuthResponseMode 抹空 refreshToken）→跳过持久化（HttpOnly 承载）；
    // HF-1：cookie 通道下后端以字面 "via-cookie" 占位——truthy 守卫会把它当真 refreshToken
    // 写入 localStorage（垃圾值：refreshViaCookie 标记一旦丢失即误导 body 通道刷新面），加排除。
    if (refreshToken && refreshToken !== 'via-cookie') {
      localStorage.setItem(REFRESH_TOKEN_KEY, refreshToken);
    }
    localStorage.setItem('userId', String(userId));
    localStorage.setItem('username', username);
    setAuthCookie(token);
    setToken(token);
    setUserId(userId);
      setUsername(username);
      setIsAdmin(false);
      setRoleLoaded(false);
      setAvatar(null);
      applyMe();
    }, []);

  // RK-18/E-11：三处 userApi.me() 收敛单源（mount/login/refreshUser 共用；
  // refreshUser 收敛后 setIsAdmin 随之刷新——原仅 avatar/username，属收敛一致化 R31）
  const applyMe = useCallback(async () => {
    try {
      const res = await userApi.me();
      const d = res.data.data;
      if (d) {
        setAvatar(d.avatar || null);
        if (d.username) setUsername(d.username);
        setIsAdmin(!!d.admin);
        // CW-D7：权限码随 me 下发（后端缺键=保持 []）
        setPermissions(Array.isArray(d.permissions) ? d.permissions : []);
      }
    } catch {
      // 静默：刷新失败保持现状
    } finally {
      // 成功/失败都置真：守卫据此判定（失败时 isAdmin 保持现状），不永久停在骨架
      setRoleLoaded(true);
    }
  }, []);

  const refreshUser = useCallback(async () => {
    await applyMe();
  }, [applyMe]);

  const logout = useCallback(() => {
    // M5-1：登出期间抑制 401 拦截器跳登录，避免登出请求/在途请求的 401 覆盖首页跳转
    setSuppressAuthRedirect(true);
    // F87：通知后端注销 Redis refreshToken（best-effort，失败仅清本地）
    if (typeof window !== 'undefined' && getAccessTokenMemory()) { // CN-K6a：内存单源门
      authApi.logout()
        .catch(() => {})
        .finally(() => setSuppressAuthRedirect(false));
    }
    clearLocalAuth();
    clearAuthCookie();
    // CN-K6a：跨标签登出广播（盲审补）——sentinel 键 storage 事件=各标签 watchLogout 收敛
    // 内存态（refreshToken 键在 cookie 通道本就不写=旧广播面失效）；登出后立即清 sentinel
    // 防下次 storage 事件误触发
    localStorage.setItem(LOGOUT_SENTINEL_KEY, String(Date.now()));
    localStorage.removeItem(LOGOUT_SENTINEL_KEY);
    setAccessTokenMemory(null);
    setToken(null);
    setUserId(null);
    setUsername(null);
    setAvatar(null);
    setIsAdmin(false);
    setPermissions([]);
    setRoleLoaded(false);
    // M5-1：主动登出整页跳转默认首页，避免与页面守卫 router.push('/login') 竞态
    window.location.assign('/');
  }, []);

  // PE-02（F-23）白闪修复：挂载前不再 return null（原实现使根布局 children 在
  // SSR 与首次客户端渲染中均为空 → 硬刷新整站白屏一帧）。始终渲染 children，
  // 未挂载时 isAuthenticated=false（与"未登录"初始态一致，页面守卫逻辑不受影响，
  // 服务端 middleware 守卫不受影响——R2）；消费方用 mounted 渲染占位。
  return (
    <AuthContext.Provider value={useMemo(() => ({
      userId,
      username,
      avatar,
      isAdmin,
      roleLoaded,
      permissions,
      token,
      isAuthenticated: !!token,
      authLoading,
      mounted,
      login,
      refreshUser,
      logout,
    }), [userId, username, avatar, isAdmin, roleLoaded, permissions, token, authLoading, mounted, login, refreshUser, logout])}>
      {children}
    </AuthContext.Provider>
  );
}

export function useAuth() {
  const ctx = useContext(AuthContext);
  if (!ctx) throw new Error('useAuth must be used within AuthProvider');
  return ctx;
}
