/**
 * CX-D7a：prefers-reduced-motion 单源读。
 * 形态说明：现有 6 处用点全部为 effect/处理器内的一次性命令式读（含模块级
 * 函数 useChatStream.startRevealTimer——不可调 hook），故以纯函数收敛而非
 * 响应式 hook；`typeof matchMedia === 'function'` 保住原 `matchMedia?.` 防御。
 */
export function prefersReducedMotion(): boolean {
  return (
    typeof window !== 'undefined'
    && typeof window.matchMedia === 'function'
    && window.matchMedia('(prefers-reduced-motion: reduce)').matches
  );
}
