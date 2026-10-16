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

const IS = '\u3000'; // 全角空格（bigText 备选行行首）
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
// route.name / durationMin / worstStatus / distanceMeters / congestedMeters / durationSec / error，
// 不读 segments，故此处显式给出这些字段（与工程师 mkRT / Kotlin rt() 夹具同法）。
function T(name, durSec, status, dist, congMeters) {
  return {
    route: { id: name, name, direction: 0 },
    durationSec: durSec, distanceMeters: dist, segments: [],
    congestedRoads: congMeters > 0 ? ['某路'] : [],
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

check('C1', '推荐不在第 0 位（最短耗时排在第 2 位）→ contentText/bigText 第1行取推荐', () => {
  const r0 = T('上班走五环', 3600, '严重拥堵', 20000, 12500); // index 0
  const r1 = T('上班走环线', 2760, '缓行', 21200, 3200);      // index 1 ← 推荐
  const r2 = T('上班走四环', 3300, '拥堵', 18000, 8000);      // index 2
  const list = [r0, r1, r2];
  const rec = pickRecommended(list);
  eq(rec.route.name, '上班走环线', 'pickRecommended 应选耗时最短的第 2 位');

  const c = buildNotificationContent(DIR_WORK, list, '8:05');
  eq(c.title, '🟡 46分 · 上班走环线', 'title');
  eq(c.contentText, '备选 🔴上班走四环 55分 · 拥堵', 'contentText 应取最优备选(四环)');
  const lines = c.bigText.split('\n');
  eq(lines.length, 3, 'bigText 行数');
  eq(lines[0], '🟡 建议走【上班走环线】46分 · 缓行 · 堵3.2公里', 'bigText 第1行=推荐');
  eq(lines[1], IS + ' 备选【上班走五环】60分 · 严重拥堵 · 堵12.5公里', 'bigText 第2行（原顺序）');
  eq(lines[2], IS + ' 备选【上班走四环】55分 · 拥堵 · 堵8公里', 'bigText 第3行');
  const cnt = c.bigText.split('上班走环线').length - 1;
  eq(cnt, 1, '推荐那条在 bigText 中出现次数');
  assert(!lines[0].includes('备选'), 'bigText 第1行不应混入“备选”');
  return '3 行、推荐唯一、未混入备选';
});

check('C2', '推荐在第 0 位（对照组）→ 同格式', () => {
  const a = T('上班走环线', 2760, '缓行', 21200, 3200);
  const b = T('上班走四环', 3300, '拥堵', 18000, 8000);
  const c = buildNotificationContent(DIR_WORK, [a, b], '8:05');
  eq(c.title, '🟡 46分 · 上班走环线', 'title');
  eq(c.contentText, '备选 🔴上班走四环 55分 · 拥堵', 'contentText');
  eq(c.bigText,
    '🟡 建议走【上班走环线】46分 · 缓行 · 堵3.2公里\n' +
    IS + ' 备选【上班走四环】55分 · 拥堵 · 堵8公里', 'bigText');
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
console.log('\n── 二、parseAmapV5 字段名 / 两层 tmcs 兜底 ──');

check('C4', 'tmcs=[] 且 cost.tmcs 有值 → 回退 cost.tmcs 生效', () => {
  const json = { route: { paths: [{ distance: '10000', cost: { duration: '600' }, steps: [
    { road_name: '某快速路', tmcs: [], cost: { tmcs: [{ tmc_status: '拥堵', tmc_distance: '2000' }] } },
  ] }] } };
  const rt = parseAmapV5(json, { id: 'x', name: 'x', direction: 0 });
  eq(rt.segments.length, 1, 'segments 数');
  eq(rt.segments[0].distance, 2000, '分段距离（来自 cost.tmcs）');
  eq(rt.congestedMeters, 2000, 'congestedMeters');
  eq(rt.congestedRoads.join(','), '某快速路', 'congestedRoads');
  return 'step.tmcs 空 → 用 cost.tmcs';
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
  assert(!rt.congestedRoads.includes(''), 'congestedRoads 不应包含空串');
  eq(rt.congestedRoads.join(','), '有名字', 'congestedRoads 只含有效路名');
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
  eq(c.subText, '8:05', 'V5 subText');
  eq(c.contentText, '路况没取到，点开重试', 'V5 contentText');
  eq(c.bigText, '⚪ 路况没取到，点开重试', 'V5 bigText');
  return '四槽位逐字一致';
});

check('C11', '单条路线 → 四槽位 = V2 逐字串', () => {
  const a = T('上班走环线', 2760, '缓行', 22000, 0);
  const c = buildNotificationContent(DIR_WORK, [a], '8:05');
  eq(c.title, '🟡 46分 · 上班走环线', 'V2 title');
  eq(c.contentText, '全程22公里 · 一路缓行', 'V2 contentText');
  eq(c.bigText, '🟡 建议走【上班走环线】46分 · 缓行 · 全程22公里', 'V2 bigText');
  return '四槽位逐字一致';
});

check('C12', 'congestedMeters=0（全畅通）→ bigText 不应出现“堵”字', () => {
  const a = T('上班走环线', 2760, '畅通', 22000, 0);
  const c = buildNotificationContent(DIR_WORK, [a], '8:05');
  assert(!c.bigText.includes('堵'), 'bigText 不应含“堵”：' + c.bigText);
  assert(!c.contentText.includes('堵'), 'contentText 不应含“堵”');
  eq(c.contentText, '全程22公里 · 一路顺畅', '畅通 → label 顺畅');
  return '无“堵”字';
});

check('C13', '备选自身是 error → contentText="备选 <name> 查询失败"', () => {
  const ok1 = T('上班走环线', 2760, '缓行', 21200, 3200);
  const bad = ERR('上班走四环');
  const c1 = buildNotificationContent(DIR_WORK, [ok1, bad], '8:05');
  eq(c1.contentText, '备选 上班走四环 查询失败', '唯一备选失败');
  eq(c1.bigText, '🟡 建议走【上班走环线】46分 · 缓行 · 堵3.2公里\n⚪ 【上班走四环】查询失败', 'bigText 失败行');
  // 有成功备选时不应误报失败
  const good = T('上班走六环', 3000, '拥堵', 30000, 5000);
  const c2 = buildNotificationContent(DIR_WORK, [ok1, bad, good], '8:05');
  eq(c2.contentText, '备选 🔴上班走六环 50分 · 拥堵', '应取成功的备选');
  return '仅当全部备选失败才显示查询失败';
});

check('C14', '超长路线名（13 字）→ shortName 截断；title 长度', () => {
  const s13 = '一二三四五六七八九十壹贰叁'; // 13 字
  eq(shortName(s13), '一二三四五六七八九十壹…', '13 字应截为前 11 字 + …');
  const a = T(s13, 2760, '缓行', 22000, 0);
  const c = buildNotificationContent(DIR_WORK, [a], '8:05');
  eq(c.title, '🟡 46分 · ' + shortName(s13), 'title 截断');
  return `shortName='${shortName(s13)}'（${shortName(s13).length} 码元）；title='${c.title}'（${c.title.length} 码元）`;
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

check('C17', 'V1/V3 逐字对照（当前文档 L224-247，全名 + emoji + 整数公里）', () => {
  const ring = T('上班走环线', 2760, '缓行', 21200, 3200);
  const fourRing = T('上班走四环', 3300, '拥堵', 18000, 8000);
  const fiveRing = T('上班走五环', 3600, '严重拥堵', 20000, 12500);
  const v1 = buildNotificationContent(DIR_WORK, [ring, fourRing], '08:05');
  const v3 = buildNotificationContent(DIR_WORK, [ring, fourRing, fiveRing], '08:05');

  const DOC = {
    'V1.title (L225)': ['🟡 46分 · 上班走环线', v1.title],
    'V1.subText (L226)': ['上班路况 · 08:05', v1.subText],
    'V1.contentText (L227)': ['备选 🔴上班走四环 55分 · 拥堵', v1.contentText],
    'V1.bigText.line1 (L230)': ['🟡 建议走【上班走环线】46分 · 缓行 · 堵3.2公里', v1.bigText.split('\n')[0]],
    'V1.bigText.line2 (L231)': [IS + ' 备选【上班走四环】55分 · 拥堵 · 堵8公里', v1.bigText.split('\n')[1]],
    'V3.contentText (L241)': ['备选 🔴上班走四环 55分 · 拥堵', v3.contentText],
    'V3.bigText.line3 (L246)': [IS + ' 备选【上班走五环】60分 · 严重拥堵 · 堵12.5公里', v3.bigText.split('\n')[2]],
  };
  const diffs = [];
  for (const k of Object.keys(DOC)) {
    const [doc, impl] = DOC[k];
    if (doc !== impl) diffs.push(`${k}\n   文档: ${JSON.stringify(doc)}\n   实现: ${JSON.stringify(impl)}`);
  }
  console.log('        V1 实现：' + JSON.stringify(v1));
  console.log('        V3 实现：' + JSON.stringify(v3));
  if (diffs.length) throw new Error('文档≠实现:\n' + diffs.join('\n'));
  return 'V1/V3 七处逐字一致';
});

check('C18', 'V2/V5/V8 逐字对照（当前文档 L234-238 / L257-261 / L285-293）', () => {
  const v2 = buildNotificationContent(DIR_WORK, [T('上班走环线', 2760, '缓行', 22000, 0)], '08:05');
  const v5 = buildNotificationContent(DIR_WORK, [ERR('走环线')], '08:05');
  const longName = '上班走京通快速转东四环避开国贸';
  const v8 = buildNotificationContent(DIR_WORK, [T(longName, 2760, '缓行', 22000, 0)], '08:05');
  eq(v2.title, '🟡 46分 · 上班走环线', 'V2.title');
  eq(v2.subText, '上班路况 · 08:05', 'V2.subText');
  eq(v2.contentText, '全程22公里 · 一路缓行', 'V2.contentText');
  eq(v2.bigText, '🟡 建议走【上班走环线】46分 · 缓行 · 全程22公里', 'V2.bigText');
  eq(v5.title, '⚪ 上班路况', 'V5.title');
  eq(v5.subText, '08:05', 'V5.subText');
  eq(v5.contentText, '路况没取到，点开重试', 'V5.contentText');
  eq(v5.bigText, '⚪ 路况没取到，点开重试', 'V5.bigText');
  eq(v8.title, '🟡 46分 · 上班走京通快速转东四环…', 'V8.title（取前 11 字 + …）');
  assert(v8.bigText.split('\n')[0].includes(longName), 'V8 bigText 应用全名（不截断）');
  eq(v8.contentText, '全程22公里 · 一路缓行', 'V8.contentText');
  return 'V2/V5/V8 一致（title 截断、bigText 全名）';
});

check('C28', 'V4（某条失败）逐字对照（当前文档 L249-255）', () => {
  const ring = T('上班走环线', 2760, '缓行', 21200, 3200);
  const v4 = buildNotificationContent(DIR_WORK, [ring, ERR('上班走四环')], '08:05');
  eq(v4.contentText, '备选 上班走四环 查询失败', 'V4.contentText（失败行不带圆点）');
  eq(v4.bigText, '🟡 建议走【上班走环线】46分 · 缓行 · 堵3.2公里\n⚪ 【上班走四环】查询失败', 'V4.bigText');
  return '一致';
});

check('C29', 'V6（降级）四槽位：标题前缀 ⚠️ + bigText 末行追加 degraded_hint（当前文档 L263-272）', () => {
  const strings = read('../app/src/main/res/values/strings.xml');
  const m = strings.match(/<string name="degraded_hint">([^<]+)<\/string>/);
  assert(m, '未找到 R.string.degraded_hint');
  const hint = m[1];
  const ring = T('上班走环线', 2760, '缓行', 21200, 3200);
  const base = buildNotificationContent(DIR_WORK, [ring, T('上班走四环', 3300, '拥堵', 18000, 8000)], '08:05');
  // 按 NotificationHelper.kt 源码语义模拟展示层加工（Kotlin 本机无法运行）
  const title = '⚠️' + base.title;
  const bigText = base.bigText + '\n' + hint;
  eq(title, '⚠️🟡 46分 · 上班走环线', 'V6.title');
  const lines = bigText.split('\n');
  eq(lines[0], '🟡 建议走【上班走环线】46分 · 缓行 · 堵3.2公里', 'V6 首行仍为结论');
  eq(lines[lines.length - 1], '⚠️ 数据可能不准（真实路况获取失败，已用模拟数据）', 'V6 末行 = degraded_hint');
  return '标题前缀 ⚠️、末行降级、首行结论';
});

check('C30', 'V7（状态未知）逐字对照（当前文档 L274-283）', () => {
  const unknown = T('上班走环线', 2760, '未知', 21200, 0);
  const v7 = buildNotificationContent(DIR_WORK, [unknown, T('上班走四环', 3300, '拥堵', 18000, 8000)], '08:05');
  eq(v7.title, '⚪ 46分 · 上班走环线', 'V7.title');
  eq(v7.bigText.split('\n')[0], '⚪ 建议走【上班走环线】46分 · 未知', 'V7 bigText 首行');
  assert(!v7.bigText.split('\n')[0].includes('堵'), 'V7 未知条不应显示“堵”');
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

check('C19', 'Kotlin bigText 备选行前缀确为全角空格 U+3000 + 半角空格', () => {
  const src = read(KT);
  const m = src.match(/"(\u3000)"?\s*" 备选【/) || src.match(/["'](\u3000) 备选【/);
  // 更稳妥：直接找含 "备选【${rt.route.name}" 的片段，检查其前一个字符串字面量首字符
  const idx = src.indexOf('备选【${rt.route.name}】');
  assert(idx > 0, '未找到 Kotlin 备选行');
  const before = src.slice(Math.max(0, idx - 6), idx);
  const hasIdeo = src.includes('"\u3000 备选【');
  assert(hasIdeo, 'Kotlin 备选行前缀未使用 U+3000+空格，附近文本=' + JSON.stringify(before));
  return 'U+3000 前缀一致（' + JSON.stringify(IS + ' 备选【') + '）';
});

check('C20', 'JS 输出的备选行行首与 Kotlin 前缀逐字节相同', () => {
  const a = T('上班走环线', 2760, '缓行', 21200, 3200);
  const b = T('上班走四环', 3300, '拥堵', 18000, 8000);
  const c = buildNotificationContent(DIR_WORK, [a, b], '8:05');
  const line2 = c.bigText.split('\n')[1];
  eq(line2.codePointAt(0), 0x3000, '行首应为 U+3000');
  eq(line2.codePointAt(1), 0x20, '第二位应为半角空格');
  return 'JS 与 Kotlin 前缀一致';
});

check('C21', '核心符号一致性：· / 【】 / emoji / ⚠️ 位置', () => {
  const src = read(KT);
  const nh = read(KT_NH);
  assert(src.includes('分 · '), 'Kotlin 应使用 “分 · ”（带空格）');
  assert(src.includes('建议走【'), 'Kotlin 应使用全角 【】');
  ['🔴', '🟡', '🟢', '⚪'].forEach((e) => assert(src.includes(e), 'Kotlin 缺少 emoji ' + e));
  assert(nh.includes('"⚠️${content.title}"'), 'NotificationHelper 应在 title 前缀 ⚠️');
  assert(nh.includes('content.bigText + "\\n"'), 'NotificationHelper 应在 bigText 末行追加');
  // 降级提示在 strings.xml 末行追加
  const strings = read('../app/src/main/res/values/strings.xml');
  assert(strings.includes('⚠️ 数据可能不准'), 'strings.xml degraded_hint 应含“⚠️ 数据可能不准”');
  return '符号/emoji/⚠️ 位置一致';
});

check('C22', '共享常量/函数名三边一致', () => {
  const ct = read('./contract.md');
  const js = read('./index.js');
  eq((read(KT_MOCK).match(/MOCK_BASE_SPEED_MPS\s*=\s*12\.0/) || [])[0], 'MOCK_BASE_SPEED_MPS = 12.0', 'Kotlin 常量');
  assert(js.includes('const MOCK_BASE_SPEED_MPS = 12.0;'), 'JS 常量');
  assert(ct.includes('MOCK_BASE_SPEED_MPS = 12.0'), 'contract 常量');
  ['formatMeters', 'shortName', 'buildNotificationContent', 'parseAmapV5', 'pickRecommended'].forEach((f) => {
    assert(js.includes(f), 'index.js 缺少 ' + f);
  });
  ['shortName', 'buildNotificationContent', 'parseAmapV5', 'pickRecommended'].forEach((f) => {
    assert(ct.includes(f), 'contract 缺少 ' + f);
  });
  if (!ct.includes('formatMeters')) {
    console.log('        （Low）contract.md 未以函数名提及 formatMeters（仅 §7 以 {km} 记法描述规则）');
  }
  assert(read(KT).includes('fun formatMeters'), 'Kotlin formatMeters');
  assert(read(KT).includes('fun shortName'), 'Kotlin shortName');
  assert(read(KT).includes('fun buildNotificationContent'), 'Kotlin buildNotificationContent');
  assert(read(KT_AMAP).includes('fun parseAmapV5'), 'Kotlin parseAmapV5');
  assert(read(KT_AMAP).includes('fun tmcsOf'), 'Kotlin tmcsOf');
  assert(read(KT_MODELS).includes('val congestedMeters'), 'Kotlin congestedMeters');
  assert(js.includes('function tmcsOf'), 'JS tmcsOf');
  return '函数名/常量三边齐全';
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

check('C25', 'Kotlin pickRecommended 用引用比较 !== 剔除推荐（同名不同实例不会被一起剔除）', () => {
  // JS 侧同语义验证：两条内容相同但不同实例
  const a1 = T('同名线', 2760, '缓行', 21200, 0);
  const a2 = T('同名线', 2760, '缓行', 21200, 0);
  const rec = pickRecommended([a1, a2]);
  const others = [a1, a2].filter((r) => r !== rec);
  eq(others.length, 1, '引用比较应只剔除被选中的那一个');
  const kt = read(KT);
  assert(kt.includes('results.filter { it !== recommended }'), 'Kotlin 应用引用比较 !==');
  assert(!kt.includes('results.filter { it != recommended }'), 'Kotlin 不应误用结构比较 !=');
  return '引用比较正确（用 != 会误剔除内容相同的两条）';
});

check('C26', '时间标签来源：NotificationHelper 用 SimpleDateFormat("HH:mm") → 真机为 24 小时补零', () => {
  const nh = read(KT_NH);
  assert(nh.includes('SimpleDateFormat("HH:mm"'), 'NotificationHelper 应用 HH:mm');
  const t = new Date(2025, 4, 12, 8, 5);
  const pad = (n) => String(n).padStart(2, '0');
  const onDevice = pad(t.getHours()) + ':' + pad(t.getMinutes());
  console.log(`        真机 08:05 时 timeLabel='${onDevice}'；设计稿 §9 各样例 subText 均为补零 '08:05'（已与实现对齐）`);
  return `8:05 → 真机渲染 '${onDevice}'`;
});

console.log(`\n══════════════════════════════════════════════════`);
console.log(`verify_iter2 结果：✅ 通过 ${pass} / ❌ 失败 ${fail}（合计 ${pass + fail}）`);
if (findings.length) {
  console.log('\n【需要重点转述的发现】');
  findings.forEach((f) => console.log(' - ' + f));
}
console.log('══════════════════════════════════════════════════');
process.exit(fail === 0 ? 0 : 1);
