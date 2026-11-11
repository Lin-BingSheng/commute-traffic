'use strict';

/**
 * 通勤路况 · 核心纯逻辑 QA 自测
 * ----------------------------------------------------------------
 * 覆盖 PRD mock 验收标准：
 *   1) 三态可区分   2) 耗时合理(20–60)  3) 稳定可复现
 *   4) 字段完整     5) 推荐有效         6) 样例(parseAmapV5)解析
 *   7) 通知四槽位   8) 里程/名字工具    9) v5 字段名守卫 + tmcs 单一层级（step.tmcs）
 *  10) 真实响应交叉验证（sample/amap_v5_real.json）  11) Key 掩码 maskKey
 * 运行：node test.js
 */

const assert = require('assert');
const path = require('path');
const fs = require('fs');
const {
  mockDriving,
  parseAmapV5,
  pickRecommended,
  sortByDuration,
  bandCells,
  bandEmoji,
  bandColorRes,
  colorRes,
  buildNotificationContent,
  statusLine,
  statusShort,
  notifSingleLine,
  notifRowLine,
  displayWidth,
  worstCongestedRoad,
  formatMeters,
  shortName,
  maskKey,
  NOTIF_BAND_CELLS,
  NOTIF_BAND_CELLS_COLLAPSED,
  DETAIL_BAND_CELLS,
  MAX_NOTIFICATION_ROUTES,
} = require('./index');

// 展开态「多路线行」的门槛：19.5 = 实测放得下的最大点（19.5 字的行渲染到 x=978 未折行、20.0 字就折）；
// 现行格式实际最长 16.5 字（`环岛干道 38分 严重拥堵 堵12.5公里`），离门槛还有 3 字余量。
// 这只是测试侧的断言阈值，不参与成品逻辑（见 notifRowLine 的宽度账）。
const ROW_LINE_SAFE_WIDTH = 19.5;

const DATE = '2025-05-12';
const HOUR = 8; // 高峰小时，固定

let passed = 0;
function check(name, fn) {
  try {
    fn();
    passed++;
    console.log(`  ✅ ${name}`);
  } catch (e) {
    console.error(`  ❌ ${name}`);
    console.error(`     ${e.message}`);
    throw e;
  }
}

// 构造自洽的 RouteTraffic（worstStatus 与 congestedMeters 均由 segments 派生，保持两者一致）
function mkRT(id, name, durSec, status, dist, congMeters, roadName) {
  const segments = [];
  if (congMeters > 0) {
    segments.push({ status: '缓行', distance: dist - congMeters });
    segments.push({ status: status, distance: congMeters });
  } else {
    segments.push({ status: status, distance: dist });
  }
  const cm = segments
    .filter((s) => s.status === '拥堵' || s.status === '严重拥堵')
    .reduce((a, s) => a + s.distance, 0);
  return {
    route: { id: id, name: name, direction: 0 },
    durationSec: durSec,
    distanceMeters: dist,
    segments: segments,
    congestedRoads: cm > 0 ? [{ name: roadName || '某路', meters: cm }] : [],
    error: null,
    degraded: false,
    worstStatus: status,
    congestedMeters: cm,
    durationMin: Math.floor(durSec / 60),
  };
}

// ---------------------------------------------------------------------------
// 1) 三态可区分：在 hour=8 下，用一组不同 id 生成，断言至少出现两种 worstStatus
// ---------------------------------------------------------------------------
check('三态可区分（hour=8 至少两种 worstStatus）', () => {
  const pool = [];
  for (let i = 0; i < 100; i++) pool.push('route_' + i);
  const byStatus = {};
  for (const id of pool) {
    const rt = mockDriving({ id: id, name: id, direction: 0 }, DATE, HOUR);
    (byStatus[rt.worstStatus] = byStatus[rt.worstStatus] || []).push(id);
  }
  const distinct = Object.keys(byStatus);
  assert.ok(
    distinct.length >= 2,
    `hour=8 下应至少出现两种 worstStatus，实际仅：${JSON.stringify(distinct)}`
  );
  console.log(`     出现状态：${distinct.join(' / ')}`);
});

// 固定 3 条候选，供后续断言复用
const routeIds = ['r0', 'r1', 'r2'];
const results = routeIds.map((id) =>
  mockDriving({ id: id, name: id, direction: 0 }, DATE, HOUR)
);

// ---------------------------------------------------------------------------
// 2) 耗时合理：每条 durationMin ∈ [20, 60] 且 > 0
// ---------------------------------------------------------------------------
check('耗时合理（durationMin 在 20–60 闭区间且 >0）', () => {
  for (const rt of results) {
    assert.ok(
      rt.durationMin >= 20 && rt.durationMin <= 60 && rt.durationMin > 0,
      `id=${rt.route.id} 的 durationMin=${rt.durationMin} 不在 20–60 闭区间`
    );
  }
});

// ---------------------------------------------------------------------------
// 3) 稳定可复现：同一 (id,date,hour) 两次结果一致
// ---------------------------------------------------------------------------
check('稳定可复现（相同输入两次结果一致）', () => {
  for (const id of routeIds) {
    const a = mockDriving({ id: id, name: id, direction: 0 }, DATE, HOUR);
    const b = mockDriving({ id: id, name: id, direction: 0 }, DATE, HOUR);
    assert.strictEqual(
      JSON.stringify(a),
      JSON.stringify(b),
      `id=${id} 两次生成结果不一致`
    );
  }
});

// ---------------------------------------------------------------------------
// 4) 字段完整：无 error、segments 非空、congestedRoads 为数组、congestedMeters 为数值
// ---------------------------------------------------------------------------
check('字段完整（error/segments/congestedRoads/congestedMeters/worstStatus）', () => {
  for (const rt of results) {
    assert.strictEqual(rt.error, null, `id=${rt.route.id} 不应有 error`);
    assert.ok(
      Array.isArray(rt.segments) && rt.segments.length > 0,
      `id=${rt.route.id} 的 segments 应非空`
    );
    assert.ok(
      Array.isArray(rt.congestedRoads),
      `id=${rt.route.id} 的 congestedRoads 应为数组`
    );
    assert.ok(
      typeof rt.worstStatus === 'string' && rt.worstStatus.length > 0,
      `id=${rt.route.id} 的 worstStatus 应非空`
    );
    const expected = rt.segments
      .filter((s) => s.status === '拥堵' || s.status === '严重拥堵')
      .reduce((acc, s) => acc + s.distance, 0);
    assert.strictEqual(
      rt.congestedMeters,
      expected,
      `id=${rt.route.id} 的 congestedMeters=${rt.congestedMeters} 应等于拥堵分段距离之和 ${expected}`
    );
  }
});

// ---------------------------------------------------------------------------
// 5) 推荐有效：3 条喂给 pickRecommended 能选出一条，且其 durationSec 是候选里最小者
// ---------------------------------------------------------------------------
check('推荐有效（pickRecommended 选中最短耗时）', () => {
  const recommended = pickRecommended(results);
  assert.ok(recommended != null, 'pickRecommended 应选出一条推荐路线');
  const minDuration = Math.min(...results.map((r) => r.durationSec));
  assert.strictEqual(
    recommended.durationSec,
    minDuration,
    `推荐路线 durationSec=${recommended.durationSec} 应等于最小耗时 ${minDuration}`
  );
  // 通知四槽位：推荐路线名应出现在标题里
  const content = buildNotificationContent(0, results, '8:05');
  assert.ok(
    content.title.indexOf(recommended.route.name) >= 0,
    `通知标题应含推荐路线名，实际 title=${content.title}`
  );
});

// ---------------------------------------------------------------------------
// 6) 样例解析：读 sample/amap_v5_sample.json，断言 durationSec/distanceMeters/拥堵路段/拥堵里程
// ---------------------------------------------------------------------------
check('样例解析（parseAmapV5：1800/21000/拥堵路段/拥堵里程）', () => {
  const file = path.join(__dirname, 'sample', 'amap_v5_sample.json');
  const json = JSON.parse(fs.readFileSync(file, 'utf8'));
  const rt = parseAmapV5(json, { id: 'sample', name: '样例路线', direction: 0 });
  assert.strictEqual(rt.durationSec, 1800, `durationSec 应=1800，实际 ${rt.durationSec}`);
  assert.strictEqual(rt.distanceMeters, 21000, `distanceMeters 应=21000，实际 ${rt.distanceMeters}`);
  assert.ok(
    rt.congestedRoads.length >= 1,
    `应至少解析出一条拥堵路段，实际 ${JSON.stringify(rt.congestedRoads)}`
  );
  assert.strictEqual(
    rt.congestedMeters, 9000,
    `拥堵里程应=9000（3000+6000），实际 ${rt.congestedMeters}`
  );
  assert.ok(rt.error == null, '样例应为有效路线（error=null）');
  console.log(`     拥堵路段：${rt.congestedRoads.map((r) => r.name + ' ' + r.meters + '米').join('、')}；congestedMeters=${rt.congestedMeters}；worstStatus=${rt.worstStatus}`);
});

// ---------------------------------------------------------------------------
// ===== QA 扩展断言（严过关加严：PRD 5 条细节 + 跨时段 + 降级约定 + 样例 + 通知四槽位） =====
const { REC_RANK } = require('./index');

// B-1) 三态可区分（hour=8）：>=2 种 worstStatus，且不同 id 结果有差异（不能全一样）
check('扩展·三态可区分（hour=8，>=2 种且不同 id 有差异）', () => {
  const statuses = new Set();
  const sig = new Set();
  for (let i = 1; i <= 30; i++) {
    const rt = mockDriving({ id: 'ext-' + i, name: 'e' + i, direction: 0 }, DATE, HOUR);
    statuses.add(rt.worstStatus);
    sig.add(rt.durationMin + '|' + rt.worstStatus + '|' + rt.distanceMeters);
  }
  assert.ok(statuses.size >= 2, `仅 ${statuses.size} 种状态：${[...statuses].join(',')}`);
  assert.ok(sig.size >= 2, '不同 id 结果完全一致，无区分度');
  console.log(`     出现状态（hour=${HOUR}）：${[...statuses].join(' / ')}`);
});

// B-2) 量级：多 hour × 多 id 的 durationMin 全部 ∈ (0,60] 且 ∈ [20,60]
check('扩展·量级（durationMin 全部 ∈ (0,60] 且 ∈ [20,60]）', () => {
  for (const h of [0, 3, 8, 12, 17, 18, 23]) {
    for (let i = 1; i <= 20; i++) {
      const rt = mockDriving({ id: `mag-${h}-${i}`, name: 'm' + i, direction: 0 }, DATE, h);
      assert.ok(rt.durationMin > 0 && rt.durationMin >= 20 && rt.durationMin <= 60,
        `hour=${h} id=${i} durationMin=${rt.durationMin} 越界`);
    }
  }
});

// B-3) 可复现：同 (id,date,hour) 两次 JSON.stringify 完全一致
check('扩展·可复现（JSON.stringify 两次一致）', () => {
  const a = mockDriving({ id: 'repro', name: 'repro', direction: 1 }, DATE, 9);
  const b = mockDriving({ id: 'repro', name: 'repro', direction: 1 }, DATE, 9);
  assert.strictEqual(JSON.stringify(a), JSON.stringify(b), '两次序列化不一致');
});

// B-4) 高峰更堵（聚合）：hour=8 整体比 hour=3 更偏拥堵（seed 含 hour，故按分布验证）
check('扩展·高峰更堵（hour=8 聚合比 hour=3 更偏拥堵）', () => {
  const N = 400;
  let peakRank = 0, offRank = 0, peakJam = 0, offJam = 0;
  for (let i = 1; i <= N; i++) {
    const id = 'pk-' + i;
    const cp = mockDriving({ id, name: id, direction: 0 }, DATE, 8);
    const co = mockDriving({ id, name: id, direction: 0 }, DATE, 3);
    peakRank += REC_RANK[cp.worstStatus] != null ? REC_RANK[cp.worstStatus] : 4;
    offRank += REC_RANK[co.worstStatus] != null ? REC_RANK[co.worstStatus] : 4;
    if (cp.worstStatus === '拥堵' || cp.worstStatus === '严重拥堵') peakJam++;
    if (co.worstStatus === '拥堵' || co.worstStatus === '严重拥堵') offJam++;
  }
  assert.ok(peakRank > offRank, `高峰均秩 ${peakRank} 未高于平峰 ${offRank}`);
  assert.ok(peakJam > offJam, `高峰拥堵数 ${peakJam} 未 > 平峰 ${offJam}`);
  console.log(`     高峰均秩=${peakRank} 平峰均秩=${offRank} | 高峰拥堵 ${peakJam}/${N} 平峰拥堵 ${offJam}/${N}`);
});

// B-5) 推荐有效：耗时最短；并列取更顺畅（rank 更低）
check('扩展·推荐有效（耗时优先，并列取更顺畅）', () => {
  const rs = [];
  for (let i = 1; i <= 12; i++) rs.push(mockDriving({ id: 'rc-' + i, name: 'c' + i, direction: 0 }, DATE, 3));
  const rec = pickRecommended(rs);
  const minDur = Math.min(...rs.map(r => r.durationSec));
  assert.strictEqual(rec.durationSec, minDur, `推荐 ${rec.durationSec} 非最短 ${minDur}`);
  const tie = rs.filter(r => r.durationSec === minDur);
  const bestRank = Math.min(...tie.map(r => REC_RANK[r.worstStatus] != null ? REC_RANK[r.worstStatus] : 4));
  const recRank = REC_RANK[rec.worstStatus] != null ? REC_RANK[rec.worstStatus] : 4;
  assert.strictEqual(recRank, bestRank, '耗时并列时未选更顺畅者');
});

// B-6) 降级文案约定：Node 纯函数不内嵌「⚠️ 数据可能不准」前缀（契约 §7：由调用方拼接）
check('扩展·降级文案：Node 纯函数不内嵌降级前缀', () => {
  const rt = mockDriving({ id: 'deg', name: 'deg', direction: 0 }, DATE, HOUR);
  rt.degraded = true; // 镜像：真实失败回退 mock
  const c = buildNotificationContent(0, [rt], '08:00');
  assert.ok(!c.title.startsWith('⚠️'),
    'Node 纯函数标题不应内嵌降级前缀（契约 §7：由 NotificationHelper 拼接）');
  assert.ok(!c.bigText.includes('数据可能不准'),
    'Node 纯函数正文不应内嵌降级提示（契约 §7：由 NotificationHelper 拼接）');
});

// B-7) 样例解析：durationSec / distanceMeters / congestedRoads / congestedMeters
check('扩展·样例解析（durationSec/distanceMeters/congestedRoads/congestedMeters）', () => {
  const json = JSON.parse(fs.readFileSync(path.join(__dirname, 'sample', 'amap_v5_sample.json'), 'utf8'));
  const rt = parseAmapV5(json, { id: 'sample', name: '样例路线', direction: 0 });
  assert.strictEqual(rt.durationSec, 1800, `durationSec=${rt.durationSec} 期望 1800`);
  assert.strictEqual(rt.distanceMeters, 21000, `distanceMeters=${rt.distanceMeters} 期望 21000`);
  assert.ok(rt.congestedRoads.length >= 1, 'congestedRoads 空');
  assert.ok(rt.congestedRoads.some((r) => r.name === '东三环') &&
    rt.congestedRoads.some((r) => r.name === '西大望路'),
  `congestedRoads=${JSON.stringify(rt.congestedRoads)}`);
  assert.strictEqual(rt.congestedMeters, 9000, `congestedMeters=${rt.congestedMeters} 期望 9000`);
  // 米数：东三环 3000 / 西大望路 6000（CongestedRoad.meters）
  assert.strictEqual(rt.congestedRoads.find((r) => r.name === '东三环').meters, 3000, '东三环米数');
  assert.strictEqual(rt.congestedRoads.find((r) => r.name === '西大望路').meters, 6000, '西大望路米数');
  console.log(`     durationSec=${rt.durationSec} distanceMeters=${rt.distanceMeters} worstStatus=${rt.worstStatus} congestedRoads=${JSON.stringify(rt.congestedRoads)} congestedMeters=${rt.congestedMeters}`);
});

// B-8) 里程格式化边界：999 / 1000 / 3200（+ 整数公里 22000）
check('扩展·formatMeters（999/1000/3200/22000 边界）', () => {
  assert.strictEqual(formatMeters(999), '999米', `999 -> ${formatMeters(999)}`);
  assert.strictEqual(formatMeters(1000), '1公里', `1000 -> ${formatMeters(1000)}`);
  assert.strictEqual(formatMeters(3200), '3.2公里', `3200 -> ${formatMeters(3200)}`);
  assert.strictEqual(formatMeters(22000), '22公里', `22000 -> ${formatMeters(22000)}`);
  assert.strictEqual(formatMeters(800), '800米', `800 -> ${formatMeters(800)}`);
});

// B-9) 路线名截断边界：11 / 12 / 13 字
check('扩展·shortName（11/12/13 字边界）', () => {
  const s11 = '一二三四五六七八九十壹'; // 11 字
  const s12 = '一二三四五六七八九十壹贰'; // 12 字
  const s13 = '一二三四五六七八九十壹贰叁'; // 13 字
  assert.strictEqual(shortName(s11), s11, '11 字不应截断');
  assert.strictEqual(shortName(s12), s12, '12 字不应截断');
  assert.strictEqual(shortName(s13), s13.slice(0, 11) + '…', '13 字应截为前 11 字 + …');
});

// docs/notification-copy-spec.md §3.0 的样例数据（S1–S6 全部基于它）：方向 = 上班。
// 色带字符由 bandCells 按 segments 切格算出，**不许硬编码**（mkRT 造的是「缓行填充 + 拥堵尾段」）。
const specHaiXiang = () => mkRT('a', '海翔大道', 1620, '畅通', 19300, 0);
const specChengGong = () => mkRT('b', '成功大道', 1860, '拥堵', 17800, 5100, '仙岳路');
const specHuanDao = () => mkRT('c', '环岛干道', 2280, '严重拥堵', 21000, 12500, '演武大桥');
const bandOf = (n, ch) => ch.repeat(n); // 仅用于拼「视觉上等长」的期望串

// B-10) S4 基准：3 条路线（27 顺 / 31 拥堵 / 38 严重拥堵），每条最多 2 行 = 说明行 + 色带行
check('扩展·S4 多条有拥堵逐字（title 方向在前 + 每条 2 行）', () => {
  const c = buildNotificationContent(0, [specHaiXiang(), specChengGong(), specHuanDao()], '08:05');
  // title：方向在最前（唯一在折叠/展开两态都渲染的槽位），**没有状态 emoji**
  assert.strictEqual(c.title, '上班 海翔大道 27分', `title=${c.title}`);
  assert.strictEqual(c.subText, '', `subText=${c.subText}`);
  // 折叠态：状态词 + 两个半角空格 + 5 格色带（色带在行尾）
  assert.strictEqual(c.contentText, '顺畅  ' + bandOf(5, '🟩'), `contentText=${c.contentText}`);
  assert.strictEqual(
    c.bigText,
    '海翔大道 27分 顺畅\n' +
    bandOf(14, '🟩') + '\n' +
    '成功大道 31分 拥堵 堵5.1公里\n' +
    bandOf(10, '🟨') + bandOf(4, '🟥') + '\n' +
    '环岛干道 38分 严重拥堵 堵12.5公里\n' +
    bandOf(6, '🟨') + bandOf(8, '🟥'),
    `bigText=${JSON.stringify(c.bigText)}`
  );
  const lines = c.bigText.split('\n');
  assert.strictEqual(lines.length, 6, `3 条 × 2 行 = 6，实际=${lines.length}`);
  // 行数账：title + 6 = 7（旧三行格式是 10 行，必被系统截掉最后一条的色带）
  assert.strictEqual(lines.length + 1, 7, '含 title 应为 7 行');
  // 说明行：不放任何状态 emoji（颜色交给紧跟的色带表达）+ 宽度必须在一行内
  for (const i of [0, 2, 4]) {
    assert.ok(!/^[🟢🟡🔴⚪🟩🟨🟥⬜]/u.test(lines[i]), `第 ${i + 1} 行不应以 emoji 开头：${lines[i]}`);
    assert.ok(!lines[i].includes('  '), `表格行字段之间只用一个空格：${lines[i]}`);
    assert.ok(displayWidth(lines[i]) <= ROW_LINE_SAFE_WIDTH, `第 ${i + 1} 行超宽：${displayWidth(lines[i])}`);
  }
  // 展开态多路线行**不含「最堵」**（实测单行容量 19.5 字，加上这半句必超；它只留给单条路线）
  assert.ok(!c.bigText.includes('最堵'), `多路线行不应出现「最堵」：${JSON.stringify(c.bigText)}`);
  // 色带行：14 格、独占一行、格子之间不加空格
  for (const i of [1, 3, 5]) {
    assert.strictEqual([...lines[i]].length, NOTIF_BAND_CELLS, `第 ${i + 1} 行色带格数=${[...lines[i]].length}`);
    assert.ok(!lines[i].includes(' '), `第 ${i + 1} 行色带不得含空格`);
  }
  // 色带方向：左端=出发地、右端=目的地
  assert.ok(lines[5].endsWith('🟥🟥'), '环岛干道拥堵在末段 -> 右端为红');
  assert.ok(lines[5].startsWith('🟨'), '左端为出发地侧（缓行=黄）');
});

// B-10a) S1/S2/S3：单条（通畅 / 有拥堵）与多条全通畅
check('扩展·S1 单条全程通畅逐字', () => {
  const c = buildNotificationContent(0, [specHaiXiang()], '08:05');
  assert.strictEqual(c.title, '上班 海翔大道 27分', `title=${c.title}`);
  assert.strictEqual(c.contentText, '顺畅  ' + bandOf(5, '🟩'), `contentText=${c.contentText}`);
  // 只有 1 条 -> 不重复名字和耗时，改说「堵在哪」；全通畅时只剩一句确认
  assert.strictEqual(c.bigText, '全程没有堵点\n' + bandOf(14, '🟩'), `bigText=${JSON.stringify(c.bigText)}`);
  assert.strictEqual(c.bigText.split('\n').length + 1, 3, '含 title 共 3 行');
});

check('扩展·S2 单条有拥堵逐字（展开态用 statusLine）', () => {
  const c = buildNotificationContent(0, [specChengGong()], '08:05');
  assert.strictEqual(c.title, '上班 成功大道 31分', `title=${c.title}`);
  assert.strictEqual(
    c.contentText,
    '拥堵 · 堵5.1公里  ' + bandOf(4, '🟨') + bandOf(1, '🟥'),
    `contentText=${c.contentText}`
  );
  // 单条那一行直接用 statusLine（与详情页同一函数、同一口径），允许折行、路名不截断
  assert.strictEqual(c.bigText.split('\n')[0], statusLine(specChengGong()), '单条行 = statusLine');
  assert.strictEqual(
    c.bigText,
    '拥堵 · 堵5.1公里 · 最堵仙岳路\n' + bandOf(10, '🟨') + bandOf(4, '🟥'),
    `bigText=${JSON.stringify(c.bigText)}`
  );
});

check('扩展·S3 多条全通畅逐字（每条仍自报名字和耗时）', () => {
  const a = specHaiXiang();
  const b = mkRT('b', '成功大道', 1860, '畅通', 17800, 0);
  const cc = mkRT('c', '环岛干道', 2280, '畅通', 21000, 0);
  const c = buildNotificationContent(0, [a, b, cc], '08:05');
  assert.strictEqual(
    c.bigText,
    '海翔大道 27分 顺畅\n' + bandOf(14, '🟩') + '\n' +
    '成功大道 31分 顺畅\n' + bandOf(14, '🟩') + '\n' +
    '环岛干道 38分 顺畅\n' + bandOf(14, '🟩'),
    `bigText=${JSON.stringify(c.bigText)}`
  );
  assert.ok(!c.bigText.includes('最堵'), '全通畅不应出现「最堵」');
});

// B-10b) 折叠态正文只用 statusShort：没有「最堵」、没有「全程{km}」、没有路线名
check('扩展·contentText = statusShort（无最堵 / 无全程 / 无路线名）', () => {
  assert.strictEqual(statusShort(specChengGong()), '拥堵 · 堵5.1公里');
  assert.strictEqual(statusShort(specHaiXiang()), '顺畅');
  const c = buildNotificationContent(0, [specChengGong()], '08:05');
  assert.ok(!c.contentText.includes('最堵'), `折叠态不显示最堵路名：${c.contentText}`);
  assert.ok(!c.contentText.includes('全程'), `折叠态不显示总里程：${c.contentText}`);
  assert.ok(!c.contentText.includes('成功大道'), `折叠态不重复路线名：${c.contentText}`);
  // 结论在前、色带在后：被截时先丢的是色带尾段
  assert.ok(c.contentText.startsWith('拥堵'), `结论必须在前：${c.contentText}`);
  assert.ok(c.contentText.endsWith(bandOf(1, '🟥')), `色带必须在行尾：${c.contentText}`);
  // 有拥堵但路名缺失 -> 只有「堵X」（与 statusLine 的前两段一致）
  const noRoad = specChengGong();
  noRoad.congestedRoads = [];
  assert.strictEqual(statusShort(noRoad), '拥堵 · 堵5.1公里');
  // 无拥堵 -> 只有状态词（「全程」已被规格 §6 删除）
  assert.strictEqual(statusShort(specHaiXiang()), '顺畅');
});

// B-10c) worstCongestedRoad：取最大米数 / 空列表 null / 单条返回自己 / 并列取首个
check('扩展·worstCongestedRoad（最大 / 空 / 单条 / 并列取首个）', () => {
  const r1 = { name: '东三环', meters: 3000 };
  const r2 = { name: '西大望路', meters: 6000 };
  const r3 = { name: '四惠桥', meters: 1000 };
  assert.strictEqual(worstCongestedRoad([r1, r2, r3]), r2, '应取米数最大的西大望路');
  assert.strictEqual(worstCongestedRoad([]), null, '空列表 -> null');
  assert.strictEqual(worstCongestedRoad([r1]), r1, '单条 -> 它自己');
  // 并列取首次出现（与 Kotlin maxByOrNull 的严格大于一致）
  const t1 = { name: 'A', meters: 5000 };
  const t2 = { name: 'B', meters: 5000 };
  assert.strictEqual(worstCongestedRoad([t1, t2]), t1, '并列应保留首次出现的那条');
  assert.strictEqual(worstCongestedRoad([t2, t1]), t2, '换顺序后取新的首个');
});

// B-11) 全部失败（V5）
check('扩展·全部失败（V5 逐字）', () => {
  const err = { route: { id: 'e', name: '走环线', direction: 0 }, error: '获取失败', degraded: false };
  const c = buildNotificationContent(0, [err], '8:05');
  assert.strictEqual(c.title, '⚪ 上班路况', `title=${c.title}`);
  assert.strictEqual(c.subText, '', `subText=${c.subText}`);
  assert.strictEqual(c.contentText, '路况没取到，点开重试', `contentText=${c.contentText}`);
  assert.strictEqual(c.bigText, '⚪ 路况没取到，点开重试', `bigText=${c.bigText}`);
});

// B-12) 仅 1 条：不重复名字和耗时（title 已说），改说「堵在哪」；色带为空时不留空行/不 trailing space
check('扩展·仅 1 条（不重复名字耗时；notifSingleLine 两态）', () => {
  const a = mkRT('a', '上班走环线', 2760, '缓行', 22000, 0);
  const c = buildNotificationContent(0, [a], '08:05');
  assert.strictEqual(c.title, '上班 上班走环线 46分', `title=${c.title}`);
  assert.strictEqual(c.contentText, '缓行  ' + bandOf(5, '🟨'), `contentText=${c.contentText}`);
  assert.ok(!c.bigText.includes('上班走环线'), `单条展开态不重复路线名：${c.bigText}`);
  assert.ok(!c.bigText.includes('46分'), `单条展开态不重复耗时：${c.bigText}`);
  assert.strictEqual(c.bigText, '全程没有堵点\n' + bandOf(14, '🟨'), `bigText=${JSON.stringify(c.bigText)}`);
  assert.strictEqual(c.bigText.split('\n').length, 2, '单条路线 = 2 行');
  // notifSingleLine：有拥堵 -> statusLine（带「最堵」）；无拥堵 -> 「全程没有堵点」
  assert.strictEqual(notifSingleLine(specChengGong()), '拥堵 · 堵5.1公里 · 最堵仙岳路');
  assert.strictEqual(notifSingleLine(specHaiXiang()), '全程没有堵点');
  // 色带为空（无分段 / 总距离 0）：折叠态退化为纯文字、行尾不留空格；色带行整行不输出
  const noSeg = mkRT('x', '海翔大道', 1620, '畅通', 0, 0);
  const c2 = buildNotificationContent(0, [noSeg], '08:05');
  assert.strictEqual(c2.contentText, '顺畅', `色带为空时 contentText=${JSON.stringify(c2.contentText)}`);
  assert.ok(!c2.contentText.endsWith(' '), '色带为空时行尾不得留空格');
  assert.strictEqual(c2.bigText, '全程没有堵点', `色带为空时不得留空行：${JSON.stringify(c2.bigText)}`);
});

// B-13) v5 字段名守卫 + tmcs 单一层级（只读 step.tmcs）
// 真实响应已确证：tmcs 挂在 step 下、与 cost 同级；step.cost 内没有 tmcs。
// 历史上兼容第三方 Apifox schema 的「回退 step.cost.tmcs」已删除，这里同时做正向与反向守卫。
check('扩展·v5 字段名 + step.tmcs 单一层级（cost.tmcs 不再兜底）', () => {
  // 正向：真实结构（cost 与 tmcs 同级）
  const json = {
    status: '1',
    route: {
      paths: [{
        distance: '10000',
        cost: { duration: '600' },
        steps: [
          { road_name: '某快速路', step_distance: '10000', cost: { duration: '600', traffic_lights: '2' },
            tmcs: [{ tmc_status: '拥堵', tmc_distance: '2000' }] },
        ],
      }],
    },
  };
  const rt = parseAmapV5(json, { id: 'x', name: 'x', direction: 0 });
  assert.strictEqual(rt.segments.length, 1, `segments 数=${rt.segments.length} 期望 1`);
  assert.strictEqual(rt.segments[0].distance, 2000, `分段距离=${rt.segments[0].distance} 期望 2000`);
  assert.strictEqual(rt.congestedMeters, 2000, `congestedMeters=${rt.congestedMeters} 期望 2000`);
  assert.ok(rt.congestedRoads.some((r) => r.name === '某快速路'),
    `congestedRoads=${JSON.stringify(rt.congestedRoads)}`);

  // 反向：tmcs 只挂在 cost 下（历史 Apifox schema）不应再被读取
  const legacy = {
    status: '1',
    route: {
      paths: [{
        distance: '10000',
        cost: { duration: '600' },
        steps: [{ road_name: '某快速路', cost: { tmcs: [{ tmc_status: '拥堵', tmc_distance: '2000' }] } }],
      }],
    },
  };
  const rt2 = parseAmapV5(legacy, { id: 'x', name: 'x', direction: 0 });
  assert.strictEqual(rt2.segments.length, 0, `step.cost.tmcs 不应再被读取，实际 segments=${rt2.segments.length}`);
  assert.strictEqual(rt2.congestedMeters, 0, 'step.cost.tmcs 不应计入拥堵里程');
  console.log('     正向 step.tmcs 解析 1 段；反向 cost.tmcs 解析 0 段');
});

// B-15) 真实响应交叉验证：152 个 tmc 分段 / 4 种状态 / 15 个 step
// 数据来源：望京 → 天安门 的真实 v5 响应（带 show_fields=cost,tmcs,polyline，已脱敏，不含 Key）
check('扩展·真实响应交叉验证（amap_v5_real.json：16931m / 2555s / 152 tmc）', () => {
  const json = JSON.parse(fs.readFileSync(path.join(__dirname, 'sample', 'amap_v5_real.json'), 'utf8'));
  const rt = parseAmapV5(json, { id: 'real', name: '望京→天安门', direction: 0 });
  assert.strictEqual(rt.distanceMeters, 16931, `distanceMeters=${rt.distanceMeters} 期望 16931`);
  assert.strictEqual(rt.durationSec, 2555, `durationSec=${rt.durationSec} 期望 2555`);
  assert.strictEqual(rt.error, null, `真实响应不应有 error，实际 ${rt.error}`);
  assert.strictEqual(rt.segments.length, 152, `segments=${rt.segments.length} 期望 152（15 个 step 的全部 tmc）`);

  const dist = {};
  for (const s of rt.segments) dist[s.status] = (dist[s.status] || 0) + 1;
  assert.strictEqual(dist['未知'], 18, `未知=${dist['未知']} 期望 18`);
  assert.strictEqual(dist['畅通'], 104, `畅通=${dist['畅通']} 期望 104`);
  assert.strictEqual(dist['缓行'], 1, `缓行=${dist['缓行']} 期望 1`);
  assert.strictEqual(dist['拥堵'], 29, `拥堵=${dist['拥堵']} 期望 29`);
  // 这一条路当天没有「严重拥堵」段，所以不要求 5 种全覆盖；只要求出现在契约枚举内。
  const allowed = ['畅通', '缓行', '拥堵', '严重拥堵', '未知'];
  assert.ok(Object.keys(dist).every((k) => allowed.includes(k)), `出现了契约外的状态：${Object.keys(dist)}`);
  assert.ok(Object.keys(dist).length >= 3, `状态种类只有 ${Object.keys(dist).length} 种，样本可能不对`);

  // 真实响应里 cost 内不含 tmcs —— 这就是可以收敛为单一层级的确证
  const steps = json.route.paths[0].steps;
  assert.strictEqual(steps.length, 15, `steps=${steps.length} 期望 15`);
  const costTmcs = steps.filter((s) => s.cost && s.cost.tmcs).length;
  assert.strictEqual(costTmcs, 0, `真实响应中 cost.tmcs 出现 ${costTmcs} 次，期望 0`);
  const stepTmcs = steps.filter((s) => Array.isArray(s.tmcs)).length;
  assert.strictEqual(stepTmcs, 15, `step.tmcs 出现在 ${stepTmcs} 个 step，期望 15（全覆盖）`);

  // 152 个 tmc 每个都自带 tmc_polyline -> 折线段数与 tmc 数一致（染色精确到路况段）
  assert.strictEqual(rt.polylineSegments.length, 152,
    `polylineSegments=${rt.polylineSegments.length} 期望 152（每个 tmc 自带折线）`);
  assert.ok(rt.polylineSegments.every((s) => s.points.length >= 2), '每段折线至少 2 个点');

  console.log(`     状态分布 未知18/畅通104/缓行1/拥堵29；worstStatus=${rt.worstStatus}；congestedMeters=${rt.congestedMeters}；折线 152 段`);
});

// B-16) Key 掩码 maskKey（与 Kotlin TrafficUtils.maskKey 逐字一致）
check('扩展·maskKey（前4 + 固定4个* + 后4；短 Key 全掩码）', () => {
  assert.strictEqual(maskKey(''), '', '空串 -> 空串');
  assert.strictEqual(maskKey('   '), '', '全空白 -> 空串');
  assert.strictEqual(maskKey('1234'), '****', '长度 4 -> 全掩码');
  assert.strictEqual(maskKey('12345678'), '****', '长度 8 -> 全掩码（前4后4会拼出完整 Key）');
  assert.strictEqual(maskKey('123456789'), '1234****6789', '长度 9');
  assert.strictEqual(maskKey('  abcdefghijklmnop  '), 'abcd****mnop', '首尾空白先 trim');
  const real = '0123456789abcdef0123456789abcdef';
  assert.strictEqual(maskKey(real), '0123****cdef', '32 位 Key');
  assert.ok(!maskKey(real).includes(real), '掩码结果不得包含完整 Key');
});

// B-14) Kotlin 字符串模板守卫（纯文本扫描，不编译）
// Kotlin 里中文字符是合法标识符字符，故 `"$frac公里"` 会被词法解析成整体标识符 `frac公里`（未定义）→ 编译失败。
// 历史 bug：formatMeters 的 `"$whole.$frac公里"`（JS 侧因用 `${frac}` 大括号而毫无症状）。
// 本守卫扫描所有 .kt，报告 `$变量` 紧跟中文/全角字符的位置，命中即失败。
check('扩展·Kotlin 字符串模板守卫（$变量紧跟中文/全角字符）', () => {
  // `$` + 标识符，且其后紧跟：CJK 或 全角标点/CJK 标点
  const BAD = /\$[A-Za-z_][A-Za-z0-9_]*(?=[\u4e00-\u9fa5\u3000-\u303f\uff00-\uffef])/g;
  const repoRoot = path.join(__dirname, '..');
  const scanRoots = [
    path.join(repoRoot, 'app', 'src', 'main', 'java'),
    path.join(repoRoot, 'app', 'src', 'test', 'java'),
  ];

  function listKtFiles(dir, acc) {
    if (!fs.existsSync(dir)) return acc;
    for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
      const full = path.join(dir, entry.name);
      if (entry.isDirectory()) listKtFiles(full, acc);
      else if (entry.isFile() && entry.name.endsWith('.kt')) acc.push(full);
    }
    return acc;
  }

  const files = scanRoots.reduce((acc, r) => listKtFiles(r, acc), []);
  const hits = [];
  for (const file of files) {
    const lines = fs.readFileSync(file, 'utf8').split('\n');
    lines.forEach((line, i) => {
      BAD.lastIndex = 0;
      let m;
      while ((m = BAD.exec(line)) !== null) {
        hits.push(`${path.relative(repoRoot, file)}:${i + 1}:${m.index + 1}  ${m[0]}`);
      }
    });
  }
  assert.strictEqual(
    hits.length,
    0,
    `发现 ${hits.length} 处「$变量紧跟中文/全角字符」会被 Kotlin 误解析为整体标识符（请改用 \${var}）：\n     ${hits.join('\n     ')}`
  );
  console.log(`     已扫描 ${files.length} 个 .kt 文件，零命中`);
});

// B-17) POI 搜索解析（parsePoiSearch）—— 地址录入的根本修复点
// 背景：v3/geocode/geo 对「中关村」返回宁夏中卫坐标且 status=1，无任何错误信号；
// 改用 v3/place/text 后由用户从候选里选定，坐标随之锁定。这里守的是解析层的三条判据：
//   1) status != "1" -> 空列表（失败/ QPS 超限，绝不返回"看起来成功"的假结果）
//   2) 拿不到合法 "lon,lat" 的条目一律丢弃（选中了却没坐标 = 回到旧 bug）
//   3) 空值字段高德回 "[]"，必须归一为空串（否则 UI 会显示「[]」）
const { parsePoiSearch, poiSubtitle, cleanAmapText, isLonLat } = require('./index');

check('扩展·POI 解析（sample/amap_poi_zhongguancun.json：3 条、地址归一、副标题）', () => {
  const json = JSON.parse(fs.readFileSync(path.join(__dirname, 'sample', 'amap_poi_zhongguancun.json'), 'utf8'));
  const list = parsePoiSearch(json);
  assert.strictEqual(list.length, 3, `应解析出 3 条，实际 ${list.length}`);

  const pgc = list[0];
  assert.strictEqual(pgc.name, '中关村', `name=${pgc.name}`);
  // 关键：北京海淀，不是宁夏中卫（geocode/geo 的错误解析）
  assert.strictEqual(pgc.location, '116.321669,39.985266', `location=${pgc.location}`);
  assert.strictEqual(pgc.cityName, '北京市', `cityname=${pgc.cityName}`);
  assert.strictEqual(pgc.district, '海淀区', `adname=${pgc.district}`);
  assert.strictEqual(pgc.address, '', `"[]" 应归一为空串，实际 ${JSON.stringify(pgc.address)}`);

  const soho = list[1];
  assert.strictEqual(soho.name, '望京SOHO T2B座', `name=${soho.name}`);
  assert.strictEqual(poiSubtitle(soho), '北京市朝阳区 · 商务住宅', `subtitle=${poiSubtitle(soho)}`);
  assert.strictEqual(poiSubtitle(pgc), '北京市海淀区 · 地名地址信息', `subtitle=${poiSubtitle(pgc)}`);
  console.log(`      ${list.map((p) => p.name + '(' + poiSubtitle(p) + ')').join(' | ')}`);
});

check('扩展·POI 解析（status!=1 / 空结果 / 无坐标条目 / 空字段）', () => {
  // QPS 超限的真实形状
  assert.deepStrictEqual(parsePoiSearch({ status: '0', info: 'CUQPS_HAS_EXCEEDED_THE_LIMIT', infocode: '10021' }), [],
    'status=0 应返回空列表');
  assert.deepStrictEqual(parsePoiSearch({ status: '1', count: '0', pois: [] }), [], 'pois=[] 应返回空列表');
  assert.deepStrictEqual(parsePoiSearch({ status: '1', pois: {} }), [], 'pois={} 应返回空列表（防御）');
  assert.deepStrictEqual(parsePoiSearch(null), [], 'null 输入应返回空列表');

  // 无坐标 / 名字缺失的条目必须被丢弃
  const messy = {
    status: '1',
    pois: [
      { name: '无坐标', location: '[]' },
      { name: '少一半', location: '116.32' },
      { name: '非数字', location: 'abc,def' },
      { name: '经度越界', location: '200.0,39.9' },
      { location: '116.32,39.98' },
      { name: '正常点', location: '116.32,39.98' },
    ],
  };
  const kept = parsePoiSearch(messy);
  assert.strictEqual(kept.length, 1, `应只保留 1 条可用条目，实际 ${kept.length}：${JSON.stringify(kept)}`);
  assert.strictEqual(kept[0].name, '正常点', `保留的应是「正常点」，实际 ${kept[0].name}`);
  // 可选字段缺失 -> 空串（不是 undefined）
  assert.strictEqual(kept[0].address, '', 'address 缺失应为空串');
  assert.strictEqual(kept[0].cityName, '', 'cityName 缺失应为空串');
  assert.strictEqual(kept[0].type, '', 'type 缺失应为空串');
});

check('扩展·cleanAmapText / isLonLat / poiSubtitle 边界（与 Kotlin 逐字一致）', () => {
  assert.strictEqual(cleanAmapText('[]'), '', '"[]" -> 空串');
  assert.strictEqual(cleanAmapText(null), '', 'null -> 空串');
  assert.strictEqual(cleanAmapText('  北京市海淀区 '), '北京市海淀区', 'trim');

  assert.strictEqual(isLonLat('116.321669,39.985266'), true, '合法坐标');
  assert.strictEqual(isLonLat(' 116.32 , 39.98 '), true, '允许首尾空白');
  assert.strictEqual(isLonLat('[]'), false, '空数组字面量');
  assert.strictEqual(isLonLat(''), false, '空串');
  assert.strictEqual(isLonLat('116.32'), false, '只有一个数');
  assert.strictEqual(isLonLat('116.32,39.98,1'), false, '三个数');
  assert.strictEqual(isLonLat('abc,def'), false, '非数字');
  assert.strictEqual(isLonLat('200.0,39.9'), false, '经度越界');
  assert.strictEqual(isLonLat('116.3,95.0'), false, '纬度越界');
  assert.strictEqual(isLonLat('-116.3,39.9'), false, '负经纬度');
  assert.strictEqual(isLonLat('0x10,39.9'), false, '十六进制（与 Kotlin toDoubleOrNull 对齐）');

  const P = (o) => Object.assign({ name: 'x', location: '1,1', address: '', cityName: '', district: '', type: '' }, o);
  assert.strictEqual(poiSubtitle(P({ cityName: '北京市', district: '朝阳区', type: '商务住宅;写字楼' })), '北京市朝阳区 · 商务住宅', '完整');
  assert.strictEqual(poiSubtitle(P({ cityName: '北京市', district: '海淀区' })), '北京市海淀区', '无 type');
  assert.strictEqual(poiSubtitle(P({ address: '阜通西大街491号', type: '商务住宅' })), '阜通西大街491号 · 商务住宅', '退化用 address');
  assert.strictEqual(poiSubtitle(P({})), '', '全空 -> 空串');
  assert.strictEqual(poiSubtitle(P({ type: '餐饮服务;中餐厅' })), '餐饮服务', '只有 type');
});

// ---------------------------------------------------------------------------
// B-18) 排序：耗时升序、error 排最后、同耗时按顺畅度、稳定
// ---------------------------------------------------------------------------
check('扩展·sortByDuration（升序 / error 最后 / 并列取顺畅 / 稳定）', () => {
  const mk = (id, dur, status) => ({
    route: { id: id, name: id, direction: 0 },
    durationSec: dur, distanceMeters: 1000, segments: [{ status: status, distance: 1000 }],
    congestedRoads: [], error: null, degraded: false,
    worstStatus: status, congestedMeters: 0, durationMin: Math.floor(dur / 60),
  });
  const err = { route: { id: 'err', name: 'err', direction: 0 }, durationSec: 0, segments: [], error: 'x', congestedRoads: [] };
  const list = [err, mk('slow', 3000, '畅通'), mk('jam', 1800, '拥堵'), mk('smooth', 1800, '畅通')];
  const out = sortByDuration(list).map((r) => r.route.id);
  assert.deepStrictEqual(out, ['smooth', 'jam', 'slow', 'err'], `sorted=${out.join(',')}`);
  // 不修改入参（返回新数组）
  assert.strictEqual(list[0].route.id, 'err', 'sortByDuration 不应原地修改输入');
  // 完全并列保持输入顺序（稳定）
  assert.deepStrictEqual(sortByDuration([mk('a', 1800, '畅通'), mk('b', 1800, '畅通')]).map((r) => r.route.id), ['a', 'b']);
  assert.deepStrictEqual(sortByDuration([mk('b', 1800, '畅通'), mk('a', 1800, '畅通')]).map((r) => r.route.id), ['b', 'a']);
  console.log(`     耗时升序 + error 置底 + 并列取顺畅 + 稳定排序 OK`);
});

// ---------------------------------------------------------------------------
// B-19) 色带 bandCells（核心纯函数）：单状态 / 各半 / 极短段 / 空 / 0 距离 /
//      cells > 米数 / 并列取更堵 / 未知
// ---------------------------------------------------------------------------
check('扩展·bandCells（单状态 / 各半 / 极短段 / 空 / cells>米数 / 并列 / 未知）', () => {
  const S = (status, distance) => ({ status: status, distance: distance });
  const eqArr = (actual, expected, what) => {
    assert.deepStrictEqual(actual, expected, `${what}\n  期望 ${JSON.stringify(expected)}\n  实际 ${JSON.stringify(actual)}`);
  };

  // 单状态全程 -> 全同色
  eqArr(bandCells([S('畅通', 21000)], 6), new Array(6).fill('畅通'), '单状态全程');

  // 两段各半 -> 前半 3 格一种、后半 3 格另一种
  eqArr(bandCells([S('畅通', 1000), S('拥堵', 1000)], 6),
    ['畅通', '畅通', '畅通', '拥堵', '拥堵', '拥堵'], '两段各半');

  // 极短分段（1 米）不会把整格染成它
  eqArr(bandCells([S('拥堵', 1), S('畅通', 2000)], 6), new Array(6).fill('畅通'), '1 米分段');

  // 空 / 总距离 0 / cells <= 0 -> 空列表
  eqArr(bandCells([], 6), [], '空 segments');
  eqArr(bandCells([S('畅通', 0)], 6), [], '总距离 0');
  eqArr(bandCells([S('畅通', 1000)], 0), [], 'cells=0');

  // cells 大于总米数（每格不足 1 米）：不崩、格数正确
  eqArr(bandCells([S('畅通', 3), S('拥堵', 2)], 10),
    ['畅通', '畅通', '畅通', '畅通', '畅通', '畅通', '拥堵', '拥堵', '拥堵', '拥堵'], 'cells>米数');

  // 一格里两种状态距离完全相等 -> 取更堵
  eqArr(bandCells([S('畅通', 1000), S('拥堵', 1000)], 1), ['拥堵'], '并列取更堵');

  // 未知段 -> ⬜ 对应的 "未知"
  eqArr(bandCells([S('未知', 500), S('畅通', 500)], 2), ['未知', '畅通'], '未知段');
  assert.strictEqual(bandEmoji('未知'), '⬜', '未知 -> ⬜');

  // 真实量级：196 段也能压成 6 格（不按分段数建 View）
  const big = [];
  for (let i = 0; i < 196; i++) big.push(S(['畅通', '缓行', '拥堵', '严重拥堵', '未知'][i % 5], 100));
  assert.strictEqual(bandCells(big, 6).length, 6, '196 段 -> 6 格');
  assert.strictEqual(bandCells(big, DETAIL_BAND_CELLS).length, DETAIL_BAND_CELLS, '196 段 -> 20 格');

  console.log(`     显式 6 格 / 20 格调用均正确；NOTIF_BAND_CELLS=${NOTIF_BAND_CELLS}（通知），DETAIL_BAND_CELLS=${DETAIL_BAND_CELLS}（历史 20 格用例；App 详情页已改 BandView 连续色带）`);
});

check('扩展·bandEmoji / bandColorRes（填充色）/ colorRes（文字色）映射（与 colors.xml 一致）', () => {
  assert.strictEqual(bandEmoji('畅通'), '🟩');
  assert.strictEqual(bandEmoji('缓行'), '🟨');
  assert.strictEqual(bandEmoji('拥堵'), '🟥');
  assert.strictEqual(bandEmoji('严重拥堵'), '🟥');
  assert.strictEqual(bandEmoji('未知'), '⬜');
  assert.strictEqual(bandEmoji('其它'), '⬜', '未知状态兜底');
  // 单字符：一个码点
  assert.strictEqual([...bandEmoji('畅通')].length, 1, 'bandEmoji 必须返回单字符');
  // 填充色（色带 / 折线）：对齐高德观感，严重拥堵与拥堵必须分开
  assert.strictEqual(bandColorRes('畅通'), '#1BC34B');
  assert.strictEqual(bandColorRes('缓行'), '#FF9F00');
  assert.strictEqual(bandColorRes('拥堵'), '#FF3B30');
  assert.strictEqual(bandColorRes('严重拥堵'), '#B71C1C');
  assert.strictEqual(bandColorRes('未知'), '#9E9E9E');
  assert.strictEqual(bandColorRes('其它'), '#9E9E9E', '未知状态兜底');
  // 文字色：深色调，与填充色分开（同一状态两套色值，不能塌成一套）
  assert.strictEqual(colorRes('畅通'), '#2E7D32');
  assert.strictEqual(colorRes('缓行'), '#B26A00', '缓行文字不能用 #F9A825（白底约 2:1）');
  assert.strictEqual(colorRes('拥堵'), '#C62828');
  assert.strictEqual(colorRes('严重拥堵'), '#8E0000');
  assert.strictEqual(colorRes('未知'), '#757575');
  assert.strictEqual(colorRes('其它'), '#757575', '未知状态兜底');
  ['畅通', '缓行', '拥堵', '严重拥堵', '未知'].forEach((s) => {
    assert.notStrictEqual(bandColorRes(s), colorRes(s), `${s} 的填充色与文字色必须不同`);
  });
});

// ---------------------------------------------------------------------------
// B-20) 通知截断：> 3 条只显示前 3 条（各 2 行）+ 「另有 N 条更慢」
// ---------------------------------------------------------------------------
check('扩展·通知截断（>3 条只显示前 3 条 + 另有 N 条更慢）', () => {
  const routes = [];
  for (let i = 0; i < 7; i++) routes.push(mkRT('r' + i, '路线' + i, 1800 + i * 60, '畅通', 20000, 0));
  const c = buildNotificationContent(0, routes, '08:05');
  const lines = c.bigText.split('\n');
  // 3 条路线 × 2 行 + 1 行「另有 N 条更慢」= 7 行（+ title = 8 行，落在展开态预算内）
  assert.strictEqual(lines.length, MAX_NOTIFICATION_ROUTES * 2 + 1, `行数=${lines.length}`);
  assert.strictEqual(lines.length + 1, 8, '含 title 共 8 行');
  assert.strictEqual(lines[0], '路线0 30分 顺畅', `第1行=${lines[0]}`);
  assert.strictEqual(lines[1], bandOf(14, '🟩'), '第2行=色带');
  assert.strictEqual(lines[2], '路线1 31分 顺畅', `第3行=${lines[2]}`);
  assert.strictEqual(lines[lines.length - 1], '另有 4 条更慢', '末行');
  assert.ok(!c.bigText.includes('路线3'), '第 4 条及以后不应出现');
  // 全畅通：说明行不出现「最堵」/「堵」，也不出现「全程没有堵点」（多条时每行自报名字耗时）
  assert.ok(!c.bigText.includes('最堵'), '无拥堵不应出现「最堵」');
  assert.ok(!c.bigText.includes('堵'), '无拥堵不应出现「堵」');
});

// B-20b) 降级：不删任何内容，只裁掉「另有 N 条更慢」给提示行腾位置
check('扩展·降级不删内容 + 裁掉「另有 N 条更慢」', () => {
  const routes = [];
  for (let i = 0; i < 5; i++) {
    const rt = mkRT('r' + i, '路线' + i, 1800 + i * 60, '拥堵', 20000, 5000, '路' + i);
    rt.degraded = true;
    routes.push(rt);
  }
  const c = buildNotificationContent(0, routes, '08:05');
  const lines = c.bigText.split('\n');
  assert.strictEqual(lines[0], '路线0 30分 拥堵 堵5公里', `降级第1行=${lines[0]}`);
  assert.ok(lines[0].includes('路线0 30分 拥堵 堵5公里'), '降级时说明行仍要自报名字、耗时、状态、堵多少');
  assert.ok(!c.bigText.includes('最堵'), '多路线行不给路名（与降级无关）');
  assert.ok(!c.bigText.includes('另有'), '降级时应裁掉「另有 N 条更慢」');
  assert.strictEqual(lines.length, MAX_NOTIFICATION_ROUTES * 2, `降级行数=${lines.length}`);
  // 折叠态本来就不显示路名/总里程，降级也不动它
  assert.ok(c.contentText.startsWith('拥堵'), `降级 contentText：${c.contentText}`);
  assert.ok(!c.contentText.includes('最堵'), '折叠态不显示路名');
  // 降级前缀/末行提示由 NotificationHelper 追加，纯函数内不出现
  assert.ok(!c.title.startsWith('⚠️'), '纯函数 title 不带 ⚠️');
  assert.ok(!c.bigText.includes('模拟数据'), '纯函数不内嵌降级提示');
});

// ---------------------------------------------------------------------------
// B-22) §7.3 不变量：多路线行必须落在一行内（门槛 19.5 = 实测放得下的最大点，现行格式最长 16.5）；
//       且这一行**永不含「最堵」**（多路线行不给路名，见 notifRowLine）
// ---------------------------------------------------------------------------
check('扩展·多路线行宽度不变量 + 不含「最堵」', () => {
  const samples = [
    [specHaiXiang(), specChengGong(), specHuanDao()],
    [specChengGong(), specHuanDao(), specHaiXiang()],
    [mkRT('a', '银河SOHO线', 1320, '拥堵', 22000, 3200, '西直门北大街'),
      mkRT('b', '中关村线', 2940, '拥堵', 18000, 8500, '中关村大街')],
  ];
  for (const list of samples) {
    const lines = buildNotificationContent(0, list, '08:05').bigText.split('\n');
    for (const line of lines) {
      if (line.length === 0 || line.startsWith('⚪')) continue;
      if ([...line].length === NOTIF_BAND_CELLS) continue; // 色带行不是文字行，不参与这个预算
      assert.ok(
        displayWidth(line) <= ROW_LINE_SAFE_WIDTH,
        `说明行超预算（${displayWidth(line)}）：${line}`
      );
      assert.ok(!line.includes('最堵'), `多路线行不应出现「最堵」：${line}`);
    }
  }

  // 直接盯住 notifRowLine：即使放得下、即使有拥堵路名，也不拼「最堵」
  const huanDao = specHuanDao();
  assert.strictEqual(notifRowLine(huanDao), '环岛干道 38分 严重拥堵 堵12.5公里');
  assert.strictEqual(displayWidth(notifRowLine(huanDao)), 16.5, '去掉路名后 = 16.5 字，落在一行内');
  assert.strictEqual(notifRowLine(specChengGong()), '成功大道 31分 拥堵 堵5.1公里');
  assert.strictEqual(notifRowLine(specHaiXiang()), '海翔大道 27分 顺畅');
  // 3 字路名 + 3 字路线名（历史上唯一“放得下”的组合）也不再拼：那条分支线上永不触发
  const tiny = mkRT('t', '走环线', 1560, '拥堵', 12000, 3000, '某大桥');
  assert.strictEqual(notifRowLine(tiny), '走环线 26分 拥堵 堵3公里');
  // 不允许做 … 截断（这一行不再有会被截掉的字段）
  for (const rt of [huanDao, tiny]) assert.ok(!notifRowLine(rt).includes('…'), '不做 … 截断');
});

check('扩展·行数统计（1 条=2 / 2 条=4 / 3 条=6 / 4 条=7）', () => {
  const mk = (i) => mkRT('r' + i, '路线' + i, 1800 + i * 60, '畅通', 20000, 0);
  const count = (n) => buildNotificationContent(0, Array.from({ length: n }, (_, i) => mk(i)), '08:05')
    .bigText.split('\n').length;
  assert.strictEqual(count(1), 2, '1 条');
  assert.strictEqual(count(2), 4, '2 条');
  assert.strictEqual(count(3), 6, '3 条');
  assert.strictEqual(count(4), 7, '4 条 = 3×2 + 另有 1 条更慢');
  // 含 title：3 条 = 7 行、4 条 = 8 行，都在展开态 6~8 行预算内（旧三行格式 3 条要 10 行）
  assert.strictEqual(count(3) + 1, 7, '3 条含 title = 7 行');
  assert.strictEqual(count(4) + 1, 8, '4 条含 title = 8 行');
});

// ---------------------------------------------------------------------------
// B-24) title：方向第 1 个字段、无 emoji、displayWidth(title) <= 15.0；色带格数常量
// ---------------------------------------------------------------------------
check('扩展·title 自检（方向在最前 / 无 emoji / <=15.0）与色带格数常量', () => {
  assert.strictEqual(NOTIF_BAND_CELLS_COLLAPSED, 5, '折叠态 5 格');
  assert.strictEqual(NOTIF_BAND_CELLS, 14, '展开态 14 格');
  const ten = mkRT('a', '一二三四五六七八九十', 1620, '严重拥堵', 21000, 12500, '某路');
  const c = buildNotificationContent(0, [ten], '08:05');
  assert.strictEqual(c.title, '上班 一二三四五六七八九十 27分', `title=${c.title}`);
  assert.ok(c.title.startsWith('上班 '), '方向必须钉在最前面（截断永远轮不到它）');
  assert.ok(!/^[🟢🟡🔴⚪⚠️]/u.test(c.title), `title 不放状态 emoji：${c.title}`);
  // 10 字名字正好压线：固定部分 5.0（方向 2 + 两个空格 1.0 + 两位分钟 1.0 + 「分」1.0）+ 10
  assert.strictEqual(displayWidth(c.title), 15, `10 字名字应为 15.0，实际 ${displayWidth(c.title)}`);
  assert.ok(displayWidth(c.title) <= 15.0, 'title 超过 15.0 会被 ROM 时间标签挤掉');
  // 8 字名字留 2 字余量
  const eight = mkRT('b', '一二三四五六七八', 1620, '畅通', 21000, 0);
  assert.strictEqual(displayWidth(buildNotificationContent(0, [eight], '08:05').title), 13,
    '8 字名字应为 13.0');
  // 下班方向同样带方向（不能指望路线名里带「上班/下班」）
  assert.strictEqual(buildNotificationContent(1, [specHaiXiang()], '18:30').title, '下班 海翔大道 27分');
  // 折叠态色带 5 格（按像素定；displayWidth 对色带算 10.0 是假象，绝不拿它当预算）
  const c6 = buildNotificationContent(0, [specChengGong()], '08:05');
  const tail = c6.contentText.slice(c6.contentText.indexOf('  ') + 2);
  assert.strictEqual([...tail].length, NOTIF_BAND_CELLS_COLLAPSED, `折叠态色带格数=${[...tail].length}`);
});

// ---------------------------------------------------------------------------
// B-21) congestedRoads 按路名累加米数（同一路名的多个 tmc 分段）
// ---------------------------------------------------------------------------
check('扩展·congestedRoads 按路名累加米数（保留首次出现顺序）', () => {
  const json = {
    status: '1',
    route: { paths: [{
      distance: '12000', cost: { duration: '1200' },
      steps: [
        { road_name: '东三环', tmcs: [
          { tmc_status: '拥堵', tmc_distance: '1000' },
          { tmc_status: '缓行', tmc_distance: '500' },
          { tmc_status: '严重拥堵', tmc_distance: '2000' },
        ] },
        { road_name: '四惠桥', tmcs: [{ tmc_status: '拥堵', tmc_distance: '3000' }] },
        { road_name: '东三环', tmcs: [{ tmc_status: '拥堵', tmc_distance: '4000' }] },
      ],
    }] },
  };
  const rt = parseAmapV5(json, { id: 'x', name: 'x', direction: 0 });
  assert.deepStrictEqual(rt.congestedRoads, [
    { name: '东三环', meters: 7000 },
    { name: '四惠桥', meters: 3000 },
  ], `congestedRoads=${JSON.stringify(rt.congestedRoads)}`);
  // 累加结果与 congestedMeters 一致
  assert.strictEqual(rt.congestedRoads.reduce((a, r) => a + r.meters, 0), rt.congestedMeters, '路名米数之和 = congestedMeters');
});

// ---------------------------------------------------------------------------
// B-25) polylineSegments：按 step 染色（不是按 tmc），mock 兜底也要有线可画
// ---------------------------------------------------------------------------
check('扩展·polylineSegments（step 粒度 / 最堵状态 / 丢弃短段 / mock 兜底）', () => {
  const json = JSON.parse(fs.readFileSync(path.join(__dirname, 'sample', 'amap_v5_sample.json'), 'utf8'));
  const rt = parseAmapV5(json, { id: 'sample', name: '样例路线', direction: 0 });
  // 样例 3 个 step、4 个 tmc：折线段数=3（step 粒度），不是 4
  assert.strictEqual(rt.segments.length, 4, 'tmc 分段数=4');
  assert.strictEqual(rt.polylineSegments.length, 3, '折线段数应为 step 数=3');
  assert.deepStrictEqual(
    rt.polylineSegments.map((s) => s.status),
    ['拥堵', '缓行', '严重拥堵'],
    '每段状态取该 step 下最堵的 tmc（东三环畅通+拥堵 -> 拥堵）'
  );
  assert.deepStrictEqual(rt.polylineSegments.map((s) => s.points.length), [3, 2, 4], '点串按 polyline 拆分');
  for (const seg of rt.polylineSegments) {
    assert.ok(seg.points.length >= 2, '有效段至少 2 点');
    for (const p of seg.points) assert.ok(isLonLat(p), `非法点 ${p}`);
  }

  // 边界：无 polyline / 只有 1 点 -> 丢弃；无 tmc -> 状态未知；"[]" 归一为空
  const edge = {
    status: '1',
    route: { paths: [{ distance: '1000', cost: { duration: '60' }, steps: [
      { road_name: 'A' },
      { road_name: 'B', polyline: '116.10,39.10' },
      { road_name: 'C', polyline: '[]', tmcs: [] },
      { road_name: 'D', polyline: '116.11,39.11;116.12,39.12', tmcs: [] },
    ] }] },
  };
  const et = parseAmapV5(edge, { id: 'e', name: 'e', direction: 0 });
  assert.strictEqual(et.polylineSegments.length, 1, '只有 D 有 >=2 个合法点');
  assert.strictEqual(et.polylineSegments[0].status, '未知', '无 tmcs -> 未知');
  assert.deepStrictEqual(et.polylineSegments[0].points, ['116.11,39.11', '116.12,39.12']);

  // mock：每段 3 个虚构点，状态与 segments 对齐
  const m = mockDriving({ id: 'm1', name: 'm1', direction: 0 }, DATE, HOUR);
  assert.strictEqual(m.polylineSegments.length, m.segments.length, 'mock 每个分段一条折线');
  assert.deepStrictEqual(m.polylineSegments.map((s) => s.status), m.segments.map((s) => s.status));
  for (const seg of m.polylineSegments) {
    assert.strictEqual(seg.points.length, 3, 'mock 每段 3 个虚构点');
    for (const p of seg.points) assert.ok(isLonLat(p), `mock 非法点 ${p}`);
  }
});

console.log(`\n全部断言通过（${passed} 项）。`);
