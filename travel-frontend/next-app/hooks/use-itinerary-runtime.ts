'use client';

import { useCallback, useState } from 'react';
import { toast } from 'sonner';
import { itineraryApi, getErrorMessage } from '@/lib/api';
import { invalidateSwr } from '@/lib/use-api-query';
import { useConfirm } from '@/components/ui/confirm-dialog';
import { titleNeedsSave } from '@/lib/schemas';
import { describeEditSaveError } from '@/lib/itinerary-edit-save';
import { syncPreferenceToSession } from '@/lib/itinerary-pref-sync';
import type { ItineraryResponse } from '@/types';

/**
 * CX-D10：行程运行态单源——详情页（app/itinerary/[id]）与行程名片弹窗
 * （itinerary-card-modal）此前各写一套"标题编辑状态机 + 版本抽屉开关 +
 * 编辑冲突确认"，saveTitle 逐字相同、handleEditSaved/Error 仅末行回读函数名
 * 不同（统一为 reload）。有意保留在消费方的差异（不合并）：
 * ① 取数入口——详情页从 URL 解析 id、loading 初值 true、失败 toast；弹窗从
 *    itineraryId 属性取、loading 初值 false、失败写 error state 并清空 data
 *    （两处各留一层薄包装，内部调 reload）；
 * ② titleInputRef 与聚焦 effect（DOM 关注点，详情页独有）；
 * ③ 详情页独有的 shareApi.createShare / mindmapFull / handleBack。
 */
export interface ItineraryRuntime {
  data: ItineraryResponse | null;
  setData: React.Dispatch<React.SetStateAction<ItineraryResponse | null>>;
  /** 按 id 取数并写入 data；成功返回数据，失败返回 null 并经 onError 回调（错误呈现留给消费方） */
  reload: (id: number) => Promise<ItineraryResponse | null>;
  titleEditing: boolean;
  setTitleEditing: (v: boolean) => void;
  titleDraft: string;
  setTitleDraft: (v: string) => void;
  titleSaving: boolean;
  versionsOpen: boolean;
  setVersionsOpen: (v: boolean) => void;
  editConfirmedOverlap: boolean;
  saveTitle: () => Promise<void>;
  handleEditSaved: (r: import('@/types').ItineraryContentEditResult) => Promise<void>;
  handleEditError: (err: unknown) => Promise<void>;
}

export function useItineraryRuntime(opts: { onError: (msg: string) => void } = { onError: () => {} }): ItineraryRuntime {
  const [data, setData] = useState<ItineraryResponse | null>(null);
  // M28-8：标题双击编辑（同详情页语义；同值零请求）
  const [titleEditing, setTitleEditing] = useState(false);
  const [titleDraft, setTitleDraft] = useState('');
  const [titleSaving, setTitleSaving] = useState(false);
  const [versionsOpen, setVersionsOpen] = useState(false);
  // BX-3d：手动编辑保存流（分型提示/40910 二次确认/setData 本地更新/列表失效/会话偏好同步）
  const editConfirm = useConfirm();
  const [editConfirmedOverlap, setEditConfirmedOverlap] = useState(false);

  const reload = useCallback(
    async (id: number): Promise<ItineraryResponse | null> => {
      try {
        const res = await itineraryApi.getById(id);
        const d = res.data.data;
        setData(d);
        return d;
      } catch (err) {
        opts.onError(getErrorMessage(err));
        return null;
      }
    },
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [],
  );

  /** M28-6：保存标题——trim 后与原标题一致直接退出（零请求）；不同才 PATCH。 */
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
    } catch (err) {
      toast.error('标题更新失败: ' + getErrorMessage(err));
      setTitleEditing(true);
      setTitleDraft(next);
    } finally {
      setTitleSaving(false);
    }
  };

  const handleEditSaved = async (r: import('@/types').ItineraryContentEditResult) => {
    if (!data) return;
    if (!r.updated) {
      toast.warning('内容未变化，未创建新版本');
      return;
    }
    invalidateSwr('itinerary:'); // R6-2：列表缓存按前缀失效
    void syncPreferenceToSession(data.id); // R3-5：锚定会话偏好 chip 同步
    setEditConfirmedOverlap(false); // BY-3b②（B1）：保存成功复位重叠确认（下次重叠重新确认）
    toast.success(`已保存新版本 v${r.version}`);
    await reload(data.id); // 两处统一：本地 setData 直接更新（消费方薄包装的 loading/error 不动）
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

  return {
    data,
    setData,
    reload,
    titleEditing,
    setTitleEditing,
    titleDraft,
    setTitleDraft,
    titleSaving,
    versionsOpen,
    setVersionsOpen,
    editConfirmedOverlap,
    saveTitle,
    handleEditSaved,
    handleEditError,
  };
}
