'use strict';

// ============================================================================
// 通勤路况 · 核心纯逻辑 Node 参考实现
// 与安卓侧 net/MockClient.kt / net/AmapClient.kt(parseAmapV5) / util/TrafficUtils.kt
// 算法、常量、输出契约完全一致。单一真相源见 contract.md。
// 零第三方依赖，仅用 Node 内置模块（Buffer / fs / Math / assert 等）。
// ============================================================================

// ---- 共享常量（与安卓 Models.kt / TrafficUtils.kt 一致） ----
const DIR_WORK = 0;
const DIR_HOME = 1;
const FREE_FLOW_SPEED = 12.0; // 米/秒 ≈ 43km/h，自由流速度

const STATUS_ORDER = { '严重拥堵': 4, '拥堵': 3, '缓行': 2, '畅通': 1, '未知': 0 };
const EMOJI = { '严重拥堵': '🔴', '拥堵': '🔴', '缓行': '🟡', '畅通': '🟢', '未知': '⚪' };
const LABEL = { '严重拥堵': '严重拥堵', '拥堵': '拥堵', '缓行': '缓行', '畅通': '顺畅', '未知': '未知' };

const ROAD_POOL = ['城市快速路', '环线高架', '主干道', '某大桥', '隧道'];
const PEAK_HOURS = new Set([7, 8, 17, 18]);

// ---- FNV-1a32（32 位无符号） ----
function fnv1a32(str) {
  let hash = 2166136261 >>> 0;
  const bytes = Buffer.from(str, 'utf8');
  for (let i = 0; i < bytes.length; i++) {
    hash = (hash ^ bytes[i]) >>> 0;
    hash = Math.imul(hash, 16777619) >>> 0;
  }
  return hash >>> 0;
}

// ---- 确定性 mock ----
function mockDistance(r1) {
  return 14000 + Math.floor(r1 * 14000); // 14000–28000 米
}
function mockCongestion(r2, hour) {
  let c = 1.0 + r2 * 0.6;
  if (PEAK_HOURS.has(hour)) c += 0.4;
  return Math.min(c, 2.0); // clamp <= 2.0
}
function overallStatus(congestion) {
  if (congestion < 1.15) return '畅通';
  if (congestion < 1.45) return '缓行';
  return '拥堵';
}
function downgrade(status) {
  // 畅通→保留，缓行→畅通，拥堵→缓行；其余保留
  if (status === '缓行') return '畅通';
  if (status === '拥堵') return '缓行';
  return status;
}
function clampInt(v, lo, hi) {
  return Math.max(lo, Math.min(hi, v));
}

function buildSegments(seed, distanceMeters, overall) {
  const nSeg = 2 + (seed % 3); // 2–4 段
  const segments = [];
  const congested = [];
  const downIndex = nSeg > 1 ? 1 + ((seed >>> 5) % (nSeg - 1)) : 1;
  const base = Math.floor(distanceMeters / nSeg);
  let remainder = distanceMeters - base * nSeg;
  for (let index = 0; index < nSeg; index++) {
    let status;
    if (index === 0) status = overall; // 至少一段取整体状态，保证 worstStatus 一致
    else if (index === downIndex) status = downgrade(overall); // 随机选一段降一级显真实
    else status = overall;
    const dist = (remainder > 0) ? (remainder--, base + 1) : base;
    segments.push({ status, distance: dist });
    if (status === '拥堵' || status === '严重拥堵') {
      const road = ROAD_POOL[(seed + index) % ROAD_POOL.length];
      if (!congested.includes(road)) congested.push(road);
    }
  }
  return { segments, congestedRoads: congested };
}

function mockDriving(route, date, hour) {
  const seed = fnv1a32(`${route.id}|${date}|${hour}`);
  const r1 = (seed % 10000) / 10000;
  const r2 = ((seed >>> 13) % 10000) / 10000;

  const distanceMeters = mockDistance(r1);
  const baseSec = Math.floor(distanceMeters / FREE_FLOW_SPEED);
  const congestion = mockCongestion(r2, hour);
  const overall = overallStatus(congestion);

  const durationMin = clampInt(Math.round(baseSec * congestion / 60), 20, 60);
  const durationSec = durationMin * 60;

  const { segments, congestedRoads } = buildSegments(seed, distanceMeters, overall);

  return makeRouteTraffic(route, {
    durationSec,
    distanceMeters,
    segments,
    congestedRoads,
    error: null,
    degraded: false
  });
}

// ---- 高德 v5 解析（纯函数，输入为已解析的 JSON 对象） ----
function normalizeStatus(raw) {
  if (raw == null) return '未知';
  const s = raw.toString();
  if (s.indexOf('严重拥堵') >= 0) return '严重拥堵';
  if (s.indexOf('拥堵') >= 0) return '拥堵';
  if (s.indexOf('缓行') >= 0) return '缓行';
  if (s.indexOf('畅通') >= 0) return '畅通';
  return '未知';
}

function parseAmapV5(jsonObj, route) {
  const routeObj = jsonObj && jsonObj.route;
  const paths = routeObj && routeObj.paths;
  const path = (paths && paths.length > 0) ? paths[0] : null;
  if (!path) return makeRouteTraffic(route, { error: '无可用路线' });

  const distance = parseInt(path.distance, 10) || 0;
  const cost = path.cost || {};
  const duration = parseInt(cost.duration, 10) || 0;

  const segments = [];
  const congested = [];
  const steps = path.steps || [];
  for (let i = 0; i < steps.length; i++) {
    const step = steps[i] || {};
    const road = step.road || '';
    const tmcs = step.tmcs || [];
    for (let j = 0; j < tmcs.length; j++) {
      const t = tmcs[j] || {};
      const rawStatus = (t.tmc_status != null) ? t.tmc_status : (t.status != null ? t.status : '');
      const status = normalizeStatus(rawStatus);
      const dist = parseInt(t.distance, 10) || 0;
      segments.push({ status, distance: dist });
      if ((status === '拥堵' || status === '严重拥堵') && road && !congested.includes(road)) {
        congested.push(road);
      }
    }
  }
  return makeRouteTraffic(route, {
    durationSec: duration,
    distanceMeters: distance,
    segments,
    congestedRoads: congested,
    error: null,
    degraded: false
  });
}

// ---- RouteTraffic 构造（镜像 Kotlin data class 的派生字段） ----
function makeRouteTraffic(route, opts) {
  const rt = {
    route,
    durationSec: opts.durationSec || 0,
    distanceMeters: opts.distanceMeters || 0,
    segments: opts.segments || [],
    congestedRoads: opts.congestedRoads || [],
    error: opts.error || null,
    degraded: !!opts.degraded
  };
  Object.defineProperty(rt, 'worstStatus', {
    enumerable: true,
    get() {
      if (this.error != null) return '未知';
      let best = '未知';
      let bestRank = -1;
      for (const s of this.segments) {
        const r = STATUS_ORDER[s.status] !== undefined ? STATUS_ORDER[s.status] : 0;
        if (r > bestRank) { bestRank = r; best = s.status; }
      }
      return best;
    }
  });
  Object.defineProperty(rt, 'extraMin', {
    enumerable: true,
    get() {
      if (this.error != null || this.distanceMeters <= 0) return 0;
      const freeSec = Math.floor(this.distanceMeters / FREE_FLOW_SPEED);
      return Math.max(0, this.durationSec - freeSec) / 60 | 0;
    }
  });
  Object.defineProperty(rt, 'durationMin', {
    enumerable: true,
    get() { return (this.durationSec / 60) | 0; }
  });
  return rt;
}

// ---- 推荐 ----
function statusRank(s) {
  return s === '畅通' ? 0 : s === '缓行' ? 1 : s === '拥堵' ? 2 : s === '严重拥堵' ? 3 : 4;
}
function pickRecommended(list) {
  const ok = (list || []).filter(r => r.error == null);
  if (ok.length === 0) return null;
  let best = ok[0];
  for (let k = 1; k < ok.length; k++) {
    const r = ok[k];
    if (r.durationSec < best.durationSec ||
        (r.durationSec === best.durationSec && statusRank(r.worstStatus) < statusRank(best.worstStatus))) {
      best = r;
    }
  }
  return best;
}

// ---- 通知文案（纯函数） ----
function buildNotificationText(direction, results) {
  const lines = (results || []).map(rt => {
    if (rt.error != null) {
      return `⚠️ ${rt.route.name}：获取失败`;
    }
    const emoji = EMOJI[rt.worstStatus] || '⚪';
    const label = LABEL[rt.worstStatus] || '未知';
    const extra = rt.extraMin > 0 ? `（多${rt.extraMin}分）` : '';
    return `${emoji} ${rt.route.name} ${rt.durationMin}分·${label}${extra}`;
  });
  const recommended = pickRecommended(results);
  if (recommended != null) {
    lines.push(`👉 推荐走${recommended.route.name}`);
  }
  return lines.join('\n');
}

// ---- CLI 辅助 ----
function makeRoute(id, name, direction) {
  return {
    id: id || 'route',
    name: name || '未命名路线',
    direction: (direction === undefined) ? DIR_WORK : direction,
    originText: '', destText: '', originCoord: '', destCoord: '', waypointsText: '', waypointsCoord: ''
  };
}

function summarize(rt) {
  return {
    name: rt.route.name,
    durationMin: rt.durationMin,
    worstStatus: rt.worstStatus,
    distanceMeters: rt.distanceMeters,
    congestedRoads: rt.congestedRoads,
    degraded: rt.degraded,
    error: rt.error
  };
}

function runCli(argv) {
  const args = argv.slice(2);
  if (args.includes('--mock')) {
    const get = (k) => { const i = args.indexOf(k); return i >= 0 ? args[i + 1] : null; };
    const id = get('--id') || 'r1';
    const name = get('--name') || '走环线';
    const dir = parseInt(get('--dir') || '0', 10) || 0;
    const date = get('--date') || new Date().toISOString().slice(0, 10);
    const hour = parseInt(get('--hour') || '8', 10) || 0;
    const rt = mockDriving(makeRoute(id, name, dir), date, hour);
    console.log('=== mock 模式 ===');
    console.log('route    :', rt.route.name, '(', rt.route.id, ')');
    console.log('date/hour:', date, hour);
    console.log('summary  :', JSON.stringify(summarize(rt)));
    console.log('--- 通知文案 ---');
    console.log(buildNotificationText(dir, [rt]));
    return;
  }
  const fileArg = args.find(a => a && !a.startsWith('--'));
  if (fileArg) {
    const fs = require('fs');
    const text = fs.readFileSync(fileArg, 'utf8');
    const jsonObj = JSON.parse(text);
    const rt = parseAmapV5(jsonObj, makeRoute('sample', '样例路线', DIR_WORK));
    console.log('=== 解析高德 v5 样例 ===');
    console.log('summary  :', JSON.stringify(summarize(rt)));
    console.log('segments :', JSON.stringify(rt.segments));
    console.log('--- 通知文案 ---');
    console.log(buildNotificationText(DIR_WORK, [rt]));
    return;
  }
  console.log('用法:');
  console.log('  node index.js <sample.json>            解析高德 v5 样例并输出摘要 + 通知文案');
  console.log('  node index.js --mock --id r1 --name 走环线 --dir 0 --date 2026-05-12 --hour 8');
}

// ---- 导出（供 test.js 复用） ----
module.exports = {
  DIR_WORK, DIR_HOME, FREE_FLOW_SPEED, ROAD_POOL, PEAK_HOURS,
  fnv1a32, mockDriving, parseAmapV5, pickRecommended, buildNotificationText,
  makeRouteTraffic, makeRoute, normalizeStatus, overallStatus, summarize
};

if (require.main === module) {
  runCli(process.argv);
}
