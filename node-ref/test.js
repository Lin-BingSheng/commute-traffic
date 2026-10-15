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
console.log(`\n全部断言通过（${passed} 项）。`);
