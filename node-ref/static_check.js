'use strict';
/**
 * static_check.js —— 本机无 Android SDK / Gradle 时的「编译期符号」静态自检
 * ---------------------------------------------------------------------------
 * 本机 JDK 只有 8、没有 gradlew/SDK，跑不了 testDebugUnitTest。为弥补这个盲区，
 * 用纯文本扫描代替编译器，检查那些**只有编译器才会报错**的问题：
 *   1. R.string.* / R.color.* / R.layout.* / R.id.* / R.drawable.* 引用是否都真实存在
 *      （含布局 XML 里的 @string/*）
 *   2. viewBinding 属性（binding.tvKeyStatus 等）是否在对应布局里有同名 @+id/
 *   3. AmapClient.evaluate / geocode 的调用点是否都传了 Context（防止漏改签名）
 *   4. Log.* 里是否可能打印出 Key 或含 Key 的 URL（密钥脱敏）
 * 运行：node node-ref/static_check.js     （退出码 0 = 通过）
 */
const fs = require('fs');
const path = require('path');

const ROOT = process.argv[2] || path.join(__dirname, '..');
const SRC = path.join(ROOT, 'app/src/main/java');
const RES = path.join(ROOT, 'app/src/main/res');

function walk(dir, acc, ext) {
  for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
    const f = path.join(dir, e.name);
    if (e.isDirectory()) walk(f, acc, ext);
    else if (e.name.endsWith(ext)) acc.push(f);
  }
  return acc;
}

const ktFiles = walk(SRC, [], '.kt');
const testKt = walk(path.join(ROOT, 'app/src/test/java'), [], '.kt');
const layouts = walk(path.join(RES, 'layout'), [], '.xml');
const xmls = walk(RES, [], '.xml');

const stringsXml = fs.readFileSync(path.join(RES, 'values/strings.xml'), 'utf8');
const stringNames = new Set([...stringsXml.matchAll(/<string name="([^"]+)"/g)].map((m) => m[1]));
const colorNames = new Set(
  [...fs.readFileSync(path.join(RES, 'values/colors.xml'), 'utf8').matchAll(/<color name="([^"]+)"/g)].map((m) => m[1])
);
const layoutNames = new Set(layouts.map((f) => path.basename(f, '.xml')));
const allIds = new Set();
for (const f of xmls) {
  for (const m of fs.readFileSync(f, 'utf8').matchAll(/@\+id\/([A-Za-z0-9_]+)/g)) allIds.add(m[1]);
}

let problems = [];

function checkRefs(files, label) {
  for (const f of files) {
    const src = fs.readFileSync(f, 'utf8');
    const rel = path.relative(ROOT, f).replace(/\\/g, '/');
    for (const m of src.matchAll(/R\.string\.([A-Za-z0-9_]+)/g)) {
      if (!stringNames.has(m[1])) problems.push(`${rel}: 引用不存在的 R.string.${m[1]}`);
    }
    for (const m of src.matchAll(/R\.color\.([A-Za-z0-9_]+)/g)) {
      if (!colorNames.has(m[1])) problems.push(`${rel}: 引用不存在的 R.color.${m[1]}`);
    }
    for (const m of src.matchAll(/R\.layout\.([A-Za-z0-9_]+)/g)) {
      if (!layoutNames.has(m[1])) problems.push(`${rel}: 引用不存在的 R.layout.${m[1]}`);
    }
    for (const m of src.matchAll(/R\.id\.([A-Za-z0-9_]+)/g)) {
      if (!allIds.has(m[1])) problems.push(`${rel}: 引用不存在的 R.id.${m[1]}`);
    }
    for (const m of src.matchAll(/@string\/([A-Za-z0-9_]+)/g)) {
      if (!stringNames.has(m[1])) problems.push(`${rel}: 引用不存在的 @string/${m[1]}`);
    }
    if (label === 'main') {
      const draw = new Set(walk(path.join(RES, 'drawable'), [], '.xml').map((p) => path.basename(p, '.xml')));
      for (const m of src.matchAll(/R\.drawable\.([A-Za-z0-9_]+)/g)) {
        if (!draw.has(m[1])) problems.push(`${rel}: 引用不存在的 R.drawable.${m[1]}`);
      }
    }
  }
}
checkRefs(ktFiles, 'main');
checkRefs(testKt, 'test');

// viewBinding：activityMain → activity_main.xml；binding.X 必须是该布局里的 @+id/X
const bindingMap = {
  'MainActivity.kt': 'activity_main',
  'RouteEditActivity.kt': 'activity_route_edit',
  'RouteDetailActivity.kt': 'activity_route_detail',
  'ItemRouteBinding_inline': null,
};
for (const [cls, layout] of Object.entries(bindingMap)) {
  if (!layout) continue;
  const f = ktFiles.find((p) => path.basename(p) === cls);
  if (!f) { problems.push(`未找到 ${cls}`); continue; }
  const src = fs.readFileSync(f, 'utf8');
  const lay = fs.readFileSync(path.join(RES, `layout/${layout}.xml`), 'utf8');
  const ids = new Set([...lay.matchAll(/@\+id\/([A-Za-z0-9_]+)/g)].map((m) => m[1]));
  for (const m of src.matchAll(/(?<!data)binding\.([a-zA-Z][A-Za-z0-9_]*)/g)) {
    if (m[1] === 'root') continue;
    if (!ids.has(m[1])) problems.push(`${cls}: binding.${m[1]} 在 ${layout}.xml 中不存在`);
  }
}
// dialog_amap_key.xml 的 findViewById(R.id.*) 已由 allIds 覆盖；再确认 key 两个控件存在
{
  const main = fs.readFileSync(path.join(SRC, 'com/example/commutetraffic/MainActivity.kt'), 'utf8');
  const dlg = fs.readFileSync(path.join(RES, 'layout/dialog_amap_key.xml'), 'utf8');
  for (const id of ['tvCurrentKey', 'etKey']) {
    if (!dlg.includes(`@+id/${id}`)) problems.push(`dialog_amap_key.xml 缺少 @+id/${id}`);
    if (!main.includes(`R.id.${id}`)) problems.push(`MainActivity 未使用 R.id.${id}`);
  }
}

// AmapClient 调用方必须带 Context（新签名）
for (const f of ktFiles) {
  const src = fs.readFileSync(f, 'utf8');
  const rel = path.relative(ROOT, f).replace(/\\/g, '/');
  for (const m of src.matchAll(/AmapClient\.(evaluate|driving)\(([^)]*)\)/g)) {
    const args = m[2];
    if (m[1] === 'evaluate' && !/^\s*(this|context|ctx|applicationContext)\b/.test(args)) {
      problems.push(`${rel}: AmapClient.evaluate 首参应为 Context，实际 ${JSON.stringify(args.trim())}`);
    }
  }
  for (const m of src.matchAll(/AmapClient\.geocode\(([^)]*)\)/g)) {
    const args = m[1];
    if (!/^\s*(this|context|ctx|applicationContext)\b/.test(args)) {
      problems.push(`${rel}: AmapClient.geocode 首参应为 Context，实际 ${JSON.stringify(args.trim())}`);
    }
  }
}

// 日志不得打出 Key / 含 Key 的 URL
for (const f of ktFiles) {
  const src = fs.readFileSync(f, 'utf8');
  const rel = path.relative(ROOT, f).replace(/\\/g, '/');
  src.split('\n').forEach((ln, i) => {
    if (/Log\.[webd]\(/.test(ln) && /(\$key\b|\$urlStr\b|\$\{url\})/.test(ln)) {
      problems.push(`${rel}:${i + 1}: 日志可能含 Key/URL -> ${ln.trim()}`);
    }
  });
}

console.log(`扫描：${ktFiles.length} 个主源 .kt，${testKt.length} 个测试 .kt，${layouts.length} 个 layout`);
if (problems.length === 0) console.log('✅ 静态自检通过：R.* / binding.* / AmapClient 调用签名 / 日志脱敏 全部无问题');
else {
  console.error(`❌ 发现 ${problems.length} 个问题：`);
  problems.forEach((p) => console.error('  - ' + p));
  process.exitCode = 1;
}
