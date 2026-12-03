import { z } from 'zod';

/**
 * CV-D8a：管理编辑表单 schema（**字段与校验逐条对齐 B4 AttractionAdminService.validate
 * 白名单 14 面**——前端零容忍提前拦，后端 40010 仍为权威）。可空字段=空串归一 null
 * （部分更新语义：null=不改）。
 */
export const ALLOWED_ATTRACTION_TYPES = [
  'CULTURE',
  'NATURE',
  'FOOD',
  'SHOPPING',
  'FAMILY',
  'LEISURE',
] as const;

/** 空串/缺位→null（部分更新面）；非空→Number */
const nullableNumber = (min: number, max: number) =>
  z.preprocess(
    (v) => (v === '' || v === null || v === undefined ? null : Number(v)),
    z.number().min(min).max(max).nullable().optional()
  );

/** 空串/缺位→null；trim 面 */
const nullableText = (max: number, msg: string) =>
  z.preprocess(
    (v) =>
      v === '' || v === null || v === undefined
        ? null
        : String(v).trim() === ''
          ? null
          : String(v).trim(),
    z.string().max(max, msg).nullable().optional()
  );

/** tags：逗号分隔串→数组（≤20 项、单项 ≤20 字符）；空=缺位 */
const tagsField = z.preprocess(
  (v) => {
    if (v === '' || v === null || v === undefined) return null;
    if (Array.isArray(v)) return v;
    return String(v)
      .split(',')
      .map((t) => t.trim())
      .filter((t) => t.length > 0);
  },
  z.array(z.string().max(20, '单个标签 ≤20 字符')).max(20, '标签 ≤20 项').nullable().optional()
);

export const attractionPatchSchema = z
  .object({
    name: z
      .string()
      .trim()
      .min(1, 'name 不能为空')
      .max(200, 'name ≤200 字符'),
    city: z
      .string()
      .trim()
      .min(1, 'city 不能为空')
      .max(50, 'city ≤50 字符'),
    district: nullableText(50, 'district ≤50 字符'),
    type: z.enum(ALLOWED_ATTRACTION_TYPES, { errorMap: () => ({ message: 'type 须为六值枚举' }) }),
    description: nullableText(5000, 'description ≤5000 字符'),
    lat: nullableNumber(-90, 90),
    lng: nullableNumber(-180, 180),
    address: nullableText(500, 'address ≤500 字符'),
    tags: tagsField,
    imageUrl: nullableText(500, 'imageUrl ≤500 字符'),
    rating: nullableNumber(0, 5),
    ticketPrice: nullableNumber(0, Number.MAX_SAFE_INTEGER),
    freeEntry: z.preprocess(
      (v) => (v === '' || v === null || v === undefined ? null : Number(v)),
      z.union([z.literal(0), z.literal(1)]).nullable().optional()
    ),
    openHours: nullableText(100, 'openHours ≤100 字符'),
    recommendedDuration: nullableText(50, 'recommendedDuration ≤50 字符'),
    // CW-D8（#106）：显式清空字段集（提交侧；白名单与后端 CLEARABLE_FIELDS 对齐）
    clearFields: z.array(z.string()).optional(),
  })
  .refine((d) => (d.lat == null) === (d.lng == null), {
    message: 'lat/lng 须成对（同填或同空）',
    path: ['lat'],
  });

export type AttractionPatchForm = z.infer<typeof attractionPatchSchema>;

/** CW-D8：clearFields 允许集（前端镜像后端 CLEARABLE_FIELDS；lat/lng 由 refine 成对约束）。 */
export const CLEARABLE_FIELDS = [
  'name', 'city', 'district', 'type', 'description', 'address', 'imageUrl',
  'recommendedDuration', 'tags', 'lat', 'lng', 'openHoursNorm',
] as const;
