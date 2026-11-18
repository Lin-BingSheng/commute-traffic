'use strict';
/**
 * 仓库内 QA 统一入口
 * ---------------------------------------------------------------------------
 * 用法（仓库根执行）：node node-ref/qa/run_all.js
 * 步骤：1) 当前实现静态自检  2) static_check 负向测试（B+C 组）
 * 所有产物写入 qa-artifacts/reports/，不写仓库外。
 */
const { spawnSync } = require('child_process');
const path = require('path');
const fs = require('fs');

const REPO = path.resolve(__dirname, '../..');
const REPORT_DIR = path.join(REPO, 'qa-artifacts', 'reports');
fs.mkdirSync(REPORT_DIR, { recursive: true });

const steps = [
  { name: 'static_check（当前实现）', script: path.join(REPO, 'node-ref', 'static_check.js') },
  { name: 'static_check 负向测试（B+C 组）', script: path.join(REPO, 'node-ref', 'qa', 'static_check_negative_test.js') },
];

const lines = [];
let failed = 0;
for (const s of steps) {
  console.log(`\n========== ${s.name} ==========`);
  const r = spawnSync(process.execPath, [s.script], {
    cwd: REPO, encoding: 'utf8', maxBuffer: 32 * 1024 * 1024,
  });
  const out = (r.stdout || '') + (r.stderr || '');
  process.stdout.write(out);
  lines.push(`========== ${s.name} ==========`);
  lines.push(out.trim());
  lines.push(`exit=${r.status}`);
  if (r.status !== 0) failed++;
}

const stamp = new Date().toISOString().replace(/[:.]/g, '-');
const report = path.join(REPORT_DIR, `run-all-${stamp}.txt`);
fs.writeFileSync(report, lines.join('\n') + '\n', 'utf8');
console.log(`\n报告：${path.relative(REPO, report)}`);
console.log(failed === 0 ? 'QA 全部通过 ✅' : `QA 有 ${failed} 步失败 ❌`);
process.exit(failed === 0 ? 0 : 1);
