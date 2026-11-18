'use strict';
/**
 * 本机模拟器验收脚本（emu_smoke.js）
 * ---------------------------------------------------------------------------
 * 定位：把模拟器验收里「机械、可重复、结果可比对」的部分脚本化。
 *       human/AI 负责看截图和判断体验，本脚本只负责操作 + 取证 + 确定性断言。
 *
 * 用法（仓库根执行）：
 *   node node-ref/qa/emu_smoke.js doctor
 *   node node-ref/qa/emu_smoke.js snap <tag>          # 抓一套设备快照
 *   node node-ref/qa/emu_smoke.js baseline save <tag> # 存数据基线
 *   node node-ref/qa/emu_smoke.js baseline load <tag> # 恢复数据基线
 *   node node-ref/qa/emu_smoke.js diff <tagA> <tagB>  # 比对两次快照的数据
 *   node node-ref/qa/emu_smoke.js notif <tag>         # 只抓通知文本
 *   node node-ref/qa/emu_smoke.js tap id|text <value> # 按 resource-id 或文字点击
 *
 * 约束：
 *   - 设备默认 127.0.0.1:7555（MuMu），可用环境变量 EMU_SERIAL 覆盖。
 *   - 所有产物只写仓库内 qa-artifacts/emu-smoke/，不写仓库外。
 *   - 零第三方依赖，只用 Node 内置模块；adb 命令直接 spawn，不经过 shell。
 *   - 不做任何视觉判断；截图只是取证，给人 / AI 看。
 */
const { spawnSync } = require('child_process');
const path = require('path');
const fs = require('fs');

const REPO = path.resolve(__dirname, '../..');
const ART = path.join(REPO, 'qa-artifacts', 'emu-smoke');
const SNAP = path.join(ART, 'snapshots');
const BASE = path.join(ART, 'baselines');
const SHOTS = path.join(ART, 'shots');
const REPORT_DIR = path.join(ART, 'reports');
const PKG = 'com.example.commutetraffic';
const PREFS = `shared_prefs/commute_prefs.xml`;
const ROUTES = `shared_prefs/routes.xml`;
const SERIAL = process.env.EMU_SERIAL || '127.0.0.1:7555';

for (const d of [ART, SNAP, BASE, SHOTS, REPORT_DIR]) fs.mkdirSync(d, { recursive: true });

// adb 直接 spawn：参数不经过 shell，避免 Git Bash 把 /sdcard/ 改写成 Windows 路径。
function adb(args, opt = {}) {
  const r = spawnSync('adb', ['-s', SERIAL, ...args], {
    cwd: REPO, encoding: 'utf8', timeout: opt.timeout || 30000,
    maxBuffer: 64 * 1024 * 1024,
  });
  const out = ((r.stdout || '') + (r.stderr || '')).trim();
  return { ok: r.status === 0, code: r.status, out };
}
function shell(cmd, opt) { return adb(['shell', cmd], opt); }
function runAs(cmd) { return shell(`run-as ${PKG} ${cmd}`); }
function need(cond, msg) { if (!cond) { console.error('❌ ' + msg); process.exit(2); } }

function connect() {
  const p = spawnSync('adb', ['connect', SERIAL], { encoding: 'utf8', timeout: 15000 });
  const state = adb(['get-state']);
  need(state.ok && state.out === 'device',
    `设备 ${SERIAL} 未就绪（connect=${(p.stdout || '').trim()} get-state=${state.out}）`);
  console.log(`设备就绪：${SERIAL}`);
}

// ---------------- doctor：环境自检 ----------------
function doctor() {
  connect();
  const checks = [];
  const push = (name, r, pass) => checks.push({ name, pass: pass(r), out: r.out });

  push('包已安装', shell(`pm path ${PKG}`), r => r.ok && r.out.includes('base.apk'));
  push('run-as 可读私有数据', runAs(`ls ${PREFS} >/dev/null && echo OK`), r => r.out.includes('OK'));
  push('uiautomator 可用', shell('uiautomator dump /sdcard/_emu_smoke_probe.xml'), r => r.out.includes(' dumped '));
  push('screencap 可用', shell('screencap -p /sdcard/_emu_smoke_probe.png'), r => r.ok);
  push('input tap 可用', shell('input tap 0 0'), r => r.ok);
  push('dumpsys notification 可用', shell('dumpsys notification --noredact'), r => r.ok);

  let bad = 0;
  for (const c of checks) {
    console.log(`${c.pass ? '✅' : '❌'} ${c.name}`);
    if (!c.pass) { bad++; if (c.out) console.log('   ' + c.out.split('\n')[0].slice(0, 160)); }
  }
  const report = checks.map(c => `${c.pass ? 'PASS' : 'FAIL'} | ${c.name} | ${c.out.split('\n')[0]}`).join('\n');
  fs.writeFileSync(path.join(REPORT_DIR, `doctor-${SERIAL.replace(/[:.]/g, '-')}.txt`), report + '\n', 'utf8');
  console.log(bad === 0 ? '\n环境自检全部通过。' : `\n${bad} 项未通过。`);
  process.exit(bad === 0 ? 0 : 1);
}

// ---------------- 数据基线与读取 ----------------
function readData() {
  const prefs = runAs(`cat ${PREFS}`);
  const routes = runAs(`cat ${ROUTES}`);
  need(prefs.ok && prefs.out.includes('<map>'), '读取 commute_prefs.xml 失败');
  need(routes.ok && routes.out.includes('<map>'), '读取 routes.xml 失败');
  return { prefs: prefs.out, routes: routes.out };
}

// 把 route_list 的 JSON 字符串解成结构化数组，便于 diff 和断言。
function parseRoutes(xml) {
  const m = xml.match(/<string name="route_list">([\s\S]*?)<\/string>/);
  if (!m) return null;
  const decoded = m[1].replace(/&quot;/g, '"').replace(/&amp;/g, '&')
    .replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&apos;/g, "'");
  try { return JSON.parse(decoded); } catch { return null; }
}
function routeSummary(xml) {
  const list = parseRoutes(xml);
  if (!list) return { count: -1, routes: [] };
  return {
    count: list.length,
    routes: list.map(r => ({ id: r.id, name: r.name, direction: r.direction,
      origin: r.originText, dest: r.destText })),
  };
}
function prefsMap(xml) {
  const out = {};
  const re = /<(string|int|long|boolean)\s+name="([^"]+)"(?:\s+value="([^"]*)")?\s*(?:>([^<]*)<\/string>)?\s*\/?>?/g;
  let m;
  while ((m = re.exec(xml)) !== null) {
    const type = m[1], key = m[2];
    out[key] = type === 'string' ? (m[4] !== undefined ? m[4] : (m[3] !== undefined ? m[3] : '')) : m[3];
  }
  return out;
}

// 写回数据：先在设备上落地到临时可读路径，再用 run-as cp 覆盖（cp 的目标受 run-as 权限约束）。
function writeDataFile(localPath, remoteName) {
  const tmp = `/data/local/tmp/_emu_smoke_${remoteName.replace(/[^\w]/g, '_')}`;
  const push = adb(['push', localPath, tmp]);
  need(push.ok, `push 失败：${push.out}`);
  const cp = runAs(`cp ${tmp} ${remoteName} && echo OK`);
  need(cp.out.includes('OK'), `写回 ${remoteName} 失败：${cp.out}`);
  adb(['shell', `rm -f ${tmp}`]);
}

// ---------------- snap：抓一套快照 ----------------
function snap(tag) {
  need(/^[\w-]+$/.test(tag), 'tag 只能包含字母数字下划线连字符');
  connect();
  const dir = path.join(SNAP, tag);
  fs.mkdirSync(dir, { recursive: true });
  const stamp = new Date().toISOString();
  const log = [];
  const step = (name, ok, detail) => {
    log.push(`${ok ? 'OK' : 'FAIL'} | ${name} | ${detail || ''}`);
    console.log(`${ok ? '✅' : '⚠️'} ${name}${detail ? ' — ' + detail : ''}`);
  };

  // 1) 数据
  const data = readData();
  fs.writeFileSync(path.join(dir, 'commute_prefs.xml'), data.prefs, 'utf8');
  fs.writeFileSync(path.join(dir, 'routes.xml'), data.routes, 'utf8');
  fs.writeFileSync(path.join(dir, 'routes-summary.json'), JSON.stringify(routeSummary(data.routes), null, 2), 'utf8');
  const rs = routeSummary(data.routes);
  step('数据 routes/prefs', rs.count >= 0, `路线数=${rs.count}`);

  // 2) UI dump（设备端 dump → adb pull，绕开路径改写）
  const d = shell('uiautomator dump /sdcard/_emu_smoke_window.xml');
  const pulled = adb(['pull', '/sdcard/_emu_smoke_window.xml', path.join(dir, 'window.xml')]);
  step('UI 层级 dump', pulled.ok, d.out.split('\n')[0]);
  adb(['shell', 'rm -f /sdcard/_emu_smoke_window.xml']);

  // 3) 截图（先写设备再 pull，不用 exec-out，避免流损坏）
  const sc = shell('screencap -p /sdcard/_emu_smoke_shot.png');
  const shotPull = adb(['pull', '/sdcard/_emu_smoke_shot.png', path.join(SHOTS, `${tag}.png`)]);
  step('截图取证', shotPull.ok && sc.ok, path.join('qa-artifacts', 'emu-smoke', 'shots', `${tag}.png`));
  adb(['shell', 'rm -f /sdcard/_emu_smoke_shot.png']);

  // 4) 通知文本
  const n = shell('dumpsys notification --noredact');
  fs.writeFileSync(path.join(dir, 'notification-dump.txt'), n.out, 'utf8');
  const mine = extractNotif(n.out);
  fs.writeFileSync(path.join(dir, 'notification-mine.txt'), mine.join('\n---\n') + '\n', 'utf8');
  step('通知文本抓取', n.ok, `本包通知记录=${mine.length}`);

  fs.writeFileSync(path.join(dir, 'meta.txt'),
    `tag=${tag}\ntime=${stamp}\nserial=${SERIAL}\nroutes=${rs.count}\nnotif=${mine.length}\n`, 'utf8');
  fs.writeFileSync(path.join(REPORT_DIR, `snap-${tag}.txt`), log.join('\n') + '\n', 'utf8');
  console.log(`\n快照已存：${path.relative(REPO, dir)}`);
}

function extractNotif(dump) {
  const lines = dump.split('\n');
  const out = [];
  for (let i = 0; i < lines.length; i++) {
    if (lines[i].includes('NotificationRecord(') && lines[i].includes(PKG)) {
      const block = lines.slice(i, i + 80);
      const pick = re => { const x = block.find(l => re.test(l)); return x ? (x.match(re) || [])[1] || '' : ''; };
      out.push([
        'title=' + pick(/android\.title=String \((.*?)\)/),
        'text=' + pick(/android\.text=String \((.*?)\)/),
        'postTime=' + pick(/postTime=(\d+)/),
        'channel=' + pick(/channel=(\S+)/),
      ].join(' | '));
    }
  }
  return out;
}

// ---------------- baseline save/load ----------------
function baseline(op, tag) {
  need(/^[\w-]+$/.test(tag), 'tag 只能包含字母数字下划线连字符');
  connect();
  const dir = path.join(BASE, tag);
  if (op === 'save') {
    fs.mkdirSync(dir, { recursive: true });
    const data = readData();
    fs.writeFileSync(path.join(dir, 'commute_prefs.xml'), data.prefs, 'utf8');
    fs.writeFileSync(path.join(dir, 'routes.xml'), data.routes, 'utf8');
    console.log(`基线已保存：${path.relative(REPO, dir)}（路线数=${routeSummary(data.routes).count}）`);
  } else if (op === 'load') {
    need(fs.existsSync(path.join(dir, 'routes.xml')) && fs.existsSync(path.join(dir, 'commute_prefs.xml')),
      `基线 ${tag} 不存在`);
    shell(`am force-stop ${PKG}`);
    writeDataFile(path.join(dir, 'routes.xml'), ROUTES);
    writeDataFile(path.join(dir, 'commute_prefs.xml'), PREFS);
    const now = routeSummary(readData().routes);
    console.log(`基线已恢复：${tag}（路线数=${now.count}）`);
  } else {
    console.error('用法：baseline save <tag> | baseline load <tag>'); process.exit(2);
  }
}

// ---------------- diff：比对两次快照的数据 ----------------
function diff(a, b) {
  const da = path.join(SNAP, a), db = path.join(SNAP, b);
  need(fs.existsSync(da) && fs.existsSync(db), `快照 ${a} 或 ${b} 不存在`);
  const ra = fs.readFileSync(path.join(da, 'routes-summary.json'), 'utf8');
  const rb = fs.readFileSync(path.join(db, 'routes-summary.json'), 'utf8');
  const pa = prefsMap(fs.readFileSync(path.join(da, 'commute_prefs.xml'), 'utf8'));
  const pb = prefsMap(fs.readFileSync(path.join(db, 'commute_prefs.xml'), 'utf8'));
  const lines = [];
  const sameRoutes = ra === rb;
  lines.push(`${sameRoutes ? '=' : '≠'} routes: ${a} vs ${b}`);
  if (!sameRoutes) { lines.push(`  ${a}: ${ra.replace(/\s+/g, ' ').slice(0, 300)}`); lines.push(`  ${b}: ${rb.replace(/\s+/g, ' ').slice(0, 300)}`); }
  const keys = [...new Set([...Object.keys(pa), ...Object.keys(pb)])].sort();
  let pdiff = 0;
  for (const k of keys) if (pa[k] !== pb[k]) { pdiff++; lines.push(`  prefs.${k}: ${pa[k]} -> ${pb[k]}`); }
  lines.push(`${pdiff === 0 ? '=' : '≠'} prefs: ${pdiff} 项变化`);
  const out = lines.join('\n');
  console.log(out);
  const f = path.join(REPORT_DIR, `diff-${a}-${b}.txt`);
  fs.writeFileSync(f, out + '\n', 'utf8');
  console.log(`\n报告：${path.relative(REPO, f)}`);
}

// ---------------- data：只快速抓数据（不截图/dump，用于限时窗口内取证） ----------------
function dataSnap(tag) {
  need(/^[\w-]+$/.test(tag), 'tag 只能包含字母数字下划线连字符');
  connect();
  const dir = path.join(SNAP, tag);
  fs.mkdirSync(dir, { recursive: true });
  const d = readData();
  fs.writeFileSync(path.join(dir, 'commute_prefs.xml'), d.prefs, 'utf8');
  fs.writeFileSync(path.join(dir, 'routes.xml'), d.routes, 'utf8');
  fs.writeFileSync(path.join(dir, 'routes-summary.json'),
    JSON.stringify(routeSummary(d.routes), null, 2), 'utf8');
  const n = routeSummary(d.routes).count;
  console.log(`数据快照 ${tag}：路线数=${n}`);
  process.exit(0);
}

// ---------------- notif：只抓通知 ----------------
function notif(tag) {
  need(/^[\w-]+$/.test(tag), 'tag 只能包含字母数字下划线连字符');
  connect();
  const n = shell('dumpsys notification --noredact');
  const mine = extractNotif(n.out);
  const f = path.join(SNAP, `${tag}-notification.txt`);
  fs.mkdirSync(SNAP, { recursive: true });
  fs.writeFileSync(f, (mine.join('\n---\n') || '(无本包通知记录)') + '\n', 'utf8');
  console.log(`本包通知记录 ${mine.length} 条：\n${mine.join('\n') || '(无)'}\n已存：${path.relative(REPO, f)}`);
}

// ---------------- UI dump：解析成节点数组，tap/assert/count 共用 ----------------
function uiDump() {
  const d = path.join(ART, '_tap-window.xml');
  shell('uiautomator dump /sdcard/_emu_smoke_tap.xml');
  adb(['pull', '/sdcard/_emu_smoke_tap.xml', d]);
  adb(['shell', 'rm -f /sdcard/_emu_smoke_tap.xml']);
  const xml = fs.readFileSync(d, 'utf8');
  const nodes = [];
  const re = /<node[^>]*\/>/g; let m;
  while ((m = re.exec(xml)) !== null) {
    const tag = m[0];
    const attr = k => { const x = tag.match(new RegExp(`${k}="([^"]*)"`)); return x ? x[1] : ''; };
    const b = attr('bounds').match(/\[(\d+),(\d+)\]\[(\d+),(\d+)\]/);
    if (b) nodes.push({ id: attr('resource-id'), text: attr('text'), desc: attr('content-desc'),
      x: (Number(b[1]) + Number(b[3])) / 2, y: (Number(b[2]) + Number(b[4])) / 2 });
  }
  return { xml, nodes };
}

// ---------------- tap：按 id 或文字点击 ----------------
function tap(kind, value, nth = 0) {
  connect();
  const { nodes } = uiDump();
  let hits;
  if (kind === 'id') hits = nodes.filter(n => n.id === value || n.id.endsWith('/' + value));
  else if (kind === 'text') hits = nodes.filter(n => n.text === value || n.desc === value);
  else { console.error('用法：tap id|text <value> [第n个]'); process.exit(2); }
  const hit = hits[nth];
  need(!!hit, `未找到第 ${nth + 1} 个可点击节点：${kind}=${value}（匹配 ${hits.length} 个）`);
  const r = shell(`input tap ${Math.round(hit.x)} ${Math.round(hit.y)}`);
  need(r.ok, `input tap 失败：${r.out}`);
  console.log(`✅ 点击 ${kind}=${value}[${nth}] @ (${Math.round(hit.x)},${Math.round(hit.y)})`);
}

// ---------------- assert：确定性文案断言（不做视觉判断） ----------------
// assert text <value>    当前页含该文字/描述
// assert absent <value>  当前页不含该文字/描述（如首页不显示路径）
// assert contains <s>    dump 原文含该子串
function assertCmd(mode, value) {
  connect();
  const { xml, nodes } = uiDump();
  let ok;
  if (mode === 'text') ok = nodes.some(n => n.text === value || n.desc === value);
  else if (mode === 'absent') ok = !nodes.some(n => n.text === value || n.desc === value);
  else if (mode === 'contains') ok = xml.includes(value);
  else { console.error('用法：assert text|absent|contains <value>'); process.exit(2); }
  console.log(`${ok ? '✅' : '❌'} 断言 ${mode}=${value}`);
  process.exit(ok ? 0 : 1);
}

// ---------------- count：统计某 resource-id 结尾的节点数 ----------------
function count(id) {
  connect();
  const { nodes } = uiDump();
  const n = nodes.filter(x => x.id === id || x.id.endsWith('/' + id)).length;
  console.log(`${id} = ${n}`);
  process.exit(0);
}

// ---------------- input：往当前焦点输入文字（ASCII，用于长度/输入类断言） ----------------
function inputText(text) {
  connect();
  const r = shell(`input text ${text}`);
  need(r.ok, `input text 失败：${r.out}`);
  console.log(`✅ 已输入：${text}`);
}

// ---------------- 入口 ----------------
const [cmd, ...args] = process.argv.slice(2);
(function main() {
  switch (cmd) {
    case 'doctor': return doctor();
    case 'snap': return snap(args[0]);
    case 'data': return dataSnap(args[0]);
    case 'baseline': return baseline(args[0], args[1]);
    case 'diff': return diff(args[0], args[1]);
    case 'notif': return notif(args[0]);
    case 'tap': return tap(args[0], args[1], Number(args[2] || 0));
    case 'assert': return assertCmd(args[0], args.slice(1).join(' '));
    case 'count': return count(args[0]);
    case 'input': return inputText(args.join(' '));
    default:
      console.log(`本机模拟器验收脚本

用法：
  node node-ref/qa/emu_smoke.js doctor
  node node-ref/qa/emu_smoke.js snap <tag>
  node node-ref/qa/emu_smoke.js data <tag>              # 只抓数据，快（限时窗口内取证用）
  node node-ref/qa/emu_smoke.js baseline save <tag>
  node node-ref/qa/emu_smoke.js baseline load <tag>
  node node-ref/qa/emu_smoke.js diff <tagA> <tagB>
  node node-ref/qa/emu_smoke.js notif <tag>
  node node-ref/qa/emu_smoke.js tap id|text <value> [第n个]
  node node-ref/qa/emu_smoke.js assert text|absent|contains <value>
  node node-ref/qa/emu_smoke.js count <resource-id>
  node node-ref/qa/emu_smoke.js input <text>

设备：${SERIAL}（环境变量 EMU_SERIAL 可覆盖）
产物：qa-artifacts/emu-smoke/`);
  }
})();
