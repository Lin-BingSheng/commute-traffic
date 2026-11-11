'use strict';
/**
 * verify_iter2.js — 严过关（QA）第 2 轮「独立对抗性」验证脚本
 * ---------------------------------------------------------------------------
 * 目的：不重跑工程师写的 test.js / qa_ext_check.js，而是自己构造对抗性用例，
 *       直接 require('./index.js')，验证「数据合规 + 通知改版」两条硬要求。
 * 约束：本文件是新增文件，不改动 index.js / test.js / qa_ext_check.js / contract.md。
 * 运行：node node-ref/verify_iter2.js
 */
const fs = require('fs');
const path = require('path');
const I = require('./index.js');

const {
  parseAmapV5, pickRecommended, buildNotificationContent,
  formatMeters, shortName, DIR_WORK, DIR_HOME,
} = I;

// ---------------------------------------------------------------------------
// 备选行层级标记（本轮契约）：可见符号 "›"（U+203A）+ 一个半角空格。
// 历史契约：v5 及之前用 U+3000 全角空格做缩进；设备实测证明「行首空白不占字宽」，
// 缩进完全不可见（QA 独立像素复核见 VERIFY_ITER2_REPORT.md §3），故改为可见符号。
// 下面三个常量用于四边（Kotlin / JS / contract / 设计稿）逐字核对，勿随意内联。
// ---------------------------------------------------------------------------
const MARK = '\u203A';        // ›  单个码点，可视、非空白
const ALT = MARK + ' ';       // "› " 备选行行首前缀（符号 + 一个半角空格）
// 已废弃 / 不可用的替代符号：全部必须在源码里零命中，用于抓住「回退」
const RETIRED = [
  ['\u3000', 'U+3000 全角空格（行首零字宽，缩进不可见）'],
  ['\u21B3', 'U+21B3 ↳（仅存在于裁剪版 NotoSansSymbols-*-Subsetted）'],
  ['\u25B8', 'U+25B8 ▸（同上，且不在主字体）'],
];
let pass = 0, fail = 0;
const findings = [];

function ok(id, msg) { pass++; console.log(`✅ ${id}  ${msg}`); }
function bad(id, msg, detail) {
  fail++; console.log(`❌ ${id}  ${msg}`);
  if (detail) console.log('        ' + String(detail).replace(/\n/g, '\n        '));
}
function check(id, title, fn) {
  try { const d = fn(); ok(id, title + (d ? '  → ' + d : '')); }
  catch (e) { bad(id, title, e && e.message); }
}
function eq(actual, expected, what) {
  if (actual !== expected) {
    throw new Error(`${what}\n  期望: ${JSON.stringify(expected)}\n  实际: ${JSON.stringify(actual)}`);
  }
}
function assert(cond, msg) { if (!cond) throw new Error(msg); }

// 构造用于「文案四槽位」的 RouteTraffic：buildNotificationContent/pickRecommended 只读
// route.name / durationMin / worstStatus / distanceMeters / congestedMeters / durationSec / error / segments，
// 色带由 segments 计算，故这里按 Kotlin rt() 同法构造自洽分段（缓行填满非拥堵部分）。
function T(name, durSec, status, dist, congMeters, roadName) {
  const segments = [];
  if (congMeters > 0) {
    segments.push({ status: '缓行', distance: dist - congMeters });
    segments.push({ status: status, distance: congMeters });
  } else {
    segments.push({ status: status, distance: dist });
  }
  return {
    route: { id: name, name, direction: 0 },
    durationSec: durSec, distanceMeters: dist, segments,
    congestedRoads: congMeters > 0 ? [{ name: roadName || '某路', meters: congMeters }] : [],
    error: null, degraded: false,
    worstStatus: status, congestedMeters: congMeters, durationMin: Math.floor(durSec / 60),
  };
}
function ERR(name) {
  return {
    route: { id: name, name, direction: 0 },
    durationSec: 0, distanceMeters: 0, segments: [], congestedRoads: [],
    error: '获取失败', degraded: false, worstStatus: '未知', congestedMeters: 0, durationMin: 0,
  };
}
const read = (p) => fs.readFileSync(path.join(__dirname, p), 'utf8');

// ===========================================================================
// 一、对抗性：推荐不在第 0 位 / 在第 0 位
// ===========================================================================
console.log('\n── 一、推荐位置（架构师点出的关键坑）──');

check('C1', '推荐不在第 0 位（最短耗时排在第 2 位）→ contentText/展开态都取推荐，路线按耗时升序', () => {
  const r0 = T('上班走五环', 3600, '严重拥堵', 20000, 12500, '北五环'); // index 0
  const r1 = T('上班走环线', 2760, '缓行', 21200, 3200, '西三环');      // index 1 ← 推荐
  const r2 = T('上班走四环', 3300, '拥堵', 18000, 8000, '东四环');      // index 2
  const list = [r0, r1, r2];
  const rec = pickRecommended(list);
  eq(rec.route.name, '上班走环线', 'pickRecommended 应选耗时最短的第 2 位');

  const c = buildNotificationContent(DIR_WORK, list, '8:05');
  eq(c.title, '🟡 上班走环线 46分', 'title（路线名优先）');
  eq(c.subText, '', 'subText 槽位停用（恒空串）');
  eq(c.contentText, '缓行 · 堵3.2公里 · 最堵西三环', 'contentText 应取推荐那条，且不重复 title');
  const lines = c.bigText.split('\n');
  eq(lines.length, 9, 'bigText 行数（3 条 × 3 行）');
  eq(lines[0], '上班走环线  最堵西三环', '第1行=路线名 + 两个空格 + 最堵路名');
  eq(lines[1], '46分 · 缓行 · 堵3.2公里', '第2行=耗时 + 状态 + 拥堵里程');
  eq(lines[2], '🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨', '第3行=推荐那条的色带');
  eq(lines[3], '上班走四环  最堵东四环', '第4行=55分那条');
  eq(lines[4], '55分 · 拥堵 · 堵8公里', '第5行=55分那条耗时行');
  eq(lines[5], '🟨🟨🟨🟨🟨🟨🟨🟨🟥🟥🟥🟥🟥🟥', '第6行=55分那条的色带');
  eq(lines[6], '上班走五环  最堵北五环', '第7行=最慢那条');
  eq(lines[7], '60分 · 严重拥堵 · 堵12.5公里', '第8行=最慢那条耗时行');
  eq(lines[8], '🟨🟨🟨🟨🟨🟥🟥🟥🟥🟥🟥🟥🟥🟥', '第9行=最慢那条的色带');
  // 排序不变量：耗时行的耗时严格升序
  const durs = [lines[1], lines[4], lines[7]].map((l) => parseInt(l.split('分')[0], 10));
  eq(durs.join(','), '46,55,60', '路线行耗时升序');
  // 路线名在展开态里只出现一次（第 1 行；旧的「结论行 + 路线行」重复已消除）
  eq(c.bigText.split('上班走环线').length - 1, 1, '推荐路线名在 bigText 中只应出现 1 次');
  // 「推荐」标识已取消：整段不得出现 👉
  assert(!c.bigText.includes('👉'), 'bigText 不应再有 👉 推荐标识');
  return '9 行、耗时升序、推荐（第一条）无特殊标识';
});

check('C2', '推荐在第 0 位（对照组）→ 同格式', () => {
  const a = T('上班走环线', 2760, '缓行', 21200, 3200, '西三环');
  const b = T('上班走四环', 3300, '拥堵', 18000, 8000, '东四环');
  const c = buildNotificationContent(DIR_WORK, [a, b], '8:05');
  eq(c.title, '🟡 上班走环线 46分', 'title');
  eq(c.contentText, '缓行 · 堵3.2公里 · 最堵西三环', 'contentText');
  eq(c.bigText,
    '上班走环线  最堵西三环\n' +
    '46分 · 缓行 · 堵3.2公里\n' +
    '🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨\n' +
    '上班走四环  最堵东四环\n' +
    '55分 · 拥堵 · 堵8公里\n' +
    '🟨🟨🟨🟨🟨🟨🟨🟨🟥🟥🟥🟥🟥🟥', 'bigText');
  return '与 C1 结论一致';
});

check('C3', '耗时相同 → 并列规则（先 durationSec，再 statusRank）', () => {
  const a = T('缓行线', 2760, '缓行', 20000, 0);   // rank 1
  const b = T('拥堵线', 2760, '拥堵', 20000, 5000); // rank 2
  eq(pickRecommended([a, b]).route.name, '缓行线', '并列应取更顺畅(缓行)');
  eq(pickRecommended([b, a]).route.name, '缓行线', '顺序颠倒后仍取更顺畅');
  // 完全并列（duration + status 都相同）→ 取列表首个（与 Kotlin minWithOrNull 首个最小一致）
  const x = T('x线', 2760, '缓行', 20000, 0);
  const y = T('y线', 2760, '缓行', 20000, 0);
  assert(pickRecommended([x, y]) === x, '完全并列应取列表首个 x');
  return '缓行 优先于 拥堵；完全并列取首个';
});

// ===========================================================================
// 二、parseAmapV5 字段与兜底
// ===========================================================================
console.log('\n── 二、parseAmapV5 字段名 / tmcs 单一层级（step.tmcs）──');

check('C4', 'tmcs 只读 step.tmcs；仅挂在 cost.tmcs（历史 Apifox schema）不再被读取', () => {
  // 反向守卫：真实响应已确证 tmcs 与 cost 同级、cost 内没有 tmcs，兜底分支已删除
  const legacy = { route: { paths: [{ distance: '10000', cost: { duration: '600' }, steps: [
    { road_name: '某快速路', tmcs: [], cost: { tmcs: [{ tmc_status: '拥堵', tmc_distance: '2000' }] } },
  ] }] } };
  const rtLegacy = parseAmapV5(legacy, { id: 'x', name: 'x', direction: 0 });
  eq(rtLegacy.segments.length, 0, 'cost.tmcs 不应再被读取（segments 数）');
  eq(rtLegacy.congestedMeters, 0, 'congestedMeters 应为 0');
  eq(rtLegacy.congestedRoads.length, 0, 'congestedRoads 应为空');

  // 正向：真实结构（tmcs 与 cost 同级）
  const real = { route: { paths: [{ distance: '10000', cost: { duration: '600' }, steps: [
    { road_name: '某快速路', step_distance: '10000', cost: { duration: '600' },
      tmcs: [{ tmc_status: '拥堵', tmc_distance: '2000' }] },
  ] }] } };
  const rt = parseAmapV5(real, { id: 'x', name: 'x', direction: 0 });
  eq(rt.segments.length, 1, 'step.tmcs segments 数');
  eq(rt.segments[0].distance, 2000, '分段距离（来自 step.tmcs）');
  eq(rt.congestedMeters, 2000, 'congestedMeters');
  eq(rt.congestedRoads.map((r) => r.name).join(','), '某快速路', 'congestedRoads 路名');
  eq(rt.congestedRoads[0].meters, 2000, 'congestedRoads 米数');
  return 'step.tmcs 读取 1 段；cost.tmcs 读取 0 段（单一层级）';
});

check('C5', 'tmcs 与 cost.tmcs 都存在且非空 → 取 step.tmcs（与 Kotlin tmcsOf 一致）', () => {
  const json = { route: { paths: [{ distance: '10000', cost: { duration: '600' }, steps: [
    { road_name: 'A', tmcs: [{ tmc_status: '缓行', tmc_distance: '1111' }],
      cost: { tmcs: [{ tmc_status: '拥堵', tmc_distance: '9999' }] } },
  ] }] } };
  const rt = parseAmapV5(json, { id: 'x', name: 'x', direction: 0 });
  eq(rt.segments.length, 1, 'segments 数');
  eq(rt.segments[0].status, '缓行', 'status 应取 step.tmcs');
  eq(rt.segments[0].distance, 1111, 'distance 应取 step.tmcs');
  eq(rt.congestedMeters, 0, 'congestedMeters 应为 0（缓行不计）');
  return 'step.tmcs 优先';
});

check('C6', 'road_name 为 null / 空串 / 缺失 → congestedRoads 不出现空串条目', () => {
  const json = { route: { paths: [{ distance: '10000', cost: { duration: '600' }, steps: [
    { road_name: '', tmcs: [{ tmc_status: '拥堵', tmc_distance: '1000' }] },
    { tmcs: [{ tmc_status: '拥堵', tmc_distance: '1000' }] },
    { road_name: null, tmcs: [{ tmc_status: '严重拥堵', tmc_distance: '1000' }] },
    { road_name: '有名字', tmcs: [{ tmc_status: '拥堵', tmc_distance: '1000' }] },
  ] }] } };
  const rt = parseAmapV5(json, { id: 'x', name: 'x', direction: 0 });
  eq(rt.segments.length, 4, 'segments 数');
  eq(rt.congestedMeters, 4000, 'congestedMeters（4 段各 1000）');
  assert(!rt.congestedRoads.some((r) => r.name === ''), 'congestedRoads 不应包含空串路名');
  eq(rt.congestedRoads.map((r) => r.name).join(','), '有名字', 'congestedRoads 只含有效路名');
  eq(rt.congestedRoads[0].meters, 1000, '有名字这 1 段的米数');
  return '空/缺失路名被过滤';
});

check('C7', 'tmc_status 缺失 / 空串 → 归一化为“未知”，且不计入 congestedMeters', () => {
  const json = { route: { paths: [{ distance: '10000', cost: { duration: '600' }, steps: [
    { road_name: 'A', tmcs: [{ tmc_distance: '1000' }] },                    // 无 tmc_status
    { road_name: 'B', tmcs: [{ tmc_status: '', tmc_distance: '1000' }] },    // 空串
    { road_name: 'C', tmcs: [{ tmc_status: '畅通', tmc_distance: '1000' }] },
  ] }] } };
  const rt = parseAmapV5(json, { id: 'x', name: 'x', direction: 0 });
  eq(rt.segments.map((s) => s.status).join(','), '未知,未知,畅通', '归一化结果');
  eq(rt.congestedMeters, 0, '未知/畅通 均不计入 congestedMeters');
  eq(rt.congestedRoads.length, 0, '非拥堵段不进 congestedRoads');
  return '未知,未知,畅通 / congestedMeters=0';
});

check('C8', 'tmc_distance 为 "0" / 缺失 / 非数字 → distance=0，不抛异常', () => {
  const json = { route: { paths: [{ distance: '10000', cost: { duration: '600' }, steps: [
    { road_name: 'A', tmcs: [{ tmc_status: '拥堵', tmc_distance: '0' }] },
    { road_name: 'B', tmcs: [{ tmc_status: '拥堵' }] },
    { road_name: 'C', tmcs: [{ tmc_status: '拥堵', tmc_distance: 'abc' }] },
  ] }] } };
  const rt = parseAmapV5(json, { id: 'x', name: 'x', direction: 0 });
  eq(rt.segments.map((s) => s.distance).join(','), '0,0,0', '三段 distance 均应为 0');
  eq(rt.congestedMeters, 0, 'congestedMeters');
  return '无异常，dist=0,0,0';
});

check('C9', 'paths=[] / route 缺失 → error="无可用路线"', () => {
  const a = parseAmapV5({ route: { paths: [] } }, { id: 'x', name: 'x', direction: 0 });
  eq(a.error, '无可用路线', 'paths=[]');
  const b = parseAmapV5({}, { id: 'x', name: 'x', direction: 0 });
  eq(b.error, '无可用路线', 'route 缺失');
  const c = parseAmapV5(null, { id: 'x', name: 'x', direction: 0 });
  eq(c.error, '无可用路线', 'null 树');
  eq(a.congestedMeters, 0, 'error 时 congestedMeters=0');
  eq(a.durationMin, 0, 'error 时 durationMin=0');
  return '三种空输入均返回 error';
});

// ===========================================================================
// 三、通知四槽位（设计稿逐字）
// ===========================================================================
console.log('\n── 三、通知四槽位（V1/V2/V5/降级/超长名）──');

check('C10', '全部路线 error → 四槽位 = V5 逐字串', () => {
  const c = buildNotificationContent(DIR_WORK, [ERR('走环线'), ERR('走四环')], '8:05');
  eq(c.title, '⚪ 上班路况', 'V5 title');
  eq(c.subText, '', 'V5 subText（槽位停用，恒空串）');
  eq(c.contentText, '路况没取到，点开重试', 'V5 contentText');
  eq(c.bigText, '⚪ 路况没取到，点开重试', 'V5 bigText');
  return '四槽位逐字一致';
});

check('C11', '单条路线 → 名 / 耗时 / 色带 3 行（V2）', () => {
  const a = T('上班走环线', 2760, '缓行', 22000, 0);
  const c = buildNotificationContent(DIR_WORK, [a], '8:05');
  eq(c.title, '🟡 上班走环线 46分', 'V2 title');
  eq(c.contentText, '缓行 · 全程22公里', 'V2 contentText（无拥堵 -> 状态词 + 全程里程）');
  eq(c.bigText,
    '上班走环线\n' +
    '46分 · 缓行\n' +
    '🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨', 'V2 bigText（无拥堵：第1行只有路线名、第2行无「堵」）');
  eq(c.bigText.split('\n').length, 3, '单条路线 = 3 行');
  return '四槽位逐字一致';
});

check('C12', 'congestedMeters=0（全畅通）→ 全文不出现「堵」字', () => {
  const a = T('上班走环线', 2760, '畅通', 22000, 0);
  const c = buildNotificationContent(DIR_WORK, [a], '8:05');
  assert(!c.bigText.includes('堵'), 'bigText 不应含“堵”：' + c.bigText);
  assert(!c.contentText.includes('堵'), 'contentText 不应含“堵”');
  eq(c.contentText, '顺畅 · 全程22公里', '无拥堵 contentText=状态词+全程里程');
  eq(c.bigText.split('\n')[0], '上班走环线', '无拥堵时第 1 行只有路线名（不拼「最堵」）');
  eq(c.bigText.split('\n')[1], '46分 · 顺畅', '畅通 -> label 顺畅');
  // 色带仍然要画（可能是全绿）
  eq(c.bigText.split('\n')[2], '🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩', '无拥堵也要画色带');
  return '无「堵」字，色带仍画';
});

check('C13', '失败路线排最后、不画色带；contentText 只反映推荐那条', () => {
  const ok1 = T('上班走环线', 2760, '缓行', 21200, 3200, '西直门北大街');
  const bad = ERR('上班走四环');
  const c1 = buildNotificationContent(DIR_WORK, [ok1, bad], '8:05');
  eq(c1.contentText, '缓行 · 堵3.2公里 · 最堵西直门北大街', '折叠态只讲推荐那条');
  eq(c1.bigText,
    '上班走环线  最堵西直门北大街\n' +
    '46分 · 缓行 · 堵3.2公里\n' +
    '🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨\n' +
    '⚪ 上班走四环 没取到', 'bigText 失败行在最后');
  const lines = c1.bigText.split('\n');
  eq(lines.length, 4, '成功那条 3 行 + 失败那条 1 行');
  assert(!/🟥|🟨|🟩|⬜/.test(lines[3]), '失败行不应画色带：' + lines[3]);
  return '失败行置底、只占 1 行、无 emoji 色带';
});

check('C14', '超长路线名（13 字）→ title 用**全名**（不主动截断）；bigText 也不截', () => {
  const s13 = '一二三四五六七八九十壹贰叁'; // 13 字
  eq(shortName(s13), '一二三四五六七八九十壹…', 'shortName 自身规则不变');
  const a = T(s13, 2760, '缓行', 22000, 0);
  const c = buildNotificationContent(DIR_WORK, [a], '8:05');
  eq(c.title, '🟡 ' + s13 + ' 46分', 'title 用全名（路线名优先，被系统截断的是末尾耗时）');
  assert(c.title.includes(s13), 'title 不应主动截断路线名');
  assert(!c.title.includes('…'), 'title 不应出现省略号');
  eq(c.bigText.split('\n')[0], s13, 'bigText 第 1 行也是全名');
  // contentText 不含路线名，故不受名字长度影响
  assert(!c.contentText.includes(s13), 'contentText 不应再出现路线名');
  return `title='${c.title}'（${[...c.title].length} 码点），路线名全名保留`;
});

// ===========================================================================
// 四、formatMeters 与 Kotlin 整数运算一致性
// ===========================================================================
console.log('\n── 四、formatMeters（含 Kotlin 整数运算等价性）──');

check('C15', 'formatMeters 边界：0/999/1000/1500/8000/22000', () => {
  eq(formatMeters(0), '0米', '0');
  eq(formatMeters(999), '999米', '999');
  eq(formatMeters(1000), '1公里', '1000');
  eq(formatMeters(1500), '1.5公里', '1500');
  eq(formatMeters(8000), '8公里', '8000');
  eq(formatMeters(22000), '22公里', '22000');
  return '0米/999米/1公里/1.5公里/8公里/22公里';
});

check('C16', 'formatMeters 与 Kotlin (meters+50)/100 整数运算在全区间一致', () => {
  const kotlin = (m) => {
    if (m < 1000) return m + '米';
    const km10 = Math.trunc((m + 50) / 100);
    const whole = Math.trunc(km10 / 10);
    const frac = km10 % 10;
    return frac === 0 ? whole + '公里' : whole + '.' + frac + '公里';
  };
  let mismatch = 0, firstBad = '';
  for (let m = 0; m <= 60000; m += 1) {
    if (formatMeters(m) !== kotlin(m)) { mismatch++; if (!firstBad) firstBad = `${m}: js=${formatMeters(m)} kt=${kotlin(m)}`; }
  }
  eq(mismatch, 0, 'JS 与 Kotlin 整数运算差异数（附首个：' + firstBad + '）');
  return '0–60000 米逐值一致（0 处差异）';
});

// ===========================================================================
// 五、与设计稿 docs/notification-redesign.md 第 9 节逐字对照
// ===========================================================================
console.log('\n── 五、设计稿 §9 逐字样例对照（当前文档 vs 实现）──');

check('C17', 'V1/V3 逐字对照 contract §7.2（并直接读文档，抓文档漂移）', () => {
  const ring = T('上班走环线', 2760, '缓行', 21200, 3200, '西三环');
  const fourRing = T('上班走四环', 3300, '拥堵', 18000, 8000, '东四环');
  const fiveRing = T('上班走五环', 3600, '严重拥堵', 20000, 12500, '北五环');
  const v1 = buildNotificationContent(DIR_WORK, [ring, fourRing], '08:05');
  const v3 = buildNotificationContent(DIR_WORK, [ring, fourRing, fiveRing], '08:05');

  const DOC = {
    'V1.title': ['🟡 上班走环线 46分', v1.title],
    'V1.subText': ['', v1.subText],
    'V1.contentText': ['缓行 · 堵3.2公里 · 最堵西三环', v1.contentText],
    'V1.bigText.line1': ['上班走环线  最堵西三环', v1.bigText.split('\n')[0]],
    'V1.bigText.line2': ['46分 · 缓行 · 堵3.2公里', v1.bigText.split('\n')[1]],
    'V1.bigText.line3': ['🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨', v1.bigText.split('\n')[2]],
    'V1.bigText.line4': ['上班走四环  最堵东四环', v1.bigText.split('\n')[3]],
    'V1.bigText.line5': ['55分 · 拥堵 · 堵8公里', v1.bigText.split('\n')[4]],
    'V1.bigText.line6': ['🟨🟨🟨🟨🟨🟨🟨🟨🟥🟥🟥🟥🟥🟥', v1.bigText.split('\n')[5]],
    'V3.contentText': ['缓行 · 堵3.2公里 · 最堵西三环', v3.contentText],
    'V3.bigText.line7': ['上班走五环  最堵北五环', v3.bigText.split('\n')[6]],
    'V3.bigText.line8': ['60分 · 严重拥堵 · 堵12.5公里', v3.bigText.split('\n')[7]],
    'V3.bigText.line9': ['🟨🟨🟨🟨🟨🟥🟥🟥🟥🟥🟥🟥🟥🟥', v3.bigText.split('\n')[8]],
  };
  const diffs = [];
  for (const k of Object.keys(DOC)) {
    const [doc, impl] = DOC[k];
    if (doc !== impl) diffs.push(`${k}\n   契约: ${JSON.stringify(doc)}\n   实现: ${JSON.stringify(impl)}`);
  }
  console.log('        V1 实现：' + JSON.stringify(v1));
  console.log('        V3 实现：' + JSON.stringify(v3));
  if (diffs.length) throw new Error('契约≠实现:\n' + diffs.join('\n'));

  // —— 真正去读文档，抓「代码改了文档没改」这类漂移 ——
  const ct = read('./contract.md');
  const doc = read('../docs/notification-redesign.md');
  const wantLines = [
    '上班走环线  最堵西三环',
    '46分 · 缓行 · 堵3.2公里',
    '🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨',
    '上班走四环  最堵东四环',
    '55分 · 拥堵 · 堵8公里',
    '🟨🟨🟨🟨🟨🟨🟨🟨🟥🟥🟥🟥🟥🟥',
    '上班走五环  最堵北五环',
    '60分 · 严重拥堵 · 堵12.5公里',
    '🟨🟨🟨🟨🟨🟥🟥🟥🟥🟥🟥🟥🟥🟥',
  ];
  const docProblems = [];
  for (const w of wantLines) {
    if (!doc.split('\n').includes(w)) docProblems.push('设计稿缺该样例行：' + JSON.stringify(w));
    if (!ct.includes(w)) docProblems.push('contract 缺该样例行：' + JSON.stringify(w));
  }
  for (const [n, s] of [['设计稿', doc], ['contract', ct]]) {
    // (a) 不允许残留全角空格 / 旧的结论行 / 旧的 › 前缀
    if (s.includes('\u3000')) docProblems.push(`${n} 仍含 U+3000`);
    if (s.includes('建议走【')) docProblems.push(`${n} 仍含旧结论行「建议走【」`);
    if (s.includes('› 备选【')) docProblems.push(`${n} 仍有旧格式「› 备选【」行`);
    // (b) 格数说明必须已更新为 14 格
    if (!s.includes('14 格')) docProblems.push(`${n} 未说明 14 格色带`);
    // (c) 三行改版的口径必须写进文档（路线名优先 + 每条 3 行）
    if (!s.includes('路线名优先')) docProblems.push(`${n} 未说明「路线名优先」`);
    if (!s.includes('每条路线 3 行') && !s.includes('每条 3 行')) docProblems.push(`${n} 未说明「每条路线 3 行」`);
  }
  if (!ct.includes('worstCongestedRoad')) docProblems.push('contract 未记录 worstCongestedRoad');
  if (docProblems.length) throw new Error('文档漂移:\n - ' + docProblems.join('\n - '));
  return 'V1/V3 十处逐字一致 + contract/设计稿含新样例、无 U+3000、无旧结论行残留';
});

check('C18', 'V2/V5/V8 逐字对照（contract §7.2 / 设计稿 §9）', () => {
  const v2 = buildNotificationContent(DIR_WORK, [T('上班走环线', 2760, '缓行', 22000, 0)], '08:05');
  const v5 = buildNotificationContent(DIR_WORK, [ERR('走环线')], '08:05');
  const longName = '上班走京通快速转东四环避开国贸';
  const v8 = buildNotificationContent(DIR_WORK, [T(longName, 2760, '缓行', 22000, 0)], '08:05');
  eq(v2.title, '🟡 上班走环线 46分', 'V2.title');
  eq(v2.subText, '', 'V2.subText（槽位停用）');
  eq(v2.contentText, '缓行 · 全程22公里', 'V2.contentText');
  eq(v2.bigText,
    '上班走环线\n' +
    '46分 · 缓行\n' +
    '🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨', 'V2.bigText');
  eq(v5.title, '⚪ 上班路况', 'V5.title');
  eq(v5.subText, '', 'V5.subText（槽位停用）');
  eq(v5.contentText, '路况没取到，点开重试', 'V5.contentText');
  eq(v5.bigText, '⚪ 路况没取到，点开重试', 'V5.bigText');
  eq(v8.title, '🟡 ' + longName + ' 46分', 'V8.title（路线名全名，不主动截断）');
  assert(v8.bigText.split('\n')[0].includes(longName), 'V8 bigText 用全名（不截断）');
  eq(v8.contentText, '缓行 · 全程22公里', 'V8.contentText（不含路线名）');
  // 设计稿里的 V8 三行必须与实现一致
  const doc = read('../docs/notification-redesign.md');
  for (const line of v8.bigText.split('\n')) {
    assert(doc.split('\n').includes(line), '设计稿 V8 缺行：' + JSON.stringify(line));
  }
  return 'V2/V5/V8 一致（title 用全名、bigText 三行）';
});

check('C28', 'V4（某条失败）逐字对照：失败行只占 1 行', () => {
  const ring = T('上班走环线', 2760, '缓行', 21200, 3200, '西三环');
  const v4 = buildNotificationContent(DIR_WORK, [ring, ERR('上班走四环')], '08:05');
  eq(v4.contentText, '缓行 · 堵3.2公里 · 最堵西三环', 'V4.contentText（只说推荐那条）');
  eq(v4.bigText,
    '上班走环线  最堵西三环\n' +
    '46分 · 缓行 · 堵3.2公里\n' +
    '🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨\n' +
    '⚪ 上班走四环 没取到', 'V4.bigText');
  eq(v4.bigText.split('\n').length, 4, '成功 3 行 + 失败 1 行 = 4');
  return '一致';
});

check('C29', 'V6（降级）：标题前缀 ⚠️ + 第 1 行路名保留 + 末行追加 degraded_hint', () => {
  const strings = read('../app/src/main/res/values/strings.xml');
  const m = strings.match(/<string name="degraded_hint">([^<]+)<\/string>/);
  assert(m, '未找到 R.string.degraded_hint');
  const hint = m[1];
  // 文案语义守卫：必须覆盖「未配 Key 走 mock」与「真实调用失败回退 mock」两种原因，
  // 故不得把原因写死成某一种（旧文案「真实路况获取失败」已不成立）。
  assert(hint.startsWith('⚠️'), 'degraded_hint 应以 ⚠️ 开头，实际=' + JSON.stringify(hint));
  assert(hint.includes('模拟数据'), 'degraded_hint 应说明是模拟数据，实际=' + JSON.stringify(hint));
  assert(!hint.includes('获取失败'), 'degraded_hint 不应写死「获取失败」（未配 Key 时并未发起请求）');
  // 降级：结果里任一 degraded=true（与 NotificationHelper 的 anyDegraded 同口径）
  const ring = T('上班走环线', 2760, '缓行', 21200, 3200, '西三环');
  ring.degraded = true;
  const fourRing = T('上班走四环', 3300, '拥堵', 18000, 8000, '东四环');
  fourRing.degraded = true;
  const base = buildNotificationContent(DIR_WORK, [ring, fourRing], '08:05');
  // 按 NotificationHelper.kt 源码语义模拟展示层加工（Kotlin 本机无法运行）
  const title = '⚠️' + base.title;
  const bigText = base.bigText + '\n' + hint;
  eq(title, '⚠️🟡 上班走环线 46分', 'V6.title');
  const lines = bigText.split('\n');
  // 降级不再删任何内容：第 1 行的路线名/路名是核心信息
  eq(lines[0], '上班走环线  最堵西三环', 'V6 第 1 行（降级也保留路名）');
  assert(lines[0].includes('最堵'), 'V6 降级时第 1 行仍要带路名');
  eq(lines[lines.length - 1], hint, 'V6 末行 = degraded_hint（与 strings.xml 逐字一致）');
  eq(lines.length, 6 + 1, '2 条 × 3 行 + 1 行降级提示');
  // 路名同时留在 contentText（锁屏仍可见）
  eq(base.contentText, '缓行 · 堵3.2公里 · 最堵西三环', 'V6 contentText 仍带路名');
  return '标题前缀 ⚠️、路名保留、末行降级；hint=' + JSON.stringify(hint);
});

check('C30', 'V7（状态未知）逐字对照', () => {
  const unknown = T('上班走环线', 2760, '未知', 21200, 0);
  const v7 = buildNotificationContent(DIR_WORK, [unknown, T('上班走四环', 3300, '拥堵', 18000, 8000, '东四环')], '08:05');
  eq(v7.title, '⚪ 上班走环线 46分', 'V7.title');
  eq(v7.contentText, '未知 · 全程21.2公里', 'V7.contentText');
  eq(v7.bigText.split('\n')[0], '上班走环线', 'V7 bigText 首行（无拥堵 -> 只有路线名）');
  eq(v7.bigText.split('\n')[1], '46分 · 未知', 'V7 bigText 第 2 行');
  eq(v7.bigText.split('\n')[2], '⬜⬜⬜⬜⬜⬜⬜⬜⬜⬜⬜⬜⬜⬜', 'V7 未知 -> 整条灰带');
  assert(!v7.bigText.split('\n')[1].includes('堵'), 'V7 未知条不应显示“堵”');
  return '一致';
});

check('C27', '域不变量：含拥堵分段的路线 worstStatus 必为 拥堵/严重拥堵', () => {
  const json = { route: { paths: [{ distance: '10000', cost: { duration: '600' }, steps: [
    { road_name: 'A', tmcs: [{ tmc_status: '缓行', tmc_distance: '7000' }, { tmc_status: '拥堵', tmc_distance: '3000' }] },
  ] }] } };
  const rt = parseAmapV5(json, { id: 'x', name: 'x', direction: 0 });
  eq(rt.congestedMeters, 3000, 'congestedMeters');
  assert(rt.worstStatus === '拥堵' || rt.worstStatus === '严重拥堵',
    '含拥堵分段时 worstStatus 应为 拥堵/严重拥堵，实际=' + rt.worstStatus);
  console.log('        注：设计稿示例「缓行 + 堵3.2公里」在真实数据中不可达，文档 L222 已注明“镜像实现真实输出/示例数据”，可接受。');
  return 'worstStatus=' + rt.worstStatus;
});

// ===========================================================================
// 六、三边一致性（Kotlin ↔ JS ↔ contract）文本级核对
// ===========================================================================
console.log('\n── 六、三边一致性（逐字）──');

const KT = '../app/src/main/java/com/example/commutetraffic/util/TrafficUtils.kt';
const KT_NH = '../app/src/main/java/com/example/commutetraffic/util/NotificationHelper.kt';
const KT_MOCK = '../app/src/main/java/com/example/commutetraffic/net/MockClient.kt';
const KT_AMAP = '../app/src/main/java/com/example/commutetraffic/net/AmapClient.kt';
const KT_MODELS = '../app/src/main/java/com/example/commutetraffic/model/Models.kt';
const KT_RD = '../app/src/main/java/com/example/commutetraffic/RouteDetailActivity.kt';

check('C19', 'Kotlin 单测期望 bigText = JS 镜像输出（逐字）；第 1 行「名 + 两空格 + 最堵路名」；色带独立 14 格', () => {
  const ktTest = read('../app/src/test/java/com/example/commutetraffic/util/TrafficUtilsTest.kt');
  const fnIdx = ktTest.indexOf('fun buildNotificationContent_twoRoutes_fourSlots');
  assert(fnIdx > 0, '未找到 buildNotificationContent_twoRoutes_fourSlots 单测');
  const rest = ktTest.slice(fnIdx);
  const m = rest.match(/"""\n([\s\S]*?)\n\s*"""/);
  assert(m, '未找到三引号 bigText 期望值');

  // 手工 trimIndent：去掉公共缩进
  const rawLines = m[1].split('\n');
  const indents = rawLines.filter((l) => l.trim().length > 0).map((l) => l.match(/^ */)[0].length);
  const indent = Math.min(...indents);
  const ktExpected = rawLines.map((l) => l.slice(indent)).join('\n');

  // 与 Kotlin 单测同夹具：46分 缓行 无拥堵；备选 55分 拥堵 堵8公里
  const actual = buildNotificationContent(DIR_WORK, [
    T('上班走环线', 2760, '缓行', 21200, 0),
    T('上班走四环', 3300, '拥堵', 18000, 8000, '东四环'),
  ], '8:05').bigText;
  eq(ktExpected, actual, 'Kotlin 单测期望 bigText ≠ JS 镜像实现输出（两侧有一侧过时）');

  const lines = actual.split('\n');
  eq(lines.length, 6, '2 条 × 3 行');
  // 第 1 行：无拥堵时只有路线名（不带任何前缀 / 状态 emoji）
  eq(lines[0], '上班走环线', '第 1 行（无拥堵）= 只有路线名');
  assert(!/^[🟢🟡🔴⚪]/u.test(lines[0]), '第 1 行不应以状态圆点开头');
  // 有拥堵那条：路线名 + 两个空格 + 最堵路名
  assert(lines[3].includes('  最堵'), '第 4 行应为「名 + 两个空格 + 最堵路名」，实际=' + JSON.stringify(lines[3]));
  assert(!/^[🟢🟡🔴⚪]/u.test(lines[3]), '第 4 行不应以状态圆点开头');
  // 第 2 行：耗时 · 状态 · 拥堵；不再有「最堵」
  assert(lines[1].includes('分 · '), '第 2 行应为「N分 · 状态」：' + JSON.stringify(lines[1]));
  assert(!lines[1].includes('最堵'), '第 2 行不应重复「最堵」');
  // 色带独立成行：方块之间不得有空格；必须 14 格
  const bandLine = lines[2];
  assert(/^[🟩🟨🟥⬜]+$/u.test(bandLine), '色带行必须是连续方块、不含空格：' + JSON.stringify(bandLine));
  eq([...bandLine].length, 14, '通知色带格数');
  eq([...bandLine].length, I.NOTIF_BAND_CELLS, '色带格数应等于 NOTIF_BAND_CELLS');

  // 四边一致：Kotlin / JS 镜像 / contract / 设计稿 都要出现同一新格式
  const quad = [
    ['Kotlin TrafficUtils.kt', read(KT).includes('  最堵')],
    ['JS index.js', read('./index.js').includes('  最堵')],
    ['contract.md', read('./contract.md').includes('上班走环线  最堵西三环')],
    ['docs/notification-redesign.md', read('../docs/notification-redesign.md').includes('上班走环线  最堵西三环')],
  ];
  const missing = quad.filter(([, okFlag]) => !okFlag).map(([n]) => n);
  eq(missing.length, 0, '以下文件未同步为新格式：' + missing.join(' / '));
  assert(!ktTest.includes('\u3000'), 'Kotlin 单测中不应残留 U+3000');
  // 「推荐」标识必须绝迹（三个源文件）
  for (const [n, src] of [['Kotlin', read(KT)], ['JS', read('./index.js')], ['Kotlin 单测', ktTest]]) {
    assert(!src.includes('👉'), `${n} 仍残留 👉 推荐标识`);
  }
  return 'Kotlin/JS 期望逐字一致；名+最堵首行；14 格独立色带；四边一致；👉 绝迹';
});

check('C20', '每条路线 3 行（名 / 耗时 / 14 格色带）；错误行只 1 行；全文无 U+3000', () => {
  const a = T('上班走环线', 2760, '缓行', 21200, 3200, '西三环');
  const b = T('上班走四环', 3300, '拥堵', 18000, 8000, '东四环');
  const c = T('上班走六环', 3000, '拥堵', 30000, 5000, '南六环');
  const r = buildNotificationContent(DIR_WORK, [a, b, c], '8:05');
  const lines = r.bigText.split('\n');
  eq(lines.length, 9, 'bigText 行数（3 条 × 3 行）');

  // 1) 名行：不得以空白/emoji 开头，必须含路线名
  for (let i = 0; i < lines.length; i += 3) {
    const ln = lines[i];
    const no = i + 1;
    assert(!/^\s/u.test(ln), `第 ${no} 行不得以空白开头`);
    assert(!/^[🟢🟡🔴⚪👉]/u.test(ln), `第 ${no} 行不应以状态 emoji 开头：${JSON.stringify(ln)}`);
    assert(ln.includes('  最堵'), `第 ${no} 行应为「名  最堵路名」：${JSON.stringify(ln)}`);
  }
  // 2) 耗时行：含「分 · 」，且不重复「最堵」
  for (let i = 1; i < lines.length; i += 3) {
    assert(lines[i].includes('分 · '), `第 ${i + 1} 行应含「N分 · 状态」：${JSON.stringify(lines[i])}`);
    assert(!lines[i].includes('最堵'), `第 ${i + 1} 行不应重复「最堵」：${JSON.stringify(lines[i])}`);
  }
  // 3) 色带行：14 格、连续无空格
  for (let i = 2; i < lines.length; i += 3) {
    const band = lines[i];
    assert(/^[🟩🟨🟥⬜]+$/u.test(band), `第 ${i + 1} 行应为纯色带：${JSON.stringify(band)}`);
    eq([...band].length, 14, `第 ${i + 1} 行色带格数`);
  }

  // 4) 折叠态 contentText 是独立槽位，不带色带
  assert(!/[🟩🟨🟥⬜]/u.test(r.contentText), 'contentText 不应含色带方块：' + r.contentText);

  // 5) 失败行是「⚪ 名 没取到」，只占 1 行、不画色带、不带【】
  const rf = buildNotificationContent(DIR_WORK, [a, ERR('上班走四环')], '8:05');
  const rlines = rf.bigText.split('\n');
  eq(rlines.length, 4, '成功 3 行 + 失败 1 行');
  const failLine = rlines.pop();
  eq(failLine, '⚪ 上班走四环 没取到', '失败行');
  assert(!/[🟩🟨🟥⬜]/u.test(failLine), '失败行不应画色带');

  // 6) 整个载荷不允许出现 U+3000，也不允许出现旧的 › 前缀 / 【】查询失败
  const blob = [r.title, r.subText, r.contentText, r.bigText, rf.bigText].join('\u0000');
  assert(!blob.includes('\u3000'), '通知载荷中不应出现 U+3000 全角空格');
  assert(!blob.includes('›'), '通知载荷中不应再出现旧的 › 层级标记');
  assert(!blob.includes('查询失败'), '旧文案「查询失败」已废弃');
  return '9 行（3×3）；contentText/失败行无色带；无 U+3000 / ›';
});

check('C21', '核心符号一致性：· / 两个空格 / emoji / 色带方块 / ⚠️ 位置；旧格式与「推荐」标识已绝迹', () => {
  const src = read(KT);
  const nh = read(KT_NH);
  assert(src.includes('分 · '), 'Kotlin 应使用 “分 · ”（带空格）');
  assert(src.includes('  最堵'), 'Kotlin 第 1 行应用**两个空格**分隔路线名与「最堵{路名}」');
  assert(src.includes('最堵'), 'Kotlin 应支持「最堵{路名}」');
  // 「推荐」标识已取消：源码里不得再出现 👉
  assert(!src.includes('👉'), 'Kotlin 仍残留 👉（推荐标识已取消）');
  assert(!read('./index.js').includes('👉'), 'index.js 仍残留 👉（推荐标识已取消）');
  ['🔴', '🟡', '🟢', '⚪'].forEach((e) => assert(src.includes(e), 'Kotlin 缺少 emoji ' + e));
  // 色带方块（设备 NotoColorEmoji.ttf 已确认存在）
  ['🟩', '🟨', '🟥', '⬜'].forEach((e) => assert(src.includes(e), 'Kotlin 缺少色带 emoji ' + e));
  assert(nh.includes('"⚠️${content.title}"'), 'NotificationHelper 应在 title 前缀 ⚠️');
  assert(nh.includes('content.bigText + "\\n"'), 'NotificationHelper 应在 bigText 末行追加');
  // subText 槽位停用：展示层必须**不再调** setSubText（否则 title 宽度又被挤掉）
  assert(!/setSubText\s*\(/.test(nh), 'NotificationHelper 不应再调 setSubText（把宽度让给 title）');
  // 降级提示在 strings.xml 末行追加；文案须同时覆盖「未配 Key」与「调用失败」两种原因
  const strings = read('../app/src/main/res/values/strings.xml');
  assert(strings.includes('⚠️'), 'strings.xml degraded_hint 应以 ⚠️ 开头');
  assert(strings.includes('模拟数据'), 'strings.xml degraded_hint 应说明是模拟数据（覆盖未配 Key / 调用失败两种原因）');
  // 旧格式必须绝迹：结论行「建议走【」/「› 备选【」/「【名】查询失败」
  assert(!src.includes('建议走【'), 'Kotlin 仍残留旧结论行「建议走【」');
  assert(!src.includes('备选【'), 'Kotlin 仍残留旧格式「备选【」');
  assert(!src.includes('查询失败'), 'Kotlin 仍残留旧失败行「查询失败」');
  assert(!src.includes('\u203A'), 'Kotlin 仍残留 U+203A ›（旧层级标记已废弃）');
  assert(!read('./index.js').includes('建议走【'), 'index.js 仍残留旧结论行「建议走【」');
  assert(!read('./index.js').includes('备选【'), 'index.js 仍残留旧格式「备选【」');
  for (const [ch, why] of RETIRED) {
    assert(!src.includes(ch), 'Kotlin 源码仍含已废弃字符 ' + why);
  }
  return '符号/emoji/色带/⚠️ 位置一致；旧格式零残留';
});

check('C22', '共享常量/函数名三边一致（含 bandCells / sortByDuration / bandEmoji / CongestedRoad）', () => {
  const ct = read('./contract.md');
  const js = read('./index.js');
  eq((read(KT_MOCK).match(/MOCK_BASE_SPEED_MPS\s*=\s*12\.0/) || [])[0], 'MOCK_BASE_SPEED_MPS = 12.0', 'Kotlin 常量');
  assert(js.includes('const MOCK_BASE_SPEED_MPS = 12.0;'), 'JS 常量');
  assert(ct.includes('MOCK_BASE_SPEED_MPS = 12.0'), 'contract 常量');
  ['formatMeters', 'shortName', 'buildNotificationContent', 'parseAmapV5', 'pickRecommended',
    'sortByDuration', 'bandCells', 'bandEmoji', 'bandColorRes', 'statusLine'].forEach((f) => {
    assert(js.includes(f), 'index.js 缺少 ' + f);
  });
  ['shortName', 'buildNotificationContent', 'parseAmapV5', 'pickRecommended',
    'sortByDuration', 'bandCells', 'bandEmoji', 'bandColorRes', 'CongestedRoad', 'statusLine'].forEach((f) => {
    assert(ct.includes(f), 'contract 缺少 ' + f);
  });
  if (!ct.includes('formatMeters')) {
    console.log('        （Low）contract.md 未以函数名提及 formatMeters（仅 §7 以 {km} 记法描述规则）');
  }
  assert(read(KT).includes('fun formatMeters'), 'Kotlin formatMeters');
  assert(read(KT).includes('fun shortName'), 'Kotlin shortName');
  assert(read(KT).includes('fun maskKey'), 'Kotlin maskKey');
  assert(read(KT).includes('fun sortByDuration'), 'Kotlin sortByDuration');
  assert(read(KT).includes('fun bandCells'), 'Kotlin bandCells');
  assert(read(KT).includes('fun bandEmoji'), 'Kotlin bandEmoji');
  assert(read(KT).includes('fun bandColorRes'), 'Kotlin bandColorRes');
  assert(read(KT).includes('fun statusLine'), 'Kotlin statusLine');
  assert(js.includes('function statusLine'), 'JS statusLine');
  assert(js.includes('function maskKey'), 'JS maskKey');
  assert(js.includes('function sortByDuration'), 'JS sortByDuration');
  assert(js.includes('function bandCells'), 'JS bandCells');
  assert(ct.includes('maskKey'), 'contract 未提及 maskKey');
  assert(read(KT).includes('fun buildNotificationContent'), 'Kotlin buildNotificationContent');
  assert(read(KT_AMAP).includes('fun parseAmapV5'), 'Kotlin parseAmapV5');
  assert(read(KT_AMAP).includes('fun tmcsOf'), 'Kotlin tmcsOf');
  assert(read(KT_MODELS).includes('val congestedMeters'), 'Kotlin congestedMeters');
  assert(read(KT_MODELS).includes('data class CongestedRoad'), 'Kotlin CongestedRoad');
  assert(js.includes('function tmcsOf'), 'JS tmcsOf');
  // 格数常量两侧一致（详情页已改用 BandView 连续色带，DETAIL_BAND_CELLS 在 Kotlin 侧标 @Deprecated，
  // 常量仍保留：node 的 20 格回归用例与这里的镜像核对都还引用它）
  assert(read(KT).includes('NOTIF_BAND_CELLS = 14'), 'Kotlin NOTIF_BAND_CELLS=14');
  assert(js.includes('NOTIF_BAND_CELLS = 14;'), 'JS NOTIF_BAND_CELLS=14');
  assert(read(KT).includes('DETAIL_BAND_CELLS = 20'), 'Kotlin DETAIL_BAND_CELLS=20（仅保留给镜像，详情页不再使用）');
  assert(js.includes('DETAIL_BAND_CELLS = 20;'), 'JS DETAIL_BAND_CELLS=20（仅保留给镜像）');
  assert(read(KT).includes('MAX_NOTIFICATION_ROUTES = 3'), 'Kotlin MAX_NOTIFICATION_ROUTES=3');
  assert(js.includes('MAX_NOTIFICATION_ROUTES = 3;'), 'JS MAX_NOTIFICATION_ROUTES=3');
  // 色带格数（折叠 / 展开两套，按视觉定）：两侧必须同值
  // 2026-10 第四次改版：`NOTIF_ROUTE_LINES` 已下线（三行格式被两行格式取代），
  // 换成「折叠态 6 格」与「展开态每行 26 字预算」两个常量；规格 §8 点名要三方核对。
  assert(read(KT).includes('NOTIF_BAND_CELLS_COLLAPSED = 6'), 'Kotlin NOTIF_BAND_CELLS_COLLAPSED=6');
  assert(js.includes('NOTIF_BAND_CELLS_COLLAPSED = 6;'), 'JS NOTIF_BAND_CELLS_COLLAPSED=6');
  assert(read(KT).includes('NOTIF_ROW_LINE_MAX_WIDTH = 26.0'), 'Kotlin NOTIF_ROW_LINE_MAX_WIDTH=26.0');
  assert(js.includes('NOTIF_ROW_LINE_MAX_WIDTH = 26.0;'), 'JS NOTIF_ROW_LINE_MAX_WIDTH=26.0');
  assert(typeof I.NOTIF_BAND_CELLS_COLLAPSED === 'number', 'index.js 未导出 NOTIF_BAND_CELLS_COLLAPSED');
  assert(typeof I.NOTIF_ROW_LINE_MAX_WIDTH === 'number', 'index.js 未导出 NOTIF_ROW_LINE_MAX_WIDTH');
  // 新增文案辅助函数：两侧同名、node 侧可 require
  ['statusShort', 'notifSingleLine', 'notifRowLine', 'bandLine'].forEach((f) => {
    assert(js.includes('function ' + f), 'index.js 缺少 ' + f);
    assert(typeof I[f] === 'function', 'index.js 未导出 ' + f);
  });
  ['statusShort', 'notifSingleLine', 'notifRowLine', 'bandLine'].forEach((f) => {
    assert(read(KT).includes('fun ' + f), 'Kotlin 缺少 ' + f);
  });
  assert(!read(KT).includes('NOTIF_ROUTE_LINES'), 'Kotlin 仍残留已下线的 NOTIF_ROUTE_LINES');
  assert(!js.includes('NOTIF_ROUTE_LINES'), 'index.js 仍残留已下线的 NOTIF_ROUTE_LINES');
  // 新增纯函数：两侧同名、contract 有记录、node 侧可 require
  assert(read(KT).includes('fun worstCongestedRoad'), 'Kotlin worstCongestedRoad');
  assert(js.includes('function worstCongestedRoad'), 'JS worstCongestedRoad');
  assert(typeof I.worstCongestedRoad === 'function', 'index.js 未导出 worstCongestedRoad');
  assert(ct.includes('worstCongestedRoad'), 'contract 未记录 worstCongestedRoad');
  return '函数名/常量/格数三边齐全';
});

check('C23', '源码（.kt/.js）中 extraMin / FREE_FLOW_SPEED / buildNotificationText 零命中（排除注释）', () => {
  const files = [KT, KT_NH, KT_MOCK, KT_AMAP, KT_MODELS, KT_RD,
    '../app/src/test/java/com/example/commutetraffic/util/TrafficUtilsTest.kt',
    '../app/src/test/java/com/example/commutetraffic/net/AmapClientParseTest.kt',
    '../app/src/test/java/com/example/commutetraffic/net/MockClientTest.kt',
    './index.js'];
  const terms = ['extraMin', 'FREE_FLOW_SPEED', 'buildNotificationText'];
  const codeHits = [], commentHits = [];
  for (const f of files) {
    const lines = read(f).split('\n');
    lines.forEach((ln, i) => {
      for (const t of terms) {
        if (ln.includes(t)) {
          const trim = ln.trim();
          const isComment = trim.startsWith('//') || trim.startsWith('*') || trim.startsWith('/*');
          (isComment ? commentHits : codeHits).push(`${f}:${i + 1}  ${trim}`);
        }
      }
    });
  }
  commentHits.forEach((h) => console.log('        （注释/说明，不算问题） ' + h));
  eq(codeHits.length, 0, '源码中不应有残留引用（非注释），命中：\n' + codeHits.join('\n'));
  return `源码零命中；注释说明 ${commentHits.length} 处（已列出）`;
});

check('C24', 'RouteDetailActivity / Models 无 extraMin / FREE_FLOW_SPEED 使用', () => {
  for (const f of [KT_RD, KT_MODELS]) {
    const lines = read(f).split('\n');
    lines.forEach((ln, i) => {
      const trim = ln.trim();
      const isComment = trim.startsWith('//') || trim.startsWith('*') || trim.startsWith('/*') || trim.startsWith('*/');
      if ((ln.includes('extraMin') || ln.includes('FREE_FLOW_SPEED')) && !isComment) {
        throw new Error(`${f}:${i + 1} 存在非注释残留引用: ${trim}`);
      }
    });
  }
  return '仅注释提及，无代码引用';
});

// ===========================================================================
// 七、附加观察（非阻断）
// ===========================================================================
console.log('\n── 七、附加观察 ──');

check('C25', '「第一行=最快」的唯一来源是 sortByDuration：通知与详情页都必须先排序；详情页无显式推荐标识', () => {
  const kt = read(KT);
  assert(kt.includes('val sorted = sortByDuration(results)'), 'buildNotificationContent 应先 sortByDuration 再取推荐');
  const rd = read(KT_RD);
  assert(rd.includes('TrafficUtils.sortByDuration(results)'), 'RouteDetailActivity.render 应先排序再渲染');
  // 「推荐」标识已取消（与通知栏一致）：排序后第一条就是最快那条。
  // 详情页不得再用 👉 前缀 / card_recommended 底色 / rt === recommended 之类的显式高亮。
  assert(!rd.includes('👉'), '详情页仍残留 👉 推荐标识');
  assert(!rd.includes('card_recommended'), '详情页仍引用推荐高亮底色 card_recommended');
  assert(!rd.includes('rt === recommended'), '详情页应已删除「推荐那条高亮」的引用比较');
  // 旧的 others/备选 逻辑已彻底移除（否则 contentText 会退回到"备选"语义）
  assert(!kt.includes('results.filter { it !== recommended }'), '旧的 others 剔除逻辑应已删除');
  return '通知/详情页都先排序；详情页无显式推荐标识；旧 others 逻辑已删';
});

// ===========================================================================
// 八、色带算法对抗性验证（独立于 test.js 的不变量）
// ===========================================================================
check('C31', 'bandCells 不变量：长度/取值域/确定性/极短段不染色/两段各半', () => {
  const S = (status, distance) => ({ status: status, distance: distance });
  const DOMAIN = ['畅通', '缓行', '拥堵', '严重拥堵', '未知'];

  // 长度与取值域
  const segs = [S('畅通', 8600), S('缓行', 2300), S('拥堵', 3800), S('严重拥堵', 1600), S('未知', 3300)];
  for (const cells of [1, 2, 3, 6, 20, 200]) {
    const out = I.bandCells(segs, cells);
    eq(out.length, cells, `cells=${cells} 时长度`);
    out.forEach((s) => assert(DOMAIN.includes(s), `cells=${cells} 出现非法状态 ${s}`));
  }

  // 确定性（同输入两次完全一致）
  eq(JSON.stringify(I.bandCells(segs, 20)), JSON.stringify(I.bandCells(segs, 20)), '两次调用应完全一致');

  // 极短段（1 米）不影响任何格
  eq(I.bandCells([S('拥堵', 1), S('畅通', 5000)], 6).join(','), new Array(6).fill('畅通').join(','), '1 米拥堵段不应染色');

  // 两段各半：切分点与格对齐 -> 前 N/2 格、后 N/2 格
  eq(I.bandCells([S('畅通', 1000), S('拥堵', 1000)], 6).join(','),
    '畅通,畅通,畅通,拥堵,拥堵,拥堵', '两段各半');

  // 未知段（真实响应里 18/152 段是未知）始终落在 ⬜ 对应的 "未知"
  eq(I.bandCells([S('未知', 100)], 1).join(','), '未知', '未知段');
  assert(I.bandEmoji('未知') === '⬜', '未知 -> ⬜');
  return '1/2/3/6/20/200 格均合规；确定性 OK';
});

check('C32', '真实响应（152 段）压成 14 格 / 20 格：不崩、不越界、与 worstStatus 不矛盾', () => {
  const json = JSON.parse(fs.readFileSync(path.join(__dirname, 'sample', 'amap_v5_real.json'), 'utf8'));
  const rt = parseAmapV5(json, { id: 'real', name: '望京→天安门', direction: 0 });
  eq(rt.segments.length, 152, '真实响应分段数');
  const b14 = I.bandCells(rt.segments, I.NOTIF_BAND_CELLS);
  const b20 = I.bandCells(rt.segments, 20);
  eq(b14.length, 14, '14 格长度');
  eq(b20.length, 20, '20 格长度');
  // 42.6% 畅通的路不该整条被描述成"一路严重拥堵"：14 格里必须出现非红格
  assert(b14.some((s) => s !== '拥堵' && s !== '严重拥堵'), '真实响应不应 14 格全红：' + b14.join(','));
  console.log(`        14 格：${b14.map(I.bandEmoji).join('')}  20 格：${b20.map(I.bandEmoji).join('')}  worstStatus=${rt.worstStatus}`);
  return `${b14.map(I.bandEmoji).join('')}（worstStatus=${rt.worstStatus}）`;
});

check('C26', '时间标签：NotificationHelper 仍用 SimpleDateFormat("HH:mm")（子槽位停用后仅作签名保留）', () => {
  const nh = read(KT_NH);
  assert(nh.includes('SimpleDateFormat("HH:mm"'), 'NotificationHelper 应用 HH:mm');
  const t = new Date(2025, 4, 12, 8, 5);
  const pad = (n) => String(n).padStart(2, '0');
  const onDevice = pad(t.getHours()) + ':' + pad(t.getMinutes());
  console.log(`        真机 08:05 时 timeLabel='${onDevice}'；subText 槽位已停用（不再展示方向/时间）`);
  return `8:05 → '${onDevice}'（已不进通知）`;
});

check('C33', '行数预算 1/2/3/4 条 + 第 1 行超宽截断 + NOTIF_ROUTE_LINES=2 退版', () => {
  const mk = (i) => T('路线' + i, 1800 + i * 60, '畅通', 20000, 0);
  const count = (n) => buildNotificationContent(DIR_WORK, Array.from({ length: n }, (_, i) => mk(i)), '8:05')
    .bigText.split('\n').length;
  eq(count(1), 1 * 3, '1 条 = 3 行');
  eq(count(2), 2 * 3, '2 条 = 6 行');
  eq(count(3), 3 * 3, '3 条 = 9 行');
  eq(count(4), 3 * 3 + 1, '4 条 = 9 + 另有 1 条更慢 = 10 行');

  // 第 1 行超宽：银河SOHO线(5) + 1 + 最堵(2) + 13 字路名 = 21 > 18 -> 路名截前 6 字 + …
  const long = T('银河SOHO线', 1380, '严重拥堵', 22000, 8000, '京通快速路辅路建国门内大街');
  eq(buildNotificationContent(DIR_WORK, [long], '08:05').bigText.split('\n')[0],
    '银河SOHO线  最堵京通快速路辅…', '超宽路名应截断（不折行）');
  // 未超预算不截
  const ok = T('银河SOHO线', 1380, '严重拥堵', 22000, 8000, '建国门内大街');
  eq(buildNotificationContent(DIR_WORK, [ok], '08:05').bigText.split('\n')[0],
    '银河SOHO线  最堵建国门内大街', '未超预算不得截断');

  // 开关：routeLines = 2 → 退回「说明行 + 色带」
  const a = T('上班走环线', 2760, '缓行', 21200, 3200, '西三环');
  const b = T('上班走四环', 3300, '拥堵', 18000, 8000, '东四环');
  const two = buildNotificationContent(DIR_WORK, [a, b], '8:05', 2);
  eq(two.bigText.split('\n').length, 4, '2 行模式：2 条 = 4 行');
  eq(two.bigText.split('\n')[0], '🟡 上班走环线 46分 缓行 堵3.2公里 最堵西三环', '2 行模式说明行');
  assert(I.NOTIF_ROUTE_LINES === 3, '默认仍为每条 3 行');
  return '3/6/9/10 行；超宽截 6 字；开关可退 2 行';
});

check('C34', 'polylineSegments 优先 tmc_polyline（精确到路况段），缺失时回退 step.polyline', () => {
  const json = { status: '1', route: { paths: [{ distance: '900', cost: { duration: '90' }, steps: [
    // step A：3 个 tmc 各自带 tmc_polyline -> 应产出 3 段，颜色各按自己的状态
    { road_name: 'A', polyline: '116.10,39.10;116.19,39.19', tmcs: [
      { tmc_status: '畅通', tmc_distance: '100', tmc_polyline: '116.100,39.100;116.101,39.101' },
      { tmc_status: '严重拥堵', tmc_distance: '200', tmc_polyline: '116.101,39.101;116.102,39.102' },
      { tmc_status: '拥堵', tmc_distance: '100', tmc_polyline: '116.102,39.102;116.103,39.103' } ] },
    // step B：只有 step 级 polyline，tmcs 无 tmc_polyline -> 回退 1 段，状态取最堵
    { road_name: 'B', polyline: '116.12,39.12;116.13,39.13', tmcs: [
      { tmc_status: '缓行', tmc_distance: '100' }, { tmc_status: '拥堵', tmc_distance: '100' } ] },
    // step C：既无 tmc 也无折线 -> 丢弃
    { road_name: 'C', tmcs: [] },
  ] }] } };
  const rt = parseAmapV5(json, { id: 'x', name: 'x', direction: 0 });
  eq(rt.polylineSegments.length, 4, 'A 出 3 段（tmc 粒度）+ B 出 1 段（step 兜底）');
  eq(rt.polylineSegments[0].status, '畅通', 'A 第 1 段按自己的 tmc 状态');
  eq(rt.polylineSegments[1].status, '严重拥堵', 'A 第 2 段按自己的 tmc 状态');
  eq(rt.polylineSegments[2].status, '拥堵', 'A 第 3 段按自己的 tmc 状态');
  eq(rt.polylineSegments[3].status, '拥堵', 'B 回退时取该 step 最堵');
  eq(rt.segments.length, 5, 'tmc 统计仍是 5 段（折线粒度不影响原有统计）');

  // 真实响应（抓取时带了 show_fields=cost,tmcs,polyline）：每个 tmc 都自带 tmc_polyline，
  // 这正是「按距离插值」不需要做的原因 —— 路况段与坐标天然一一对应。
  const real = JSON.parse(fs.readFileSync(path.join(__dirname, 'sample', 'amap_v5_real.json'), 'utf8'));
  const rrt = parseAmapV5(real, { id: 'real', name: 'r', direction: 0 });
  eq(rrt.segments.length, 152, '真实响应共 152 个 tmc');
  eq(rrt.polylineSegments.length, 152, '每个 tmc 自带折线 -> 152 段');
  assert(rrt.polylineSegments.every((s) => s.points.length >= 2), '每段至少 2 个点');
  return 'A=3 段(tmc 粒度) / B=1 段(step 兜底) / 真实响应 152 段';
});

check('C35', 'polyline 三边镜像：Kotlin / JS / contract 都有 polylineSegments，请求带 show_fields=polyline', () => {
  const amap = read(KT_AMAP);
  const js = read('./index.js');
  const ct = read('./contract.md');
  const mock = read(KT_MOCK);
  assert(amap.includes('show_fields=cost,tmcs,polyline'), 'Kotlin 请求未带 polyline');
  assert(amap.includes('polylineSegments'), 'Kotlin parseAmapV5 未产出 polylineSegments');
  assert(amap.includes('stepWorstStatus'), 'Kotlin 未保留 step 级兜底（取最堵状态）');
  assert(js.includes('polylineSegments'), 'JS parseAmapV5 未产出 polylineSegments');
  assert(js.includes('stepWorstStatus'), 'JS 未保留 step 级兜底');
  assert(js.includes('mockPolylineSegments'), 'JS mock 未生成折线');
  assert(mock.includes('PolylineSegment'), 'Kotlin MockClient 未生成折线');
  assert(ct.includes('polylineSegments'), 'contract 未记录 polylineSegments');
  // 两侧都必须读 tmc_polyline：实测真实 v5 响应里 tmc_polyline 与 tmc_status 成对返回，
  // 用它染色才能精确到每个路况段（旧实现按 step 取最堵，粒度粗一档）。
  assert(amap.includes('tmc_polyline'), 'Kotlin 未读取 tmc_polyline（染色会退化成 step 粒度）');
  assert(js.includes('tmc_polyline'), 'JS 未读取 tmc_polyline');
  // mock 兜底：未配 Key 时地图也要有线
  const m = I.mockDriving({ id: 'm', name: 'm', direction: 0 }, '2025-05-12', 8);
  assert(Array.isArray(m.polylineSegments) && m.polylineSegments.length === m.segments.length,
    'mock 每个分段应有一条折线');
  m.polylineSegments.forEach((s) => assert(s.points.length >= 2, 'mock 折线段至少 2 点'));
  return `Kotlin/JS/contract 齐全；mock ${m.polylineSegments.length} 段`;
});

console.log(`\n══════════════════════════════════════════════════`);
console.log(`verify_iter2 结果：✅ 通过 ${pass} / ❌ 失败 ${fail}（合计 ${pass + fail}）`);
if (findings.length) {
  console.log('\n【需要重点转述的发现】');
  findings.forEach((f) => console.log(' - ' + f));
}
console.log('══════════════════════════════════════════════════');
process.exit(fail === 0 ? 0 : 1);
