'use strict';
/**
 * verify_iter2.js — 严过关（QA）「独立对抗性」验证脚本
 * ---------------------------------------------------------------------------
 * 目的：不重跑工程师写的 test.js / qa_ext_check.js，而是自己构造对抗性用例，
 *       直接 require('./index.js')，验证「数据合规 + 通知改版」两条硬要求。
 * 约束：本文件是新增文件，不改动 index.js / test.js / qa_ext_check.js / contract.md。
 * 运行：node node-ref/verify_iter2.js
 *
 * ⚠️ 文案断言的唯一真相源：`docs/notification-copy-spec.md`（§2.1 槽位表 / §3 逐字矩阵
 * S1~S6 / §4 色带 / §7 边界规则）。本文件**不读** TrafficUtils.kt 与 index.js 里
 * buildNotificationContent / statusShort / notifRowLine / notifSingleLine / bandLine 的函数体，
 * 所有期望值都按规格独立推出；色带字符一律用 bandCells()/bandEmoji() 现算，**不硬编码**
 * （规格 §3.0：「下面的色带字符是排版示意，真值由 bandCells() 按 segments 切格决定，不许硬编码」）。
 */
const fs = require('fs');
const path = require('path');
const I = require('./index.js');

const {
  parseAmapV5, pickRecommended, buildNotificationContent,
  formatMeters, shortName, DIR_WORK, DIR_HOME,
} = I;

// ---------------------------------------------------------------------------
// 备选行层级标记（历史轮次的契约）：可见符号 "›"（U+203A）+ 一个半角空格。
// 见 VERIFY_ITER2_REPORT.md §3。下面常量用于「回退守卫」：这些字符必须在源码里零命中。
// ---------------------------------------------------------------------------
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

// ---------------------------------------------------------------------------
// 规格 §2.0 的「纯文字行」宽度口径：按 UTF-16 char 遍历，c < 0x80 记 0.5，其余记 1.0。
// 这里自己实现一份（不拿被测实现的 displayWidth 当期待值），再与镜像做交叉核对（C19/C33）。
// ---------------------------------------------------------------------------
function dw(s) {
  let w = 0;
  for (let i = 0; i < s.length; i++) w += s.charCodeAt(i) < 0x80 ? 0.5 : 1.0;
  return w;
}

// 色带：格数由规格 §4 定（折叠 4 / 展开 14）。折叠 4 格是锁屏正文控件 660px（SystemUI 布局树
// `android:id/text` bounds）+ 色块步进 52px 逐像素算出来的结论，**不是** displayWidth 结论；
// 颜色由 bandCells 按 segments 切格算出。
// ⚠️ 折叠格数只有这一个入口（SPEC_COLLAPSED_CELLS）：规格拍板改数时只动这一行 + 各断言里的文案。
const SPEC_COLLAPSED_CELLS = 4;
const BAND_CHARS = '🟩🟨🟥⬜';
const isBandLine = (s) => s.length > 0 && [...s].every((ch) => BAND_CHARS.includes(ch));
const bandStr = (rt, cells) => I.bandCells(rt.segments, cells).map(I.bandEmoji).join('');
const bandCollapsed = (rt) => bandStr(rt, I.NOTIF_BAND_CELLS_COLLAPSED);
const band14 = (rt) => bandStr(rt, I.NOTIF_BAND_CELLS);
const stripBand = (s) => s.replace(/[🟩🟨🟥⬜]/gu, '').replace(/⏎/g, '').trim();
const countBand = (s) => [...s].filter((ch) => BAND_CHARS.includes(ch)).length;

// 展开态多路线行的一行容量（规格 §2.0：模拟器实测 ∈ [19.5, 20.0) 字，取 19.5 作门槛；§8 点名要求）。
// 这是断言的局部常量，不是被测代码里的常量（`NOTIF_ROW_LINE_MAX_WIDTH` 已随「最堵」尾段一起删除，
// 通知链上不再有任何宽度判定）。
const ROW_LINE_MAX_WIDTH = 19.5;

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

// 规格 §3.0 的样例数据（下面所有文案用例都基于它，方便与文档逐字核对）
const SPEC = {
  // 海翔大道 27 分 畅通 0 拥堵 19.3 公里
  haiXiang: () => T('海翔大道', 1620, '畅通', 19300, 0),
  // 成功大道 31 分 拥堵 5.1 公里 最堵仙岳路
  chengGong: () => T('成功大道', 1860, '拥堵', 17800, 5100, '仙岳路'),
  // 环岛干道 38 分 严重拥堵 12.5 公里 最堵演武大桥
  huanDao: () => T('环岛干道', 2280, '严重拥堵', 21000, 12500, '演武大桥'),
};

const read = (p) => fs.readFileSync(path.join(__dirname, p), 'utf8');

// ---------------------------------------------------------------------------
// 源码注释剥离：判定「旧格式是否绝迹」时必须去注释（KDoc 里的历史说明不算残留）
// ---------------------------------------------------------------------------
function stripComments(src) {
  const n = src.length;
  let out = '';
  let i = 0;
  while (i < n) {
    if (src[i] === '/' && src[i + 1] === '/') { while (i < n && src[i] !== '\n') i++; continue; }
    if (src[i] === '/' && src[i + 1] === '*') {
      i += 2;
      while (i < n && !(src[i] === '*' && src[i + 1] === '/')) i++;
      i += 2; continue;
    }
    if (src.startsWith('"""', i)) { // Kotlin 原始字符串
      const j = src.indexOf('"""', i + 3);
      const end = j < 0 ? n : j + 3;
      out += src.slice(i, end); i = end; continue;
    }
    if (src[i] === '"' || src[i] === "'" || src[i] === '`') {
      const q = src[i];
      out += q; i++;
      while (i < n) {
        if (src[i] === '\\') { out += src[i] + (src[i + 1] || ''); i += 2; continue; }
        out += src[i];
        if (src[i] === q) { i++; break; }
        i++;
      }
      continue;
    }
    out += src[i]; i++;
  }
  return out;
}

function walkFiles(dir, ext, acc) {
  const out = acc || [];
  for (const ent of fs.readdirSync(dir, { withFileTypes: true })) {
    const p = path.join(dir, ent.name);
    if (ent.isDirectory()) walkFiles(p, ext, out);
    else if (ent.name.endsWith(ext)) out.push(path.relative(__dirname, p).split(path.sep).join('/'));
  }
  return out;
}

// ---------------------------------------------------------------------------
// 「直接读文档」用的小工具：把 copy spec §3 与 contract §7.2 的 S1~S6 解析成字段表。
// 色带字符只取**格数**（§3.0 明令示意字符不作真值），文字部分逐字比对。
// ---------------------------------------------------------------------------
function sliceBetween(txt, from, to, label) {
  const a = txt.indexOf(from);
  const b = txt.indexOf(to);
  assert(a >= 0 && b > a, `${label}：文档结构变了，未找到「${from}」~「${to}」`);
  return txt.slice(a, b);
}

function parseSpecScenarios() {
  const txt = read('../docs/notification-copy-spec.md');
  const sec = sliceBetween(txt, '## 3. 逐字文案矩阵', '## 4. 色带怎么放', 'copy spec');
  const parts = sec.split(/^### (S\d)｜/m);
  const map = {};
  for (let i = 1; i < parts.length; i += 2) map[parts[i]] = parts[i + 1];
  return map;
}

function parseContractScenarios() {
  const txt = read('./contract.md');
  const sec = sliceBetween(txt, '### 7.2 变体逐字样例', '## 8. 推荐规则', 'contract §7.2');
  const parts = sec.split(/^- \*\*(S\d)｜/m);
  const map = {};
  for (let i = 1; i < parts.length; i += 2) map[parts[i]] = parts[i + 1];
  return map;
}

// copy spec §3：每个场景一个 ``` 块，块内是「槽位标签 + 值」的排版样例，`模板：` 行跳过。
function specFields(section) {
  const m = section.match(/```[a-z]*\n([\s\S]*?)\n\s*```/);
  assert(m, 'copy spec 该场景没有 ``` 示例块（文档结构变了）');
  const raw = {};
  let cur = null;
  for (const line of m[1].split('\n')) {
    const t = line.replace(/\s+$/, '');
    if (!t.trim()) continue;
    if (t.includes('模板：')) continue;
    const lm = t.match(/^(title|contentText|bigText)\s{2,}(.*)$/);
    if (lm) { cur = lm[1]; (raw[cur] = raw[cur] || []).push(lm[2]); continue; }
    if (cur) raw[cur].push(t.trim());
  }
  return normalizeFields(raw);
}

// contract §7.2：每个场景是 markdown 列表项，值用 `槽位`：`值` 或 `槽位`=`值` 给出；
// bigText 优先取 ``` 块，取不到再退回行内值（模板占位符 `{…}` 不算逐字值）。
function contractFields(section) {
  const val = (name) => {
    const re = new RegExp('`' + name + '`[^：:=]{0,60}?[：:=]\\s*`([^`]+)`');
    const m = section.match(re);
    if (!m) return null;
    return /\{/.test(m[1]) ? null : m[1];
  };
  const raw = {};
  const title = val('title'); if (title != null) raw.title = [title];
  const ct = val('contentText'); if (ct != null) raw.contentText = [ct];
  const sub = val('subText'); if (sub != null) raw.subText = [sub];
  const fence = section.match(/```\n([\s\S]*?)\n\s*```/);
  if (fence) raw.bigText = fence[1].split('\n').map((l) => l.trim()).filter(Boolean);
  else { const bt = val('bigText'); if (bt != null) raw.bigText = [bt]; }
  return normalizeFields(raw);
}

function normalizeFields(raw) {
  const out = {};
  const first = (k) => (raw[k] ? stripBand(raw[k][0]) : null);
  out.title = first('title');
  out.contentText = first('contentText');
  out.subText = first('subText');
  out.contentTextBand = raw.contentText ? countBand(raw.contentText[0]) : 0;
  if (raw.bigText) {
    out.bigText = raw.bigText.map(stripBand).filter((s) => s.length > 0);
    out.bigBands = raw.bigText.map(countBand).filter((n) => n > 0);
  }
  return out;
}

// 实现侧的同样字段（色带只取格数；文字部分与文档逐字比对）
function implFields(c) {
  const lines = c.bigText.split('\n');
  return {
    title: c.title,
    subText: c.subText,
    contentText: stripBand(c.contentText),
    contentTextBand: countBand(c.contentText),
    bigText: lines.map(stripBand).filter((s) => s.length > 0),
    bigBands: lines.map(countBand).filter((n) => n > 0),
  };
}

// ===========================================================================
// 一、对抗性：推荐不在第 0 位 / 在第 0 位
// ===========================================================================
console.log('\n── 一、推荐位置（架构师点出的关键坑）──');

check('C1', '推荐不在第 0 位（最短那条在第 2 位）→ title/contentText 取推荐；bigText 按耗时升序、每条 2 行', () => {
  const huan = SPEC.huanDao();    // 38 分
  const hai = SPEC.haiXiang();    // 27 分 ← 推荐，原列表第 2 位
  const cheng = SPEC.chengGong(); // 31 分
  const list = [huan, hai, cheng];
  eq(pickRecommended(list).route.name, '海翔大道', 'pickRecommended 应选耗时最短的（原列表第 2 位）');

  const c = buildNotificationContent(DIR_WORK, list, '08:05');
  eq(c.title, '上班 海翔大道 27分', 'title = {方向}␣{名}␣{n}分（取推荐那条，无状态 emoji）');
  eq(c.subText, '', 'subText 槽位停用（恒空串）');
  eq(c.contentText, '顺畅  ' + bandCollapsed(hai), 'contentText = {状态}␣␣{band5}（推荐那条，不重复 title）');

  const lines = c.bigText.split('\n');
  const exp = [
    '海翔大道 27分 顺畅', band14(hai),
    // 规格 §2.1 第 4 行 + §7.3：多路线行只到「堵{公里}」为止，不再拼「最堵{路名}」
    '成功大道 31分 拥堵 堵5.1公里', band14(cheng),
    '环岛干道 38分 严重拥堵 堵12.5公里', band14(huan),
  ];
  eq(lines.length, exp.length, '3 条 × 2 行 = 6 行 bigText');
  exp.forEach((e, i) => eq(lines[i], e, `bigText 第 ${i + 1} 行`));

  const durs = [lines[0], lines[2], lines[4]].map((l) => parseInt(l.split(' ')[1], 10));
  eq(durs.join(','), '27,31,38', '路线行耗时严格升序（排序后才取推荐）');
  eq(c.bigText.split('海翔大道').length - 1, 1, '推荐路线名在 bigText 中只出现 1 次');
  assert(!c.bigText.includes('👉') && !c.title.includes('👉'), '不应再有 👉 推荐标识');
  assert(!/[🟢🟡🔴]/u.test(c.title), 'title 不应带状态 emoji：' + c.title);
  return '6 行、耗时升序、title/contentText 取推荐、无 emoji 无箭头';
});

check('C2', '推荐在第 0 位（对照组）→ 同一套格式', () => {
  const hai = SPEC.haiXiang();
  const cheng = SPEC.chengGong();
  const c = buildNotificationContent(DIR_WORK, [hai, cheng], '08:05');
  eq(c.title, '上班 海翔大道 27分', 'title');
  eq(c.contentText, '顺畅  ' + bandCollapsed(hai), 'contentText');
  eq(c.bigText, [
    '海翔大道 27分 顺畅', band14(hai),
    '成功大道 31分 拥堵 堵5.1公里', band14(cheng),
  ].join('\n'), 'bigText');
  return '与 C1 同格式（每条 2 行）';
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
// 三、通知四槽位（docs/notification-copy-spec.md §2.1 / §3 逐字）
// ===========================================================================
console.log('\n── 三、通知四槽位（S1/S2/S3/S4/S5/S6/降级/状态未知/超长名）──');

check('C10', 'S6｜全部路线 error → 四槽位逐字（本场景一个字都没改）', () => {
  const c = buildNotificationContent(DIR_WORK, [ERR('走环线'), ERR('走四环')], '08:05');
  eq(c.title, '⚪ 上班路况', 'S6 title');
  eq(c.subText, '', 'S6 subText（槽位停用，恒空串）');
  eq(c.contentText, '路况没取到，点开重试', 'S6 contentText');
  eq(c.bigText, '⚪ 路况没取到，点开重试', 'S6 bigText');
  eq(c.bigText.split('\n').length + 1, 2, '全部失败 = 2 行（含 title）');
  return '四槽位逐字一致、行数 2';
});

check('C11', 'S1｜单条 · 全程通畅 → title / contentText / bigText 共 3 行', () => {
  const a = SPEC.haiXiang();
  const c = buildNotificationContent(DIR_WORK, [a], '08:05');
  eq(c.title, '上班 海翔大道 27分', 'S1 title');
  eq(c.subText, '', 'S1 subText');
  eq(c.contentText, '顺畅  ' + bandCollapsed(a), 'S1 contentText = {状态}␣␣{band5}');
  eq(c.bigText, '全程没有堵点\n' + band14(a), 'S1 bigText（1 条不重复名字和耗时，改说「堵在哪」）');
  eq(c.bigText.split('\n').length + 1, 3, '1 条 = bigText 2 行 + title = 3 行');
  return '四槽位逐字一致；行数 3';
});

check('C12', '全畅通 → contentText 无「堵」；「堵」字只允许出现在「全程没有堵点」；无「最堵」无里程', () => {
  const a = SPEC.haiXiang(); // 27 分 畅通 19.3 公里 无拥堵
  const c = buildNotificationContent(DIR_WORK, [a], '08:05');
  eq(c.contentText, '顺畅  ' + bandCollapsed(a), 'contentText = 状态词 + 色带');
  assert(!c.contentText.includes('堵'), 'contentText 不应含「堵」：' + c.contentText);
  assert(!c.contentText.includes('全程'), '折叠态不应再出现「全程{km}」（规格 §6 已删）');
  const lines = c.bigText.split('\n');
  eq(lines[0], '全程没有堵点', '无拥堵时展开态首行 = 全程没有堵点（§2.1 第 3 行）');
  eq(lines.filter((l) => l.includes('堵')).length, 1, '「堵」字只允许出现在「全程没有堵点」这一行');
  assert(!c.bigText.includes('最堵'), '全畅通不应出现「最堵」：' + c.bigText);
  assert(!/\d/.test(c.bigText), '全畅通不应出现任何里程数字：' + c.bigText);
  eq(bandCollapsed(a), '🟩'.repeat(SPEC_COLLAPSED_CELLS), `折叠态 ${SPEC_COLLAPSED_CELLS} 格全绿（规格 §4：按锁屏可用宽度像素实测定）`);
  eq(band14(a), '🟩'.repeat(14), '展开态 14 格全绿（无拥堵也要画色带）');
  return 'contentText 无「堵」、无「全程{km}」；色带仍画';
});

check('C13', 'S5｜某条失败 → 失败行置底、只占 1 行、不画色带；contentText 只讲推荐那条', () => {
  const ok = SPEC.haiXiang();
  const c = buildNotificationContent(DIR_WORK, [ok, ERR('成功大道')], '08:05');
  eq(c.title, '上班 海翔大道 27分', 'S5 title（取成功的那条）');
  eq(c.contentText, '顺畅  ' + bandCollapsed(ok), 'S5 contentText 只讲推荐那条');
  eq(c.bigText, ['海翔大道 27分 顺畅', band14(ok), '⚪ 成功大道 没取到'].join('\n'), 'S5 bigText');
  const lines = c.bigText.split('\n');
  eq(lines.length, 3, '成功 2 行 + 失败 1 行 = 3（+ title = 4）');
  const failLine = lines[lines.length - 1];
  assert(!isBandLine(failLine), '失败行不应画色带（画一条空白带会被读成「全程未知」）：' + failLine);
  eq(c.bigText.split('海翔大道').length - 1, 1, '成功那条带名字（条目数 2），且只出现一次');
  return '失败行置底、1 行、无色带';
});

check('C14', '超长路线名（13 字）→ title 用全名不主动截断，方向钉在最前', () => {
  const s13 = '一二三四五六七八九十壹贰叁'; // 13 字
  eq(shortName(s13), '一二三四五六七八九十壹…', 'shortName 自身规则不变（11 字 + …）');
  const a = T(s13, 1620, '畅通', 19300, 0);
  const c = buildNotificationContent(DIR_WORK, [a], '08:05');
  eq(c.title, '上班 ' + s13 + ' 27分', 'title 用全名（不截断）');
  assert(c.title.startsWith('上班 '), '方向必须在 title 最前（系统从尾部截，永远轮不到它）');
  assert(!c.title.includes('…'), 'title 不应出现省略号');
  eq(dw(c.title), 18.0, 'title 宽度 = 固定 5.0 + 名字 13 字（本文件按 §2.0 自算）');
  eq(I.displayWidth(c.title), 18.0, '镜像 displayWidth 与自算一致');
  assert(!c.bigText.includes(s13), '单条路线时展开态不重复路线名（§2.1 第 3 行）');
  assert(!c.contentText.includes(s13), 'contentText 不含路线名');
  console.log('        注：规格 §5 只保证 ≤10 字时方向不被挤掉；13 字时被系统截掉的是名字尾部与「N分」。');
  return `title 全名保留，displayWidth=${dw(c.title)}`;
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
// 五、文档 ↔ 文档 ↔ 实现 三方逐字对照（抓文档漂移 / 抓实现回退）
// ===========================================================================
console.log('\n── 五、copy spec §3 ↔ contract §7.2 ↔ 实现（逐字，色带按格数）──');

check('C17', 'S1/S2/S4/S5：copy spec §3 与 contract §7.2 逐字段一致，且实现与两边逐字一致', () => {
  const spec = parseSpecScenarios();
  const ct = parseContractScenarios();
  const SCEN = ['S1', 'S2', 'S4', 'S5'];

  // —— 1) 两份文档互相对照 ——
  const diffs = [];
  const compared = [];
  for (const id of SCEN) {
    assert(spec[id], 'copy spec 缺场景 ' + id);
    assert(ct[id], 'contract 缺场景 ' + id);
    const a = specFields(spec[id]);
    const b = contractFields(ct[id]);
    for (const k of ['title', 'contentText']) {
      if (a[k] == null || b[k] == null) continue;
      compared.push(`${id}.${k}`);
      if (a[k] !== b[k]) diffs.push(`${id}.${k}\n     规格: ${JSON.stringify(a[k])}\n     契约: ${JSON.stringify(b[k])}`);
    }
    if (a.contentTextBand && b.contentTextBand) {
      compared.push(`${id}.contentText 色带格数`);
      if (a.contentTextBand !== b.contentTextBand) {
        diffs.push(`${id}.contentText 色带格数 规格=${a.contentTextBand} 契约=${b.contentTextBand}`);
      }
      if (a.contentTextBand !== I.NOTIF_BAND_CELLS_COLLAPSED) {
        diffs.push(`${id}.contentText 色带应为 ${I.NOTIF_BAND_CELLS_COLLAPSED} 格（§4），规格写的是 ${a.contentTextBand}`);
      }
    }
    if (a.bigText && b.bigText) {
      compared.push(`${id}.bigText`);
      if (a.bigText.join('⏎') !== b.bigText.join('⏎')) {
        diffs.push(`${id}.bigText\n     规格: ${JSON.stringify(a.bigText)}\n     契约: ${JSON.stringify(b.bigText)}`);
      }
      if (a.bigBands.join(',') !== b.bigBands.join(',')) {
        diffs.push(`${id}.bigText 色带格数 规格=${a.bigBands} 契约=${b.bigBands}`);
      }
    }
  }
  if (diffs.length) throw new Error('两份文档逐字段不一致:\n   - ' + diffs.join('\n   - '));

  // —— 2) 实现对照文档（每个场景用规格 §3.0 的同一批样例数据重建） ——
  const cases = {
    S1: () => [SPEC.haiXiang()],
    S2: () => [SPEC.chengGong()],
    S4: () => [SPEC.haiXiang(), SPEC.chengGong(), SPEC.huanDao()],
    S5: () => [SPEC.haiXiang(), ERR('成功大道')],
  };
  const implDiffs = [];
  for (const id of SCEN) {
    const c = buildNotificationContent(DIR_WORK, cases[id](), '08:05');
    const got = implFields(c);
    const doc = specFields(spec[id]);
    for (const k of ['title', 'contentText']) {
      if (doc[k] == null) continue;
      if (doc[k] !== got[k]) implDiffs.push(`${id}.${k} 文档=${JSON.stringify(doc[k])} 实现=${JSON.stringify(got[k])}`);
    }
    if (doc.contentTextBand && doc.contentTextBand !== got.contentTextBand) {
      implDiffs.push(`${id}.contentText 色带格数 文档=${doc.contentTextBand} 实现=${got.contentTextBand}`);
    }
    if (doc.bigText && doc.bigText.join('⏎') !== got.bigText.join('⏎')) {
      implDiffs.push(`${id}.bigText\n     文档: ${JSON.stringify(doc.bigText)}\n     实现: ${JSON.stringify(got.bigText)}`);
    }
    if (doc.bigBands.join(',') !== got.bigBands.join(',')) {
      implDiffs.push(`${id}.bigText 色带格数 文档=${doc.bigBands} 实现=${got.bigBands}`);
    }
  }
  if (implDiffs.length) throw new Error('文档≠实现:\n   - ' + implDiffs.join('\n   - '));

  // —— 3) 色带真值由 bandCells 现算（文档里的示意字符不作真值） ——
  const s4 = buildNotificationContent(DIR_WORK, [SPEC.haiXiang(), SPEC.chengGong(), SPEC.huanDao()], '08:05')
    .bigText.split('\n');
  eq(s4[1], band14(SPEC.haiXiang()), 'S4 第 2 行色带 = bandCells(海翔大道.segments, 14)');
  eq(s4[3], band14(SPEC.chengGong()), 'S4 第 4 行色带 = bandCells(成功大道.segments, 14)');
  eq(s4[5], band14(SPEC.huanDao()), 'S4 第 6 行色带 = bandCells(环岛干道.segments, 14)');

  console.log('        注：§3.0 声明色带字符是排版示意，故跨文档只比格数；两家文档的示意字符本身不同（已记入报告）。');
  return `${compared.length} 处字段跨文档一致、实现逐字一致；色带按 bandCells 现算`;
});

check('C18', 'S3/S6：两份文档逐字段一致 + 实现一致；S6「一个字都不改」', () => {
  const spec = parseSpecScenarios();
  const ct = parseContractScenarios();
  assert(spec.S3 && ct.S3 && spec.S6 && ct.S6, 'copy spec / contract 缺 S3 或 S6');

  // —— S3：多条全通畅 ——
  const a3 = specFields(spec.S3);
  const b3 = contractFields(ct.S3);
  eq(a3.title, b3.title, 'S3 title 跨文档');
  eq(a3.contentText, b3.contentText, 'S3 contentText 跨文档');
  assert(a3.bigText.length === 3, 'S3 规格应给出 3 个文字行，实际 ' + a3.bigText.length);
  // 契约 S3 只给行格式模板（无逐字块），模板必须与规格的行格式逐字一致
  const tplSpec = ((spec.S3.match(/每条模板：\s*([^⏎\n]*)/) || [])[1] || '').trim();
  const tplCt = ((ct.S3.match(/每条\s*`([^`]+)`/) || [])[1] || '').trim();
  assert(tplSpec && tplCt, 'S3 行格式模板未提取到');
  eq(tplSpec.replace(/␣/g, ' ').replace(/\{状态\}/g, '顺畅'), tplCt, 'S3 每条行格式跨文档一致');
  // 实现
  const s3 = buildNotificationContent(DIR_WORK, [
    SPEC.haiXiang(), T('成功大道', 1860, '畅通', 17800, 0), T('环岛干道', 2280, '畅通', 21000, 0),
  ], '08:05');
  const f3 = implFields(s3);
  eq(f3.title, a3.title, 'S3 title 文档=实现');
  eq(f3.contentText, a3.contentText, 'S3 contentText 文档=实现');
  eq(f3.bigText.join('⏎'), a3.bigText.join('⏎'), 'S3 文字行 文档=实现');
  eq(s3.bigText.split('\n').length + 1, 7, 'S3 行数 7（含 title）');

  // —— S6：全部失败 ——
  const a6 = specFields(spec.S6);
  const b6 = contractFields(ct.S6);
  eq(a6.title, b6.title, 'S6 title 跨文档');
  eq(a6.contentText, b6.contentText, 'S6 contentText 跨文档');
  eq(a6.bigText.join('⏎'), b6.bigText.join('⏎'), 'S6 bigText 跨文档');
  eq((b6.subText || '').replace(/^""$/, ''), '', 'S6 subText 跨文档 = 空串');
  const c6 = buildNotificationContent(DIR_WORK, [ERR('海翔大道'), ERR('成功大道')], '08:05');
  eq(c6.title, a6.title, 'S6 title 文档=实现');
  eq(c6.subText, '', 'S6 subText 实现 = 空串');
  eq(c6.contentText, a6.contentText, 'S6 contentText 文档=实现');
  eq(c6.bigText, a6.bigText.join('\n'), 'S6 bigText 文档=实现');
  return 'S3 7 行 + S6 逐字（含 subText 空串）三方一致';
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

check('C19', 'Kotlin 单测（S4）期望 bigText = JS 镜像输出（逐字）；行格式 / 宽度 / 色带格数与规格一致', () => {
  const ktTest = read('../app/src/test/java/com/example/commutetraffic/util/TrafficUtilsTest.kt');
  const fnIdx = ktTest.indexOf('fun buildNotificationContent_S4_multiRoute_withJam');
  assert(fnIdx > 0, '未找到 buildNotificationContent_S4_multiRoute_withJam 单测');
  const rest = ktTest.slice(fnIdx);
  const m = rest.match(/"""\n([\s\S]*?)\n\s*"""/);
  assert(m, '未找到三引号 bigText 期望值');

  // 手工 trimIndent：去掉公共缩进
  const rawLines = m[1].split('\n');
  const indents = rawLines.filter((l) => l.trim().length > 0).map((l) => l.match(/^ */)[0].length);
  const indent = Math.min(...indents);
  const ktExpected = rawLines.map((l) => l.slice(indent)).join('\n');

  // Kotlin 夹具（specHaiXiang / specChengGong / specHuanDao）= 规格 §3.0 的同一批样例数据
  const actual = buildNotificationContent(DIR_WORK, [SPEC.haiXiang(), SPEC.chengGong(), SPEC.huanDao()], '08:05').bigText;
  eq(actual, ktExpected, 'Kotlin 单测期望 bigText ≠ JS 镜像输出（两侧有一侧过时）');

  const lines = actual.split('\n');
  eq(lines.length, 6, '3 条 × 2 行');
  eq(lines[0], '海翔大道 27分 顺畅', '表格行 = {名}␣{n}分␣{状态}（字段间单空格）');
  // 规格 §2.1 第 4 行：多路线行 = {名}␣{n}分␣{状态}[␣堵{km}]，不拼「最堵{路名}」（§7.3）
  eq(lines[2], '成功大道 31分 拥堵 堵5.1公里', '表格行（有拥堵）');
  eq(lines[4], '环岛干道 38分 严重拥堵 堵12.5公里', '表格行（严重拥堵）');
  // 规格 §2.1 第 4 行「实测」列点名的三行宽度：9.0 / 14.0 / 16.5
  eq(dw(lines[4]), 16.5, '规格 §2.1 的 16.5（按 §2.0 定义自算）');
  eq(I.displayWidth(lines[4]), 16.5, '镜像 displayWidth 与自算一致');
  for (const i of [1, 3, 5]) {
    assert(isBandLine(lines[i]), `第 ${i + 1} 行应为纯色带：${JSON.stringify(lines[i])}`);
    eq([...lines[i]].length, I.NOTIF_BAND_CELLS, `第 ${i + 1} 行色带格数`);
    assert(!lines[i].includes(' '), `第 ${i + 1} 行色带内不得有空格`);
  }
  for (const i of [0, 2, 4]) {
    assert(!/^[🟢🟡🔴⚪🟩🟨🟥⬜]/u.test(lines[i]), `第 ${i + 1} 行不应以 emoji 开头：${JSON.stringify(lines[i])}`);
  }
  // 四边一致：Kotlin 单测 / JS 镜像 / contract / copy spec 同一行格式
  const ROW = '环岛干道 38分 严重拥堵 堵12.5公里';
  const quad = [
    ['Kotlin 单测', ktExpected.includes(ROW)],
    ['JS 镜像', actual.includes(ROW)],
    ['contract.md §7.2', read('./contract.md').includes(ROW)],
    ['docs/notification-copy-spec.md §3', read('../docs/notification-copy-spec.md').includes(ROW)],
  ];
  const missing = quad.filter(([, f]) => !f).map(([n]) => n);
  eq(missing.length, 0, '以下文件未同步为新行格式：' + missing.join(' / '));
  assert(!ktTest.includes('\u3000'), 'Kotlin 单测中不应残留 U+3000');
  for (const [n, src] of [['Kotlin', read(KT)], ['JS', read('./index.js')], ['Kotlin 单测', ktTest]]) {
    assert(!src.includes('👉'), `${n} 仍残留 👉 推荐标识`);
  }
  return 'Kotlin/JS 期望逐字一致；表格行 + 14 格独立色带；四边一致；👉 绝迹';
});

check('C20', '多条路线：每条 2 行（表格行 + 14 格色带）；失败行 1 行；载荷无 U+3000 / ›', () => {
  const routes = [SPEC.haiXiang(), SPEC.chengGong(), SPEC.huanDao()];
  const r = buildNotificationContent(DIR_WORK, routes, '8:05');
  const lines = r.bigText.split('\n');
  eq(lines.length, 6, 'bigText 行数（3 条 × 2 行）');

  // 1) 文字行：不以空白/emoji 开头，必含「{名} {n}分 」，且满足 19.5 字预算（规格 §2.0 模拟器实测上限）
  for (let i = 0; i < lines.length; i += 2) {
    const no = i + 1;
    assert(!/^\s/u.test(lines[i]), `第 ${no} 行不得以空白开头`);
    assert(!/^[🟢🟡🔴⚪🟩🟨🟥⬜👉]/u.test(lines[i]), `第 ${no} 行不应以 emoji 开头：${JSON.stringify(lines[i])}`);
    assert(/^.+ \d+分 /.test(lines[i]), `第 ${no} 行应为「{名} {n}分 {状态}…」：${JSON.stringify(lines[i])}`);
    assert(dw(lines[i]) <= ROW_LINE_MAX_WIDTH, `第 ${no} 行 displayWidth ${dw(lines[i])} 超 19.5 预算：${JSON.stringify(lines[i])}`);
  }
  // 2) 色带行：14 格、连续无空格、独占一行
  for (let i = 1; i < lines.length; i += 2) {
    assert(isBandLine(lines[i]), `第 ${i + 1} 行应为纯色带：${JSON.stringify(lines[i])}`);
    eq([...lines[i]].length, I.NOTIF_BAND_CELLS, `第 ${i + 1} 行色带格数`);
    assert(!lines[i].includes(' '), '色带行内不得有空格');
  }
  // 3) 折叠态：结论在前、两个半角空格、色带在行尾
  eq(r.contentText, '顺畅  ' + bandCollapsed(SPEC.haiXiang()), 'contentText');
  assert(/^顺畅 {2}[🟩🟨🟥⬜]+$/u.test(r.contentText), 'contentText = 状态词 + 两个半角空格 + 色带：' + r.contentText);
  // 4) 失败行：⚪ 名 没取到，只占 1 行、不画色带
  const rf = buildNotificationContent(DIR_WORK, [SPEC.haiXiang(), ERR('成功大道')], '8:05');
  const rlines = rf.bigText.split('\n');
  eq(rlines.length, 3, '成功 2 行 + 失败 1 行');
  eq(rlines[rlines.length - 1], '⚪ 成功大道 没取到', '失败行');
  assert(!isBandLine(rlines[rlines.length - 1]), '失败行不应画色带');
  // 5) 整个载荷
  const blob = [r.title, r.subText, r.contentText, r.bigText, rf.bigText].join('\u0000');
  assert(!blob.includes('\u3000'), '通知载荷中不应出现 U+3000 全角空格');
  assert(!blob.includes('›'), '通知载荷中不应再出现旧的 › 层级标记');
  assert(!blob.includes('查询失败'), '旧文案「查询失败」已废弃');
  assert(!/\s\n|\n\s/.test(r.bigText), '行首行尾不得留空白：' + JSON.stringify(r.bigText));
  return '6 行（3×2）；色带 14 格独占一行；contentText 两空格 + 行尾色带';
});

check('C21', '旧格式 / 推荐标识 / 层级标记在源码里彻底绝迹（去注释后判定）；title 无状态 emoji', () => {
  const ktFiles = walkFiles(path.join(__dirname, '../app/src/main'), '.kt');
  assert(ktFiles.length >= 20, '主源 .kt 文件数应 ≥ 20，实际 ' + ktFiles.length);
  const targets = ktFiles.concat(['./index.js']);

  // 规格 §6 / §8 点名下线的符号 + 历史废弃字符
  const RETIRED_CODE = [
    'NOTIF_ROUTE_LINES', 'nameLine(', 'metricLine(', 'compactLine(',
    'NAME_LINE_MAX_WIDTH', 'NAME_LINE_ROAD_CHARS',
  ];
  const RETIRED_TEXT = ['👉', '\u203A', '建议走【', '备选【', '查询失败', '\u3000'];
  const codeHits = [], commentHits = [];
  for (const f of targets) {
    const raw = read(f);
    const code = stripComments(raw);
    for (const t of RETIRED_CODE.concat(RETIRED_TEXT)) {
      if (code.includes(t)) codeHits.push(`${f} 仍含 ${JSON.stringify(t)}`);
      else if (raw.includes(t)) commentHits.push(`${f} 仅注释提及 ${JSON.stringify(t)}`);
    }
  }
  if (codeHits.length) throw new Error('源码（去注释后）仍有残留:\n   - ' + codeHits.join('\n   - '));

  // title 不带状态 emoji：5 种状态 × 两个方向，title 必须逐字相同
  const statuses = ['畅通', '缓行', '拥堵', '严重拥堵', '未知'];
  for (const dir of [DIR_WORK, DIR_HOME]) {
    const dirLabel = dir === DIR_WORK ? '上班' : '下班';
    for (const s of statuses) {
      const c = buildNotificationContent(dir, [T('海翔大道', 1620, s, 19300, 0)], '08:05');
      eq(c.title, `${dirLabel} 海翔大道 27分`, `title 不因状态变化而多任何字符（${dirLabel}/${s}）`);
      assert(!/[🟢🟡🔴]/u.test(c.title), `title 不应含状态 emoji（${dirLabel}/${s}）：${c.title}`);
    }
  }
  // 详情页共用的 statusLine「 · 」分隔符必须保留（与详情页同一函数、同一口径）
  assert(stripComments(read(KT)).includes(' · 堵'), 'Kotlin statusLine 的「 · 堵」分隔符必须保留（详情页依赖）');
  assert(read('./index.js').includes(' · 堵'), 'JS statusLine 的「 · 堵」分隔符必须保留');
  // 失败分支的 ⚪ 是字面量，色带方块仍在
  for (const ch of ['⚪', '🟩', '🟨', '🟥', '⬜']) {
    assert(stripComments(read(KT)).includes(ch), 'Kotlin 缺字面量 ' + ch);
  }
  assert(read(KT_NH).includes('"⚠️${content.title}"'), 'NotificationHelper 应在 title 前缀 ⚠️');
  assert(read(KT_NH).includes('content.bigText + "\\n"'), 'NotificationHelper 应在 bigText 末行追加降级提示');
  assert(!/setSubText\s*\(/.test(read(KT_NH)), 'NotificationHelper 不应再调 setSubText（把宽度让给 title）');
  for (const [ch, why] of RETIRED) {
    assert(!stripComments(read(KT)).includes(ch), 'Kotlin 源码仍含已废弃字符 ' + why);
  }
  commentHits.forEach((h) => console.log('        （注释/说明，不算问题） ' + h));
  return `${targets.length} 个文件去注释后零命中；title 5 状态 × 2 方向无 emoji；注释提及 ${commentHits.length} 处（已列出）`;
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
  // 色带格数（折叠 / 展开两套，按像素定）：两侧必须同值
  // 2026-10 第五次改版：折叠态 6 格 → 5 格 → 4 格（锁屏一行可用 660px 实测：
  // 最坏文字 431px + 4 格 208px = 639px 放得下，5 格 691px 超 31px，最右一格被截）。
  // 同时 `NOTIF_ROW_LINE_MAX_WIDTH`(26.0) 整个常量**删除**：它只服务于多路线行的「最堵{路名}」尾段，
  // 尾段不存在了就没有判定对象，留一个没人读的常量就是假旋钮（规格 §6 / §8，contract §7）。
  assert(read(KT).includes(`NOTIF_BAND_CELLS_COLLAPSED = ${SPEC_COLLAPSED_CELLS}`), `Kotlin NOTIF_BAND_CELLS_COLLAPSED=${SPEC_COLLAPSED_CELLS}`);
  assert(js.includes(`NOTIF_BAND_CELLS_COLLAPSED = ${SPEC_COLLAPSED_CELLS};`), `JS NOTIF_BAND_CELLS_COLLAPSED=${SPEC_COLLAPSED_CELLS}`);
  assert(typeof I.NOTIF_BAND_CELLS_COLLAPSED === 'number', 'index.js 未导出 NOTIF_BAND_CELLS_COLLAPSED');
  eq(I.NOTIF_BAND_CELLS_COLLAPSED, SPEC_COLLAPSED_CELLS, 'index.js NOTIF_BAND_CELLS_COLLAPSED 值');
  // 假旋钮守卫：源码 / 单测 / 导出里零命中；两份文档只允许出现在「已下线的符号」清单里
  for (const [where, src] of [['Kotlin', read(KT)], ['index.js', js], ['node-ref/test.js', read('./test.js')]]) {
    assert(!src.includes('NOTIF_ROW_LINE_MAX_WIDTH'), `${where} 仍残留已删除的 NOTIF_ROW_LINE_MAX_WIDTH`);
  }
  assert(!('NOTIF_ROW_LINE_MAX_WIDTH' in I), 'index.js 仍在导出已删除的 NOTIF_ROW_LINE_MAX_WIDTH');
  for (const [where, file] of [['contract.md', './contract.md'],
    ['notification-copy-spec.md', '../docs/notification-copy-spec.md'],
    ['ARCHITECTURE.md', '../docs/ARCHITECTURE.md']]) {
    // 文档里允许「记录删除」：命中行 ±5 行内必须出现「已下线 / 下线 / 删除 / 不再有」这类标记，
    // 否则说明还把它当活常量在描述。
    const src = read(file).split('\n');
    const bad = [];
    src.forEach((ln, i) => {
      if (!ln.includes('NOTIF_ROW_LINE_MAX_WIDTH')) return;
      const ctx = src.slice(Math.max(0, i - 5), i + 6).join('\n');
      if (!/已下线|下线|删除|不再有/.test(ctx)) bad.push(`${where}:${i + 1}  ${ln.trim()}`);
    });
    eq(bad.length, 0, `以下位置仍把已删除的常量当活常量描述：${JSON.stringify(bad)}`);
  }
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
  assert(!('NOTIF_ROUTE_LINES' in I), 'index.js 仍在导出已下线的 NOTIF_ROUTE_LINES');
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

check('C27', '域不变量：含拥堵分段的路线 worstStatus 必为 拥堵/严重拥堵', () => {
  const json = { route: { paths: [{ distance: '10000', cost: { duration: '600' }, steps: [
    { road_name: 'A', tmcs: [{ tmc_status: '缓行', tmc_distance: '7000' }, { tmc_status: '拥堵', tmc_distance: '3000' }] },
  ] }] } };
  const rt = parseAmapV5(json, { id: 'x', name: 'x', direction: 0 });
  eq(rt.congestedMeters, 3000, 'congestedMeters');
  assert(rt.worstStatus === '拥堵' || rt.worstStatus === '严重拥堵',
    '含拥堵分段时 worstStatus 应为 拥堵/严重拥堵，实际=' + rt.worstStatus);
  console.log('        注：规格示例里的「缓行 + 堵3.2公里」在真实数据中不可达；文案用例只验格式，不验域。');
  return 'worstStatus=' + rt.worstStatus;
});

check('C28', 'S5 变体：失败路线即使排在输入第 0 位，也必须被排到最后（行数预算 4）', () => {
  const ok = SPEC.haiXiang();
  const c = buildNotificationContent(DIR_WORK, [ERR('成功大道'), ok], '08:05');
  eq(c.title, '上班 海翔大道 27分', 'title 取成功的那条（失败路线不参与推荐）');
  eq(c.contentText, '顺畅  ' + bandCollapsed(ok), 'contentText 只讲推荐那条');
  const lines = c.bigText.split('\n');
  eq(lines.length, 3, '成功 2 行 + 失败 1 行 = 3（+ title = 4）');
  eq(lines[0], '海翔大道 27分 顺畅', '第 1 行 = 成功那条（表格行）');
  eq(lines[1], band14(ok), '第 2 行 = 色带');
  eq(lines[2], '⚪ 成功大道 没取到', '第 3 行 = 失败行（置底）');
  assert(!isBandLine(lines[2]), '失败行不画色带');
  return '输入顺序无关：失败行恒置底';
});

check('C29', 'S7｜降级：title 前缀 ⚠️（NotificationHelper 加）+ 展开态内容不删 + 末行 degraded_hint；>3 条先裁「另有」', () => {
  const strings = read('../app/src/main/res/values/strings.xml');
  const m = strings.match(/<string name="degraded_hint">([^<]+)<\/string>/);
  assert(m, '未找到 R.string.degraded_hint');
  const hint = m[1];
  // 文案语义守卫：必须覆盖「未配 Key 走 mock」与「真实调用失败回退 mock」两种原因
  assert(hint.startsWith('⚠️'), 'degraded_hint 应以 ⚠️ 开头，实际=' + JSON.stringify(hint));
  assert(hint.includes('模拟数据'), 'degraded_hint 应说明是模拟数据，实际=' + JSON.stringify(hint));
  assert(!hint.includes('获取失败'), 'degraded_hint 不应写死「获取失败」（未配 Key 时并未发起请求）');

  const hai = SPEC.haiXiang();
  hai.degraded = true;
  const cheng = SPEC.chengGong();
  cheng.degraded = true;
  const base = buildNotificationContent(DIR_WORK, [hai, cheng], '08:05');
  // 纯函数不内嵌前缀/提示（契约 §7：由 NotificationHelper 拼接）
  assert(!base.title.includes('⚠️'), 'Node 纯函数不应内嵌降级前缀：' + base.title);
  assert(!base.bigText.includes('模拟数据'), 'Node 纯函数不应内嵌降级提示');

  // 按 NotificationHelper.kt 源码语义模拟展示层加工（Kotlin 本机无法运行）
  const title = '⚠️' + base.title;
  const bigText = base.bigText + '\n' + hint;
  eq(title, '⚠️上班 海翔大道 27分', 'S7 title（前缀拼上后）');
  const lines = bigText.split('\n');
  eq(lines[0], '海翔大道 27分 顺畅', 'S7 第 1 行：降级不删内容');
  eq(lines[1], band14(hai), 'S7 第 2 行色带');
  eq(lines[2], '成功大道 31分 拥堵 堵5.1公里', 'S7 第 3 行：多路线行只到「堵{公里}」为止，不拼最堵路名（§7.3）');
  eq(lines[lines.length - 1], hint, 'S7 末行 = degraded_hint（与 strings.xml 逐字一致）');
  eq(lines.length, 2 * 2 + 1, '2 条 × 2 行 + 1 行降级提示 = 5');
  eq(base.contentText, '顺畅  ' + bandCollapsed(hai), 'S7 contentText 不变（折叠态本来就没有路名）');

  // >3 条 + 降级：先裁「另有 N 条更慢」（降级要追加末行提示，行数预算不够）
  const mk = (i) => { const r = T('路线' + i, 1800 + i * 60, '畅通', 20000, 0); r.degraded = true; return r; };
  const many = buildNotificationContent(DIR_WORK, [0, 1, 2, 3].map(mk), '08:05').bigText.split('\n');
  assert(!many.join('').includes('另有'), '降级时应先裁掉「另有 N 条更慢」：' + JSON.stringify(many));
  assert(many.length + 1 + 1 <= 8, '降级 + 4 条：载荷行数（bigText + 提示 + title）仍在 8 行预算内');
  return '⚠️ 前缀、内容不删、末行提示；>3 条先裁「另有」；hint=' + JSON.stringify(hint);
});

check('C30', 'S8｜状态未知：title 不因状态多字符；色带 ⬜；单条不写名字', () => {
  const unk = T('海翔大道', 1620, '未知', 19300, 0);
  const smooth = buildNotificationContent(DIR_WORK, [SPEC.haiXiang()], '08:05');
  const c = buildNotificationContent(DIR_WORK, [unk], '08:05');
  eq(c.title, '上班 海翔大道 27分', 'S8 title');
  eq(c.title, smooth.title, 'title 与畅通时逐字相同（不因状态多任何字符）');
  eq(c.contentText, '未知  ' + bandCollapsed(unk), 'S8 contentText');
  eq(bandCollapsed(unk), '⬜'.repeat(SPEC_COLLAPSED_CELLS), `未知 -> 折叠态 ${SPEC_COLLAPSED_CELLS} 格 ⬜（规格 §4）`);
  eq(c.bigText, '全程没有堵点\n' + '⬜'.repeat(14), 'S8 单条 bigText（首行 = 全程没有堵点）');
  assert(!c.bigText.includes('堵5') && !c.contentText.includes('堵'), '未知且无拥堵时不应出现「堵{km}」');

  // 多条：未知那条按表格行自报名字与耗时
  const multi = buildNotificationContent(DIR_WORK, [unk, SPEC.chengGong()], '08:05').bigText.split('\n');
  eq(multi[0], '海翔大道 27分 未知', '多条时未知行自报名字与耗时');
  assert(!multi[0].includes('堵'), '未知且无拥堵的行不应出现「堵」');
  eq(multi[1], '⬜'.repeat(14), '未知色带 14 格');
  return `title 不变；${SPEC_COLLAPSED_CELLS} / 14 格 ⬜；两种行格式都正确`;
});

check('C33', '行数预算（§2.1 行数账）1/2/3/4 条 + 多路线行不拼路名（§7.3）', () => {
  const mk = (i) => T('路线' + i, 1800 + i * 60, '畅通', 20000, 0);
  const big = (n) => buildNotificationContent(DIR_WORK, Array.from({ length: n }, (_, i) => mk(i)), '8:05')
    .bigText.split('\n');
  eq(big(1).length, 2, '1 条 = 2 行 bigText（+title = 3）');
  eq(big(2).length, 4, '2 条 = 4 行（+title = 5）');
  eq(big(3).length, 6, '3 条 = 6 行（+title = 7）');
  eq(big(4).length, 7, '4 条 = 前 3 条 6 行 + 「另有 1 条更慢」= 7（+title = 8）');
  eq(big(4)[6], '另有 1 条更慢', '末行 = 另有 {N} 条更慢');
  eq(big(4).slice(0, 6).filter((l) => !isBandLine(l)).map((l) => l.split(' ')[0]).join(','),
    '路线0,路线1,路线2', '只展示最快 3 条（按耗时升序）');

  // §7.3：多路线行只到「堵{公里}」为止 —— 「最堵{路名}」尾段整体删除，因此也不存在
  // 「超宽丢路名」这条分支，任何情况下都不做 … 截断。8 字路线名放不下是**已知残余风险**
  // （规格 §2.1 第 4 行 / contract §7：8 字名 20.5 字会折成 2 行），与尾段无关。
  const wide = T('一二三四五六七八', 2280, '严重拥堵', 21000, 12500, '演武大桥'); // 名 8 字
  const keep = T('环岛干道', 2280, '严重拥堵', 21000, 12500, '演武大桥');        // 名 4 字
  const rows = buildNotificationContent(DIR_WORK, [SPEC.haiXiang(), wide, keep], '08:05')
    .bigText.split('\n').filter((l) => !isBandLine(l));
  eq(rows.length, 3, '3 个文字行');
  eq(rows[1], '一二三四五六七八 38分 严重拥堵 堵12.5公里', '8 字名：格式与样例完全同构，不因宽度丢任何字段');
  eq(rows[2], '环岛干道 38分 严重拥堵 堵12.5公里', '4 字名：同一格式');
  assert(!rows.join('').includes('最堵'), '多路线行不得出现「最堵」：' + JSON.stringify(rows));
  assert(!rows.join('').includes('…'), '不得出现省略号：' + JSON.stringify(rows));
  eq(dw(rows[2]), 16.5, '样例行宽度 16.5（规格 §2.1 第 4 行实测列）');
  eq(dw(rows[1]), 20.5, '8 字路线名那一行 20.5 字（规格/契约已声明：会折行，属残余风险，不截断）');
  assert(dw(rows[2]) <= ROW_LINE_MAX_WIDTH, `样例行必须在 19.5 字预算内：${dw(rows[2])}`);
  eq(I.displayWidth(rows[1]), dw(rows[1]), '镜像 displayWidth 与自算一致（§2.0 口径）');
  // 规格 §8 的单测门槛：对样例集合，多路线行 displayWidth <= 19.5
  const sampleRows = buildNotificationContent(DIR_WORK, [SPEC.haiXiang(), SPEC.chengGong(), SPEC.huanDao()], '08:05')
    .bigText.split('\n').filter((l) => !isBandLine(l));
  eq(sampleRows.length, 3, '样例 3 个文字行');
  sampleRows.forEach((l, i) => assert(dw(l) <= ROW_LINE_MAX_WIDTH,
    `样例第 ${i + 1} 行 displayWidth ${dw(l)} 超 19.5：${JSON.stringify(l)}`));
  return `2/4/6/7 行；多路线行无「最堵」尾段、无宽度分支；样例行 ${sampleRows.map(dw).join('/')} ≤ 19.5`;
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

// ===========================================================================
// 九、新规格新增覆盖（本轮补的 3 条：色带格数 / 行格式分流 / 1 成功 + 1 失败）
// ===========================================================================
console.log('\n── 九、新规格新增覆盖（§4 格数 / §7.2 分流 / §3 S5 名字）──');

check('C36', `折叠态色带格数 = NOTIF_BAND_CELLS_COLLAPSED(${SPEC_COLLAPSED_CELLS})；展开态 = NOTIF_BAND_CELLS(14)（§4）`, () => {
  eq(I.NOTIF_BAND_CELLS_COLLAPSED, SPEC_COLLAPSED_CELLS, `NOTIF_BAND_CELLS_COLLAPSED 必须为 ${SPEC_COLLAPSED_CELLS}（规格 §4 / §8）`);
  eq(I.NOTIF_BAND_CELLS, 14, 'NOTIF_BAND_CELLS 必须为 14');
  const cases = [
    ['畅通', SPEC.haiXiang()],
    ['缓行', T('缓行线', 1620, '缓行', 19300, 2000, '某路')],
    ['拥堵', SPEC.chengGong()],
    ['严重拥堵', SPEC.huanDao()],
    ['未知', T('未知线', 1620, '未知', 19300, 0)],
  ];
  for (const [name, rt] of cases) {
    const c = buildNotificationContent(DIR_WORK, [rt], '08:05');
    // 折叠态：状态词 + 两个半角空格 + 4 格色带，色带在行尾（规格 §2.1 第 2 行）
    const textPart = c.contentText.replace(/[🟩🟨🟥⬜]+$/u, '');
    eq(c.contentText, textPart + bandCollapsed(rt), `折叠态 contentText（${name}）`);
    eq([...bandCollapsed(rt)].length, I.NOTIF_BAND_CELLS_COLLAPSED, `折叠态色带格数（${name}）`);
    assert(textPart.endsWith('  '), `文字与色带之间必须是两个半角空格（${name}）：${JSON.stringify(c.contentText)}`);
    // 展开态：14 格独占一行
    const bands = c.bigText.split('\n').filter(isBandLine);
    eq(bands.length, 1, `展开态色带行数（${name}）`);
    eq([...bands[0]].length, I.NOTIF_BAND_CELLS, `展开态色带格数（${name}）`);
  }
  // 色带为空（segments 空 / 总距离 0）：退化且行尾不留空格；展开态整行不输出
  const empty = T('空分段', 1620, '畅通', 0, 0);
  eq(I.bandCells(empty.segments, SPEC_COLLAPSED_CELLS).length, 0, '前置：空分段切不出格');
  const ce = buildNotificationContent(DIR_WORK, [empty], '08:05');
  eq(ce.contentText, '顺畅', '色带为空时 contentText = {状态}，行尾不留空格');
  eq(ce.bigText, '全程没有堵点', '色带为空时对应色带行整行不输出（不留空行）');
  return `${SPEC_COLLAPSED_CELLS} / 14 格一致；空色带退化正确`;
});

check('C37', '§7.2 行格式只看 shown.size：==1 不写名字与耗时；>=2 每条都自报名字与耗时', () => {
  // shown.size == 1（有拥堵）
  const one = buildNotificationContent(DIR_WORK, [SPEC.chengGong()], '08:05');
  eq(one.bigText, ['拥堵 · 堵5.1公里 · 最堵仙岳路', band14(SPEC.chengGong())].join('\n'),
    '1 条有拥堵：首行 = statusLine（带「堵在哪」）+ 14 格色带');
  assert(!one.bigText.includes('成功大道'), '1 条：展开态不出现路线名');
  assert(!one.bigText.includes('31分'), '1 条：展开态不出现耗时');
  // shown.size == 1（无拥堵）
  const oneSmooth = buildNotificationContent(DIR_WORK, [SPEC.haiXiang()], '08:05');
  eq(oneSmooth.bigText.split('\n')[0], '全程没有堵点', '1 条全畅通：首行 = 全程没有堵点');
  assert(!oneSmooth.bigText.includes('海翔大道'), '1 条：不出现路线名');
  assert(!oneSmooth.bigText.includes('27分'), '1 条：不出现耗时');
  // shown.size >= 2：每条文字行必须以「{名} ␣{n}分 ␣」开头
  const routes = [SPEC.haiXiang(), SPEC.chengGong(), SPEC.huanDao()];
  const rows = buildNotificationContent(DIR_WORK, routes, '08:05').bigText.split('\n').filter((l) => !isBandLine(l));
  eq(rows.length, 3, '3 条 -> 3 个文字行');
  routes.forEach((rt, i) => {
    const prefix = `${rt.route.name} ${rt.durationMin}分 `;
    eq(rows[i].startsWith(prefix), true,
      `第 ${i + 1} 条必须以「{名} {n}分 」开头（实际 ${JSON.stringify(rows[i])}，期望前缀 ${JSON.stringify(prefix)}）`);
  });
  return '==1 不写名字耗时；>=2 每条自报名字与耗时';
});

check('C38', '1 条成功 + 1 条失败：成功那条**必须带名字**（shown.size = 2，不是 1）', () => {
  const ok = SPEC.haiXiang();
  const c = buildNotificationContent(DIR_WORK, [ok, ERR('成功大道')], '08:05');
  const lines = c.bigText.split('\n');
  eq(lines.length, 3, '成功 2 行 + 失败 1 行');
  eq(lines[0], '海翔大道 27分 顺畅', '成功那条带名字与耗时（条目数 2，必须能对上谁是谁）');
  eq(lines[1], band14(ok), '成功那条的 14 格色带');
  eq(lines[2], '⚪ 成功大道 没取到', '失败行置底、只占 1 行');
  // 对照组：同一条路线单独出现时反而**不**带名字（shown.size = 1）
  const solo = buildNotificationContent(DIR_WORK, [SPEC.haiXiang()], '08:05');
  eq(solo.bigText.split('\n')[0], '全程没有堵点', '单条时不写名字');
  assert(!solo.bigText.includes('海翔大道'), '单条时不出现路线名');
  return 'shown.size=2 时成功那条带名字；=1 时不带';
});

// 规格 §8 写死了折叠态格数（`NOTIF_BAND_CELLS_COLLAPSED = N`），它是「规格 ↔ Kotlin ↔ Node ↔ 契约」
// 四方核对的锚。锚本身在半迁移时最容易漏改，所以这里单独解析比对，而不是只比代码。
check('C39', '折叠态格数四方同值：规格 §8 / Kotlin / index.js / contract.md 声明的 N 必须一致', () => {
  const grab = (src, where) => {
    const m = src.match(/NOTIF_BAND_CELLS_COLLAPSED\s*=\s*(\d+)/);
    assert(m, `${where} 里找不到「NOTIF_BAND_CELLS_COLLAPSED = N」的声明`);
    return Number(m[1]);
  };
  const declared = {
    '规格§8': grab(read('../docs/notification-copy-spec.md'), 'docs/notification-copy-spec.md'),
    Kotlin: grab(read(KT), 'TrafficUtils.kt'),
    'index.js': grab(read('./index.js'), 'node-ref/index.js'),
    契约: grab(read('./contract.md'), 'node-ref/contract.md'),
    实现导出: I.NOTIF_BAND_CELLS_COLLAPSED,
  };
  const vals = Object.values(declared);
  const detail = Object.entries(declared).map(([k, v]) => `${k}=${v}`).join(' / ');
  eq(Math.min(...vals), Math.max(...vals), `折叠态格数四方不一致：${detail}`);
  eq(declared.实现导出, SPEC_COLLAPSED_CELLS, `实现与断言期望不一致：${detail}`);
  return detail;
});

console.log(`\n══════════════════════════════════════════════════`);
console.log(`verify_iter2 结果：✅ 通过 ${pass} / ❌ 失败 ${fail}（合计 ${pass + fail}）`);
if (findings.length) {
  console.log('\n【需要重点转述的发现】');
  findings.forEach((f) => console.log(' - ' + f));
}
console.log('══════════════════════════════════════════════════');
process.exit(fail === 0 ? 0 : 1);
