#!/usr/bin/env node
'use strict';

/**
 * 主理人注入负测：验证 tools/lead-review-7ad9d17.js 的断言不是空转。
 *
 * 每组：精确替换一处源码 -> 跑复核 -> 必须 exit!=0 且命中指定关键字 -> 还原。
 * 用 node 做替换（不用 sed/perl），因为替换串里有大量 $ 与反引号，
 * 并且每步都断言「替换确实发生了」——替换没生效时本组结果作废，
 * 绝不能把「没改动」误报成「守卫挡住了」。
 *
 * 运行：node tools/lead-negtest-7ad9d17.js
 */

const fs = require('fs');
const path = require('path');
const { execFileSync } = require('child_process');

const ROOT = path.join(__dirname, '..');
const KT = path.join(ROOT, 'app/src/main/java/com/example/commutetraffic/util/TrafficUtils.kt');
const JS = path.join(ROOT, 'node-ref/index.js');
const FILES = [KT, JS];

const ORIG = new Map(FILES.map((f) => [f, fs.readFileSync(f, 'utf8')]));

function restoreAll() {
  for (const f of FILES) fs.writeFileSync(f, ORIG.get(f), 'utf8');
}

function patch(file, from, to) {
  const src = fs.readFileSync(file, 'utf8');
  if (!src.includes(from)) {
    throw new Error(`注入锚点不存在于 ${path.basename(file)}：${JSON.stringify(from)}`);
  }
  const n = src.split(from).length - 1;
  if (n !== 1) throw new Error(`锚点出现 ${n} 次（要求恰好 1 次）：${JSON.stringify(from)}`);
  fs.writeFileSync(file, src.split(from).join(to), 'utf8');
}

function runReview() {
  try {
    const out = execFileSync('node', [path.join(__dirname, 'lead-review-7ad9d17.js')], {
      encoding: 'utf8',
      stdio: ['ignore', 'pipe', 'pipe'],
    });
    return { code: 0, out };
  } catch (e) {
    return { code: e.status == null ? 1 : e.status, out: (e.stdout || '') + (e.stderr || '') };
  }
}

const cases = [
  {
    name: 'M1 title 去掉方向标签',
    expect: 'T1 title',
    apply() {
      patch(KT,
        'val title = "$dirLabel ${recommended.route.name} ${recommended.durationMin}分"',
        'val title = "${recommended.route.name} ${recommended.durationMin}分"');
      patch(JS,
        'const title = `${dirLabel} ${recommended.route.name} ${recommended.durationMin}分`;',
        'const title = `${recommended.route.name} ${recommended.durationMin}分`;');
    },
  },
  {
    name: 'M2 折叠态两个半角空格改成 1 个',
    expect: 'T2 折叠态正文',
    apply() {
      patch(KT, 'else head + "  " + bandCollapsed', 'else head + " " + bandCollapsed');
      patch(JS, ': `${head}  ${bandCollapsed}`', ': `${head} ${bandCollapsed}`');
    },
  },
  {
    name: 'M3 行格式按「成功条数」分流（不是 shown.size）',
    expect: 'T5 1 成功',
    apply() {
      patch(KT, 'val multi = shown.size >= 2',
        'val multi = shown.count { it.error == null } >= 2');
      patch(JS, 'const multi = shown.length >= 2;',
        'const multi = shown.filter((r) => r.error == null).length >= 2;');
    },
  },
  {
    name: 'M4 折叠态色带 6 格改 8 格',
    expect: 'T2 折叠态正文',
    apply() {
      patch(KT, 'const val NOTIF_BAND_CELLS_COLLAPSED = 6',
        'const val NOTIF_BAND_CELLS_COLLAPSED = 8');
      patch(JS, 'const NOTIF_BAND_CELLS_COLLAPSED = 6;',
        'const NOTIF_BAND_CELLS_COLLAPSED = 8;');
    },
  },
  {
    name: 'M5 色带为空时仍然拼两个空格（行尾留空白）',
    expect: 'T2d',
    apply() {
      patch(KT,
        'val contentText = if (bandCollapsed.isEmpty()) head else head + "  " + bandCollapsed',
        'val contentText = head + "  " + bandCollapsed');
      patch(JS,
        'const contentText = bandCollapsed.length === 0 ? head : `${head}  ${bandCollapsed}`;',
        'const contentText = `${head}  ${bandCollapsed}`;');
    },
  },
  {
    name: 'M6 降级时仍输出「另有 N 条更慢」',
    expect: 'T7b',
    apply() {
      patch(KT, 'if (hidden > 0 && !degraded) lines.add', 'if (hidden > 0) lines.add');
      patch(JS, 'if (hidden > 0 && !degraded) lines.push', 'if (hidden > 0) lines.push');
    },
  },
  {
    name: 'M7 单条路线也复述名字与耗时（退回旧格式）',
    expect: 'T3 单条路线',
    apply() {
      patch(KT, 'lines.add(if (multi) notifRowLine(rt) else notifSingleLine(rt))',
        'lines.add(notifRowLine(rt))');
      patch(JS, 'lines.push(multi ? notifRowLine(rt) : notifSingleLine(rt));',
        'lines.push(notifRowLine(rt));');
    },
  },
  {
    name: 'M8 超宽时用 … 截断路名（而不是整段不给）',
    expect: 'T8b',
    apply() {
      patch(KT, 'return if (displayWidth(candidate) <= NOTIF_ROW_LINE_MAX_WIDTH) candidate else base',
        'return if (displayWidth(candidate) <= NOTIF_ROW_LINE_MAX_WIDTH) candidate else base + " 最堵…"');
      patch(JS, 'return displayWidth(candidate) <= NOTIF_ROW_LINE_MAX_WIDTH ? candidate : s;',
        "return displayWidth(candidate) <= NOTIF_ROW_LINE_MAX_WIDTH ? candidate : s + ' 最堵…';");
    },
  },
  {
    name: 'M9 色带推到文字行之前（归属错位）',
    expect: 'T4c',
    apply() {
      patch(KT,
        'lines.add(if (multi) notifRowLine(rt) else notifSingleLine(rt))\n            val band = bandLine(rt)\n            if (band.isNotEmpty()) lines.add(band)',
        'val band = bandLine(rt)\n            if (band.isNotEmpty()) lines.add(band)\n            lines.add(if (multi) notifRowLine(rt) else notifSingleLine(rt))');
      patch(JS,
        'lines.push(multi ? notifRowLine(rt) : notifSingleLine(rt));\n    const band = bandLine(rt);\n    if (band.length > 0) lines.push(band);',
        'const band = bandLine(rt);\n    if (band.length > 0) lines.push(band);\n    lines.push(multi ? notifRowLine(rt) : notifSingleLine(rt));');
    },
  },
  {
    name: 'M10 statusShort 里塞进路名（锁屏放不下）',
    expect: 'T2b',
    apply() {
      patch(KT,
        'append(label(rt.worstStatus))\n        if (rt.congestedMeters > 0) append(" · 堵").append(formatMeters(rt.congestedMeters))',
        'append(label(rt.worstStatus))\n        if (rt.congestedMeters > 0) append(" · 堵").append(formatMeters(rt.congestedMeters))\n        worstCongestedRoad(rt.congestedRoads)?.let { append(" · 最堵").append(it.name) }');
      patch(JS,
        'let s = label(rt.worstStatus);\n  if (rt.congestedMeters > 0) s += ` · 堵${formatMeters(rt.congestedMeters)}`;\n  return s;',
        'let s = label(rt.worstStatus);\n  if (rt.congestedMeters > 0) s += ` · 堵${formatMeters(rt.congestedMeters)}`;\n  const wr = worstCongestedRoad(rt.congestedRoads);\n  if (wr && wr.name) s += ` · 最堵${wr.name}`;\n  return s;');
    },
  },
];

console.log('注入负测（每组改完立即还原）\n');
let pass = 0;
const fails = [];

for (const c of cases) {
  restoreAll();
  let injected = true;
  try {
    c.apply();
  } catch (e) {
    injected = false;
    fails.push({ name: c.name, msg: `注入失败：${e.message}` });
    console.log(`  ⚠️  ${c.name} —— ${e.message}`);
  }
  if (!injected) continue;

  const r = runReview();
  if (r.code === 0) {
    fails.push({ name: c.name, msg: '注入后复核仍 exit=0（断言没挡住）' });
    console.log(`  ❌ ${c.name} —— 注入后仍然 exit=0`);
  } else if (!r.out.includes(c.expect)) {
    const hit = r.out.split('\n').filter((l) => l.includes('❌')).slice(0, 2).join(' | ');
    fails.push({ name: c.name, msg: `没命中关键字 [${c.expect}]，实际失败项：${hit}` });
    console.log(`  ❌ ${c.name} —— exit=${r.code} 但没命中 [${c.expect}]`);
    console.log(`       实际失败：${hit}`);
  } else {
    pass++;
    console.log(`  ✅ ${c.name} —— exit=${r.code}，命中 [${c.expect}]`);
  }
}

restoreAll();
console.log('\n==== 还原后复跑 ====');
const final = runReview();
console.log(final.code === 0 ? `  ✅ 复核恢复全绿（${pass} 组注入全部被挡住）` : '  ❌ 还原后复核仍失败！');
if (final.code !== 0) fails.push({ name: '还原', msg: '还原后复核未恢复' });

// 顺手确认源码与 HEAD 一致（防止注入残留）
try {
  const diff = execFileSync('git', ['status', '--porcelain', '--',
    'app/src/main/java/com/example/commutetraffic/util/TrafficUtils.kt', 'node-ref/index.js'],
    { cwd: ROOT, encoding: 'utf8' });
  if (diff.trim()) {
    console.log(`  ❌ 源码仍有未还原改动：\n${diff}`);
    fails.push({ name: '工作区', msg: '有残留改动' });
  } else {
    console.log('  ✅ 源码与 HEAD 一致，无注入残留');
  }
} catch (e) {
  console.log(`  ⚠️  git 状态检查跳过：${e.message}`);
}

console.log('');
if (fails.length === 0) {
  console.log(`${pass} 组注入全部被挡住`);
  process.exit(0);
}
console.log(`${pass} 组被挡住，${fails.length} 组有问题`);
for (const f of fails) console.log(`  ❌ ${f.name}: ${f.msg}`);
process.exit(1);
