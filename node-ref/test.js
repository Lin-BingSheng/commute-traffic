'use strict';

/**
 * 通勤路况 · 核心纯逻辑 QA 自测
 * ----------------------------------------------------------------
 * 覆盖 PRD mock 验收标准：
 *   1) 三态可区分   2) 耗时合理(20–60)  3) 稳定可复现
 *   4) 字段完整     5) 推荐有效         6) 样例(parseAmapV5)解析
 * 运行：node test.js
 */

const assert = require('assert');
const path = require('path');
const fs = require('fs');
const {
  mockDriving,
  parseAmapV5,
  pickRecommended,
  buildNotificationText,
} = require('./index');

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
// 4) 字段完整：无 error、segments 非空、congestedRoads 为数组、worstStatus 非空
// ---------------------------------------------------------------------------
check('字段完整（error/segments/congestedRoads/worstStatus）', () => {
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
  // 推荐文案中应包含被推荐路线名
  const text = buildNotificationText(0, results);
  assert.ok(
    text.indexOf('👉 推荐走' + recommended.route.name) >= 0,
    '通知文案应含推荐路线'
  );
});

// ---------------------------------------------------------------------------
// 6) 样例解析：读 sample/amap_v5_sample.json，断言 durationSec/distanceMeters/拥堵路段
// ---------------------------------------------------------------------------
check('样例解析（parseAmapV5：1800/21000/至少一条拥堵）', () => {
  const file = path.join(__dirname, 'sample', 'amap_v5_sample.json');
  const json = JSON.parse(fs.readFileSync(file, 'utf8'));
  const rt = parseAmapV5(json, { id: 'sample', name: '样例路线', direction: 0 });
  assert.strictEqual(rt.durationSec, 1800, `durationSec 应=1800，实际 ${rt.durationSec}`);
  assert.strictEqual(rt.distanceMeters, 21000, `distanceMeters 应=21000，实际 ${rt.distanceMeters}`);
  assert.ok(
    rt.congestedRoads.length >= 1,
    `应至少解析出一条拥堵路段，实际 ${JSON.stringify(rt.congestedRoads)}`
  );
  assert.ok(rt.error == null, '样例应为有效路线（error=null）');
  console.log(`     拥堵路段：${rt.congestedRoads.join('、')}；worstStatus=${rt.worstStatus}`);
});

// ---------------------------------------------------------------------------
// ===== QA 扩展断言（严过关加严：PRD 5 条细节 + 跨时段 + 降级约定 + 样例） =====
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

// B-6) 降级文案约定：Node 纯函数不内嵌前缀（契约 §7：由调用方拼接）
check('扩展·降级文案：Node 纯函数不内嵌「⚠️ 数据可能不准」前缀', () => {
  const rt = mockDriving({ id: 'deg', name: 'deg', direction: 0 }, DATE, HOUR);
  rt.degraded = true; // 镜像：真实失败回退 mock
  const text = buildNotificationText(0, [rt]);
  assert.ok(!text.startsWith('⚠️ 数据可能不准'),
    'Node 纯函数不应内嵌降级前缀（契约 §7：由 NotificationHelper/详情页在首行拼接）');
});

// B-7) 样例解析：durationSec / distanceMeters / 至少一条拥堵路段 / congestedRoads 非空
check('扩展·样例解析（durationSec/distanceMeters/congestedRoads）', () => {
  const json = JSON.parse(fs.readFileSync(path.join(__dirname, 'sample', 'amap_v5_sample.json'), 'utf8'));
  const rt = parseAmapV5(json, { id: 'sample', name: '样例路线', direction: 0 });
  assert.strictEqual(rt.durationSec, 1800, `durationSec=${rt.durationSec} 期望 1800`);
  assert.strictEqual(rt.distanceMeters, 21000, `distanceMeters=${rt.distanceMeters} 期望 21000`);
  assert.ok(rt.congestedRoads.length >= 1, 'congestedRoads 空');
  assert.ok(rt.congestedRoads.includes('东三环') && rt.congestedRoads.includes('西大望路'),
    `congestedRoads=${JSON.stringify(rt.congestedRoads)}`);
  console.log(`     durationSec=${rt.durationSec} distanceMeters=${rt.distanceMeters} worstStatus=${rt.worstStatus} congestedRoads=${JSON.stringify(rt.congestedRoads)}`);
});

console.log(`\n全部断言通过（${passed} 项）。`);
