'use strict';
// QA 独立扩展断言（严过关）：在真实 index.js（与 commit eeb7f21 一致）之上加严验证 PRD 5 条 + 降级约定 + 样例。
// 运行：node node-ref/qa_ext_check.js
const assert = require('assert');
const fs = require('fs');
const path = require('path');
const {
  fnv1a32, mockDriving, parseAmapV5, pickRecommended, buildNotificationContent,
  worstCongestedRoad, formatMeters, shortName, REC_RANK,
} = require('./index');

const DATE = '2025-05-12';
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

// B-9) 通知槽位分工：title 讲「哪条、多久」，contentText 讲「多难受、堵在哪」（不重复）
check('B-9 通知槽位分工 + worstCongestedRoad（最大 / 空 / 单条）', () => {
  // 直接读样例：东三环 3000 / 西大望路 6000 -> 最堵西大望路
  const json = JSON.parse(fs.readFileSync(path.join(__dirname, 'sample', 'amap_v5_sample.json'), 'utf8'));
  const rt = parseAmapV5(json, R('sample', '样例路线'));
  const worst = worstCongestedRoad(rt.congestedRoads);
  assert.strictEqual(worst.name, '西大望路', `最堵应为西大望路，实际 ${JSON.stringify(worst)}`);
  assert.strictEqual(worstCongestedRoad([]), null, '空列表应为 null');
  assert.strictEqual(worstCongestedRoad([{ name: 'X', meters: 1 }]).name, 'X', '单条应返回它自己');

  const c = buildNotificationContent(0, [rt], '08:00');
  assert.ok(c.contentText.includes('堵9公里'), `contentText 应含拥堵里程：${c.contentText}`);
  assert.ok(c.contentText.includes('最堵西大望路'), `contentText 应含最堵路名：${c.contentText}`);
  // 折叠态不得再重复 title 里的耗时与路线名
  assert.ok(!c.contentText.includes('分'), `contentText 不应含耗时：${c.contentText}`);
  assert.ok(!c.contentText.includes(rt.route.name), `contentText 不应含路线名：${c.contentText}`);
  // 展开态：3 行（名+最堵 / 耗时+拥堵 / 14 格色带），路线名优先
  const lines = c.bigText.split('\n');
  assert.strictEqual(lines.length, 3, `单条路线应为 3 行，实际 ${lines.length}`);
  assert.ok(/^[🟢🟡🔴⚪] /u.test(c.title), `标题应以状态圆点起头：${c.title}`);
  assert.ok(c.title.endsWith(` ${rt.route.name} ${rt.durationMin}分`),
    `标题应为「{emoji} {路线名} {N}分」（路线名优先）：${c.title}`);
  assert.ok(!c.title.includes('分 · '), `旧格式「46分 · 路线名」已废弃：${c.title}`);
  assert.strictEqual(c.subText, '', `subText 槽位已停用，应为空串：${c.subText}`);
  assert.strictEqual(lines[0], `${rt.route.name}  最堵西大望路`, `第 1 行应为名 + 最堵路名：${lines[0]}`);
  assert.ok(!/^[🟢🟡🔴⚪]/u.test(lines[0]), `第 1 行不应有状态 emoji：${lines[0]}`);
  assert.ok(lines[1].includes('堵9公里'), `第 2 行应含拥堵里程：${lines[1]}`);
  assert.ok(!lines[1].includes('最堵'), `第 2 行不应重复「最堵」：${lines[1]}`);
  assert.strictEqual([...lines[2]].length, 14, `色带应为 14 格：${lines[2]}`);
  console.log(`       contentText='${c.contentText}' / bigText='${JSON.stringify(c.bigText)}'`);
});

console.log(`\nQA 扩展断言：${passed} 通过 / ${failed} 失败`);
process.exit(failed === 0 ? 0 : 1);
