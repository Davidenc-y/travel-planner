// 行程相关类型定义

export interface ItineraryGenerateRequest {
  destination: string;
  days: number;
  budget?: number;
  interests?: string[];
  party?: string;
  startDate?: string;
  clientRequestId: string;
  /** F87：可选关联会话（存在时行程知识写入该会话的 session_context） */
  sessionId?: string;
  /** M7 Batch 3：请求级模型（可选；null=角色默认） */
  model?: string;
}

export interface DayPlan {
  day: number;
  date?: string;
  summary: string;
  attractions: AttractionVisit[];
  transportMode?: string;
  hotelSuggestion?: string;
}

export interface AttractionVisit {
  name: string;
  timeSlot: string;
  cost?: number;
  notes?: string;
  /** M15-2：景点类型（CULTURE/NATURE/FOOD/SHOPPING/FAMILY/LEISURE；缺失时灰点） */
  type?: string;
  /** M11-2：景点坐标（后端读取时回查；缺失时为 undefined，地图降级） */
  latitude?: number;
  longitude?: number;
}

export interface MindmapSection {
  title: string;
  items: string[];
}

export interface MindmapData {
  title: string;
  destination?: string;
  days?: string;
  budget?: string;
  sections: MindmapSection[];
}

/** CY-B2：预算消费分项（与后端 DTO 字段同名；null=后端该字段缺失）。 */
export interface BudgetBreakdown {
  ticketCost?: number | null;
  mealCost?: number | null;
  transportCost?: number | null;
  hotelCost?: number | null;
  otherCost?: number | null;
  totalCost?: number | null;
  perPersonCost?: number | null;
  currency?: string | null;
  notes?: string | null;
}

export interface ItineraryResponse {
  /** CY-B2：预算消费分项（后端 ItineraryDtoAssembler 从 content.budgetEstimate 解析） */
  budgetBreakdown?: BudgetBreakdown | null;
  id: number;
  /** M25（E5）：同行人（分享页展示） */
  party?: string;
  title: string;
  destination: string;
  days: number;
  /** M15-4：当前启用的版本号（版本切换不新增版本） */
  version?: number;
  /** M13-2g：行程预算上限（聊天/页面生成请求回填） */
  budget?: number;
  dayPlans?: DayPlan[];
  estimatedCost?: number;
  mindmap?: MindmapData;
  generatedAt?: string;
  /** M28-12：兴趣（后端 interests JSON 数组解析；party 字段上方已有） */
  interests?: string[];
  /** M4-9：行程状态（GENERATING/FAILED/GENERATED…） */
  status?: string;
  /** M6-52：是否可继续生成（FAILED 或僵尸 GENERATING） */
  resumable?: boolean;
  /** M28-6：来源会话 id（版本切换后据此同步该会话偏好标签） */
  sessionId?: string;
  /** M28-6：出发日期（yyyy-MM-dd 约束列） */
  startDate?: string;
}

export interface PageResult<T> {
  list: T[];
  total: number;
  page: number;
  size: number;
  totalPages: number;
}

// ==================== M12 地图路线 ====================
export interface MapPoint {
  lng: number;
  lat: number;
}

export interface MapRouteSegment {
  fromName: string;
  fromLng: number;
  fromLat: number;
  toName: string;
  toLng: number;
  toLat: number;
  mode: 'WALKING' | 'DRIVING' | 'UNSUPPORTED';
  distanceMeters?: number | null;
  durationSeconds?: number | null;
  /** 真实路网折线（[lng,lat] 对象序列）；null/空=示意降级 */
  polyline?: MapPoint[] | null;
  source: string;
}

export interface HotelAnchor {
  text?: string;
  point?: MapPoint | null;
  source: string;
}

/** M15-1：每日天气角标（map-routes 随响应返回；无数据时为空） */
export interface DailyWeather {
  date: string;
  weatherCode?: number;
  weatherText?: string;
  tempMax?: number;
  tempMin?: number;
}

export interface DayMapRoute {
  day: number;
  segments: MapRouteSegment[];
  hotel?: HotelAnchor | null;
}

export interface MapRouteResponse {
  itineraryId: number;
  destination: string;
  status: 'CACHED' | 'FULL' | 'PARTIAL' | 'DEGRADED' | 'EMPTY' | string;
  days: DayMapRoute[];
  usage: {
    hits: number;
    routeCalls: number;
    geocodeCalls: number;
  };
  /** M15-1：按 dayPlans 顺序对齐的每日天气 */
  weather?: DailyWeather[];
}

// 聊天相关
/** CR-A3：thinking 行（stage 分组时间线；渲染处对无 ts/stage 的旧本地态容错——
 * 见 lib/thinking-stage.ts normalizeThinkingLine） */
export interface ThinkingLine {
  stage: string;
  message: string;
  ts: number;
}

/** B3（09 C-03/C-07）：轮次执行过程（前端本地采集，非后端字段） */
export interface MessageProcess {
  /** thinking 行（按到达顺序；CR-A3 起 {stage,message,ts}，旧字符串态渲染面容错） */
  stages: ThinkingLine[];
  /** thinking 首事件到 done 的前端耗时（ms） */
  elapsedMs: number;
}

/** CR-A4b：景点 lookup 轻通道载荷（hover 弹窗/focus 直达共用；description 后端 SQL 层截断 80） */
export interface AttractionLookup {
  id: number;
  name: string;
  city?: string;
  type?: string;
  rating?: number;
  ticketPrice?: number;
  imageUrl?: string;
  description?: string;
}

export interface ChatMessage {
  id?: number;
  sessionId: string;
  role: string;
  content: string;
  tokens?: number;
  /** CS-C3：done 帧兜底归因透出（粗粒度类别名，FALLBACK_REASON_TEXT 映射渲染） */
  fallbackReason?: string;
  createdAt?: string;
  /** PE-03/F-13：乐观消息的本地稳定 key（后端 id 到达前用作 React key） */
  localKey?: string;
  /** B3/09 C-03：已完成轮次的执行过程（折叠摘要用） */
  process?: MessageProcess;
  /** B3/09 C-09：JSON 兜底路径返回的行程 id（SSE done 暂无该字段，就绪后自动获得） */
  itineraryId?: number;
}

/** CS-C3：用户 token 配额快照（对齐后端 UserQuotaService.QuotaSnapshot） */
export interface UsageQuotaSnapshot {
  enabled: boolean;
  hourlyLimit: number;
  hourlyUsed: number;
  dailyLimit: number;
  dailyUsed: number;
}

export interface ChatSession {
  id: number;
  sessionId: string;
  userId: number;
  title: string;
  /** R2/A5：会话状态（t_chat_session 仅写入 ACTIVE/ARCHIVED，struct/14 核验） */
  status: 'ACTIVE' | 'ARCHIVED';
  createdAt: string;
}

export interface ChatResponse {
  sessionId: string;
  response: string;
  itineraryId?: number;
  tokens?: number;
  /** M5-1：首条消息自动生成标题时返回；其余场景为 undefined */
  sessionTitle?: string;
  /** AW-3：JSON 路径本轮有效约束回写（与 SSE done 帧 preferenceSync 同构；非规划轮为空） */
  preferenceSync?: {
    destination?: string;
    days?: number;
    budget?: string;
    party?: string;
    startDate?: string;
    interests?: string[];
  };
}

/** M6-42：轮次状态查询结果（前端刷新后恢复"执行已中断 + 重试"入口） */
export interface TurnStatus {
  status: string | null;
  resumable: boolean;
  userMessage?: string;
}

/** M6-47：会话最近可恢复中断轮次（浏览器刷新/重进会话时后端权威查询） */
export interface LatestInterruptedTurn {
  clientMessageId: string | null;
  userMessage?: string;
  resumable: boolean;
}

// 景点相关
export interface Attraction {
  id: number;
  name: string;
  city: string;
  type: string;
  description: string;
  ticketPrice: number;
  freeEntry: number;
  rating: number;
  tags: string;
  recommendedDuration: string;
  imageUrl?: string;
}

export interface SearchResult {
  docId: string;
  title: string;
  snippet: string;
  score: number;
  keywords?: string[];
  /** F121/P1：检索结果带图（ES/Milvus 返回；无图为空） */
  imageUrl?: string;
  source: string;
  /** CJ-A3：区/县（判分上下文透出链前端可选面；后端 null=库无此数据，缺席序列化） */
  district?: string;
}

// 用户相关
export interface AuthResponse {
  accessToken: string;
  refreshToken: string;
  userId: number;
  username: string;
}

/** F121：当前用户资料（/api/v1/users/me） */
export interface UserInfo {
  id: number;
  username: string;
  avatar?: string | null;
  email?: string | null;
  phone?: string | null;
  /** M11-3：管理员白名单标识（后端 travel.admin.user-ids） */
  admin?: boolean;
  /** CW-D7：权限码列表（rbac 关=管理员 ["*"]；缺键=[] 回退 isAdmin） */
  permissions?: string[];
}

// 统一响应
export interface R<T> {
  code: number;
  message: string;
  data: T;
  timestamp: number;
}

// U1：个人中心使用统计（GET /api/v1/users/me/usage-stats，数据源 t_agent_trace）
export interface DailyToken {
  date: string; // yyyy-MM-dd
  tokens: number;
}

export interface DailyModelToken {
  date: string;
  model: string;
  tokens: number;
}

export interface ModelUsage {
  model: string;
  tokens: number;
}

export interface UsageStats {
  totalTokens: number;
  peakDayTokens: number;
  longestTurnMs: number;
  currentStreakDays: number;
  longestStreakDays: number;
  daily: DailyToken[]; // 近 365 天逐日总量（热力图）
  trend: DailyModelToken[]; // 近 range 天逐日×模型（趋势图）
  modelUsage: ModelUsage[]; // 近 range 天按模型（环形图）
}

/** M7 Batch 3：前端模型清单条目（GET /api/v1/models，仅 enabled+selectable） */
export interface ModelOption {
  key: string;
  displayName: string;
  provider: string;
  selectable: boolean;
}

/** M23（E1）：锚定行程 brief（会话锚定标签/注入视图）。 */
export interface AnchorBrief {
  id: number;
  title: string;
  destination?: string | null;
  days?: number | null;
  budget?: string | null;
  party?: string | null;
  version?: number | null;
  attractionNames?: string[] | null;
}

/** BX-2a：景点联想项（GET /api/v1/attractions/suggest；指标列来源 t_attraction_metric JOIN）。 */
export interface AttractionSuggest {
  id: number;
  name: string;
  city: string;
  type?: string | null;
  openHoursNorm?: string | null;
  openHours?: string | null;
  ticketPrice?: number | null;
  freeEntry?: boolean | null;
  rating?: number | null;
  recommendedDuration?: string | null;
  lat?: number | null;
  lng?: number | null;
}

/** BX-3a：行程手动编辑载荷（PUT /{id}/content；与后端 ItineraryContentEditRequest 同构）。 */
export interface ItineraryContentEditPayload {
  content: {
    routePlan: {
      days: Array<{
        day?: number | null;
        date?: string | null;
        summary?: string | null;
        /** 空天=空数组合法（后端 40001 守卫 days 1~30）。 */
        attractions: Array<{
          name: string;
          timeSlot?: string | null;
          cost?: number | null;
          notes?: string | null;
        }>;
        transportMode?: string | null;
        hotelSuggestion?: string | null;
      }>;
    };
    budgetEstimate: {
      ticketCost?: number | null;
      mealCost?: number | null;
      transportCost?: number | null;
      hotelCost?: number | null;
      otherCost?: number | null;
      currency?: string | null;
      notes?: string | null;
    };
  };
  /** 同日重叠二次确认（后端 40910 未确认拒绝）。 */
  confirmedOverlap: boolean;
}

/** BX-3a：手动编辑保存结果（updated=false=no-op 零建版，version=原版本）。 */
export interface ItineraryContentEditResult {
  updated: boolean;
  version: number;
  versionDiff: string | null;
}
