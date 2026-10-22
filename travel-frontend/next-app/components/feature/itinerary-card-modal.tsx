'use client';

import { useCallback, useEffect, useState } from 'react';
import { MapPin, Calendar, DollarSign, Clock , Users, Heart} from 'lucide-react';
import { useRouter } from 'next/navigation';
import { toast } from 'sonner';
import { encodeItineraryId } from '@/lib/url-guard';
import { titleNeedsSave } from '@/lib/schemas';
import { ExportIcsButton } from '@/components/feature/ExportIcsButton';
import { itineraryApi, getErrorMessage } from '@/lib/api';
import { EditableItinerarySection } from '@/components/feature/editable-itinerary-section';
import { syncPreferenceToSession } from '@/lib/itinerary-pref-sync';
import { describeEditSaveError } from '@/lib/itinerary-edit-save';
import { useConfirm } from '@/components/ui/confirm-dialog';
import { invalidateSwr } from '@/lib/use-api-query';
import type { ItineraryResponse } from '@/types';
import { formatCurrency, formatDate } from '@/lib/utils';
import { Skeleton } from '@/components/ui/skeleton';
import { ErrorState } from '@/components/ui/error-state';
import { Dialog, type DialogOriginRect } from '@/components/ui/dialog';
import dynamic from 'next/dynamic';
import { ItineraryVersionDialog } from '@/components/feature/itinerary-version-dialog';

const BudgetSection = dynamic(() => import('@/components/feature/budget-section').then((m) => m.BudgetSection), {
  ssr: false,
  loading: () => <Skeleton className="h-56 w-full" />,
});
const MarkmapView = dynamic(() => import('@/components/markmap-view').then((m) => m.MarkmapView), {
  ssr: false,
  loading: () => <Skeleton className="h-64 w-full" />,
});
// M11-2：路线地图仅客户端加载（Leaflet 依赖 window），卡片弹窗与完整详情页共用
const ItineraryMap = dynamic(
  () => import('@/components/feature/ItineraryMap').then((m) => m.ItineraryMap),
  {
    ssr: false,
    loading: () => <Skeleton className="h-[380px] w-full" />,
  },
);

interface Props {
  itineraryId: number | null;
  onClose: () => void;
  /** C5：Container Transform 起点矩形（被点击卡片的位置），由列表页捕获传入 */
  originRect?: DialogOriginRect | null;
}

/** 行程名片弹窗（F103）+ C5 容器变换：以被点击卡片为起点展开/收回；×/遮罩/Esc 关闭 */
export function ItineraryCardModal({ itineraryId, onClose, originRect }: Props) {
  const router = useRouter();
  const [data, setData] = useState<ItineraryResponse | null>(null);
  // M28-8：标题双击编辑（同详情页语义；同值零请求）
  const [titleEditing, setTitleEditing] = useState(false);
  const [titleDraft, setTitleDraft] = useState('');
  const [titleSaving, setTitleSaving] = useState(false);

  const saveTitle = async () => {
    if (!data || titleSaving) return;
    const next = titleDraft.trim();
    setTitleEditing(false);
    if (!titleNeedsSave(data.title, next)) return;
    setTitleSaving(true);
    try {
      await itineraryApi.renameItinerary(data.id, next);
      setData({ ...data, title: next });
      invalidateSwr('itinerary:'); // AW-9：改名后列表页/卡片缓存失效（标题同步）
      toast.success('标题已更新');
      // 打开中的面板数据刷新由调用方 focus 回读兜底
    } catch (err) {
      toast.error('标题更新失败: ' + getErrorMessage(err));
      setTitleEditing(true);
      setTitleDraft(next);
    } finally {
      setTitleSaving(false);
    }
  };
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [versionsOpen, setVersionsOpen] = useState(false);

  const load = useCallback(async () => {
    if (itineraryId == null) return;
    setLoading(true);
    setError(null);
    try {
      const res = await itineraryApi.getById(itineraryId);
      setData(res.data.data);
    } catch (err) {
      setError(getErrorMessage(err));
      setData(null);
    } finally {
      setLoading(false);
    }
  }, [itineraryId]);

  // BX-3d：手动编辑保存流（与详情页同分型；setData 本地更新+列表失效+会话偏好同步）
  const editConfirm = useConfirm();
  const [editConfirmedOverlap, setEditConfirmedOverlap] = useState(false);
  const handleEditSaved = async (r: import('@/types').ItineraryContentEditResult) => {
    if (!data) return;
    if (!r.updated) {
      toast.warning('内容未变化，未创建新版本');
      return;
    }
    invalidateSwr('itinerary:');
    void syncPreferenceToSession(data.id);
    setEditConfirmedOverlap(false); // BY-3b②（B1）：保存成功复位重叠确认（下次重叠重新确认）
    toast.success(`已保存新版本 v${r.version}`);
    await load(); // 弹窗本地 setData 直接更新
  };
  const handleEditError = async (err: unknown) => {
    const info = describeEditSaveError(err);
    if (info.kind === 'overlap') {
      const ok = await editConfirm({
        title: '存在同日时间重叠',
        description: '确认保留重叠安排将原样保存（后端已放行 confirmedOverlap）。',
        confirmText: '确认重叠并保存',
      });
      if (ok) {
        setEditConfirmedOverlap(true);
        toast.info('已确认保留重叠，请再次点击「保存」生效');
      }
      return;
    }
    toast.error(info.message);
  };

  useEffect(() => {
    if (itineraryId != null) {
      void load();
    } else {
      setData(null);
      setError(null);
    }
  }, [itineraryId, load]);

  /** 行程名片弹窗（F103）+ B3 迁移 ui/dialog 基座（F-09：Esc/滚动锁/焦点圈禁/进出动画）；
      关闭方式保持：× / 点击遮罩 / Esc */
  return (
    <>
      <Dialog open={itineraryId != null} onClose={onClose} ariaLabel="行程详情" originRect={originRect}>
      {loading && (
        <div className="space-y-3">
          <Skeleton className="h-7 w-1/2" />
          <Skeleton className="h-24 w-full" />
          <Skeleton className="h-48 w-full" />
        </div>
      )}

      {!loading && error && (
        <ErrorState message={error} onReset={load} />
      )}

      {!loading && !error && data && (
          <>
            <div className="mb-4 flex items-start justify-between gap-2">
              {titleEditing ? (
                <input
                  value={titleDraft}
                  onChange={(e) => setTitleDraft(e.target.value)}
                  onBlur={saveTitle}
                  onKeyDown={(e) => {
                    if (e.key === 'Enter') saveTitle();
                    if (e.key === 'Escape') setTitleEditing(false);
                  }}
                  maxLength={100}
                  aria-label="编辑行程标题"
                  className="text-xl font-bold bg-transparent border-b-2 border-brand-500 outline-none min-w-0 flex-1"
                />
              ) : (
                <h2
                  className="text-xl font-bold cursor-text select-none"
                  title="双击修改标题"
                  onDoubleClick={() => {
                    setTitleDraft(data.title ?? '');
                    setTitleEditing(true);
                  }}
                >
                  {data.title}
                </h2>
              )}
              <div className="flex shrink-0 items-center gap-1.5">
                <button
                  type="button"
                  onClick={() => router.push(`/itinerary/${encodeURIComponent(String(data.id))}?itineraryId=${encodeItineraryId(data.id)}`)}
                  className="rounded-lg border border-line px-2.5 py-1.5 text-xs text-ink-secondary hover:border-brand-400 hover:text-brand-500 focus-ring"
                >
                  完整详情
                </button>
                <ExportIcsButton itineraryId={data.id} />
                <button
                  type="button"
                  onClick={() => setVersionsOpen(true)}
                  className="rounded-lg border border-line px-2.5 py-1.5 text-xs text-ink-secondary hover:border-brand-400 hover:text-brand-500 focus-ring"
                >
                  历史版本
                </button>
              </div>
            </div>

            <div className="grid grid-cols-2 gap-3 mb-5 md:grid-cols-4">
              <div className="rounded-lg bg-slate-50 dark:bg-slate-800/50 p-3">
                <MapPin className="h-4 w-4 text-brand-500 mb-1" />
                <p className="text-xs text-slate-400">目的地</p>
                <p className="font-medium">{data.destination}</p>
              </div>
              <div className="rounded-lg bg-slate-50 dark:bg-slate-800/50 p-3">
                <Calendar className="h-4 w-4 text-brand-500 mb-1" />
                <p className="text-xs text-slate-400">天数</p>
                <p className="font-medium">{data.days} 天</p>
              </div>
              {data.party && (
                <div className="rounded-lg bg-slate-50 dark:bg-slate-800/50 p-3">
                  <Users className="h-4 w-4 text-brand-500 mb-1" />
                  <p className="text-xs text-slate-400">同行人</p>
                  <p className="font-medium">{data.party}</p>
                </div>
              )}
              {data.interests && data.interests.length > 0 && (
                <div className="rounded-lg bg-slate-50 dark:bg-slate-800/50 p-3">
                  <Heart className="h-4 w-4 text-brand-500 mb-1" />
                  <p className="text-xs text-slate-400">兴趣</p>
                  <p className="font-medium truncate" title={data.interests.join('、')}>{data.interests.join('、')}</p>
                </div>
              )}
              <div className="rounded-lg bg-slate-50 dark:bg-slate-800/50 p-3">
                <DollarSign className="h-4 w-4 text-brand-500 mb-1" />
                <p className="text-xs text-slate-400">预算</p>
                <p className="font-medium">{data.budget ? formatCurrency(data.budget) : '未指定'}</p>
              </div>
              <div className="rounded-lg bg-slate-50 dark:bg-slate-800/50 p-3">
                <DollarSign className="h-4 w-4 text-brand-500 mb-1" />
                <p className="text-xs text-slate-400">估算费用</p>
                <p className="font-medium">{formatCurrency(data.estimatedCost)}</p>
              </div>
              <div className="rounded-lg bg-slate-50 dark:bg-slate-800/50 p-3">
                <Clock className="h-4 w-4 text-brand-500 mb-1" />
                <p className="text-xs text-slate-400">生成时间</p>
                <p className="font-medium text-sm">{formatDate(data.generatedAt)}</p>
              </div>
            </div>

            {/* M11-2：按天路线地图（与完整详情页同款，坐标缺失自动降级） */}
            {data.dayPlans && data.dayPlans.length > 0 && (
              <div className="mb-5">
                <h3 className="font-semibold mb-2">路线地图</h3>
                <ItineraryMap dayPlans={data.dayPlans} itineraryId={data.id} />
              </div>
            )}

            {/* BX-3d：手动编辑区（弹窗内与详情页同分型保存流） */}
            {data.dayPlans && (
              <div className="mb-5">
                <EditableItinerarySection
                  itineraryId={data.id}
                  destination={data.destination}
                  dayPlans={data.dayPlans}
                  initialBudget={(data as unknown as { budgetBreakdown?: Partial<import('@/components/feature/editable-itinerary-section').BudgetDraft> }).budgetBreakdown} // BY-3b①（J-5 上半，实测名适配：详情线字段=budgetBreakdown，ItineraryDtoAssembler 从 content.budgetEstimate 解析）
                  confirmedOverlap={editConfirmedOverlap}
                  onSaved={handleEditSaved}
                  onError={handleEditError}
                />
              </div>
            )}

            {data.dayPlans && data.dayPlans.length > 0 && (
              <div className="mb-5">
                <h3 className="font-semibold mb-2">每日行程</h3>
                <div className="space-y-3">
                  {data.dayPlans.map((day) => (
                    <div key={day.day} className="rounded-xl border border-slate-200 dark:border-slate-700 p-3">
                      <p className="font-medium mb-1">
                        第 {day.day} 天{day.date ? ` · ${day.date}` : ''}
                      </p>
                      <p className="text-sm text-slate-500 dark:text-slate-400 mb-2">{day.summary}</p>
                      {(day.attractions || []).map((attr, idx) => (
                        <div key={idx} className="flex items-start gap-2 text-sm">
                          <span className="text-brand-500 text-xs mt-0.5">{attr.timeSlot}</span>
                          <span className="font-medium">{attr.name}</span>
                          {attr.notes && <span className="text-slate-400">{attr.notes}</span>}
                        </div>
                      ))}
                      {day.hotelSuggestion && (
                        <p className="text-xs text-slate-400 mt-2">🏨 {day.hotelSuggestion}</p>
                      )}
                    </div>
                  ))}
                </div>
              </div>
            )}

            {data.mindmap && (
              <div className="mb-5">
                <h3 className="font-semibold mb-2">思维导图</h3>
                <div className="h-64 rounded-xl border border-slate-200 dark:border-slate-700 p-2">
                  <MarkmapView data={data.mindmap} />
                </div>
              </div>
            )}

            {/* R3：预算概览统一组件（含空态） */}
            <BudgetSection
              estimatedCost={data.estimatedCost}
              dayPlans={data.dayPlans}
              bodyClassName="rounded-xl border border-line p-3"
            />
        </>
      )}
      </Dialog>
      <ItineraryVersionDialog
        open={versionsOpen}
        itineraryId={itineraryId}
        activeVersion={data?.version ?? null}
        onClose={() => setVersionsOpen(false)}
        onActivated={() => { void load(); }}
      />
    </>
  );
}
