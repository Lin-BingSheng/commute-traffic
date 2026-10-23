'use strict';

/**
 * 通勤路况 · 核心纯逻辑 Node 参考实现
 * ----------------------------------------------------------------
 * 本文件是安卓侧（app/...）核心纯逻辑的 1:1 镜像，算法、常量、输出契约
 * 以 node-ref/contract.md 为单一真相源，两侧必须逐字一致。
 *
 * 零第三方依赖，仅用 Node 内置模块（fs / path）。
 * 导出 7 个纯函数：mockDriving / parseAmapV5 / pickRecommended / buildNotificationContent
 *                + 文案工具 formatMeters / shortName / maskKey
 * 另含 FNV-1a32。
 * CLI：
 *   node index.js sample/amap_v5_sample.json            # 解析 v5 样例（step.tmcs 单一层级）
 *   node index.js sample/amap_v5_real.json               # 解析真实响应（196 个 tmc 分段）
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
      if (congestedRoads.indexOf(road) < 0) congestedRoads.push(road);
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
      if ((status === '拥堵' || status === '严重拥堵') &&
          road.length > 0 &&
          congestedRoads.indexOf(road) < 0) {
        congestedRoads.push(road);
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
// 4d) buildNotificationContent —— 镜像 TrafficUtils.buildNotificationContent
// 返回四槽位：{ title, subText, contentText, bigText }
// 降级提示不在本函数内（由 NotificationHelper 追加），与契约 §7 一致。
// ---------------------------------------------------------------------------
function buildNotificationContent(direction, results, timeLabel) {
  const dirLabel = direction === DIR_HOME ? '下班' : '上班';
  const recommended = pickRecommended(results);

  if (recommended == null) {
    // 全部失败（或无候选）
    return {
      title: `⚪ ${dirLabel}路况`,
      subText: timeLabel,
      contentText: '路况没取到，点开重试',
      bigText: '⚪ 路况没取到，点开重试',
    };
  }

  const others = (results || []).filter((r) => r !== recommended);

  const title = `${emoji(recommended.worstStatus)} ${recommended.durationMin}分 · ${shortName(recommended.route.name)}`;
  const subText = `${dirLabel}路况 · ${timeLabel}`;

  let contentText;
  if (others.length === 0) {
    contentText = `全程${formatMeters(recommended.distanceMeters)} · 一路${label(recommended.worstStatus)}`;
  } else {
    const bestAlt = pickRecommended(others) || others[0];
    if (bestAlt.error != null) {
      contentText = `备选 ${bestAlt.route.name} 查询失败`;
    } else {
      contentText = `备选 ${emoji(bestAlt.worstStatus)}${bestAlt.route.name} ${bestAlt.durationMin}分 · ${label(bestAlt.worstStatus)}`;
    }
  }

  const lines = [];
  const single = others.length === 0;
  let head = `${emoji(recommended.worstStatus)} 建议走【${recommended.route.name}】${recommended.durationMin}分 · ${label(recommended.worstStatus)}`;
  if (single) head += ` · 全程${formatMeters(recommended.distanceMeters)}`;
  if (recommended.congestedMeters > 0) head += ` · 堵${formatMeters(recommended.congestedMeters)}`;
  lines.push(head);

  for (const rt of others) {
    if (rt.error != null) {
      lines.push(`⚪ 【${rt.route.name}】查询失败`);
    } else {
      // 层级标记统一用可见符号 "›"（U+203A），不用空白做层级缩进：
      // 行首空白不保证占位 —— 实测 U+3000 与半角空格在行首均不占宽（行内空格正常），故改用可见符号。
      let l = `› 备选【${rt.route.name}】${rt.durationMin}分 · ${label(rt.worstStatus)}`;
      if (rt.congestedMeters > 0) l += ` · 堵${formatMeters(rt.congestedMeters)}`;
      lines.push(l);
    }
  }

  return { title, subText, contentText, bigText: lines.join('\n') };
}

// ---------------------------------------------------------------------------
// CLI
// ---------------------------------------------------------------------------
function main() {
  const args = process.argv.slice(2);
  const sampleRoute = { id: 'sample', name: '样例路线', direction: DIR_WORK };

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
  fnv1a32,
  mockDriving,
  parseAmapV5,
  pickRecommended,
  formatMeters,
  shortName,
  maskKey,
  buildNotificationContent,
};

if (require.main === module) {
  main();
}
