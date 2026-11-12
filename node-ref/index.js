'use strict';

/**
 * 通勤路况 · 核心纯逻辑 Node 参考实现
 * ----------------------------------------------------------------
 * 本文件是安卓侧（app/...）核心纯逻辑的 1:1 镜像，算法、常量、输出契约
 * 以 node-ref/contract.md 为单一真相源，两侧必须逐字一致。
 *
 * 零第三方依赖，仅用 Node 内置模块（fs / path）。
 * 导出纯函数：mockDriving / parseAmapV5 / pickRecommended / sortByDuration
 *                / bandCells / bandEmoji / bandColorRes / colorRes / buildNotificationContent
 *                / worstCongestedRoad / slowMeters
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

// 色带格数：通知栏 14 格（独占一行，方块之间不加空格）。
// **格数是产品定的「看几段」的粒度，不是设备宽度的推算结果**：14 段能看出红黄分布，
// 又不至于细到读不出「哪一段红」。不随屏幕、字体、ROM 通知模板变化，换机型不重新标定。
// 一行放不下由系统从右往左省略，先丢色带尾段；代码不做任何宽度判定。
// App 详情页**已不使用格数**（改用 widget/BandView 按原始 tmc 分段等比例绘制）；
// DETAIL_BAND_CELLS=20 仅作历史规格保留：test.js 的 20 格用例 / verify_iter2 的三边常量核对仍引用它。
const NOTIF_BAND_CELLS = 14;
const DETAIL_BAND_CELLS = 20;
// 通知**折叠态**（锁屏）色带格数：4。与展开态的 14 分开，是因为两处要说的详略不一样：
// 锁屏只是「瞄一眼」，4 段足够判断堵在头还是尾；展开态才是给用户认真比几条路线用的。
// 与展开态一样，4 是产品粒度、不是设备宽度的推算结果，不随屏幕、字体、ROM 变化。
// 折叠态正文固定按「结论 → 两个半角空格 → 色带」输出，色带在行尾；窄屏或大字号下由系统
// 从右往左省略，先丢色带尾段，保住「拥堵」这个结论。代码不做任何宽度判定。
const NOTIF_BAND_CELLS_COLLAPSED = 4;
// 通知展开态最多显示几条路线：每条最多 2 行（说明行 + 色带行），3 条 = 6 行（+ title = 7 行，在预算内）。
const MAX_NOTIFICATION_ROUTES = 3;

// 色带 emoji：对齐高德路况图例的四级配色（绿畅通 / 黄缓行 / 橙拥堵 / 红严重拥堵 / 灰无数据）。
// 纯文本方块没有「深红」，故按色深递进用 🟧 表示拥堵、🟥 表示严重拥堵 —— 两档必须可区分。
// 需在设备 NotoColorEmoji.ttf 内：🟩 U+1F7E9 / 🟨 U+1F7E8 / 🟧 U+1F7E7 / 🟥 U+1F7E5 / ⬜ U+2B1C
const BAND_EMOJI = { '畅通': '🟩', '缓行': '🟨', '拥堵': '🟧', '严重拥堵': '🟥', '未知': '⬜' };
// 色带 / 折线**填充色**（与 app/src/main/res/values/colors.xml 的 status_* 逐字一致）。
// 对齐高德导航 App 的观感：更亮、更饱和。只用于大面积色块（色带 / 地图折线），不要给文字用。
const BAND_COLOR = { '畅通': '#1BC34B', '缓行': '#FF9F00', '拥堵': '#FF3B30', '严重拥堵': '#B71C1C', '未知': '#9E9E9E' };
// **文字前景色**（与 colors.xml 的 status_*_text 逐字一致）：保持深色调，保证浅底上的对比度。
// 缓行原为 #F9A825（白底约 2:1），这里改成深琥珀 #B26A00。
const TEXT_COLOR = { '畅通': '#2E7D32', '缓行': '#B26A00', '拥堵': '#C62828', '严重拥堵': '#8E0000', '未知': '#757575' };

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
    // 未配 Key 时地图页也要有线可画：与 Kotlin MockClient.buildPolylineSegments 逐字对应
    polylineSegments: mockPolylineSegments(segments, seed, route.originCoord),
    error: null,
    degraded: false,
    worstStatus: worstStatusOf(segments, null),
    congestedMeters: congestedMetersOf(segments),
    durationMin: Math.floor(durationSec / 60),
  };
}

// mock 折线：每个分段 3 个确定性虚构点（只由 seed 决定）。坐标以起点坐标为基准
// （没有起点坐标时才用北京附近），避免「标记在厦门、折线在北京」；degraded=true 时 UI 会提示「模拟数据」。
function mockPolylineSegments(segments, seed, originCoord) {
  if (!segments || segments.length === 0) return [];
  let baseLng = 116.40 + (seed % 1000) / 10000.0;
  let baseLat = 39.90 + ((seed >>> 10) % 1000) / 10000.0;
  if (isLonLat(originCoord)) {
    const parts = String(originCoord).split(',');
    baseLng = Number(parts[0].trim());
    baseLat = Number(parts[1].trim());
  }
  let cursor = 0;
  return segments.map((seg) => {
    const points = [];
    for (let k = 0; k < 3; k++) {
      const n = cursor + k;
      points.push(
        (baseLng + n * 0.003).toFixed(6) + ',' + (baseLat + n * 0.002).toFixed(6)
      );
    }
    cursor += 3;
    return { status: seg.status, points: points };
  });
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
      polylineSegments: [],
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
  const polylineSegments = [];
  const steps = Array.isArray(path.steps) ? path.steps : [];
  for (const step of steps) {
    // 道路名：v5 为 road_name（旧 v3 为 road），防御式兼容
    const road = (step && (step.road_name || step.road)) || '';
    const tmcs = tmcsOf(step);
    let tmcPolyCount = 0;
    for (const t of tmcs) {
      // 状态：v5 为 tmc_status（旧 v3 为 status）
      const raw = (t && (t.tmc_status || t.status)) || null;
      const status = normalizeStatus(raw);
      // 分段距离：v5 为 tmc_distance（旧 v3 为 distance）
      const dist = parseInt((t && (t.tmc_distance || t.distance)) || '0', 10) || 0;
      segments.push({ status: status, distance: dist });
      if (status === '拥堵' || status === '严重拥堵') {
        accumulateRoad(congestedRoads, road, dist);
      }

      // 染色优先用 tmc 自带折线：实测真实 v5 响应里 tmc_polyline 与 tmc_status 成对返回，
      // 天然能把「哪一段堵」精确落到坐标上，不需要按距离插值。
      // 比按 step 取最堵状态染色精确得多（一个 step 通常含多个路况段）。
      const tmcPoints = pointsOf(t, 'tmc_polyline');
      if (tmcPoints.length >= 2) {
        polylineSegments.push({ status: status, points: tmcPoints });
        tmcPolyCount++;
      }
    }

    // 兜底：整个 step 一条 tmc 折线都没有时，用 step 自己的 polyline + 该 step 最堵状态。
    // 没有这层兜底，某些响应会一条线都画不出来（地图上只剩标记）。
    if (tmcPolyCount === 0) {
      const stepPoints = pointsOf(step, 'polyline');
      if (stepPoints.length >= 2) {
        polylineSegments.push({ status: stepWorstStatus(tmcs), points: stepPoints });
      }
    }
  }

  return {
    route: route,
    durationSec: duration,
    distanceMeters: distance,
    segments: segments,
    congestedRoads: congestedRoads,
    polylineSegments: polylineSegments,
    error: null,
    degraded: false,
    worstStatus: worstStatusOf(segments, null),
    congestedMeters: congestedMetersOf(segments),
    durationMin: Math.floor(duration / 60),
  };
}

// 从 obj 里取某个折线字段（tmc_polyline 优先 / polyline 兜底）并转成合法点列表。
// 高德空值可能回 '[]' 或空串，统一清洗；非法点直接丢弃（镜像 Kotlin AmapClient.pointsOf）。
function pointsOf(obj, field) {
  if (obj == null || typeof obj !== 'object') return [];
  const raw = cleanAmapText(obj[field]);
  if (raw.length === 0) return [];
  return raw.split(';').map((s) => s.trim()).filter((s) => isLonLat(s));
}

// step 内最堵的 tmc 状态；无 tmc -> 未知。等级与 worstStatus 一致（严重拥堵 4 > 拥堵 3 > 缓行 2 > 畅通 1 > 未知 0），
// 并列保留首次出现（严格大于才替换）。镜像 Kotlin AmapClient.stepWorstStatus。
const STEP_STATUS_RANK = { '严重拥堵': 4, '拥堵': 3, '缓行': 2, '畅通': 1, '未知': 0 };
function stepWorstStatus(tmcs) {
  if (!Array.isArray(tmcs) || tmcs.length === 0) return '未知';
  let best = '未知';
  let bestRank = -1;
  for (const t of tmcs) {
    const raw = (t && (t.tmc_status || t.status)) || null;
    const status = normalizeStatus(raw);
    const rank = STEP_STATUS_RANK[status] != null ? STEP_STATUS_RANK[status] : 0;
    if (rank > bestRank) {
      best = status;
      bestRank = rank;
    }
  }
  return best;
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

// 色带单元 -> **填充色**（色带 / 地图折线用；Node 侧无法引用资源 id，返回与 status_* 逐字一致的 hex）
function bandColorRes(status) {
  return BAND_COLOR[status] != null ? BAND_COLOR[status] : BAND_COLOR['未知'];
}

// 状态 -> **文字前景色**（详情页状态行用；镜像 Kotlin TrafficUtils.colorRes 的 status_*_text）
function colorRes(status) {
  return TEXT_COLOR[status] != null ? TEXT_COLOR[status] : TEXT_COLOR['未知'];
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
// 4e) statusLine —— 镜像 TrafficUtils.statusLine
// 状态行：`{状态词}[ · 堵{km}][ · 最堵{路名}]`。无拥堵 -> 只有状态词；
// 有拥堵但路名缺失 -> 只有「堵{km}」，不出现半截的「最堵」。
// App 详情页折叠态直接用；通知里只用于**单条路线的展开态那一行**（那时折行不掉信息）。
// 通知折叠态用 statusShort（同前两段、无路名），展开态多路线行用 notifRowLine（也无路名）。
// ---------------------------------------------------------------------------
function statusLine(rt) {
  let s = label(rt.worstStatus);
  if (rt.congestedMeters > 0) {
    s += ` · 堵${formatMeters(rt.congestedMeters)}`;
    const worst = worstCongestedRoad(rt.congestedRoads);
    if (worst != null) s += ` · 最堵${worst.name}`;
  }
  return s;
}

// ---------------------------------------------------------------------------
// 4f) buildNotificationContent —— 镜像 TrafficUtils.buildNotificationContent
// 返回四槽位：{ title, subText, contentText, bigText }
// 降级提示不在本函数内（由 NotificationHelper 追加），与契约 §7 一致。
// 逐字规格见 docs/notification-copy-spec.md（该文案链的唯一真相源）。
//
// 三个原则 + 一条基准：
// 1. 一个槽位只说一件事，且说这件事的那一半 —— title 说「谁 + 多久」，折叠态说「多难受」，展开态说「其他选项 + 堵在哪」。
// 2. 凡是两种状态都能看到的信息只写在 title 里 —— 展开态走 BigTextStyle，contentText 会被 bigText 顶掉。
//    所以「上班还是下班」只能放 title。
// 3. 结论在前、颜色在后 —— 通知栏从右往左省略，丢色带尾段可以忍，丢「拥堵」这个词不行。
// 基准：**通知链不做任何宽度判定** —— 不按像素算一行能放几个字、不按设备决定输出几格。
//    只输出固定的字段顺序，一行放不下交给系统省略；格数是产品定的分段粒度，与设备无关。
//
// title = `{方向} {路线名全名} {n}分`（如 `上班 海翔大道 27分`），**没有状态 emoji**：
// 折叠态第二行已经有「状态词 + 色带」两个颜色信号。**方向钉在第 1 个字段**：通知栏从右往左省略，
// 名字尾部和耗时可能被吃掉，方向在最前面就永远保得住。路线名全名、不主动截断、不做宽度自检。
// subText 固定空串（槽位停用）：Android 12+ 把 subText 与 title 挤同一行，停用后整行归 title。
//
// contentText（仅折叠态 / 锁屏）：`{状态词} · [{路名}]{里程}` + 两个半角空格 + NOTIF_BAND_CELLS_COLLAPSED 格色带。
// 色带在**行尾**；色带为空（无分段 / 总距离 0）时退化为纯文字，行尾不留空格。锁屏不再出现总里程。
//
// bigText 按 shown.size 分两种行格式（只看这一个数，含失败路线）：
//   shown.size == 1 -> notifSingleLine(rt)（畅通→`全程没有堵点`，其余→statusShort(rt)）+ 换行 + 14 格色带（共 2 行）
//   shown.size >= 2 -> 每条 `{名} {n}分 {状态}[ {里程}]` + 换行 + 14 格色带（每条 2 行）
// 两种格式都不放状态 emoji；错误路线 `⚪ {名} 没取到` 只占 1 行、不画色带、排最后；
// 超过 MAX_NOTIFICATION_ROUTES 条：前 3 条 + `另有 N 条更慢`（降级时该行被裁掉）。
//
// 「推荐」标识已取消：按耗时排序后第一条就是最快的，排序本身即推荐，不再加箭头前缀。
//
// 行数：1/2/3 条 = 3/5/7 行（含 title），3 条时从旧方案的 10 行降下来，色带不会被系统截掉。
//
// 降级：本函数不为降级删任何内容；唯一保留的降级裁剪是「另有 N 条更慢」——
// 降级时 NotificationHelper 要多占一行提示。判定口径必须与 NotificationHelper 追加提示的条件一致
// （`results.some(r => r.degraded)`）。
// ---------------------------------------------------------------------------

// 估算**纯文字行**的显示宽度（汉字/全角=1，ASCII=0.5；按 UTF-16 码元逐个计数，与 Kotlin 的 Char 循环一致）
// 只用于详情页路段清单（ROADS_LINE_MAX_WIDTH）的截断判定，不参与输出；
// **通知链上不再有任何调用者**：通知文案不做宽度判定，格数是产品粒度、不是量出来的。
// **绝不要拿它量色带**：一个 🟩 是代理对算 2.0，与视觉宽度不是一回事；色带格数不进这个函数。
function displayWidth(s) {
  let w = 0;
  for (let i = 0; i < s.length; i++) w += s.charCodeAt(i) < 0x80 ? 0.5 : 1;
  return w;
}

// 折叠态正文主体：`{状态词}[ · 堵{公里}]`。与 statusLine 只差一处：不拼「最堵{路名}」
// （锁屏这行固定是「结论 → 两个空格 → 色带」，路名是第五个信息、又是最先被系统省略的尾段，
//   加上去没有价值；展开态多路线行同理，见 notifRowLine）。
// 缓行里程：仅统计 segments 中 status === '缓行' 的 distance 之和。
// 不改数据模型、不改 congestedMeters 的语义（后者只统计拥堵 / 严重拥堵）。
// 缓行段不记录路名，故拼进文案时也不带路名。镜像 Kotlin TrafficUtils.slowMeters。
function slowMeters(segments) {
  let sum = 0;
  for (const s of (segments || [])) {
    if (s.status === '缓行') sum += s.distance;
  }
  return sum;
}

// 折叠态正文主体 + 展开态单路线行：**同一函数**。
// `{状态词} · [{路名}]{里程}`（路名与里程紧贴，中间不加空格）。
// 缓行与拥堵统一句式（用户拍板）：都走「状态 · 里程」，不再写「堵」字（状态词已说清这串数字是什么）。
// 里程 m：congestedMeters > 0 -> 拥堵分支（取 worstCongestedRoad 路名）；
//         worstStatus === '缓行' -> 缓行里程 slowMeters；其余 -> 0。
// 路名缺位（congestedRoads 空 / 路名为空串）退化为 `{状态词} · {里程}`，句式不变。
// 与 Kotlin TrafficUtils.statusShort 逐字对应。
function statusShort(rt) {
  let s = label(rt.worstStatus);
  const m = rt.congestedMeters > 0 ? rt.congestedMeters
    : rt.worstStatus === '缓行' ? slowMeters(rt.segments) : 0;
  if (m > 0) {
    s += ' · ';
    const road = worstCongestedRoad(rt.congestedRoads);
    if (road != null && road.name != null && road.name.length > 0) s += road.name;
    s += formatMeters(m);
  }
  return s;
}

// 展开态、只有 1 条路线时的那一行：与折叠态同源（同一个 statusShort）。
//   畅通（worstStatus === '畅通'）-> `全程没有堵点`；其余 -> statusShort(rt)。
// 过去「无拥堵一律『全程没有堵点』」会让纯缓行路线误报「全程没有堵点」—— 缓行也是堵的一种。
// 改为「只有畅通才报全通畅」，缓行走 statusShort 输出 `缓行 · 800米`，消除误报。
function notifSingleLine(rt) {
  return rt.worstStatus === '畅通' ? '全程没有堵点' : statusShort(rt);
}

// 展开态、2 条及以上时每条路线的那一行：`{名} {n}分 {状态}[ {里程}]`
// 字段之间全部一个半角空格（表格行，` · ` 每个多花 1 字）。
// 与 statusShort 共用同一个里程 m（含缓行里程）：缓行也给里程；不含「堵」字、不带路名。
// 与 Kotlin TrafficUtils.notifRowLine 逐字对应。
function notifRowLine(rt) {
  let s = `${rt.route.name} ${rt.durationMin}分 ${label(rt.worstStatus)}`;
  const m = rt.congestedMeters > 0 ? rt.congestedMeters
    : rt.worstStatus === '缓行' ? slowMeters(rt.segments) : 0;
  if (m > 0) s += ` ${formatMeters(m)}`;
  return s;
}

// 色带行：格子之间不加空格。cells 默认 14（展开态），折叠态传 NOTIF_BAND_CELLS_COLLAPSED（4）。
function bandLine(rt, cells = NOTIF_BAND_CELLS) {
  return bandCells(rt.segments || [], cells).map(bandEmoji).join('');
}

function buildNotificationContent(direction, results, timeLabel) {
  const dirLabel = direction === DIR_HOME ? '下班' : '上班';
  const sorted = sortByDuration(results);
  const recommended = pickRecommended(sorted);

  if (recommended == null) {
    // 全部失败（或无候选）：行为不变
    return {
      title: `⚪ ${dirLabel}路况`,
      subText: '',
      contentText: '路况没取到，点开重试',
      bigText: '⚪ 路况没取到，点开重试',
    };
  }

  // 方向只放得进 title：展开态里 contentText 不渲染
  const title = `${dirLabel} ${recommended.route.name} ${recommended.durationMin}分`;
  // subText 停用（恒空串）
  const subText = '';

  // 折叠态正文：结论在前、色带在后；色带为空时行尾不留空格
  const bandCollapsed = bandLine(recommended, NOTIF_BAND_CELLS_COLLAPSED);
  const head = statusShort(recommended);
  const contentText = bandCollapsed.length === 0 ? head : `${head}  ${bandCollapsed}`;

  // 与 NotificationHelper 追加降级提示的条件一致（任一结果 degraded）
  const degraded = (results || []).some((r) => r.degraded);

  const lines = [];
  const shown = sorted.slice(0, MAX_NOTIFICATION_ROUTES);
  // 行格式只看条目数（含失败路线）：只剩一条成功、另一条失败时，成功那条也必须带名字
  const multi = shown.length >= 2;
  for (const rt of shown) {
    if (rt.error != null) {
      lines.push(`⚪ ${rt.route.name} 没取到`);
      continue;
    }
    lines.push(multi ? notifRowLine(rt) : notifSingleLine(rt));
    const band = bandLine(rt);
    if (band.length > 0) lines.push(band);
  }

  const hidden = sorted.length - shown.length;
  // 降级时裁掉「另有 N 条更慢」，把行数让给降级提示（唯一保留的降级裁剪）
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
  NOTIF_BAND_CELLS_COLLAPSED,
  DETAIL_BAND_CELLS,
  MAX_NOTIFICATION_ROUTES,
  BAND_EMOJI,
  BAND_COLOR,
  TEXT_COLOR,
  fnv1a32,
  mockDriving,
  parseAmapV5,
  pickRecommended,
  sortByDuration,
  bandCells,
  bandEmoji,
  bandColorRes,
  colorRes,
  formatMeters,
  shortName,
  maskKey,
  worstCongestedRoad,
  slowMeters,
  statusLine,
  statusShort,
  notifSingleLine,
  notifRowLine,
  bandLine,
  displayWidth,
  buildNotificationContent,
  cleanAmapText,
  isLonLat,
  poiSubtitle,
  parsePoiSearch,
};

if (require.main === module) {
  main();
}
