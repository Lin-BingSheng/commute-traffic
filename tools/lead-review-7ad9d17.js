#!/usr/bin/env node
'use strict';

/**
 * 主理人独立复核：7ad9d17「折叠态补全方向与色带，展开态按路线条数分流」
 *
 * 这份脚本**不看** node-ref/test.js 的断言，也不复用它的 mkRT 构造器：
 * 数据自己造，期望值从 docs/notification-copy-spec.md 的 §2.1 / §7 推出。
 * 唯一借助的现成函数是 bandCells / bandEmoji（本次未改动），因为分格算法
 * 不该由复核方重新实现一遍 —— 重写只会验证"我写了个一样的算法"。
 * 全畅通这种退化情形仍然自己写死 🟩×N，不借 bandCells。
 *
 * 运行：node tools/lead-review-7ad9d17.js
 * 退出码 0 = 全部通过；1 = 有失败项
 */

const path = require('path');
const idx = require(path.join(__dirname, '..', 'node-ref', 'index.js'));
const {
  buildNotificationContent,
  statusLine,
  bandCells,
  bandEmoji,
  displayWidth,
} = idx;

let pass = 0;
const fails = [];

function ck(name, fn) {
  try {
    fn();
    pass++;
    console.log(`  ✅ ${name}`);
  } catch (e) {
    fails.push({ name, msg: e.message });
    console.log(`  ❌ ${name}\n       ${e.message}`);
  }
}

function eq(actual, expected, label) {
  if (actual !== expected) {
    throw new Error(
      `${label || '不相等'}\n       实际: ${JSON.stringify(actual)}\n       期望: ${JSON.stringify(expected)}`
    );
  }
}

function ok(cond, msg) {
  if (!cond) throw new Error(msg);
}

// --- 造数据（自己写，不用 test.js 的 mkRT） --------------------------------
// 忠实复刻 Kotlin 的 `RouteTraffic.worstStatus`（model/Models.kt:95-100）：
//   error != null        -> "未知"
//   否则取 segments 中等级最高者（并列取第一个）；等级表 未知0 < 畅通1 < 缓行2 < 拥堵3 < 严重拥堵4
//   空 segments          -> maxByOrNull 返回 null -> "未知"
//
// 为什么要复刻：Node 侧 `rt.worstStatus` 是**输入字段**，造数据时可以随便指定；
// Kotlin 侧它是**派生属性**，由 segments 算出来，编不了。不复刻这层派生，
// 就会构造出真实世界不存在的组合，测出「假过」。
// （教训来自 CI 42971971634：Kotlin 单测用 `segments = emptyList()` 期望状态「顺畅」，
//  而派生规则给出「未知」，六道 Node 闸门全绿也没发现——因为 Node 侧数据是编的。）
function worstStatusOf(segs, error) {
  if (error != null) return '未知';
  const order = { 未知: 0, 畅通: 1, 缓行: 2, 拥堵: 3, 严重拥堵: 4 };
  let best = null;
  let bestRank = -1;
  for (const s of segs) {
    const r = order[s[0]] != null ? order[s[0]] : 0;
    if (r > bestRank) { bestRank = r; best = s[0]; }
  }
  return best == null ? '未知' : best;
}

// segs: [ [status, meters], ... ]；congestedMeters 由拥堵段累加得出
function rt(name, durationMin, segs, opts) {
  opts = opts || {};
  const distanceMeters = segs.reduce((a, s) => a + s[1], 0);
  const segments = segs.map((s) => ({ status: s[0], distance: s[1] }));
  const congestedMeters = segs
    .filter((s) => s[0] === '拥堵' || s[0] === '严重拥堵')
    .reduce((a, s) => a + s[1], 0);
  const derived = worstStatusOf(segs, opts.error || null);
  // 构造器自检：手写的 worstStatus 与派生结果不一致时立刻报错，不允许出现「编出来的状态」
  if (opts.worstStatus != null && opts.worstStatus !== derived) {
    throw new Error(
      `构造器自检失败：${name} 手写 worstStatus=${opts.worstStatus}，派生规则给出 ${derived}`
    );
  }
  return {
    route: { id: name, name, direction: 0 },
    durationSec: durationMin * 60,
    durationMin,
    distanceMeters,
    segments,
    congestedRoads: opts.road ? [{ name: opts.road, meters: congestedMeters }] : [],
    error: opts.error || null,
    degraded: !!opts.degraded,
    worstStatus: derived,
    congestedMeters,
  };
}

const bandOf = (r, cells) => bandCells(r.segments, cells).map(bandEmoji).join('');
const lines = (c) => c.bigText.split('\n');
// 任何 emoji（含 ⚪ 之外的图形符号）都不该出现在 title 里
const GRAPHIC = /[\u{1F000}-\u{1FAFF}\u{2190}-\u{21FF}\u{2600}-\u{27BF}\u{2B00}-\u{2BFF}\u{FE0F}]/u;

// 三条真实感样例（比 test.js 的两段式更接近真机数据：畅通→缓行→拥堵→畅通）
const A = rt('海翔大道', 27, [['畅通', 19300]]);
const B = rt('成功大道', 31, [
  ['畅通', 7000], ['缓行', 5700], ['拥堵', 5100],
], { road: '仙岳路' });
const C = rt('环岛干道', 38, [
  ['畅通', 4000], ['缓行', 4500], ['严重拥堵', 12500],
], { road: '演武大桥' });

console.log('复核对象：7ad9d17 — 四槽位文案改造\n');

// =========================================================================
// T1  title 必须有方向、无 emoji、名字紧跟方向、宽度 <= 15
// =========================================================================
ck('T1 title 带方向标签且无 emoji（上班 / 下班两个方向）', () => {
  const w = buildNotificationContent(0, [A], '08:05').title;
  const h = buildNotificationContent(1, [A], '08:05').title;
  ok(w.startsWith('上班 '), `上班方向未打头：${JSON.stringify(w)}`);
  ok(h.startsWith('下班 '), `下班方向未打头：${JSON.stringify(h)}`);
  ok(!GRAPHIC.test(w), `title 里还有图形字符：${JSON.stringify(w)}`);
  ok(!GRAPHIC.test(h), `title 里还有图形字符：${JSON.stringify(h)}`);
  // 名字必须紧跟方向（方向与名字之间只有一个空格）
  ok(w.indexOf('海翔大道') === 3, `路线名没紧跟方向：${JSON.stringify(w)}`);
  eq(w, '上班 海翔大道 27分');
});

ck('T1b title 的 displayWidth <= 15.0（20 减 ROM 时间标签 5.0）', () => {
  for (const r of [A, B, C]) {
    const w = displayWidth(buildNotificationContent(0, [r], '08:05').title);
    ok(w <= 15.0, `${r.route.name} 的 title 宽 ${w} > 15.0`);
  }
});

ck('T1c 10 字路线名仍然不挤掉方向（规格 §5 的压线结论）', () => {
  const long = rt('京通快速转东四环辅路', 27, [['畅通', 19300]]); // 10 字
  const w = buildNotificationContent(0, [long], '08:05').title;
  ok(w.startsWith('上班 '), `方向被挤掉了：${JSON.stringify(w)}`);
});

// =========================================================================
// T2  contentText = {状态}[ · 堵{km}] + 两个半角空格 + band6，色带在行尾
// =========================================================================
ck('T2 折叠态正文 = 状态词 + 两个半角空格 + 6 格色带（行尾）', () => {
  const c = buildNotificationContent(0, [A], '08:05').contentText;
  eq(c, '顺畅' + '  ' + '🟩🟩🟩🟩🟩🟩', '全畅通的折叠态正文');
});

ck('T2b 有拥堵时状态词后接 " · 堵{公里}"，再接两个空格与色带', () => {
  const c = buildNotificationContent(0, [B], '08:05').contentText;
  const head = '拥堵 · 堵5.1公里';
  eq(c, head + '  ' + bandOf(B, 6), '有拥堵的折叠态正文');
  ok(c.indexOf('  ') === head.length, `两个半角空格位置不对：${JSON.stringify(c)}`);
});

ck('T2c 折叠态正文里不再出现全程里程', () => {
  const c = buildNotificationContent(0, [A], '08:05').contentText;
  ok(!c.includes('全程'), `全程里程还在：${JSON.stringify(c)}`);
  ok(!c.includes('19.3'), `总里程还在：${JSON.stringify(c)}`);
});

ck('T2d 无分段（空 segments）：状态兜底为「未知」，色带为空、行尾不留空格', () => {
  const noSeg = rt('空分段路', 20, []);
  // worstStatus 的兜底：segments 为空 -> 「未知」（不是「畅通」，这是派生属性，不是字段）
  eq(noSeg.worstStatus, '未知', '空分段的派生状态');
  const c = buildNotificationContent(0, [noSeg], '08:05');
  eq(c.contentText, '未知', '无分段时的折叠态正文');
  ok(!/\s$/.test(c.contentText), '行尾有空白');
  ok(!lines(c).includes(''), 'bigText 里有空行');
});

ck('T2e 有分段但总距离 0：状态仍是「畅通」，色带为空、行尾不留空格', () => {
  // 这才是「状态正常、只是色带算不出来」的场景 —— 与 T2d 是两个不同的来源
  const zeroSeg = rt('零距离路', 20, [['畅通', 0]]);
  eq(zeroSeg.worstStatus, '畅通', '零距离分段的派生状态');
  const c = buildNotificationContent(0, [zeroSeg], '08:05');
  eq(c.contentText, '顺畅', '零距离分段时的折叠态正文');
  ok(!/\s$/.test(c.contentText), '行尾有空白');
  ok(!lines(c).includes(''), 'bigText 里有空行');
  eq(c.bigText, '全程没有堵点', '色带为空时展开态只剩这一行');
});

// =========================================================================
// T3  bigText 单条路线（shown.size == 1）：不重复 title 的名字与耗时
// =========================================================================
ck('T3 单条路线有拥堵：展开态第一行是 statusLine，不复述名字', () => {
  const c = buildNotificationContent(0, [B], '08:05');
  const L = lines(c);
  eq(L[0], statusLine(B), '第一行应等于 statusLine(B)');
  eq(L[0], '拥堵 · 堵5.1公里 · 最堵仙岳路', '规格 §2.1 第 3 行给的实测串');
  ok(!L[0].startsWith('成功大道'), `复述了路线名：${JSON.stringify(L[0])}`);
  ok(!L[0].includes('31分'), `复述了耗时：${JSON.stringify(L[0])}`);
  eq(L[1], bandOf(B, 14), '第二行应是 14 格色带');
  eq(L.length, 2, '单条路线展开态应为 2 行');
});

ck('T3b 单条路线全通畅：展开态第一行是「全程没有堵点」', () => {
  const L = lines(buildNotificationContent(0, [A], '08:05'));
  eq(L[0], '全程没有堵点');
  eq(L[1], '🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩');
  eq(L.length, 2);
});

// =========================================================================
// T4  bigText 多条路线（shown.size >= 2）：每行自报名字 + 耗时
// =========================================================================
ck('T4 三条路线：文字行自报名字与耗时，色带紧跟其后，共 6 行', () => {
  const L = lines(buildNotificationContent(0, [A, B, C], '08:05'));
  eq(L.length, 6, '三条路线展开态行数');
  for (let i = 0; i < 3; i++) {
    const txt = L[i * 2];
    const band = L[i * 2 + 1];
    const r = [A, B, C][i];
    ok(txt.startsWith(r.route.name + ' ' + r.durationMin + '分 '),
      `第 ${i} 条文字行没自报名字/耗时：${JSON.stringify(txt)}`);
    eq(band, bandOf(r, 14), `第 ${i} 条色带行`);
  }
});

ck('T4b 多条路线的字段分隔符是单空格，不是 " · "', () => {
  const L = lines(buildNotificationContent(0, [A, B, C], '08:05'));
  eq(L[2], '成功大道 31分 拥堵 堵5.1公里 最堵仙岳路', '第二条文字行');
  eq(L[4], '环岛干道 38分 严重拥堵 堵12.5公里 最堵演武大桥', '第三条文字行');
  ok(!L[2].includes(' · '), '多条路线行里出现了 " · "');
});

ck('T4c 每条路线的色带行紧跟在它自己的文字行后面', () => {
  const L = lines(buildNotificationContent(0, [A, B, C], '08:05'));
  eq(L[1], bandOf(A, 14), 'A 的色带应在第 2 行');
  eq(L[3], bandOf(B, 14), 'B 的色带应在第 4 行');
  eq(L[5], bandOf(C, 14), 'C 的色带应在第 6 行');
  ok(L[1] !== L[3] || bandOf(A, 14) === bandOf(B, 14), '色带没跟着各自的路线');
});

// =========================================================================
// T5  行格式只看 shown.size（含失败路线），不是「成功条数」
// =========================================================================
ck('T5 1 成功 + 1 失败：成功那条仍必须带名字（shown.size == 2）', () => {
  const bad = rt('成功大道', 31, [], { error: 'HTTP 500' });
  const c = buildNotificationContent(0, [A, bad], '08:05');
  const L = lines(c);
  eq(L.length, 3, '行数应为「A 文字 + A 色带 + 失败行」');
  ok(L[0].startsWith('海翔大道 27分 '),
    `条目数=2，成功那条却没带名字：${JSON.stringify(L[0])}`);
  eq(L[2], '⚪ 成功大道 没取到', '失败行');
});

ck('T5b 失败路线只占 1 行、不画色带、排在最后', () => {
  const bad = rt('失败二号', 40, [], { error: 'timeout' });
  const L = lines(buildNotificationContent(0, [A, B, bad], '08:05'));
  eq(L.length, 5, '2 成功各 2 行 + 1 失败行');
  eq(L[4], '⚪ 失败二号 没取到');
  ok(!L[4].includes('🟩') && !L[4].includes('⬜'), '失败行画了色带');
});

// =========================================================================
// T6  推荐路线取排序后第一条，不是列表第 0 条
// =========================================================================
ck('T6 title/contentText 取最快那条，不取录入顺序第一条', () => {
  const slow = rt('慢路', 50, [['缓行', 20000]]);
  const fast = rt('快路', 22, [['畅通', 20000]]);
  const c = buildNotificationContent(0, [slow, fast], '08:05');
  eq(c.title, '上班 快路 22分');
  ok(c.contentText.startsWith('顺畅'), `contentText 取错了路线：${JSON.stringify(c.contentText)}`);
});

// =========================================================================
// T7  >3 条：另有 N 条更慢；降级时裁掉
// =========================================================================
ck('T7 5 条路线：前 3 条各 2 行 + 「另有 2 条更慢」', () => {
  const rs = [A, B, C,
    rt('第四条', 45, [['缓行', 20000]]),
    rt('第五条', 52, [['拥堵', 20000]], { road: '某路' })];
  const L = lines(buildNotificationContent(0, rs, '08:05'));
  eq(L.length, 7, '3 条 x 2 行 + 另有行');
  eq(L[6], '另有 2 条更慢');
});

ck('T7b 降级时不出「另有 N 条更慢」（把行数让给降级提示）', () => {
  const d = rt('降级路', 45, [['缓行', 20000]], { degraded: true });
  const rs = [A, B, C, d, rt('第五条', 52, [['拥堵', 20000]])];
  const L = lines(buildNotificationContent(0, rs, '08:05'));
  ok(!L.some((x) => x.includes('另有')), '降级时仍输出了「另有 N 条更慢」');
});

// =========================================================================
// T8  行宽不变量：展开态文字行 <= 26，title <= 15
// =========================================================================
ck('T8 展开态每条文字行 displayWidth <= 26', () => {
  const L = lines(buildNotificationContent(0, [A, B, C], '08:05'));
  for (let i = 0; i < 3; i++) {
    const w = displayWidth(L[i * 2]);
    ok(w <= 26.0, `第 ${i} 条文字行宽 ${w} > 26：${JSON.stringify(L[i * 2])}`);
  }
  ok(displayWidth(L[4]) === 23.0, `规格点名的 23.0 对不上：${displayWidth(L[4])}`);
});

ck('T8b 超宽时「最堵{路名}」整段不给，不做 … 截断', () => {
  const longRoad = '一条特别特别特别长的拥堵路段名字'; // 15 字
  const r = rt('某路', 40, [['畅通', 5000], ['拥堵', 8000]], { road: longRoad });
  const line = idx.notifRowLine(r);
  ok(!line.includes('最堵'), `超宽了还给路名：${JSON.stringify(line)}`);
  ok(!line.includes('…'), `做了省略号截断：${JSON.stringify(line)}`);
  eq(line, '某路 40分 拥堵 堵8公里', '超宽时应退回到 base');
});

// =========================================================================
// T9  状态未知 / 降级前缀 / subText 停用
// =========================================================================
ck('T9 状态未知：title 不多任何字符，色带格为 ⬜', () => {
  const u = rt('未知路', 46, [['未知', 18000]], { worstStatus: '未知' });
  const c = buildNotificationContent(0, [u], '08:05');
  eq(c.title, '上班 未知路 46分');
  eq(c.contentText, '未知  ' + bandOf(u, 6));
  ok(bandOf(u, 6) === '⬜⬜⬜⬜⬜⬜', `未知色带不对：${bandOf(u, 6)}`);
});

ck('T9b subText 恒为空串（槽位停用）', () => {
  for (const rs of [[A], [A, B, C]]) {
    eq(buildNotificationContent(0, rs, '08:05').subText, '');
  }
});

ck('T9c 全部取数失败：四槽位与旧文案完全一致', () => {
  const c = buildNotificationContent(1, [], '08:05');
  eq(c.title, '⚪ 下班路况');
  eq(c.subText, '');
  eq(c.contentText, '路况没取到，点开重试');
  eq(c.bigText, '⚪ 路况没取到，点开重试');
});

// =========================================================================
// T10 行尾不留空格、行首不留空白（契约硬约束）
// =========================================================================
ck('T10 bigText 每行行尾无空格、行首无空白', () => {
  for (const rs of [[A], [A, B], [A, B, C], [A, B, C, rt('x', 50, [['拥堵', 9000]], { road: '某路' })]]) {
    for (const ln of lines(buildNotificationContent(0, rs, '08:05'))) {
      ok(!/\s$/.test(ln), `行尾有空白：${JSON.stringify(ln)}`);
      ok(ln === ln.trimStart(), `行首有空白：${JSON.stringify(ln)}`);
    }
  }
});

// =========================================================================
// T11 statusLine 一字未动（详情页依赖它）
// =========================================================================
ck('T11 statusLine 输出与规格 §2.1 第 3 行给的口径一致', () => {
  eq(statusLine(B), '拥堵 · 堵5.1公里 · 最堵仙岳路');
  eq(statusLine(A), '顺畅');
});

// =========================================================================
// T12 Kotlin 与 Node 关键模板串两侧都在（防镜像分家）
// =========================================================================
ck('T12 Kotlin 与 node 镜像的关键模板串逐字对应', () => {
  const fs = require('fs');
  const kt = fs.readFileSync(
    path.join(__dirname, '..', 'app/src/main/java/com/example/commutetraffic/util/TrafficUtils.kt'),
    'utf8'
  );
  const templates = [
    '上班', '下班', '分', '· 堵', '  ', '全程没有堵点', '另有 ', ' 条更慢',
    '⚪ ', ' 没取到', '最堵', 'NOTIF_BAND_CELLS_COLLAPSED = 6', 'NOTIF_ROW_LINE_MAX_WIDTH = 26.0',
  ];
  for (const t of templates) {
    ok(kt.includes(t), `Kotlin 侧缺少模板串：${JSON.stringify(t)}`);
  }
  // 被删掉的旧路径不许复活
  for (const dead of ['NOTIF_ROUTE_LINES', 'nameLine(', 'metricLine(', 'compactLine(',
    'NAME_LINE_MAX_WIDTH', 'NAME_LINE_ROAD_CHARS']) {
    ok(!kt.includes(dead), `Kotlin 侧仍有已删除符号：${dead}`);
  }
  // title 里不许再调 emoji(
  const m = kt.match(/val title = .*/);
  ok(m, '找不到 title 的赋值行');
  ok(!m[0].includes('emoji('), `title 又用上 emoji()：${m[0].trim()}`);
  ok(m[0].includes('dirLabel'), `title 里没有方向标签：${m[0].trim()}`);
});

ck('T12b Node 镜像也清干净了旧符号', () => {
  const fs = require('fs');
  const js = fs.readFileSync(path.join(__dirname, '..', 'node-ref', 'index.js'), 'utf8');
  for (const dead of ['NOTIF_ROUTE_LINES', 'nameLine', 'metricLine', 'compactLine',
    'NAME_LINE_MAX_WIDTH', 'NAME_LINE_ROAD_CHARS']) {
    ok(!js.includes(dead), `node-ref/index.js 仍有：${dead}`);
  }
  ok(js.includes('NOTIF_BAND_CELLS_COLLAPSED'), 'Node 侧缺 NOTIF_BAND_CELLS_COLLAPSED');
  ok(js.includes('notifRowLine'), 'Node 侧缺 notifRowLine');
  ok(js.includes('statusShort'), 'Node 侧缺 statusShort');
});

// =========================================================================
console.log('');
if (fails.length === 0) {
  console.log(`全部通过：${pass} 项`);
  process.exit(0);
}
console.log(`通过 ${pass} 项，失败 ${fails.length} 项`);
for (const f of fails) console.log(`  ❌ ${f.name}: ${f.msg}`);
process.exit(1);
