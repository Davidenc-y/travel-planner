// CN-A1a（v2.0.9.36）：CSP 单源纯函数（P2-01/N1 前置）。指令集与顺序对齐 middleware.ts:43-53
// 现值（含 report-uri、无 frame-ancestors/form-action）；唯一许可偏差 = img-src 增瓦片白名单
// 两域（A2 底图降级联动）。"删裸 https:" 仅适用 next.config.js 面（A1b），middleware 面本无。
// planningBase/knowledgeBase/streamBase 默认值=middleware 既有 env 推导的回落字面值；
// A1b 调用点须继续传 env 推导值并显式传 reportUri=${planningBase}/api/v1/csp-report。
const IMG_SRC_HOSTS = ["https://*.is.autonavi.com", "https://*.amap.com", "https://*.tile.openstreetmap.org"];
/** CN-A1b 预检适配：JSDoc 型注解——TS(allowJs) 对无默认值解构属性的推断缺失，显式补齐
 *  scriptSrc/reportUri 必填面（运行时行为零变化）。
 *  CQ-B3：img-src MinIO 源改 NEXT_PUBLIC_MINIO_ENDPOINT 推导（缺省 http://localhost:9000
 *  仅 dev 回退）——与 image-url.ts/safeImgSrc.ts 消费面同键单源（原 NEXT_PUBLIC_MINIO_PUBLIC_URL
 *  为死键：env 三面均未定义，恒落硬编码回退）；192.168.253.129 硬编码删除，部署侧 .env
 *  须透传 NEXT_PUBLIC_MINIO_ENDPOINT 指向 MinIO 对外地址。
 *  @param {{ scriptSrc: string, reportUri: string, planningBase?: string, knowledgeBase?: string, streamBase?: string, minioBase?: string }} [params] */
function buildCsp({ scriptSrc, reportUri, planningBase = "http://localhost:8081",
  knowledgeBase = "http://localhost:8082", streamBase = "http://localhost:8083",
  minioBase = process.env.NEXT_PUBLIC_MINIO_ENDPOINT || "http://localhost:9000" } = {}) {
  return [
    `default-src 'self'`, `script-src ${scriptSrc}`, `style-src 'self' 'unsafe-inline'`,
    `img-src 'self' data: blob: ${IMG_SRC_HOSTS.join(" ")} ${knowledgeBase} ${minioBase}`,
    `connect-src 'self' ws: wss: ${planningBase} ${knowledgeBase} ${streamBase}`,
    `font-src 'self' data:`, `object-src 'none'`, `base-uri 'self'`,
    // CV-F9（#92 P3 杂项）：点击劫持与表单面收口
    `frame-ancestors 'none'`, `form-action 'self'`,
    `report-uri ${reportUri}`,
  ].join("; ");
}
module.exports = { buildCsp, IMG_SRC_HOSTS };
