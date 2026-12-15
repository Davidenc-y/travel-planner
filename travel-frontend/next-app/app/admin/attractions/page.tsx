'use client';

import { useEffect, useRef, useState } from 'react';
import { toast } from 'sonner';
import { TaskProgressCard } from '@/components/admin/task-progress';
import { useTaskStore } from '@/lib/task-store';
import { useForm } from 'react-hook-form';
import { zodResolver } from '@hookform/resolvers/zod';
import {
  adminAttractionApi,
  type AdminAttractionRow,
} from '@/lib/api/admin';
import { getErrorMessage } from '@/lib/api/http';
import { errorMessage, sanitizeDetail } from '@/lib/admin-task-presentation';
import { Can } from '@/components/admin/can';
import { DataTable, type DataTableColumn } from '@/components/ui/data-table';
import { useConfirm } from '@/components/ui/confirm-dialog';
import { useApiQuery } from '@/lib/use-api-query';
import { useDebouncedValue } from '@/hooks/use-debounced-value';
import { Dialog } from '@/components/ui/dialog';
import { FilterBar } from '@/components/ui/filter-bar';
import { DEFAULT_ADMIN_PAGE_SIZE } from '@/lib/constants';
import { attractionTypeLabelsSnapshot } from '@/lib/meta-options';
import {
  attractionPatchSchema,
  ALLOWED_ATTRACTION_TYPES,
  type AttractionPatchForm,
} from '@/lib/admin-attraction-schema';

/**
 * CV-D8a：景点数据管理页（筛选列表+编辑表单）。表单校验=zod（与 B4 校验表逐条对齐，
 * 后端 40010 仍为权威）；提交前 useConfirm 二次确认；保存流程（taskId 进度条/重试/
 * 对账弹窗）=CV-D8b 面。
 */
export default function AdminAttractionsPage() {
  const confirm = useConfirm();
  // CX-D2：关键字 300ms 防抖（输入即时回显，查询按防抖值发起，筛选语义不变）
  const [keywordInput, setKeywordInput] = useState('');
  const keyword = useDebouncedValue(keywordInput, 300);
  const [type, setType] = useState('');
  const [indexed, setIndexed] = useState('');
  const [page, setPage] = useState(1);
  const [editing, setEditing] = useState<AdminAttractionRow | null>(null);
  // CW-D5a：单槽任务态退役——提交成功 upsert 进全局 TaskStore（toaster/轮询单点承接）
  const [dialog, setDialog] = useState<{ kind: 'scan' | 'consistency'; data: Record<string, unknown> } | null>(null);

  const list = useApiQuery(
    () =>
      adminAttractionApi
        .list({
          keyword: keyword || undefined,
          type: type || undefined,
          indexed: indexed === '' ? undefined : Number(indexed),
          page,
          size: DEFAULT_ADMIN_PAGE_SIZE,
        })
        .then((res) => res.data.data),
    [keyword, type, indexed, page],
    { cacheKey: `admin:attractions:${keyword}:${type}:${indexed}:${page}` }
  );

  const rows = (list.data?.rows as AdminAttractionRow[] | undefined) ?? [];
  const totalPages = Math.max(1, Math.ceil(Number(list.data?.total ?? 0) / 20));

  const refresh = () => list.refetch();

  const { upsert } = useTaskStore();
  const upsertRef = useRef(upsert);
  upsertRef.current = upsert;
  // CW-D5a：终态回调订阅——store 内新到终态任务触发 toast/刷新（幂等 ref 面）
  const { visibleTasks } = useTaskStore();
  const notifiedRef = useRef<Set<string>>(new Set());
  useEffect(() => {
    for (const t of visibleTasks) {
      const st = String(t.status ?? '');
      if ((st === 'SUCCESS' || st === 'PARTIAL' || st === 'FAILED')
        && !notifiedRef.current.has(t.taskId)) {
        notifiedRef.current.add(t.taskId);
        if (st === 'SUCCESS') {
          toast.success('已保存并完成索引');
          refresh();
        } else {
          toast.error(`索引未完全成功（${st}）——可在任务中心重试`);
        }
      }
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [visibleTasks.map((t) => `${t.taskId}:${t.status}`).join(',')]);

  const onEditSaved = async (msg: string) => {
    toast.success(msg);
    refresh();
    setEditing(null);
  };

  const columns: DataTableColumn<AdminAttractionRow>[] = [
    { key: 'name', header: '名称' },
    { key: 'city', header: '城市' },
    { key: 'district', header: '区县' },
    { key: 'type', header: '类型' },
    { key: 'rating', header: '评分', render: (r) => (r.rating == null ? '—' : String(r.rating)) },
    { key: 'indexed', header: '已索引', render: (r) => (r.indexed === 1 ? '是' : '否') },
    {
      key: 'actions',
      header: '操作',
      render: (r) => (
        // CW-D7：按钮级权限（attraction:edit）
        <Can code="attraction:edit">
          <button
            type="button"
            onClick={() => setEditing(r)}
            className="rounded-lg px-2 py-1 text-xs bg-surface-2 hover:bg-surface-3 focus-ring"
          >
            编辑
          </button>
        </Can>
      ),
    },
  ];

  return (
    <div className="space-y-4" data-testid="admin-attractions-page">
      {/* CX-D5b：筛选栏外壳收敛 FilterBar（容器+计数展示） */}
      <FilterBar total={Number(list.data?.total ?? 0)}>
        <input
          value={keywordInput}
          onChange={(e) => {
            setKeywordInput(e.target.value);
            setPage(1);
          }}
          placeholder="名称前缀"
          className="rounded-lg border border-line bg-transparent px-3 py-1.5 text-sm focus-ring"
        />
        <select
          value={type}
          onChange={(e) => {
            setType(e.target.value);
            setPage(1);
          }}
          className="rounded-lg border border-line bg-transparent px-2 py-1.5 text-sm focus-ring"
        >
          <option value="">全部类型</option>
          {ALLOWED_ATTRACTION_TYPES.map((t) => (
            <option key={t} value={t}>
              {attractionTypeLabelsSnapshot()[t] || t}
            </option>
          ))}
        </select>
        <select
          value={indexed}
          onChange={(e) => {
            setIndexed(e.target.value);
            setPage(1);
          }}
          className="rounded-lg border border-line bg-transparent px-2 py-1.5 text-sm focus-ring"
        >
          <option value="">全部索引态</option>
          <option value="1">已索引</option>
          <option value="0">未索引</option>
        </select>
        <div className="ml-auto flex gap-2">
          {/* CW-D7：按钮级权限（attraction:scan） */}
          <Can code="attraction:scan">
            <button
              type="button"
              onClick={async () => {
                try {
                  const res = await adminAttractionApi.scan(500);
                  setDialog({ kind: 'scan', data: res.data.data ?? {} });
                } catch (err) {
                  toast.error(getErrorMessage(err));
                }
              }}
              className="rounded-lg px-3 py-1.5 text-sm bg-surface-2 hover:bg-surface-3 focus-ring"
            >
              手动一致性扫描
            </button>
          </Can>
          <button
            type="button"
            onClick={async () => {
              try {
                const res = await adminAttractionApi.consistency();
                setDialog({ kind: 'consistency', data: res.data.data ?? {} });
              } catch (err) {
                toast.error(getErrorMessage(err));
              }
            }}
            className="rounded-lg px-3 py-1.5 text-sm bg-surface-2 hover:bg-surface-3 focus-ring"
          >
            三库对账
          </button>
        </div>
      </FilterBar>

      <DataTable
        columns={columns}
        rows={rows}
        rowKey={(r) => r.id}
        loading={list.loading}
        error={list.error}
        onRetry={list.refetch}
        emptyMessage="暂无景点"
        page={page}
        totalPages={totalPages}
        onPageChange={setPage}
      />

      {editing ? (
        <EditDialog
          row={editing}
          onClose={() => setEditing(null)}
          onSaved={onEditSaved}
          onTask={(attractionId, taskId) => {
            // CW-D5a：upsert 全局 store；终态 toast 由下方订阅承接
            upsert({ taskId, targetType: 'ATTRACTION', targetId: attractionId });
          }}
          confirm={confirm}
        />
      ) : null}

      {/* CX-D4：手写遮罩并入共享 Dialog（z-[100]）；info-only 无未保存态=Esc/遮罩可关 */}
      <Dialog
        open={!!dialog}
        onClose={() => setDialog(null)}
        hideClose
        ariaLabel="操作结果"
        className="surface-overlay max-h-[70vh] w-[480px] max-w-none rounded-xl p-4"
      >
        {dialog ? (
          <div className="space-y-2" data-testid="ops-dialog">
            <p className="text-sm font-bold">
              {dialog.kind === 'scan' ? '手动一致性扫描结果' : '三库对账（列表封顶 200）'}
            </p>
            {/* CW-D4 + 审计修复：按 dialog.kind 区分渲染 scan（已扫描/缺失/过期/已重索引）与 consistency（三库计数） */}
            <div className="space-y-1 text-sm" data-testid="ops-summary">
              {dialog.kind === 'scan' ? (
                <>
                  <p>已扫描景点：{String(dialog.data?.scanned ?? '—')}</p>
                  <p>缺失条目：{String(dialog.data?.missing ?? '—')}</p>
                  <p>过期条目：{String(dialog.data?.stale ?? '—')}</p>
                  <p>已触发重索引：{String(dialog.data?.reindexed ?? '—')}</p>
                </>
              ) : (
                <>
                  <p>MySQL 景点：{String(dialog.data?.mysql ?? '—')}</p>
                  <p>ES 文档：{String(dialog.data?.es ?? '—')}</p>
                  <p>Milvus 向量：{String(dialog.data?.milvus ?? '—')}</p>
                  <p>缺失（ES/Milvus）：{String((dialog.data?.missingInEs as string[] | undefined)?.length ?? 0)} / {String((dialog.data?.missingInMilvus as string[] | undefined)?.length ?? 0)}</p>
                </>
              )}
              {dialog.data?.truncated ? (
                <p className="text-xs text-ink-faint">仅显示前 20 条，共 {String((dialog.data?.sampleIds as string[] | undefined)?.length ?? 0)} 条样本</p>
              ) : null}
              {dialog.data?.errorCode ? (
                <p className="text-xs text-red-600">{errorMessage(String(dialog.data.errorCode))}</p>
              ) : null}
            </div>
            <details className="text-xs text-ink-secondary">
              <summary className="cursor-pointer select-none">查看详情（技术）</summary>
              <pre className="mt-1 whitespace-pre-wrap break-all rounded bg-surface-2 p-2">
                {sanitizeDetail(JSON.stringify(dialog.data, null, 2))}
              </pre>
            </details>
            <div className="flex justify-end">
              <button
                type="button"
                onClick={() => setDialog(null)}
                className="rounded-lg px-3 py-1.5 text-sm bg-surface-2 hover:bg-surface-3 focus-ring"
              >
                关闭
              </button>
            </div>
          </div>
        ) : null}
      </Dialog>
    </div>
  );
}

/** tags 列=JSON 数组文本（如 ["CULTURE"]，全部 4070 行同形态）→ 表单的逗号分隔文本。
 *  不转换直接回填会让整个 JSON 串被当成一个标签回写（损坏标签数据）。 */
function tagsToText(v: unknown): string {
  if (v == null) return '';
  if (Array.isArray(v)) return v.map(String).join(',');
  const s = String(v).trim();
  if (s.startsWith('[')) {
    try {
      const arr = JSON.parse(s) as unknown;
      return Array.isArray(arr) ? arr.map(String).join(',') : s;
    } catch {
      return s;
    }
  }
  return s;
}

/** CV 审计修复：详情端点现值 → 表单初值（列表行是轻投影：描述/地址/经纬度/标签等 10 个字段不在其中，
 *  原表单对这些字段一律用空白初值=管理员看不到正在被替换的旧值）。表单内数值/标签以字符串承载
 *  （schema 预处理负责转换），与受控 input 的运行时形态一致。 */
function detailToForm(d: Record<string, unknown>): Partial<AttractionPatchForm> {
  const text = (v: unknown) => (v == null ? '' : String(v));
  const num = (v: unknown) => (v == null || v === '' ? null : Number(v));
  return {
    name: text(d.name),
    city: text(d.city),
    district: text(d.district),
    type: (d.type as AttractionPatchForm['type']) ?? 'CULTURE',
    description: text(d.description),
    lat: num(d.lat),
    lng: num(d.lng),
    address: text(d.address),
    tags: tagsToText(d.tags) as unknown as AttractionPatchForm['tags'],
    imageUrl: text(d.imageUrl),
    rating: num(d.rating),
    ticketPrice: num(d.ticketPrice),
    freeEntry: num(d.freeEntry) as unknown as AttractionPatchForm['freeEntry'],
    openHours: text(d.openHours),
    recommendedDuration: text(d.recommendedDuration),
  };
}

/** 编辑抽屉（react-hook-form+zod；B4 校验表前端镜像）。 */
function EditDialog({
  row,
  onClose,
  onSaved,
  onTask,
  confirm,
}: {
  row: AdminAttractionRow;
  onClose: () => void;
  onSaved: (msg: string) => void;
  onTask: (attractionId: number, taskId: string) => void;
  confirm: (opts: { title: string; confirmText?: string; danger?: boolean }) => Promise<boolean>;
}) {
  const {
    register,
    handleSubmit,
    reset,
    formState: { errors, isDirty },
  } = useForm<AttractionPatchForm>({
    resolver: zodResolver(attractionPatchSchema),
    defaultValues: {
      name: row.name,
      city: row.city,
      district: (row as unknown as { district?: string | null }).district ?? '',
      type: (row.type as AttractionPatchForm['type']) ?? 'CULTURE',
      description: '',
      lat: null,
      lng: null,
      address: '',
      tags: null,
      imageUrl: '',
      rating: (row.rating as unknown as number) ?? null,
      ticketPrice: null,
      freeEntry: null,
      openHours: '',
      recommendedDuration: '',
    },
  });
  // CV 审计修复（浏览器实弹）：打开即经详情端点加载现值并回填（不传 cacheKey=每次打开重取，
  // 保存后再次打开不会拿到旧缓存）；现值到位前字段与保存禁用，避免在空白初值上提交。
  const detail = useApiQuery(
    () =>
      adminAttractionApi
        .detail(row.id)
        .then((res) => (res.data.data ?? {}) as Record<string, unknown>),
    [row.id]
  );
  const detailData = detail.data && Object.keys(detail.data).length > 0 ? detail.data : null;
  useEffect(() => {
    if (detailData) reset(detailToForm(detailData));
  }, [detailData, reset]);
  const ready = !!detailData;

  const onSubmit = async (form: AttractionPatchForm) => {
    if (
      !(await confirm({
        title: `确认保存「${row.name}」的修改？`,
        confirmText: '保存',
      }))
    ) {
      return;
    }
    // CV 审计修复（浏览器实弹）：只提交相对现值有改动的字段。全量回送会让后端对**未改动**的现值
    // 重新校验——现值 imageUrl 的主机不在管理白名单的景点，改任何字段都被 40010 拒绝。
    const initial = detailToForm(detailData ?? {});
    const patch: Record<string, unknown> = {};
    const clearFields: string[] = [];
    const clearable = new Set<string>(['district', 'description', 'address', 'imageUrl', 'recommendedDuration', 'tags', 'lat', 'lng']);
    (Object.keys(form) as (keyof AttractionPatchForm)[]).forEach((k) => {
      if (k === 'clearFields') return;
      const next = form[k];
      const prev = initial[k];
      if (String(next ?? '') !== String(prev ?? '')) {
        const prevNonEmpty = prev != null && String(prev).trim() !== '' && (!Array.isArray(prev) || prev.length > 0);
        const nextEmpty = next == null || String(next).trim() === '' || (Array.isArray(next) && next.length === 0);
        if (prevNonEmpty && nextEmpty && clearable.has(k)) {
          clearFields.push(k);
        } else {
          patch[k] = next;
        }
      }
    });
    if (clearFields.length > 0) {
      patch.clearFields = clearFields;
    }
    if (Object.keys(patch).length === 0) {
      toast.info('没有需要保存的修改');
      return;
    }
    try {
      const res = await adminAttractionApi.update(row.id, patch);
      const taskId = res.data.data?.taskId ?? '';
      onSaved('已提交，索引进度见右下角');
      if (taskId) {
        onTask(row.id, taskId);
      }
      // CV-D8b：40908=乐观并发面——http.ts 40908 分支已 toast 后端文案（提示刷新后重填），
      // 此处不再叠加提示（文案单源）
    } catch (err) {
      toast.error(getErrorMessage(err)); // 40908=刷新后重填；40010=校验明细
    }
  };

  const err = (msg?: string) =>
    msg ? <span className="text-xs text-red-500">{msg}</span> : null;

  const field = 'w-full rounded-lg border border-line bg-transparent px-3 py-1.5 text-sm focus-ring';

  // CX-D4：手写遮罩并入共享 Dialog；未保存编辑（isDirty）时 Esc/遮罩拒关（语义保持）
  return (
    <Dialog
      open
      onClose={onClose}
      hideClose
      ariaLabel={`编辑景点 #${row.id}`}
      beforeClose={() => !isDirty}
      className="surface-overlay max-h-[85vh] w-[560px] max-w-none rounded-xl p-4"
    >
      <form
        onSubmit={handleSubmit(onSubmit)}
        data-testid="edit-dialog"
        className="space-y-3"
      >
        <p className="text-sm font-bold" data-testid="edit-dialog-title">
          编辑景点 #{row.id}
          {ready ? null : detail.error ? (
            <span className="ml-2 font-normal text-red-500">
              现值加载失败
              <button
                type="button"
                onClick={() => detail.refetch()}
                className="ml-2 underline focus-ring"
              >
                重试
              </button>
            </span>
          ) : (
            <span className="ml-2 font-normal text-ink-faint">正在加载现值…</span>
          )}
        </p>
        <fieldset disabled={!ready} className="grid min-w-0 grid-cols-2 gap-3">
          {ready ? (
            <p className="col-span-2 text-xs text-ink-faint">将已有值的可选字段改为空并保存即可清空；原为空且未填写的字段保持不变</p>
          ) : null}
          <label className="text-xs text-ink-secondary">
            名称
            <input {...register('name')} className={field} />
            {err(errors.name?.message)}
          </label>
          <label className="text-xs text-ink-secondary">
            城市
            <input {...register('city')} className={field} />
            {err(errors.city?.message)}
          </label>
          <label className="text-xs text-ink-secondary">
            区县
            <input {...register('district')} className={field} />
            {err(errors.district?.message)}
          </label>
          <label className="text-xs text-ink-secondary">
            类型
            <select {...register('type')} className={field}>
              {ALLOWED_ATTRACTION_TYPES.map((t) => (
                <option key={t} value={t}>
                  {attractionTypeLabelsSnapshot()[t] || t}
                </option>
              ))}
            </select>
            {err(errors.type?.message)}
          </label>
          <label className="text-xs text-ink-secondary">
            纬度 lat
            <input {...register('lat')} className={field} />
            {err(errors.lat?.message)}
          </label>
          <label className="text-xs text-ink-secondary">
            经度 lng
            <input {...register('lng')} className={field} />
            {err(errors.lng?.message)}
          </label>
          <label className="text-xs text-ink-secondary">
            评分（0~5，一位小数）
            <input {...register('rating')} className={field} />
            {err(errors.rating?.message)}
          </label>
          <label className="text-xs text-ink-secondary">
            门票（元）
            <input {...register('ticketPrice')} className={field} />
            {err(errors.ticketPrice?.message)}
          </label>
          <label className="text-xs text-ink-secondary">
            免费（0/1）
            <input {...register('freeEntry')} className={field} />
            {err(errors.freeEntry?.message)}
          </label>
          <label className="text-xs text-ink-secondary">
            开放时间
            <input {...register('openHours')} className={field} />
            {err(errors.openHours?.message)}
          </label>
          <label className="text-xs text-ink-secondary">
            推荐时长
            <input {...register('recommendedDuration')} className={field} />
            {err(errors.recommendedDuration?.message)}
          </label>
          <label className="text-xs text-ink-secondary">
            图片 URL
            <input {...register('imageUrl')} className={field} />
            {err(errors.imageUrl?.message)}
          </label>
          <label className="col-span-2 text-xs text-ink-secondary">
            标签（逗号分隔，≤20 项）
            <input {...register('tags')} className={field} />
            {err(errors.tags?.message)}
          </label>
          <label className="col-span-2 text-xs text-ink-secondary">
            地址
            <input {...register('address')} className={field} />
            {err(errors.address?.message)}
          </label>
          <label className="col-span-2 text-xs text-ink-secondary">
            描述（≤5000）
            <textarea {...register('description')} rows={3} className={field} />
            {err(errors.description?.message)}
          </label>
        </fieldset>
        <div className="flex justify-end gap-2">
          <button
            type="button"
            onClick={onClose}
            className="rounded-lg px-3 py-1.5 text-sm bg-surface-2 hover:bg-surface-3 focus-ring"
          >
            取消
          </button>
          <button
            type="submit"
            disabled={!ready}
            className="rounded-lg px-3 py-1.5 text-sm bg-brand-500 text-white focus-ring disabled:opacity-40"
          >
            保存
          </button>
        </div>
      </form>
    </Dialog>
  );
}
