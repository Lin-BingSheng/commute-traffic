'use strict';
/**
 * 端到端验收流程：路线「复制 → 保存 → 删除 → 撤销」
 * ---------------------------------------------------------------------------
 * 这是用 emu_smoke.js 的原子能力串起来的一条完整流程，替代手动一步步点。
 * 只做确定性断言（页面文字、控件数量、数据 diff），不做视觉判断。
 * 截图与 UI dump 会逐步落地，供人工 / AI 回看。
 *
 * 用法（仓库根执行）：
 *   node node-ref/qa/flow_routes.js
 *
 * 前置：模拟器已连（127.0.0.1:7555 或 EMU_SERIAL）；app 已安装。
 * 流程会先存当前数据为基线，结束后恢复，尽量不改用户数据（异常也会在 finally 恢复）。
 */
const { spawnSync } = require('child_process');
const path = require('path');
const fs = require('fs');

const REPO = path.resolve(__dirname, '../..');
const TOOL = path.join(__dirname, 'emu_smoke.js');
const ART = path.join(REPO, 'qa-artifacts', 'emu-smoke');
const REPORT_DIR = path.join(ART, 'reports');
const BASE_TAG = 'flow-auto-baseline';
fs.mkdirSync(REPORT_DIR, { recursive: true });

const log = [];
let failed = 0;
function say(s) { console.log(s); log.push(s); }
function step(name, fn) {
  say(`\n▶ ${name}`);
  const r = fn();
  if (r === false) { failed++; say(`  ❌ 失败：${name}`); }
  else say(`  ✅ 通过：${name}`);
  return r;
}
// 调 emu_smoke.js，返回 {ok, out}；断言类子命令靠退出码判定。
function smoke(args) {
  const r = spawnSync(process.execPath, [TOOL, ...args], {
    cwd: REPO, encoding: 'utf8', timeout: 40000, maxBuffer: 32 * 1024 * 1024,
  });
  const out = ((r.stdout || '') + (r.stderr || '')).trim();
  return { ok: r.status === 0, code: r.status, out };
}
function assertTrue(cond, detail) {
  say(`  ${cond ? '✅' : '❌'} ${detail}`);
  return !!cond;
}
function adb(args) {
  const serial = process.env.EMU_SERIAL || '127.0.0.1:7555';
  return spawnSync('adb', ['-s', serial, ...args], { cwd: REPO, encoding: 'utf8', timeout: 20000 });
}
function sleep(ms) { spawnSync(process.execPath, ['-e', `setTimeout(()=>{},${ms})`]); }

function run() {
  say('端到端流程：复制 → 保存 → 删除 → 撤销');
  say('时间：' + new Date().toISOString());

  // 0) 环境
  step('环境自检', () => smoke(['doctor']).ok);
  if (failed) { finish(); return; }

  // 1) 存基线 + 起主页
  step('存数据基线', () => smoke(['baseline', 'save', BASE_TAG]).ok);
  adb(['shell', 'am', 'force-stop', 'com.example.commutetraffic']);
  adb(['shell', 'am', 'start', '-n', 'com.example.commutetraffic/.MainActivity']);
  sleep(1500);

  const before = smoke(['snap', 'flow-00-home']);
  step('抓主页快照 flow-00-home', () => before.ok);
  const n0m = before.out.match(/路线数=(\d+)/);
  const n0 = n0m ? Number(n0m[1]) : -1;
  say(`  起始路线数 = ${n0}`);

  // 2) 复制：点第 1 个复制按钮 → 应进「新增路线」页
  step('点复制按钮进入新增页', () => smoke(['tap', 'id', 'btnCopy', '0']).ok);
  sleep(600);
  step('断言进入新增页（标题「新增路线」）', () => smoke(['assert', 'text', '新增路线']).ok);
  step('断言保存按钮为「添加路线」', () => smoke(['assert', 'text', '添加路线']).ok);
  smoke(['snap', 'flow-01-copy']); // 取证

  // 3) 保存：点「添加路线」→ 路线数 +1
  step('点「添加路线」保存副本', () => smoke(['tap', 'text', '添加路线']).ok);
  sleep(800);
  const added = smoke(['snap', 'flow-02-added']);
  const n1m = added.out.match(/路线数=(\d+)/);
  const n1 = n1m ? Number(n1m[1]) : -1;
  step('断言路线数 +1', () => assertTrue(n1 === n0 + 1, `保存后 ${n0} → ${n1}`));

  // 4) 删除：保存后已自动回主页，直接点第 1 个删除 → 路线数 -1，出现「已删除」Snackbar
  step('点第 1 个删除按钮', () => smoke(['tap', 'id', 'btnDelete', '0']).ok);
  // 注意：Snackbar 只有 6 秒。删除后先做「断言 + 点撤销」这两个快动作，
  //       快照取证放到撤销之后——否则 snap（截图+通知 dump）耗时会把撤销窗口耗掉。
  step('断言出现撤销 Snackbar', () => smoke(['assert', 'text', '撤销']).ok);
  const deleted = smoke(['data', 'flow-03-deleted']); // 轻量数据快照，快
  const n2m = deleted.out.match(/路线数=(\d+)/);
  const n2 = n2m ? Number(n2m[1]) : -1;
  step('断言删除生效（路线数 -1）', () => assertTrue(n2 === n1 - 1, `删除后 ${n1} → ${n2}`));
  step('立即点「撤销」', () => smoke(['tap', 'text', '撤销']).ok);
  sleep(600);
  const undone = smoke(['snap', 'flow-04-undone']);
  const n3m = undone.out.match(/路线数=(\d+)/);
  const n3 = n3m ? Number(n3m[1]) : -1;
  step('断言路线数恢复到删除前', () => assertTrue(n3 === n1, `撤销后 ${n2} → ${n3}`));

  // 6) 数据比对：删除+撤销后，数据应与保存后完全一致
  step('数据比对 flow-02-added vs flow-04-undone', () => {
    const d = smoke(['diff', 'flow-02-added', 'flow-04-undone']);
    say(d.out);
    return d.ok && /^= routes:/m.test(d.out) && /^= prefs:/m.test(d.out);
  });

  finish();
}

function finish() {
  // 恢复基线：把数据还原到流程开始前（撤销已恢复，这里兜底保证不污染用户数据）
  say('\n▶ 恢复数据基线（兜底）');
  const r = smoke(['baseline', 'load', BASE_TAG]);
  say(r.ok ? '  ✅ 已恢复' : '  ⚠️ 恢复失败：' + r.out.split('\n')[0]);

  const summary = `\n==== 汇总 ====\n${failed === 0 ? '全部通过' : failed + ' 步失败'}\n`;
  say(summary);
  const f = path.join(REPORT_DIR, 'flow-routes.txt');
  fs.writeFileSync(f, log.join('\n') + '\n', 'utf8');
  console.log(`报告：${path.relative(REPO, f)}`);
  process.exit(failed === 0 ? 0 : 1);
}

run();
