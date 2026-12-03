import { z } from 'zod';
import { interestOptionsSnapshot, partyOptionsSnapshot } from './meta-options';

/**
 * M23c（E4）：偏好标签 schema——与原 /plan 表单字段同构（单源），
 * 后端 PreferenceTagsDTO 校验语义对齐（双端一致）。
 */
// CV-G4b：码内 INTEREST_OPTIONS/PARTY_OPTIONS 选项表 retired——后端下发单源
// （GET /api/v1/meta/preference-options；快照面 lib/meta-options.ts；
// 选项数≠选择数——max(6) 选择上限双端不变（PreferenceTagsDTO @Size(max=6) 对齐））

export const preferenceTagsSchema = z.object({
  destination: z.string().trim().min(2, '目的地至少 2 字').max(20, '目的地最多 20 字').optional().or(z.literal('')),
  days: z.number().int('天数须为整数').min(1, '天数至少 1 天').max(30, '天数最多 30 天').optional(),
  budget: z.number().min(0, '预算不能为负').optional(),
  party: z.string().min(1).optional(),
  interests: z.array(z.string().min(1)).max(6, '兴趣标签最多 6 项').optional(),
  startDate: z.string().regex(/^\d{4}-\d{2}-\d{2}$/, '日期格式 yyyy-MM-dd').optional().or(z.literal('')),
  /** M25（E4 收尾）：勾选"记住为长期偏好"（不作为标签渲染，仅随消息落画像） */
  remember: z.boolean().optional(),
}).superRefine((tags, ctx) => {
  // CV-G4b：运行时成员校验（选项后端下发；未装载=跳过——后端 @Size/@PartyCanonicalValue 权威）
  const parties = partyOptionsSnapshot();
  if (tags.party && parties.length > 0 && !parties.includes(tags.party)) {
    ctx.addIssue({ code: z.ZodIssueCode.custom, path: ['party'], message: '同行人类型非法' });
  }
  const interests = interestOptionsSnapshot();
  const chosen = tags.interests ?? [];
  if (interests.length > 0 && chosen.some((i) => !interests.includes(i))) {
    ctx.addIssue({ code: z.ZodIssueCode.custom, path: ['interests'], message: '兴趣标签含未开放选项' });
  }
});

export type PreferenceTags = z.infer<typeof preferenceTagsSchema>;

/** 是否所有字段都为空（空偏好不随消息发送）。 */
export function isPreferenceEmpty(tags: PreferenceTags): boolean {
  return (!tags.destination || tags.destination === '')
    && tags.days == null
    && tags.budget == null
    && !tags.party
    && (!tags.interests || tags.interests.length === 0)
    && (!tags.startDate || tags.startDate === '');
}

/** 偏好标签文案（发送区上侧横向标签行；每枚独立 ×）。 */
export function preferenceTagTexts(tags: PreferenceTags): { key: string; text: string }[] {
  const out: { key: string; text: string }[] = [];
  if (tags.destination && tags.destination !== '') {
    out.push({ key: 'destination', text: tags.destination });
  }
  if (tags.days != null) {
    out.push({ key: 'days', text: `${tags.days}天` });
  }
  if (tags.budget != null) {
    out.push({ key: 'budget', text: `¥${tags.budget}` });
  }
  if (tags.party) {
    out.push({ key: 'party', text: tags.party });
  }
  if (tags.interests && tags.interests.length > 0) {
    out.push({ key: 'interests', text: tags.interests.join('+') });
  }
  if (tags.startDate && tags.startDate !== '') {
    out.push({ key: 'startDate', text: tags.startDate });
  }
  return out;
}

/** 移除单枚标签（× 对应字段落空）。 */
export function removePreferenceField(tags: PreferenceTags, key: string): PreferenceTags {
  const next = { ...tags };
  switch (key) {
    case 'destination': next.destination = ''; break;
    case 'days': delete next.days; break;
    case 'budget': delete next.budget; break;
    case 'party': delete next.party; break;
    case 'interests': delete next.interests; break;
    case 'startDate': next.startDate = ''; break;
    default: break;
  }
  return next;
}

/** CW-B4（S-03）：注册入参 schema（与后端 RegisterRequest 校验语义对齐）。 */
export const registerSchema = z.object({
  username: z
    .string()
    .trim()
    .min(3, '用户名长度须为 3~32 个字符')
    .max(32, '用户名长度须为 3~32 个字符')
    .regex(/^[A-Za-z0-9_\-\u4e00-\u9fa5]+$/, '用户名只能包含字母、数字、下划线、中划线或汉字'),
  password: z
    .string()
    .min(8, '密码长度须为 8~64 个字符')
    .max(64, '密码长度须为 8~64 个字符'),
  email: z
    .string()
    .trim()
    .max(128, '邮箱过长')
    .email('邮箱格式不正确')
    .optional()
    .or(z.literal('')),
});

export type RegisterInput = z.infer<typeof registerSchema>;

/**
 * M28-6：标题是否需要保存——trim 后与新值不同且非空才发请求
 * （会话标题与行程标题双击编辑共用；同值零请求）。
 */
export function titleNeedsSave(
  current: string | null | undefined,
  next: string | null | undefined,
): boolean {
  const a = (current ?? '').trim();
  const b = (next ?? '').trim();
  return b.length > 0 && a !== b;
}

// 重构 R3.0：mergePreferenceSync 已剪切至 lib/preference-merge.ts。兼容 re-export 壳，消费方 import 路径不变。
export { mergePreferenceSync } from '@/lib/preference-merge';
