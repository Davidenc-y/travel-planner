// CN-A2（v2.0.9.36）：地图瓦片源单源 + 底图降级 reducer（P2-01）。TILE_SOURCES 自
// ItineraryMap.tsx 原样迁出（两源域均已被 lib/csp-policy.js IMG_SRC_HOSTS 覆盖，
// 联动等值断言见 __tests__/comp/itinerary-map-tiles.test.tsx）。
import type { TileLayerOptions } from 'leaflet';

export interface TileSource {
  name: string;
  url: string;
  options: TileLayerOptions;
}

export const TILE_SOURCES: TileSource[] = [
  {
    name: '高德',
    url: 'https://webrd0{s}.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8&x={x}&y={y}&z={z}',
    options: {
      subdomains: ['1', '2', '3', '4'],
      maxZoom: 18,
      attribution: '© 高德地图',
    },
  },
  {
    name: 'OpenStreetMap',
    url: 'https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png',
    options: {
      maxZoom: 18,
      attribution: '&copy; OpenStreetMap contributors',
    },
  },
];

/** CN-A2：tileerror 纯 reducer——输入当前源序号与累计错误数，输出下一状态。
 *  原内联语义逐字保持（累计第 6 次错误且非末源 → 推进下一源并清零）；
 *  唯一新增 = 末源第 6 次错误置 baseMapFailed=true（重试前粘滞）。 */
export function nextSourceOnError(
  sourceIndex: number,
  tileErrors: number,
): { sourceIndex: number; tileErrors: number; baseMapFailed: boolean } {
  const nextErrors = tileErrors + 1;
  if (nextErrors >= 6) {
    if (sourceIndex < TILE_SOURCES.length - 1) {
      return { sourceIndex: sourceIndex + 1, tileErrors: 0, baseMapFailed: false };
    }
    return { sourceIndex, tileErrors: nextErrors, baseMapFailed: true };
  }
  return { sourceIndex, tileErrors: nextErrors, baseMapFailed: false };
}
