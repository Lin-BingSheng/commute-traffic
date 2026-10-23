'use strict';

/**
 * 通勤路况 · 核心纯逻辑 Node 参考实现
 * ----------------------------------------------------------------
 * 本文件是安卓侧（app/...）核心纯逻辑的 1:1 镜像，算法、常量、输出契约
 * 以 node-ref/contract.md 为单一真相源，两侧必须逐字一致。
 *
 * 零第三方依赖，仅用 Node 内置模块（fs / path）。
 * 导出纯函数：mockDriving / parseAmapV5 / pickRecommended / sortByDuration
 *                / bandCells / bandEmoji / bandColorRes / buildNotificationContent
 *                / worstCongestedRoad
 *                + POI 搜索链路 parsePoiSearch / poiSubtitle / cleanAmapText / isLonLat
 *                + 文案工具 formatMeters / shortName / maskKey
 * 另含 FNV-1a32。
 * CLI：
 *   node index.js sample/amap_v5_sample.json            # 解析 v5 样例（step.tmcs 单一层级）
 *   node index.js sample/amap_v5_real.json               # 解析真实响应（196 个 tmc 分段）
 *   node index.js --poi                                  # 解析 POI 搜索样例（sample/amap_poi_zhongguancun.json）
 *   node index.js --mock --id r1 --name 走环线 --dir 0 --date 2025-05-12 --hour 8
 */

const fs = require('fs');
const path = require('path');

// ---------------------------------------------------------------------------
// 共享常量（与 contract.md 一致）
// ---------------------------------------------------------------------------
// mock 内部用来"编造"耗时的速度常数（米/秒）：仅让 mock 输出稳定的合理数字，
// 不是真实世界的自由流速度，也不对应任何高德 API 字段。
const MOCK_BASE_SPEED_MPS = 12.0;
const DIR_WORK = 0;
const DIR_HOME = 1;
const ROAD_POOL = ['城市快速路', '环线高架', '主干道', '某大桥', '隧道'];
const PEAK_HOURS = new Set([7, 8, 17, 18]);

// 推荐排序用等级（越小越顺畅）：畅通0 < 缓行1 < 拥堵2 < 严重拥堵3 < 未知4
const REC_RANK = { '畅通': 0, '缓行': 1, '拥堵': 2, '严重拥堵': 3, '未知': 4 };
// worstStatus 取最拥堵：严重拥堵最高（4），未知最低（0）
const WORST_ORDER = { '严重拥堵': 4, '拥堵': 3, '缓行': 2, '畅通': 1, '未知': 0 };

// 色带格数：通知栏 14 格（独占一行，方块之间不加空格；真机折行只改这一个数）；
// App 详情页 20 格（屏幕更宽，更细腻）
const NOTIF_BAND_CELLS = 14;
const DETAIL_BAND_CELLS = 20;
// 通知展开态最多显示几条路线：每条 2 行（说明 + 色带），3 条 = 6 行，超出部分压成「另有 N 条更慢」
const MAX_NOTIFICATION_ROUTES = 3;

// 色带 emoji（需在设备 NotoColorEmoji.ttf 内：🟩 U+1F7E9 / 🟨 U+1F7E8 / 🟥 U+1F7E5 / ⬜ U+2B1C）
const BAND_EMOJI = { '畅通': '🟩', '缓行': '🟨', '拥堵': '🟥', '严重拥堵': '🟥', '未知': '⬜' };
// 色带颜色（与 app/src/main/res/values/colors.xml 的 status_* 逐字一致）
const BAND_COLOR = { '畅通': '#2E7D32', '缓行': '#F9A825', '拥堵': '#C62828', '严重拥堵': '#C62828', '未知': '#9E9E9E' };

// ---------------------------------------------------------------------------
// FNV-1a32（32 位无符号）
// offset = 0x811C9DC5 = 2166136261
// prime = 0x01000193 = 16777619
// hash = (hash XOR byte) * prime，取低 32 位（无符号回绕）
// ---------------------------------------------------------------------------
function fnv1a32(str) {
  let hash = 2166136261; // 0x811C9DC5
  const bytes = Buffer.from(str, 'utf8');
  for (let i = 0; i < bytes.length; i++) {
    hash = hash ^ bytes[i];
    hash = Math.imul(hash, 16777619); // 0x01000193，32 位有符号乘法即低 32 位回绕
    hash = hash >>> 0; // 保持 32 位无符号
  }
  return hash >>> 0;
}

// ---------------------------------------------------------------------------
// 小工具
// ---------------------------------------------------------------------------
function clampInt(v, lo, hi) {
  return Math.max(lo, Math.min(hi, v));
}

function emoji(status) {
  if (status === '严重拥堵' || status === '拥堵') return '🔴';
  if (status === '缓行') return '🟡';
  if (status === '畅通') return '🟢';
  return '⚪';
}

function label(status) {
  switch (status) {
    case '严重拥堵': return '严重拥堵';
    case '拥堵': return '拥堵';
    case '缓行': return '缓行';
    case '畅通': return '顺畅';
    default: return '未知';
  }
}

function normalizeStatus(raw) {
  if (raw == null) return '未知';
  if (raw.indexOf('严重拥堵') >= 0) return '严重拥堵';
  if (raw.indexOf('拥堵') >= 0) return '拥堵';
  if (raw.indexOf('缓行') >= 0) return '缓行';
  if (raw.indexOf('畅通') >= 0) return '畅通';
  return '未知';
}

function downgrade(status) {
  if (status === '缓行') return '畅通';
  if (status === '拥堵') return '缓行';
  return status;
}

// worstStatus：error!=null 返回 "未知"；否则取 segments 中等级最高者
function worstStatusOf(segments, error) {
  if (error != null) return '未知';
  let best = '未知';
  let bestRank = -1;
  for (const seg of segments) {
    const r = WORST_ORDER[seg.status] != null ? WORST_ORDER[seg.status] : 0;
    if (r > bestRank) {
      bestRank = r;
      best = seg.status;
    }
  }
  return best;
}

// congestedMeters：segments 中 status ∈ {拥堵, 严重拥堵} 的 distance 之和
function congestedMetersOf(segments) {
  let sum = 0;
  for (const s of (segments || [])) {
    if (s.status === '拥堵' || s.status === '严重拥堵') sum += s.distance;
  }
  return sum;
}

// 拥堵路段累加：同一路名的多个 tmc 分段要把米数加上去（不是"见过就丢"）。
// 用数组 + 线性查找保持**首次出现顺序**（镜像 Kotlin 的 LinkedHashMap）。
function accumulateRoad(list, name, meters) {
  if (name == null || name.length === 0) return;
  for (const r of list) {
    if (r.name === name) { r.meters += meters; return; }
  }
  list.push({ name: name, meters: meters });
}

// ---------------------------------------------------------------------------
// 1) mockDriving —— 镜像 MockClient.driving（确定性）
// ---------------------------------------------------------------------------
function mockDriving(route, date, hour) {
  const seed = fnv1a32(`${route.id}|${date}|${hour}`);
  const r1 = (seed % 10000) / 10000.0;
  const r2 = ((seed >>> 13) % 10000) / 10000.0;

  const distanceMeters = 14000 + Math.floor(r1 * 14000); // 14000–27999 米
  const baseSec = Math.floor(distanceMeters / MOCK_BASE_SPEED_MPS);
  let congestion = 1.0 + r2 * 0.6;
  if (PEAK_HOURS.has(hour)) congestion += 0.4; // 早晚高峰
  congestion = Math.min(congestion, 2.0); // 峰值 <= 2.0

  let overall;
  if (congestion < 1.15) overall = '畅通';
  else if (congestion < 1.45) overall = '缓行';
  else overall = '拥堵';

  const durationMin = clampInt(Math.round((baseSec * congestion) / 60), 20, 60);
  const durationSec = durationMin * 60;

  // 分段
  const nSeg = 2 + (seed % 3); // 2–4
  const downIndex = 1 + ((seed >>> 5) % (nSeg - 1)); // 与第 0 段不同的某段
  const segments = [];
  const congestedRoads = [];
  const base = Math.floor(distanceMeters / nSeg);
  let remainder = distanceMeters - base * nSeg;

  for (let index = 0; index < nSeg; index++) {
    let status;
    if (index === 0) status = overall; // 至少一段取整体状态，保证 worstStatus 一致
    else if (index === downIndex) status = downgrade(overall); // 降一级显真实
    else status = overall;

    const dist = remainder > 0 ? (remainder--, base + 1) : base;
    segments.push({ status: status, distance: dist });

    if (status === '拥堵' || status === '严重拥堵') {
      const road = ROAD_POOL[(seed + index) % ROAD_POOL.length];
      accumulateRoad(congestedRoads, road, dist);
    }
  }

  return {
    route: route,
    durationSec: durationSec,
    distanceMeters: distanceMeters,
    segments: segments,
    congestedRoads: congestedRoads,
    error: null,
    degraded: false,
    worstStatus: worstStatusOf(segments, null),
    congestedMeters: congestedMetersOf(segments),
    durationMin: Math.floor(durationSec / 60),
  };
}

// ---------------------------------------------------------------------------
// 2) parseAmapV5 —— 镜像 AmapClient.parseAmapV5（高德 v5 JSON -> RouteTraffic）
// ---------------------------------------------------------------------------
// 取某个 step 的 tmc 数组：**只读 step.tmcs 单一层级**（镜像 Kotlin AmapClient.tmcsOf）。
// 已用真实响应确证（sample/amap_v5_real.json：望京→天安门，19595 米 / 4833 秒 / 18 step / 196 tmc / 5 种状态）：
// v5 的 tmcs 挂在 step 下、与 cost 同级；step.cost 内只有 duration/tolls/toll_distance/toll_road/traffic_lights。
// 历史上兼容第三方 Apifox schema 的「回退 step.cost.tmcs」分支已删除。
function tmcsOf(step) {
  return step && Array.isArray(step.tmcs) ? step.tmcs : [];
}

function parseAmapV5(jsonTree, route) {
  const path = jsonTree &&
    jsonTree.route &&
    Array.isArray(jsonTree.route.paths) &&
    jsonTree.route.paths[0];
  if (!path) {
    return {
      route: route,
      durationSec: 0,
      distanceMeters: 0,
      segments: [],
      congestedRoads: [],
      error: '无可用路线',
      degraded: false,
      worstStatus: '未知',
      congestedMeters: 0,
      durationMin: 0,
    };
  }

  const distance = parseInt(path.distance, 10) || 0;
  const duration = parseInt((path.cost && path.cost.duration) || '0', 10) || 0;

  const segments = [];
  const congestedRoads = [];
  const steps = Array.isArray(path.steps) ? path.steps : [];
  for (const step of steps) {
    // 道路名：v5 为 road_name（旧 v3 为 road），防御式兼容
    const road = (step && (step.road_name || step.road)) || '';
    for (const t of tmcsOf(step)) {
      // 状态：v5 为 tmc_status（旧 v3 为 status）
      const raw = (t && (t.tmc_status || t.status)) || null;
      const status = normalizeStatus(raw);
      // 分段距离：v5 为 tmc_distance（旧 v3 为 distance）
      const dist = parseInt((t && (t.tmc_distance || t.distance)) || '0', 10) || 0;
      segments.push({ status: status, distance: dist });
      if (status === '拥堵' || status === '严重拥堵') {
        accumulateRoad(congestedRoads, road, dist);
      }
    }
  }

  return {
    route: route,
    durationSec: duration,
    distanceMeters: distance,
    segments: segments,
    congestedRoads: congestedRoads,
    error: null,
    degraded: false,
    worstStatus: worstStatusOf(segments, null),
    congestedMeters: congestedMetersOf(segments),
    durationMin: Math.floor(duration / 60),
  };
}

// ---------------------------------------------------------------------------
// 3) pickRecommended —— 镜像 TrafficUtils.pickRecommended
// ---------------------------------------------------------------------------
function pickRecommended(list) {
  const ok = (list || []).filter((r) => r.error == null);
  if (ok.length === 0) return null;
  ok.sort((a, b) => {
    if (a.durationSec !== b.durationSec) return a.durationSec - b.durationSec;
    return (REC_RANK[a.worstStatus] != null ? REC_RANK[a.worstStatus] : 4) -
           (REC_RANK[b.worstStatus] != null ? REC_RANK[b.worstStatus] : 4);
  });
  return ok[0];
}

// ---------------------------------------------------------------------------
// 3b) sortByDuration —— 镜像 TrafficUtils.sortByDuration
// 按耗时升序；error != null 的路线没有有效耗时，一律排最后；
// 耗时相同时按 statusRank 升序（更顺畅的排前面）。稳定排序：完全并列保持输入顺序。
// ---------------------------------------------------------------------------
function sortByDuration(list) {
  const rank = (s) => (REC_RANK[s] != null ? REC_RANK[s] : 4);
  return (list || []).slice().sort((a, b) => {
    const ae = a.error == null ? 0 : 1;
    const be = b.error == null ? 0 : 1;
    if (ae !== be) return ae - be;
    if (a.durationSec !== b.durationSec) return a.durationSec - b.durationSec;
    return rank(a.worstStatus) - rank(b.worstStatus);
  });
}

// ---------------------------------------------------------------------------
// 3c) bandCells —— 镜像 TrafficUtils.bandCells（通知与 App 共用的核心纯函数）
// ---------------------------------------------------------------------------
// 算法（两侧必须逐字对应）：
//   1. total = Σ segment.distance；total <= 0 或 cells <= 0 -> []
//   2. cellWidth = total / cells（浮点）
//   3. 分段按顺序占 [cursor, cursor+distance)，与每个格求重叠长度，按状态累加票数（float）
//   4. 每格取票数最大者；票数并列时取 statusRank 更大者（更堵，保守）
//   5. 空票格（分段总距离小于格宽等边界）：先向前找最近的非空格，找不到再向后找
// 用 Double 累加，避免整数截断；不用四舍五入，避免浮点误差造成漏判。
function bandCells(segments, cells) {
  if (!(cells > 0)) return [];
  const list = segments || [];
  let total = 0;
  for (const s of list) total += s.distance;
  if (total <= 0) return [];

  const cellWidth = total / cells;
  const votes = [];
  for (let i = 0; i < cells; i++) votes.push(new Map());

  let cursor = 0;
  for (const seg of list) {
    const segStart = cursor;
    const segEnd = cursor + seg.distance;
    if (!(seg.distance > 0)) { cursor = segEnd; continue; }
    for (let i = 0; i < cells; i++) {
      const cStart = i * cellWidth;
      const cEnd = (i + 1) * cellWidth;
      const overlap = Math.min(segEnd, cEnd) - Math.max(segStart, cStart);
      if (overlap > 0) {
        const m = votes[i];
        m.set(seg.status, (m.get(seg.status) || 0) + overlap);
      }
    }
    cursor = segEnd;
  }

  // 票数最大者；并列取更堵（statusRank 更大）
  const rankOf = (s) => (REC_RANK[s] != null ? REC_RANK[s] : 4);
  const out = new Array(cells).fill(null);
  for (let i = 0; i < cells; i++) {
    let best = null;
    let bestVotes = -1;
    for (const [status, v] of votes[i]) {
      if (v > bestVotes ||
          (v === bestVotes && best !== null && rankOf(status) > rankOf(best))) {
        best = status;
        bestVotes = v;
      }
    }
    out[i] = best;
  }

  // 空格回填：向前找最近非空格，再不行向后找；都没有 -> 未知
  for (let i = 0; i < cells; i++) {
    if (out[i] !== null) continue;
    let j = i - 1;
    while (j >= 0 && out[j] === null) j--;
    if (j >= 0) { out[i] = out[j]; continue; }
    let k = i + 1;
    while (k < cells && out[k] === null) k++;
    out[i] = k < cells ? out[k] : '未知';
  }
  return out;
}

// 色带单元 -> emoji 方块（通知栏用；纯文本，不依赖自定义布局）。单字符，不要拼多格。
function bandEmoji(status) {
  return BAND_EMOJI[status] != null ? BAND_EMOJI[status] : '⬜';
}

// 色带单元 -> colors.xml 的颜色（Node 侧给 hex，与 status_* 逐字一致）
function bandColorRes(status) {
  return BAND_COLOR[status] != null ? BAND_COLOR[status] : BAND_COLOR['未知'];
}

// ---------------------------------------------------------------------------
// 4a) formatMeters —— 镜像 TrafficUtils.formatMeters
// ---------------------------------------------------------------------------
function formatMeters(meters) {
  if (meters < 1000) return `${meters}米`;
  const km10 = Math.floor((meters + 50) / 100); // 整数四舍五入到 0.1 公里
  const whole = Math.floor(km10 / 10);
  const frac = km10 % 10;
  return frac === 0 ? `${whole}公里` : `${whole}.${frac}公里`;
}

// ---------------------------------------------------------------------------
// 4b) shortName —— 镜像 TrafficUtils.shortName
// ---------------------------------------------------------------------------
function shortName(name) {
  return name.length > 12 ? name.slice(0, 11) + '…' : name;
}

// ---------------------------------------------------------------------------
// 4c) maskKey —— 镜像 TrafficUtils.maskKey（Key 掩码：前 4 + 固定 4 个 * + 后 4）
// 空串 -> ''；长度 <= 8 -> '****'（前后 4 位会拼出完整 Key）；否则前 4 + '****' + 后 4。
// 掩码前先 trim，与 Prefs.setAmapKey 的 trim 一致。
// ---------------------------------------------------------------------------
function maskKey(key) {
  const k = (key == null ? '' : String(key)).trim();
  if (k.length === 0) return '';
  if (k.length <= 8) return '****';
  return k.slice(0, 4) + '****' + k.slice(-4);
}

// ---------------------------------------------------------------------------
// 4d) worstCongestedRoad —— 镜像 TrafficUtils.worstCongestedRoad
// 按 meters 取最大；空列表（= 无拥堵）返回 null。米数并列时保留**首次出现**的那条
// （只在严格更大时替换，与 Kotlin maxByOrNull 一致）。
// ---------------------------------------------------------------------------
function worstCongestedRoad(roads) {
  let best = null;
  for (const r of (roads || [])) {
    if (best === null || r.meters > best.meters) best = r;
  }
  return best;
}

// ---------------------------------------------------------------------------
// 4e) buildNotificationContent —— 镜像 TrafficUtils.buildNotificationContent
// 返回四槽位：{ title, subText, contentText, bigText }
// 降级提示不在本函数内（由 NotificationHelper 追加），与契约 §7 一致。
//
// 分工：title 讲「哪条、多久」，contentText 讲「多难受、堵在哪」，两者不重复。
//
// bigText 结构（自 2026-10 通知栏改版起）：每条路线 **2 行**
//   推荐行 `👉 {名} {durationMin}分 {状态词}[ 堵{km}][ 最堵{路名}]`（👉 代替状态圆点）
//   备选行 `{E} {名} {durationMin}分 {状态词}[ 堵{km}]`
//   色带行 NOTIF_BAND_CELLS 个 emoji 方块（不加空格，左端=出发地、右端=目的地）
//   错误路线 `⚪ {名} 没取到`（排最后，不画色带）
//   超过 MAX_NOTIFICATION_ROUTES 条：只显示前 3 条 + `另有 N 条更慢`
//
// 折行取舍（有意为之）：推荐那条多了「最堵{路名}」约 5 字，行宽 ~27 > 20，会折成两行。
// 可接受——色带已独立成行，折行只多占一行，不会吃掉色带。
//
// 降级取舍：degraded（任一结果）时 NotificationHelper 要追加末行提示，推荐那条**不显示路名**，
// 把它压回一行（3 条路线 6 行 + 提示 = 7 行）；路名此时只在 contentText 里出现。
// 降级判定用 `results.some(r => r.degraded)`，与 NotificationHelper 追加提示的条件同一口径。
// ---------------------------------------------------------------------------
// 单条路线的说明行：推荐那条用 👉 代替状态圆点（状态词仍在，颜色兜底不丢）
function routeLine(rt, isRecommended, showWorstRoad) {
  let s = isRecommended ? '👉 ' : `${emoji(rt.worstStatus)} `;
  s += `${rt.route.name} ${rt.durationMin}分 ${label(rt.worstStatus)}`;
  if (rt.congestedMeters > 0) {
    s += ` 堵${formatMeters(rt.congestedMeters)}`;
    if (showWorstRoad) {
      const worst = worstCongestedRoad(rt.congestedRoads);
      if (worst != null) s += ` 最堵${worst.name}`;
    }
  }
  return s;
}

// 色带行：格子之间不加空格
function bandLine(rt) {
  return bandCells(rt.segments || [], NOTIF_BAND_CELLS).map(bandEmoji).join('');
}

function buildNotificationContent(direction, results, timeLabel) {
  const dirLabel = direction === DIR_HOME ? '下班' : '上班';
  const sorted = sortByDuration(results);
  const recommended = pickRecommended(sorted);

  if (recommended == null) {
    // 全部失败（或无候选）
    return {
      title: `⚪ ${dirLabel}路况`,
      subText: timeLabel,
      contentText: '路况没取到，点开重试',
      bigText: '⚪ 路况没取到，点开重试',
    };
  }

  const title = `${emoji(recommended.worstStatus)} ${recommended.durationMin}分 · ${shortName(recommended.route.name)}`;
  const subText = `${dirLabel}路况 · ${timeLabel}`;

  // 折叠态（锁屏不下拉唯一能看的一行）：状态词 + 拥堵里程 + 最堵路名，不重复路线名/耗时
  let contentText = label(recommended.worstStatus);
  if (recommended.congestedMeters > 0) {
    contentText += ` · 堵${formatMeters(recommended.congestedMeters)}`;
    const worst = worstCongestedRoad(recommended.congestedRoads);
    if (worst != null) contentText += ` · 最堵${worst.name}`;
  } else if (recommended.distanceMeters > 0) {
    // 全程不堵时「堵X公里」无处可说，改说全程里程（否则锁屏正文只剩「顺畅」两个字）
    contentText += ` · 全程${formatMeters(recommended.distanceMeters)}`;
  }

  // 与 NotificationHelper 追加降级提示的条件一致（任一结果 degraded）
  const degraded = (results || []).some((r) => r.degraded);

  const lines = [];
  const shown = sorted.slice(0, MAX_NOTIFICATION_ROUTES);
  for (const rt of shown) {
    const isRecommended = rt === recommended;
    if (rt.error != null) {
      lines.push(`⚪ ${rt.route.name} 没取到`);
      continue;
    }
    lines.push(routeLine(rt, isRecommended, isRecommended && !degraded));
    const band = bandLine(rt);
    if (band.length > 0) lines.push(band);
  }

  const hidden = sorted.length - shown.length;
  // 降级时先裁掉「另有 N 条更慢」，把行数让给降级提示
  if (hidden > 0 && !degraded) lines.push(`另有 ${hidden} 条更慢`);

  return { title, subText, contentText, bigText: lines.join('\n') };
}

// ---------------------------------------------------------------------------
// 5) POI 搜索解析 —— 镜像 AmapClient.parsePoiSearch（高德 v3/place/text -> PoiItem[]）
// ---------------------------------------------------------------------------
// 为什么地址录入不再用 v3/geocode/geo：它是「结构化地址标准化」，对口语化输入会返回
// status:"1" 却解析到外省市（真实 Key 实测：中关村 -> 宁夏中卫、建国路88号 -> 新疆博乐、
// 望京SOHO -> 住宅区「望京」），没有任何错误信号。place/text 才是「找地方」。
//
// 高德对**空值字段**返回 JSON 数组字面量 `[]`（不是 null 也不是空串），如 "address":"[]"；
// org.json 的 optString 会把它取成字符串 "[]"，直接显示就会出现「[]」——故必须清洗。
function cleanAmapText(raw) {
  const v = (raw == null ? '' : String(raw)).trim();
  return v === '[]' || v === 'null' ? '' : v;
}

// 与 Kotlin String.toDoubleOrNull 对齐：只接受十进制字面量（拒绝 0x/Infinity/空串/NaN）
function parseCoordNumber(s) {
  const t = s.trim();
  if (!/^[+-]?(\d+(\.\d*)?|\.\d+)$/.test(t)) return null;
  const n = Number(t);
  return isFinite(n) ? n : null;
}

// "lon,lat" 合法性：经度 0–180、纬度 0–90（镜像 AmapClient.isLonLat）
function isLonLat(value) {
  if (typeof value !== 'string') return false;
  const parts = value.split(',');
  if (parts.length !== 2) return false;
  const lon = parseCoordNumber(parts[0]);
  const lat = parseCoordNumber(parts[1]);
  if (lon == null || lat == null) return false;
  return lon > 0 && lon < 180 && lat > 0 && lat < 90;
}

// 下拉列表第二行：`城市+区 · 类型首段`（镜像 AmapClient.poiSubtitle）
function poiSubtitle(poi) {
  const p = poi || {};
  const typeParts = String(p.type == null ? '' : p.type).split(';');
  const typeFirst = (typeParts.length > 0 ? typeParts[0] : '').trim();
  const city = String(p.cityName == null ? '' : p.cityName).trim();
  const district = String(p.district == null ? '' : p.district).trim();
  const address = String(p.address == null ? '' : p.address).trim();
  const region = city + district;
  const head = region.length > 0 ? region : address;
  if (head.length === 0 && typeFirst.length === 0) return '';
  if (typeFirst.length === 0) return head;
  if (head.length === 0) return typeFirst;
  return head + ' · ' + typeFirst;
}

// 过滤判据：**拿不到坐标的条目一律丢弃**（选中了却没坐标 = 回到旧 bug）
function parsePoiSearch(jsonTree) {
  if (!jsonTree || String(jsonTree.status) !== '1') return [];
  const pois = jsonTree.pois;
  if (!Array.isArray(pois)) return []; // 无结果时高德给 []；个别网关给 {} -> 同样视为空
  const out = [];
  for (const o of pois) {
    if (o == null || typeof o !== 'object') continue;
    const name = cleanAmapText(o.name);
    const location = cleanAmapText(o.location);
    if (name.length === 0 || !isLonLat(location)) continue;
    out.push({
      name: name,
      location: location,
      address: cleanAmapText(o.address),
      cityName: cleanAmapText(o.cityname),
      district: cleanAmapText(o.adname),
      type: cleanAmapText(o.type),
    });
  }
  return out;
}

// ---------------------------------------------------------------------------
// CLI
// ---------------------------------------------------------------------------
function main() {
  const args = process.argv.slice(2);
  const sampleRoute = { id: 'sample', name: '样例路线', direction: DIR_WORK };

  if (args.length > 0 && args[0] === '--poi') {
    const file = args[1] || path.join(__dirname, 'sample', 'amap_poi_zhongguancun.json');
    const json = JSON.parse(fs.readFileSync(file, 'utf8'));
    const list = parsePoiSearch(json);
    console.log(JSON.stringify(list.map((p) => Object.assign({}, p, { subtitle: poiSubtitle(p) })), null, 2));
    return;
  }

  if (args.length > 0 && args[0] === '--mock') {
    const opts = { id: 'r1', name: '走环线', dir: 0, date: '2025-05-12', hour: 8 };
    for (let i = 0; i < args.length; i++) {
      if (args[i] === '--id') opts.id = args[++i];
      else if (args[i] === '--name') opts.name = args[++i];
      else if (args[i] === '--dir') opts.dir = parseInt(args[++i], 10);
      else if (args[i] === '--date') opts.date = args[++i];
      else if (args[i] === '--hour') opts.hour = parseInt(args[++i], 10);
    }
    const route = { id: opts.id, name: opts.name, direction: opts.dir };
    const res = mockDriving(route, opts.date, opts.hour);
    console.log(JSON.stringify(res, null, 2));
    const content = buildNotificationContent(opts.dir, [res], '8:05');
    console.log(JSON.stringify(content, null, 2));
  } else {
    const file = args[0] || path.join(__dirname, 'sample', 'amap_v5_sample.json');
    const json = JSON.parse(fs.readFileSync(file, 'utf8'));
    const res = parseAmapV5(json, sampleRoute);
    console.log(JSON.stringify(res, null, 2));
    const content = buildNotificationContent(DIR_WORK, [res], '8:05');
    console.log(JSON.stringify(content, null, 2));
  }
}

module.exports = {
  MOCK_BASE_SPEED_MPS,
  DIR_WORK,
  DIR_HOME,
  ROAD_POOL,
  PEAK_HOURS,
  REC_RANK,
  WORST_ORDER,
  NOTIF_BAND_CELLS,
  DETAIL_BAND_CELLS,
  MAX_NOTIFICATION_ROUTES,
  BAND_EMOJI,
  BAND_COLOR,
  fnv1a32,
  mockDriving,
  parseAmapV5,
  pickRecommended,
  sortByDuration,
  bandCells,
  bandEmoji,
  bandColorRes,
  formatMeters,
  shortName,
  maskKey,
  worstCongestedRoad,
  buildNotificationContent,
  cleanAmapText,
  isLonLat,
  poiSubtitle,
  parsePoiSearch,
};

if (require.main === module) {
  main();
}
