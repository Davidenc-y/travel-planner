/**
 * CX-D7a：管理用户面文案单源——角色/状态标签逐字取自 admin/users 页原实现
 * （'管理员'/'普通用户'、'正常'/'已禁用'），页面/弹窗共用。
 */
export function roleLabel(role: string): string {
  return role === 'ADMIN' ? '管理员' : '普通用户';
}

export function statusLabel(status: number): string {
  return status === 1 ? '正常' : '已禁用';
}
