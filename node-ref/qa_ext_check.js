'use strict';
// QA 独立扩展断言（严过关）：在真实 index.js（与 commit eeb7f21 一致）之上加严验证 PRD 5 条 + 降级约定 + 样例。
// 运行：node node-ref/qa_ext_check.js
const assert = require('assert');
const fs = require('fs');
const path = require('path');
const {
  fnv1a32, mockDriving, parseAmapV5, pickRecommended, buildNotificationContent,
  worstCongestedRoad, formatMeters, shortName, REC_RANK,
  bandCells, bandEmoji, NOTIF_BAND_CELLS, NOTIF_BAND_CELLS_COLLAPSED,
} = require('./index');

const DATE = '2025-05-12';
// 折叠态色带格数：产品定的「锁屏看几段」的粒度，与设备宽度无关，换机型不重新标定。
// 唯一入口：产品改粒度时只动这一行。
const SPEC_COLLAPSED_CELLS = 4;
const R = (id, name) => ({ id, name, direction: 0 });
let passed = 0, failed = 0;
function check(name, fn) {
  try { fn(); passed++; console.log(`  ✅ ${name}`); }
  catch (e) { failed++; console.error(`  ❌ ${name}\n     ${e.message}`); }
}

console.log('QA 扩展断言（基于真实 index.js）');

// B-1) 三态可区分（hour=8）：>=2 种 worstStatus，且不同 id 结果有差异（不能全一样）
check('B-1 三态可区分（hour=8，>=2 种且不同 id 有差异）', () => {
  const statuses = new Set();
  const sig = new Set();
  for (let i = 1; i <= 30; i++) {
    const rt = mockDriving(R('ext-' + i, 'e' + i), DATE, 8);
    statuses.add(rt.worstStatus);
    sig.add(rt.durationMin + '|' + rt.worstStatus + '|' + rt.distanceMeters);
  }
  assert.ok(statuses.size >= 2, `仅 ${statuses.size} 种状态：${[...statuses].join(',')}`);
  assert.ok(sig.size >= 2, '不同 id 结果完全一致，无区分度');
  console.log(`       出现状态（hour=8）：${[...statuses].join(' / ')}`);
});

// B-2) 量级：多 hour × 多 id 的 durationMin 全部 ∈ (0,60] 且 ∈ [20,60]
check('B-2 量级（durationMin 全部 ∈ (0,60] 且 ∈ [20,60]）', () => {
  const seen = [];
  for (const h of [0, 3, 8, 12, 17, 18, 23]) {
    for (let i = 1; i <= 20; i++) {
      const rt = mockDriving(R(`mag-${h}-${i}`, 'm' + i), DATE, h);
      assert.ok(rt.durationMin > 0 && rt.durationMin >= 20 && rt.durationMin <= 60,
        `hour=${h} id=${i} durationMin=${rt.durationMin} 越界`);
      seen.push(rt.durationMin);
    }
  }
  console.log(`       覆盖 durationMin 区间：[${Math.min(...seen)}, ${Math.max(...seen)}]，全部在 20–60`);
});

// B-3) 可复现：同 (id,date,hour) 两次 JSON.stringify 完全一致
check('B-3 可复现（JSON.stringify 两次一致）', () => {
  const a = mockDriving(R('repro', 'repro'), DATE, 9);
  const b = mockDriving(R('repro', 'repro'), DATE, 9);
  assert.strictEqual(JSON.stringify(a), JSON.stringify(b), '两次序列化不一致');
});

// B-4) 高峰更堵（聚合）：hour=8 整体比 hour=3 更偏拥堵（seed 含 hour，故按分布验证）
check('B-4 高峰更堵（hour=8 聚合比 hour=3 更偏拥堵）', () => {
  const N = 400;
  let peakRank = 0, offRank = 0, peakJam = 0, offJam = 0;
  for (let i = 1; i <= N; i++) {
    const id = 'pk-' + i;
    const cp = mockDriving(R(id, id), DATE, 8);
    const co = mockDriving(R(id, id), DATE, 3);
    peakRank += REC_RANK[cp.worstStatus] != null ? REC_RANK[cp.worstStatus] : 4;
    offRank += REC_RANK[co.worstStatus] != null ? REC_RANK[co.worstStatus] : 4;
    if (cp.worstStatus === '拥堵' || cp.worstStatus === '严重拥堵') peakJam++;
    if (co.worstStatus === '拥堵' || co.worstStatus === '严重拥堵') offJam++;
  }
  assert.ok(peakRank > offRank, `高峰均秩 ${peakRank} 未高于平峰 ${offRank}`);
  assert.ok(peakJam > offJam, `高峰拥堵数 ${peakJam} 未 > 平峰 ${offJam}`);
  console.log(`       高峰均秩=${peakRank} 平峰均秩=${offRank} | 高峰拥堵 ${peakJam}/${N}  平峰拥堵 ${offJam}/${N}`);
});

// B-5) 推荐有效：耗时最短；并列取更顺畅（rank 更低）
check('B-5 推荐有效（耗时优先，并列取更顺畅）', () => {
  const rs = [];
  for (let i = 1; i <= 12; i++) rs.push(mockDriving(R('rc-' + i, 'c' + i), DATE, 3));
  const rec = pickRecommended(rs);
  const minDur = Math.min(...rs.map(r => r.durationSec));
  assert.strictEqual(rec.durationSec, minDur, `推荐 ${rec.durationSec} 非最短 ${minDur}`);
  const tie = rs.filter(r => r.durationSec === minDur);
  const bestRank = Math.min(...tie.map(r => REC_RANK[r.worstStatus] != null ? REC_RANK[r.worstStatus] : 4));
  const recRank = REC_RANK[rec.worstStatus] != null ? REC_RANK[rec.worstStatus] : 4;
  assert.strictEqual(recRank, bestRank, '耗时并列时未选更顺畅者');
});

// B-6) 降级文案约定：Node 纯函数不内嵌前缀（契约 §7：由调用方拼接）；安卓侧使用含「⚠️ …模拟数据」的资源
check('B-6 降级文案：Node 纯函数不内嵌降级前缀/提示', () => {
  const rt = mockDriving(R('deg', 'deg'), DATE, 8);
  rt.degraded = true; // 镜像：未配 Key 走 mock / 真实失败回退 mock
  const c = buildNotificationContent(0, [rt], '08:00');
  assert.ok(!c.title.startsWith('⚠️'),
    'Node 纯函数标题不应内嵌降级前缀（契约 §7：由 NotificationHelper 拼接）');
  assert.ok(!c.bigText.includes('数据可能不准') && !c.bigText.includes('模拟数据'),
    'Node 纯函数正文不应内嵌降级提示（契约 §7：由 NotificationHelper 在末行拼接）');
  console.log('       约定一致：降级前缀/提示由调用方拼接；安卓 R.string.degraded_hint =「⚠️ 当前为模拟数据，非真实路况」');
});

// B-7) 样例解析：durationSec / distanceMeters / 至少一条拥堵路段 / congestedMeters 求和
check('B-7 样例解析（durationSec/distanceMeters/congestedRoads/congestedMeters）', () => {
  const json = JSON.parse(fs.readFileSync(path.join(__dirname, 'sample', 'amap_v5_sample.json'), 'utf8'));
  const rt = parseAmapV5(json, R('sample', '样例路线'));
  assert.strictEqual(rt.durationSec, 1800, `durationSec=${rt.durationSec} 期望 1800`);
  assert.strictEqual(rt.distanceMeters, 21000, `distanceMeters=${rt.distanceMeters} 期望 21000`);
  assert.ok(rt.congestedRoads.length >= 1, 'congestedRoads 空');
  assert.ok(rt.congestedRoads.some((r) => r.name === '东三环') &&
    rt.congestedRoads.some((r) => r.name === '西大望路'),
  `congestedRoads=${JSON.stringify(rt.congestedRoads)}`);
  // 每条拥堵路段都带米数（CongestedRoad: {name, meters}），且东三环=3000 / 西大望路=6000
  assert.strictEqual(rt.congestedRoads.find((r) => r.name === '东三环').meters, 3000, '东三环米数');
  assert.strictEqual(rt.congestedRoads.find((r) => r.name === '西大望路').meters, 6000, '西大望路米数');
  assert.strictEqual(rt.congestedMeters, 9000, `congestedMeters=${rt.congestedMeters} 期望 9000`);
  console.log(`       durationSec=${rt.durationSec} distanceMeters=${rt.distanceMeters} worstStatus=${rt.worstStatus} congestedMeters=${rt.congestedMeters} congestedRoads=${JSON.stringify(rt.congestedRoads)}`);
});

// B-8) 里程/短名工具（边界）
check('B-8 formatMeters / shortName（边界）', () => {
  assert.strictEqual(formatMeters(999), '999米');
  assert.strictEqual(formatMeters(1000), '1公里');
  assert.strictEqual(formatMeters(3200), '3.2公里');
  const s13 = '一二三四五六七八九十壹贰叁'; // 13 字
  assert.strictEqual(shortName(s13), s13.slice(0, 11) + '…');
});

// B-9) 通知槽位分工（docs/notification-copy-spec.md §2.1）：title 讲「谁 + 多久」，
//      折叠态讲「多难受」（状态词 + 堵多少 + 色带，**没有**最堵路名），展开态讲「堵在哪」。
check('B-9 通知槽位分工 + worstCongestedRoad（最大 / 空 / 单条）', () => {
  // 直接读样例：东三环 3000 / 西大望路 6000 -> 最堵西大望路
  const json = JSON.parse(fs.readFileSync(path.join(__dirname, 'sample', 'amap_v5_sample.json'), 'utf8'));
  const rt = parseAmapV5(json, R('sample', '样例路线'));
  const worst = worstCongestedRoad(rt.congestedRoads);
  assert.strictEqual(worst.name, '西大望路', `最堵应为西大望路，实际 ${JSON.stringify(worst)}`);
  assert.strictEqual(worstCongestedRoad([]), null, '空列表应为 null');
  assert.strictEqual(worstCongestedRoad([{ name: 'X', meters: 1 }]).name, 'X', '单条应返回它自己');

  // 色带真值由 bandCells 按 segments 切格算出（规格 §3.0：不许硬编码）
  const bandC = bandCells(rt.segments, NOTIF_BAND_CELLS_COLLAPSED).map(bandEmoji).join('');
  const band14 = bandCells(rt.segments, NOTIF_BAND_CELLS).map(bandEmoji).join('');
  // 格数由规格 §4 + §8 定死：折叠 4 / 展开 14
  assert.strictEqual(NOTIF_BAND_CELLS_COLLAPSED, SPEC_COLLAPSED_CELLS,
    `产品粒度：NOTIF_BAND_CELLS_COLLAPSED 必须为 ${SPEC_COLLAPSED_CELLS}，实际 ${NOTIF_BAND_CELLS_COLLAPSED}`);
  // emoji 是代理对，格数必须按码点算
  assert.strictEqual([...bandC].length, SPEC_COLLAPSED_CELLS, `折叠态色带应 ${SPEC_COLLAPSED_CELLS} 格：${bandC}`);
  assert.strictEqual([...band14].length, 14, `展开态色带应 14 格：${band14}`);

  const c = buildNotificationContent(0, [rt], '08:00');

  // —— title：{方向} {路线名全名} {n}分，无状态 emoji（规格 §5 / §6）——
  assert.strictEqual(c.title, `上班 ${rt.route.name} ${rt.durationMin}分`,
    `标题应为「{方向} {路线名} {N}分」：${c.title}`);
  assert.ok(!/^[🟢🟡🔴⚪]/u.test(c.title), `标题不应以状态圆点起头（已删 emoji）：${c.title}`);
  assert.ok(!c.title.includes('分 · '), `旧格式「46分 · 路线名」已废弃：${c.title}`);
  assert.strictEqual(c.subText, '', `subText 槽位已停用，应为空串：${c.subText}`);

  // —— contentText：{状态词} · [{路名}]{里程} + 两个半角空格 + 4 格色带（行尾）（规格 §2.1 第 2 行 / §4）——
  assert.strictEqual(c.contentText, `严重拥堵 · 西大望路9公里  ${bandC}`,
    `折叠态正文不符：${JSON.stringify(c.contentText)}`);
  assert.ok(c.contentText.includes('9公里') && c.contentText.includes('西大望路'),
    `contentText 应含拥堵里程与最堵路名：${c.contentText}`);
  assert.ok(!c.contentText.includes('最堵'),
    `折叠态不再显示最堵路名（锁屏固定「结论 → 两个空格 → 色带」，路名是最先被系统省略的尾段，给了也看不见）：${c.contentText}`);
  assert.ok(!c.contentText.includes('全程'),
    `折叠态不再显示总里程（用户明确说没用，规格 §6）：${c.contentText}`);
  assert.ok(!c.contentText.includes('分'), `contentText 不应含耗时：${c.contentText}`);
  assert.ok(!c.contentText.includes(rt.route.name), `contentText 不应含路线名：${c.contentText}`);

  // —— bigText：只有 1 条路线 -> 不重复名字与耗时，改说「哪段堵、堵多长」（状态 · 里程）；2 行 ——
  const lines = c.bigText.split('\n');
  assert.strictEqual(lines.length, 2, `单条路线应为 2 行（+title = 3），实际 ${lines.length}：${JSON.stringify(c.bigText)}`);
  assert.strictEqual(lines[0], '严重拥堵 · 西大望路9公里',
    `单条首行应 = notifSingleLine = statusShort（含路名与里程，不带「堵」字、不带「最堵」）：${lines[0]}`);
  assert.ok(!/^[🟢🟡🔴⚪]/u.test(lines[0]), `说明行不应有状态 emoji：${lines[0]}`);
  assert.ok(!lines[0].includes(rt.route.name), `单条路线时展开态不重复路线名：${lines[0]}`);
  assert.ok(!lines[0].includes(`${rt.durationMin}分`), `单条路线时展开态不重复耗时：${lines[0]}`);
  assert.strictEqual(lines[1], band14, `第 2 行应为 14 格色带：${lines[1]}`);
  assert.strictEqual([...lines[1]].length, 14, `色带应为 14 格：${lines[1]}`);
  console.log(`       contentText='${c.contentText}' / bigText='${JSON.stringify(c.bigText)}'`);
});

check('B-10 色带四级配色：拥堵（橙）与严重拥堵（红）必须可区分', () => {
  assert.strictEqual(bandEmoji('畅通'), '🟩');
  assert.strictEqual(bandEmoji('缓行'), '🟨');
  assert.strictEqual(bandEmoji('拥堵'), '🟧');
  assert.strictEqual(bandEmoji('严重拥堵'), '🟥');
  assert.strictEqual(bandEmoji('未知'), '⬜');
  assert.notStrictEqual(bandEmoji('拥堵'), bandEmoji('严重拥堵'), '四档配色必须可区分');
});

console.log(`\nQA 扩展断言：${passed} 通过 / ${failed} 失败`);
process.exit(failed === 0 ? 0 : 1);
