'use strict';
/**
 * static_check.js 负向测试（仓库内自包含，B 组 + C 组）
 * ---------------------------------------------------------------------------
 * 用法：node node-ref/qa/static_check_negative_test.js
 *
 * 做法：在 qa-artifacts/.negtest-work 建一份最小仓库副本（app/ + static_check.js），
 * 每个用例「还原 -> 只注入一处 -> 跑 static_check.js -> 断言 exit code 与文案 -> 再还原」。
 * 临时副本跑完即删；结果写入 qa-artifacts/reports/。全程不碰业务源码，不写仓库外。
 */
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const { spawnSync } = require('child_process');

const REPO = path.resolve(__dirname, '../..');
const WORK = path.join(REPO, 'qa-artifacts', '.negtest-work');
const REPORT_DIR = path.join(REPO, 'qa-artifacts', 'reports');
const CHECK_IN = path.join(REPO, 'node-ref', 'static_check.js');
const CHECK = path.join(WORK, 'node-ref', 'static_check.js');

function copyDir(src, dst) {
  fs.mkdirSync(dst, { recursive: true });
  for (const e of fs.readdirSync(src, { withFileTypes: true })) {
    const s = path.join(src, e.name);
    const d = path.join(dst, e.name);
    if (e.isDirectory()) copyDir(s, d);
    else fs.copyFileSync(s, d);
  }
}

fs.rmSync(WORK, { recursive: true, force: true });
fs.mkdirSync(WORK, { recursive: true });
copyDir(path.join(REPO, 'app'), path.join(WORK, 'app'));
fs.mkdirSync(path.dirname(CHECK), { recursive: true });
fs.copyFileSync(CHECK_IN, CHECK);

const P = (p) => path.join(WORK, p);
const LAYOUT = P('app/src/main/res/layout/activity_route_edit.xml');
const DRAWABLE = P('app/src/main/res/drawable/bg_route_card.xml');
const ACT = P('app/src/main/java/com/example/commutetraffic/RouteEditActivity.kt');
const ICADD = P('app/src/main/res/drawable/ic_add.xml');

const PRISTINE = {
  [LAYOUT]: fs.readFileSync(LAYOUT, 'utf8'),
  [ACT]: fs.readFileSync(ACT, 'utf8'),
  [ICADD]: fs.readFileSync(ICADD, 'utf8'),
};
const drawablePristine = fs.existsSync(DRAWABLE);

const sha = (f) => (fs.existsSync(f)
  ? crypto.createHash('sha256').update(fs.readFileSync(f)).digest('hex').slice(0, 12)
  : '(不存在)');
const pristineSha = { [ACT]: sha(ACT), [LAYOUT]: sha(LAYOUT), [ICADD]: sha(ICADD), [CHECK]: sha(CHECK) };

console.log(`被测副本：${fs.realpathSync.native(WORK)}`);
console.log(`  cwd   ：${process.cwd()}`);
console.log(`  指纹(${pristineSha[CHECK]}) static_check.js`);
console.log(`        (${pristineSha[ACT]}) RouteEditActivity.kt`);
console.log(`        (${pristineSha[LAYOUT]}) activity_route_edit.xml`);

const restore = () => {
  for (const f of Object.keys(PRISTINE)) fs.writeFileSync(f, PRISTINE[f]);
  if (!drawablePristine && fs.existsSync(DRAWABLE)) fs.unlinkSync(DRAWABLE);
};
const must = (c, h) => { if (!c) throw new Error('注入锚点失效：' + h); };
const edit = (file, fn) => {
  const s = fs.readFileSync(file, 'utf8');
  const out = fn(s);
  must(out !== s, '替换后无变化');
  fs.writeFileSync(file, out);
};
const run = () => {
  const r = spawnSync(process.execPath, [CHECK], { cwd: WORK, encoding: 'utf8' });
  return { code: r.status, out: (r.stdout || '') + (r.stderr || '') };
};
const anchorBtn = (s, id, replacer) => {
  const i = s.indexOf(`@+id/${id}"`); must(i > 0, id);
  const end = s.indexOf('/>', i);
  const tag = s.slice(i, end + 2);
  return s.slice(0, i) + replacer(tag) + s.slice(end + 2);
};

const cases = [
  { id: 'N1', name: '标记尺寸上界 22->40', expect: ['途经点图标过大'],
    apply: () => edit(ACT, (s) => s.replace(/WAYPOINT_ICON_DP\s*=\s*22/, 'WAYPOINT_ICON_DP = 40')) },
  { id: 'N2', name: 'layout: topPanel -> overlayRoot', expect: ['@+id/overlayRoot'],
    apply: () => edit(LAYOUT, (s) => s.replace('@+id/topPanel"', '@+id/overlayRoot"')) },
  { id: 'N3', name: 'cardRoot 挂回 bg_route_card + drawable 重建', expect: ['bg_route_card'],
    apply: () => {
      edit(LAYOUT, (s) => s.replace('android:id="@+id/cardRoot"',
        'android:id="@+id/cardRoot"\n                        android:background="@drawable/bg_route_card"'));
      fs.writeFileSync(DRAWABLE, '<?xml version="1.0" encoding="utf-8"?>\n<shape xmlns:android="http://schemas.android.com/apk/res/android"><solid android:color="?attr/colorSurface" /></shape>\n');
    } },
  { id: 'N4', name: '绘制顺序对调（起点先画）', expect: ['途经点画在起点之后'],
    apply: () => edit(ACT, (s) => {
      const wp = '            for (index in 1 until clean.size - 1) {\n' +
        '                addPointMarker(map, clean[index], index, isOrigin = false, isDest = false)\n' +
        '                    ?.let { boundsPoints.add(it) }\n            }';
      const oe = '            // 起点：单点路线（clean.size == 1）时它同时是终点，语义与旧逻辑保持一致\n' +
        '            addPointMarker(map, clean[0], 0, isOrigin = true, isDest = clean.size == 1)\n' +
        '                ?.let { boundsPoints.add(it) }';
      must(s.includes(wp) && s.includes(oe), 'redrawMap 两块');
      return s.replace(wp + '\n' + oe, oe + '\n' + wp);
    }) },
  { id: 'N5', name: '删 tvWaypointsRow 的 layout_weight', expect: ['tvWaypointsRow 缺少 android:layout_weight'],
    apply: () => edit(LAYOUT, (s) => anchorBtn(s, 'tvWaypointsRow', (t) => t.replace('android:layout_weight="1"', ''))) },
  { id: 'N6', name: '删 stroke 那次 drawCircle', expect: ['半径公式只出现 1 次'],
    apply: () => edit(ACT, (s) => s.replace('\n        canvas.drawCircle(center, center, center - size / 8f, stroke)', '')) },
  { id: 'N7', name: 'isNotEmpty 换成 run {', expect: ['if (clean.isNotEmpty())'],
    apply: () => edit(ACT, (s) => s.replace(
      '        // clean 可能为空（刚进本页时起点/终点都是空占位），此时没有标记可画，直接跳过\n        if (clean.isNotEmpty()) {', '        run {')) },
  { id: 'N8', name: '【补2】尺寸下界 22->18', expect: ['途经点图标过小'],
    apply: () => edit(ACT, (s) => s.replace(/WAYPOINT_ICON_DP\s*=\s*22/, 'WAYPOINT_ICON_DP = 18')) },
  { id: 'N9', name: '【补1】binding.topPanel -> overlayRoot', expect: ['binding.overlayRoot'],
    apply: () => edit(ACT, (s) => s.replace(/binding\.topPanel\b/g, 'binding.overlayRoot')) },
  { id: 'N10', name: 'WAYPOINT_TEXT_SP 11f->18f', expect: ['途经点序号过大'],
    apply: () => edit(ACT, (s) => s.replace(/WAYPOINT_TEXT_SP\s*=\s*11f/, 'WAYPOINT_TEXT_SP = 18f')) },
  { id: 'N11', name: '加回 xmlns:app', expect: ['xmlns:app'],
    apply: () => edit(LAYOUT, (s) => s.replace('xmlns:android="http://schemas.android.com/apk/res/android"',
      'xmlns:android="http://schemas.android.com/apk/res/android"\n    xmlns:app="http://schemas.android.com/apk/res-auto"')) },
  { id: 'N12', name: 'cardRoot 加回 elevation="6dp"', expect: ['android:elevation="6dp"'],
    apply: () => edit(LAYOUT, (s) => s.replace('android:id="@+id/cardRoot"', 'android:id="@+id/cardRoot"\n                        android:elevation="6dp"')) },
  { id: 'N13', name: 'btnSwap 40dp -> wrap_content', expect: ['btnSwap 缺少 android:layout_width="40dp"'],
    apply: () => edit(LAYOUT, (s) => anchorBtn(s, 'btnSwap', (t) => t.replace('android:layout_width="40dp"', 'android:layout_width="wrap_content"'))) },
  { id: 'N14', name: '【⑫】改回 doOnLayout', expect: ['没有持续的布局变化监听'],
    apply: () => edit(ACT, (s) => s.replace('binding.topPanel.addOnLayoutChangeListener', 'binding.topPanel.doOnLayout')) },
  { id: 'N15', name: '【⑫】删「高度未变就早退」', expect: ['高度未变就早退'],
    apply: () => edit(ACT, (s) => s.replace('            if (bottom - top == oldBottom - oldTop) return@addOnLayoutChangeListener\n', '')) },
  { id: 'N16', name: '【⑬】字号改回乘 scaledDensity', expect: ['乘了 scaledDensity'],
    apply: () => edit(ACT, (s) => s.replace('textSize = WAYPOINT_TEXT_SP * resources.displayMetrics.density',
      'textSize = WAYPOINT_TEXT_SP * resources.displayMetrics.scaledDensity')) },
  { id: 'N17', name: '【⑫】去掉 lp.topMargin != cardH', expect: ['lp.topMargin != cardH'],
    apply: () => edit(ACT, (s) => s.replace('if (lp is FrameLayout.LayoutParams && lp.topMargin != cardH) {', 'if (lp is FrameLayout.LayoutParams) {')) },
  { id: 'N18', name: '【⑫】加回无用 import doOnLayout', expect: ['import androidx.core.view.doOnLayout'],
    apply: () => edit(ACT, (s) => s.replace('import androidx.core.content.ContextCompat',
      'import androidx.core.content.ContextCompat\nimport androidx.core.view.doOnLayout')) },
  { id: 'N19', name: '【⑫】删 if (cardH <= 0) 早退', expect: ['高度非法就早退'],
    apply: () => edit(ACT, (s) => s.replace('            if (cardH <= 0) return@addOnLayoutChangeListener\n', '')) },
  { id: 'N20', name: '【防假阳】只在注释写被禁名字 -> 必须 exit 0', expectPass: true,
    apply: () => edit(ACT, (s) => s.replace('        // 必须用持续监听而不是一次性的 doOnLayout：面板高度会变 ——',
      '        // 以前是 binding.topPanel.doOnLayout { }，字号也乘过 scaledDensity ——\n' +
      '        // 必须用持续监听而不是一次性的 doOnLayout：面板高度会变 ——')) },
  { id: 'N21', name: '【防假通过】删真码注释留形状 -> 必须仍红', expect: ['没有持续的布局变化监听'],
    apply: () => edit(ACT, (s) => s.replace(
      '        binding.topPanel.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->',
      '        // binding.topPanel.addOnLayoutChangeListener {')) },
  { id: 'N22', name: '【⑭】删 btnSwap 的 android:tint', expect: ['却没有上色来源'],
    apply: () => edit(LAYOUT, (s) => anchorBtn(s, 'btnSwap', (t) => t.replace(/android:tint="[^"]*"\n\s*/, ''))) },
  { id: 'N23', name: '【⑭】ic_add 加回自带 tint -> 合法来源，必须 exit 0', expectPass: true,
    apply: () => edit(ICADD, (s) => s.replace('android:viewportHeight="24"',
      'android:viewportHeight="24"\n    android:tint="?attr/colorControlNormal"')) },
  { id: 'N24', name: '【⑭】新增未上色白图标 ic_map_pin（硬编码 id 版抓不到）', expect: ['却没有上色来源'],
    apply: () => edit(LAYOUT, (s) => s.replace('                <!-- 面板底边：把面板与地图切成两块（通栏，无 margin） -->',
      '                <ImageButton\n                    android:id="@+id/btnExtra"\n' +
      '                    android:src="@drawable/ic_map_pin"\n' +
      '                    android:contentDescription="@string/route_edit_back"\n' +
      '                    android:layout_width="40dp"\n' +
      '                    android:layout_height="40dp" />\n\n' +
      '                <!-- 面板底边：把面板与地图切成两块（通栏，无 margin） -->')) },
  { id: 'N25', name: '【⑭】MaterialButton app:icon 白图标无 app:iconTint', expect: ['却没有上色来源'],
    apply: () => edit(LAYOUT, (s) => s.replace('                <!-- 面板底边：把面板与地图切成两块（通栏，无 margin） -->',
      '                <com.google.android.material.button.MaterialButton\n' +
      '                    android:id="@+id/btnExtra"\n' +
      '                    app:icon="@drawable/ic_add"\n' +
      '                    android:layout_width="40dp"\n' +
      '                    android:layout_height="40dp" />\n\n' +
      '                <!-- 面板底边：把面板与地图切成两块（通栏，无 margin） -->')) },
  { id: 'N26', name: '【⑭】同上但补 app:iconTint -> 不得再报上色来源缺失', expectAbsent: ['却没有上色来源'],
    apply: () => edit(LAYOUT, (s) => s.replace('                <!-- 面板底边：把面板与地图切成两块（通栏，无 margin） -->',
      '                <com.google.android.material.button.MaterialButton\n' +
      '                    android:id="@+id/btnExtra"\n' +
      '                    app:icon="@drawable/ic_add"\n' +
      '                    app:iconTint="?attr/colorPrimary"\n' +
      '                    android:layout_width="40dp"\n' +
      '                    android:layout_height="40dp" />\n\n' +
      '                <!-- 面板底边：把面板与地图切成两块（通栏，无 margin） -->')) },
  // C 组：交叉复核（原 _qa_engprobe.js 的 N-ENG1 / N-ENG2）
  { id: 'N27', name: '【C/ENG1】新增 id + ic_map_pin 无 tint -> exit=1 且命中 ⑭', expect: ['却没有上色来源'],
    apply: () => edit(LAYOUT, (s) => s.replace('                <!-- 面板底边：把面板与地图切成两块（通栏，无 margin） -->',
      '<ImageButton\n                    android:id="@+id/btnNegProbe"\n' +
      '                    android:src="@drawable/ic_map_pin"\n' +
      '                    android:layout_width="40dp"\n' +
      '                    android:layout_height="40dp" />\n\n' +
      '                <!-- 面板底边：把面板与地图切成两块（通栏，无 margin） -->')) },
  { id: 'N28', name: '【C/ENG2】同一探针补 android:tint -> exit=0 且 ⑭ 不报', expectPass: true,
    apply: () => edit(LAYOUT, (s) => s.replace('                <!-- 面板底边：把面板与地图切成两块（通栏，无 margin） -->',
      '<ImageButton\n                    android:id="@+id/btnNegProbe"\n' +
      '                    android:src="@drawable/ic_map_pin"\n' +
      '                    android:tint="?attr/colorOnSurfaceVariant"\n' +
      '                    android:layout_width="40dp"\n' +
      '                    android:layout_height="40dp" />\n\n' +
      '                <!-- 面板底边：把面板与地图切成两块（通栏，无 margin） -->')) },
];

const results = [];
try {
  restore();
  const control = run();
  results.push({ id: 'CTRL', name: '控制组（不注入，必须 exit 0）', code: control.code, ok: control.code === 0, detail: control.out.trim() });

  for (const c of cases) {
    restore();
    c.apply();
    const r = run();
    let ok;
    if (c.expectPass) ok = r.code === 0;
    else if (c.expectAbsent) ok = r.code !== 0 && c.expectAbsent.every((k) => !r.out.includes(k));
    else ok = r.code !== 0 && c.expect.every((k) => r.out.includes(k));
    results.push({ id: c.id, name: c.name, code: r.code, ok, detail: r.out.trim() });
  }
  restore();

  let bad = 0;
  for (const r of results) {
    if (!r.ok) bad++;
    console.log(`[${r.ok ? 'PASS' : 'FAIL'}] ${r.id} exit=${r.code}  ${r.name}`);
    if (!r.ok) for (const l of r.detail.split('\n')) console.log('         ' + l);
  }
  console.log(`汇总：${results.length} 个用例（1 控制组 + ${cases.length} 注入），失败 ${bad} 个`);

  const drift = Object.keys(pristineSha).filter((f) => sha(f) !== pristineSha[f]);
  if (!drawablePristine && fs.existsSync(DRAWABLE)) drift.push(DRAWABLE);
  if (drift.length) {
    console.error('还原失败：以下文件未回到初始字节 —— ' + drift.join(', '));
    bad++;
  } else {
    console.log('还原完整性：3 份文件 + 1 份可选 drawable 均已回到初始指纹 ✅');
  }

  fs.mkdirSync(REPORT_DIR, { recursive: true });
  const stamp = new Date().toISOString().replace(/[:.]/g, '-');
  const report = path.join(REPORT_DIR, `negative-test-${stamp}.txt`);
  fs.writeFileSync(report,
    results.map((r) => `[${r.ok ? 'PASS' : 'FAIL'}] ${r.id} exit=${r.code}  ${r.name}`).join('\n') +
    `\n\n汇总：${results.length} 个用例，失败 ${bad} 个\n`, 'utf8');
  console.log(`报告：${path.relative(REPO, report)}`);

  process.exitCode = bad === 0 ? 0 : 1;
} finally {
  fs.rmSync(WORK, { recursive: true, force: true });
}
