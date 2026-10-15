'use strict';

// 通勤路况核心算法自测（零第三方依赖，仅 Node 内置 assert）。
// 运行：node test.js  （或 npm test）
// 全部断言须通过；失败即退出码非 0，不放松断言。

const assert = require('assert');
const fs = require('fs');
const path = require('path');
const {
  mockDriving, parseAmapV5, pickRecommended, buildNotificationText, makeRoute
} = require('./index');

const DATE = '2026-05-12';
let passed = 0;

function check(name, fn) {
  try {
    fn();
    passed++;
    console.log(`  ✅ ${name}`);
  } catch (e) {
    console.error(`  ❌ ${name}`);
    console.error('     ', e.message);
    process.exitCode = 1;
    throw e; // 任一失败立即停止，符合"先修算法不要放宽断言"
  }
}

console.log('通勤路况 · 核心算法断言');

// 1) 三态可区分：同 (date,hour) 多个不同 id 的 mock，至少出现 2 种不同 worstStatus
check('三态可区分（>=2 种 worstStatus）', () => {
  const hour = 15; // 平峰，可覆盖 畅通/缓行/拥堵
  const statuses = new Set();
  for (let i = 1; i <= 30; i++) {
    const rt = mockDriving(makeRoute(`route-${i}`, `路线${i}`, 0), DATE, hour);
    statuses.add(rt.worstStatus);
  }
  assert.ok(statuses.size >= 2, `仅出现 ${statuses.size} 种状态：${[...statuses].join(',')}`);
  console.log(`      实际出现状态：${[...statuses].join(', ')}`);
});

// 2) 量级：所有 durationMin ∈ [20, 60]
check('量级（durationMin ∈ [20,60]）', () => {
  for (let i = 1; i <= 30; i++) {
    const rt = mockDriving(makeRoute(`route-${i}`, `路线${i}`, 0), DATE, 8);
    assert.ok(
      rt.durationMin >= 20 && rt.durationMin <= 60,
      `route-${i} durationMin=${rt.durationMin} 越界`
    );
  }
});

// 3) 稳定可复现：同一 (id,date,hour) 两次调用输出完全一致
check('稳定可复现（两次调用一致）', () => {
  const a = mockDriving(makeRoute('r-stable', '稳定路线', 1), DATE, 7);
  const b = mockDriving(makeRoute('r-stable', '稳定路线', 1), DATE, 7);
  assert.strictEqual(a.durationMin, b.durationMin);
  assert.strictEqual(a.worstStatus, b.worstStatus);
  assert.strictEqual(a.distanceMeters, b.distanceMeters);
  assert.deepStrictEqual(a.segments, b.segments);
  assert.deepStrictEqual(a.congestedRoads, b.congestedRoads);
});

// 4) 推荐有效：pickRecommended 在多候选中选中耗时最短者
check('推荐有效（选中耗时最短）', () => {
  const results = [];
  for (let i = 1; i <= 12; i++) {
    results.push(mockDriving(makeRoute(`pick-${i}`, `候选${i}`, 0), DATE, 3));
  }
  const recommended = pickRecommended(results);
  assert.ok(recommended != null, '未选出推荐路线');
  const minDuration = Math.min(...results.map(r => r.durationSec));
  assert.strictEqual(
    recommended.durationSec, minDuration,
    `推荐耗时 ${recommended.durationSec} 非最短 ${minDuration}`
  );
});

// 5) parseAmapV5 对样例解析出的 durationMin / worstStatus / congestedRoads 与人工预期一致
check('parseAmapV5 样例解析（人工预期一致）', () => {
  const text = fs.readFileSync(path.join(__dirname, 'sample', 'amap_v5_sample.json'), 'utf8');
  const jsonObj = JSON.parse(text);
  const rt = parseAmapV5(jsonObj, makeRoute('sample', '样例路线', 0));
  // 距离 21000、耗时 1500 -> durationMin = 1500/60 = 25
  assert.strictEqual(rt.durationMin, 25, `durationMin=${rt.durationMin} 期望 25`);
  // 含"拥堵"段 -> worstStatus = 拥堵
  assert.strictEqual(rt.worstStatus, '拥堵', `worstStatus=${rt.worstStatus} 期望 拥堵`);
  // "某某高架" 含拥堵段 -> congestedRoads = ["某某高架"]
  assert.deepStrictEqual(rt.congestedRoads, ['某某高架'], `congestedRoads=${JSON.stringify(rt.congestedRoads)}`);
  assert.ok(rt.congestedRoads.length > 0, 'congestedRoads 不应为空');
});

// 6) 通知文案格式（附带校验，确保 buildNotificationText 输出结构正确）
check('通知文案含推荐行', () => {
  const rt = mockDriving(makeRoute('r-note', '通知路线', 0), DATE, 8);
  const text = buildNotificationText(0, [rt]);
  assert.ok(text.includes('推荐走通知路线'), '未包含推荐行');
  assert.ok(text.includes(`${rt.durationMin}分`), '未包含耗时');
});

console.log(`\n全部 ${passed} 项断言通过 ✅`);
