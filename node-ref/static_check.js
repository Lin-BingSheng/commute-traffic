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

// 资源 XML（layout/*.xml、values/*.xml）里的 @string/ @color/ @style/ @drawable/ @mipmap/ 引用
// 也必须存在 —— 这类缺失是 aapt 编译错误，而上面两个 checkRefs 只扫 .kt，扫不到这里。
// 例外：Material Components 的 style 定义在 AAR 里（com.google.android.material:material），
// 本仓库的 values/*.xml 里查不到它们，但 aapt 能解析。只放行这些库前缀，其余仍要求本地存在。
const LIB_STYLE_PREFIXES = [
  'Widget.Material3.',
  'Widget.MaterialComponents.',
  'Widget.AppCompat.',
  'TextAppearance.Material3.',
  'TextAppearance.MaterialComponents.',
  'ThemeOverlay.Material3.',
];
function isLibraryStyle(name) {
  return LIB_STYLE_PREFIXES.some((p) => name.startsWith(p));
}
{
  const styleNames = new Set();
  for (const f of xmls) {
    const src = fs.readFileSync(f, 'utf8');
    for (const m of src.matchAll(/<style\s+name="([^"]+)"/g)) styleNames.add(m[1]);
  }
  const drawNames = new Set(walk(path.join(RES, 'drawable'), [], '.xml').map((p) => path.basename(p, '.xml')));
  const mipmapNames = new Set();
  for (const dir of fs.readdirSync(RES).filter((d) => d.startsWith('mipmap'))) {
    for (const f of walk(path.join(RES, dir), [], '.xml')) mipmapNames.add(path.basename(f, '.xml'));
  }
  const refKinds = [
    ['string', (n) => stringNames.has(n)],
    ['color', (n) => colorNames.has(n)],
    ['style', (n) => styleNames.has(n) || isLibraryStyle(n)],
    ['drawable', (n) => drawNames.has(n)],
    ['mipmap', (n) => mipmapNames.has(n)],
    ['layout', (n) => layoutNames.has(n)],
  ];
  for (const f of xmls) {
    const src = fs.readFileSync(f, 'utf8');
    const rel = path.relative(ROOT, f).replace(/\\/g, '/');
    for (const [kind, has] of refKinds) {
      const re = new RegExp('@' + kind + '/([A-Za-z0-9_.]+)', 'g');
      for (const m of src.matchAll(re)) {
        if (m[1].startsWith('android:')) continue;
        if (!has(m[1])) problems.push(`${rel}: 引用不存在的 @${kind}/${m[1]}`);
      }
    }
    // layout 里 android:text 直接用中文字面量（未抽到 strings.xml）也应提示
    for (const m of src.matchAll(/android:(?:text|hint|contentDescription)="([^"@?]*[\u4e00-\u9fa5][^"]*)"/g)) {
      problems.push(`${rel}: 中文文案未抽到 strings.xml -> ${JSON.stringify(m[1])}`);
    }
  }
}

// viewBinding：activityMain → activity_main.xml；binding.X 必须是该布局里的 @+id/X
// 注意排除 `this::binding.isInitialized`（lateinit 判空，不是视图属性）与 `binding.root`。
const bindingMap = {
  'MainActivity.kt': 'activity_main',
  'RouteEditActivity.kt': 'activity_route_edit',
  'RoutePlanActivity.kt': 'activity_route_plan',
  'RouteDetailActivity.kt': 'activity_route_detail',
  'ItemRouteBinding_inline': null,
};
const NOT_VIEW_PROPS = new Set(['root', 'isInitialized']);
for (const [cls, layout] of Object.entries(bindingMap)) {
  if (!layout) continue;
  const f = ktFiles.find((p) => path.basename(p) === cls);
  if (!f) { problems.push(`未找到 ${cls}`); continue; }
  const src = fs.readFileSync(f, 'utf8');
  const lay = fs.readFileSync(path.join(RES, `layout/${layout}.xml`), 'utf8');
  const ids = new Set([...lay.matchAll(/@\+id\/([A-Za-z0-9_]+)/g)].map((m) => m[1]));
  for (const m of src.matchAll(/(?<!data)binding\.([a-zA-Z][A-Za-z0-9_]*)/g)) {
    if (NOT_VIEW_PROPS.has(m[1])) continue;
    if (!ids.has(m[1])) problems.push(`${cls}: binding.${m[1]} 在 ${layout}.xml 中不存在`);
  }
}

// findViewById / inflate 用的条目布局：必须逐个布局校验 id（binding 检查覆盖不到这里，
// 且 allIds 是全局集合 —— 同一个 id 名出现在别的布局里会掩盖"用错布局"的问题）
const layoutIdGuards = {
  'item_poi.xml': ['tvPoiName', 'tvPoiSub'],
  // 行程单行：地名 / 输入框 / 候选列表 / 序号 / 地图选点 / 删除 / 拖动把手
  'item_route_point.xml': [
    'tvPointIndex', 'tvPointName', 'etPointName', 'tvPointStatus', 'llPointResults',
    'btnPointMap', 'btnPointRemove', 'ivDragHandle',
  ],
};
for (const [layName, wantIds] of Object.entries(layoutIdGuards)) {
  const p = path.join(RES, `layout/${layName}`);
  if (!fs.existsSync(p)) { problems.push(`缺少布局 layout/${layName}`); continue; }
  const src = fs.readFileSync(p, 'utf8');
  for (const id of wantIds) {
    if (!src.includes(`@+id/${id}`)) problems.push(`${layName} 缺少 @+id/${id}`);
  }
}

// 地图式编辑页 / 行程单编辑页的结构守卫：
// 这一批把「表单式」RouteEditActivity 重写成地图页，地址录入链路整体迁到 RoutePlanActivity。
// 下面两组 id 缺任何一个，都说明页面被退回成了「没有地图 / 没有行程单」的旧形态。
{
  const edit = fs.readFileSync(path.join(RES, 'layout/activity_route_edit.xml'), 'utf8');
  for (const id of ['mapContainer', 'tvMapNotice', 'rowOrigin', 'rowWaypoints', 'rowDest',
    'tvOriginRow', 'tvWaypointsRow', 'tvDestRow', 'btnSwap', 'btnAddWaypoint',
    'tvRouteSummary', 'etName', 'btnSave']) {
    if (!edit.includes(`@+id/${id}`)) problems.push(`activity_route_edit.xml 缺少 @+id/${id}（地图式编辑页结构被退回？）`);
  }
  // 地图必须是「代码创建」而不是 XML 里直接写 MapView（未同意隐私前不能构造 SDK 对象）
  if (/<com\.amap\.api\.maps\.MapView/.test(edit)) {
    problems.push('activity_route_edit.xml: 不得直接写 MapView（未同意隐私 / 未配 Key 时会黑屏或崩溃，应由代码创建）');
  }

  const plan = fs.readFileSync(path.join(RES, 'layout/activity_route_plan.xml'), 'utf8');
  for (const id of ['rvPoints', 'btnBack', 'btnDone', 'btnAddWaypoint', 'tvAddHint',
    'btnMyLocation', 'suggestRoot', 'llSuggestions']) {
    if (!plan.includes(`@+id/${id}`)) problems.push(`activity_route_plan.xml 缺少 @+id/${id}（行程单结构被退回？）`);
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
const CONTEXT_FIRST = /^\s*(this|context|ctx|applicationContext)\b/;
for (const f of ktFiles) {
  const src = fs.readFileSync(f, 'utf8');
  const rel = path.relative(ROOT, f).replace(/\\/g, '/');
  for (const m of src.matchAll(/AmapClient\.(evaluate|driving)\(([^)]*)\)/g)) {
    const args = m[2];
    if (m[1] === 'evaluate' && !CONTEXT_FIRST.test(args)) {
      problems.push(`${rel}: AmapClient.evaluate 首参应为 Context，实际 ${JSON.stringify(args.trim())}`);
    }
  }
  for (const m of src.matchAll(/AmapClient\.geocode\(([^)]*)\)/g)) {
    const args = m[1];
    if (!CONTEXT_FIRST.test(args)) {
      problems.push(`${rel}: AmapClient.geocode 首参应为 Context，实际 ${JSON.stringify(args.trim())}`);
    }
  }
  // POI / 逆地理 / 静态地图：UI 层只能调「带 Context」的重载，禁止让 UI 直接持有 Key
  for (const name of ['searchPoi', 'reverseGeocode', 'staticMap']) {
    const re = new RegExp(`AmapClient\\.${name}\\(([^)]*)\\)`, 'g');
    for (const m of src.matchAll(re)) {
      if (!CONTEXT_FIRST.test(m[1])) {
        problems.push(`${rel}: AmapClient.${name} 首参应为 Context（UI 层不应直接传 Key），实际 ${JSON.stringify(m[1].trim())}`);
      }
    }
  }
}

// 地址录入不得再走 geocode：地图页 / 行程单页里出现 AmapClient.geocode( 即回归
// （v3/geocode/geo 会把口语化地址解析到外省市且返回 status=1，必须用 searchPoi + 用户选定）
for (const cls of ['RouteEditActivity.kt', 'RoutePlanActivity.kt']) {
  const f = ktFiles.find((p) => path.basename(p) === cls);
  if (!f) {
    problems.push(`未找到 ${cls}`);
    continue;
  }
  const src = fs.readFileSync(f, 'utf8');
  if (/AmapClient\.geocode\s*\(/.test(src)) {
    problems.push(`${cls}: 地址录入又用了 AmapClient.geocode —— v3/geocode/geo 会把口语化地址解析到外省市且返回 status=1，必须用 searchPoi`);
  }
}

// 行程单页是地址录入的唯一入口（地图页只负责展示与保存）
{
  const f = ktFiles.find((p) => path.basename(p) === 'RoutePlanActivity.kt');
  if (f) {
    const src = fs.readFileSync(f, 'utf8');
    if (!/AmapClient\.searchPoi\s*\(/.test(src)) {
      problems.push('RoutePlanActivity.kt: 未见 AmapClient.searchPoi 调用（行内地点搜索应走 POI 搜索）');
    }
  }
}

// 保存路径不得再发网络请求：save() / finishWithResult() 内出现 Thread 说明旧逻辑被恢复
{
  const f = ktFiles.find((p) => path.basename(p) === 'RouteEditActivity.kt');
  if (f) {
    const src = fs.readFileSync(f, 'utf8');
    const saveIdx = src.indexOf('private fun save()');
    if (saveIdx < 0) problems.push('RouteEditActivity.kt: 未找到 save()');
    else {
      const saveBody = src.slice(saveIdx, src.indexOf('\n    private fun toast', saveIdx) > 0
        ? src.indexOf('\n    private fun toast', saveIdx)
        : src.length);
      if (/Thread\s*\{/.test(saveBody)) {
        problems.push('RouteEditActivity.kt: save() 里出现了后台线程（保存不应发网络请求，坐标应来自下拉选定）');
      }
    }
  }
}
{
  const f = ktFiles.find((p) => path.basename(p) === 'RoutePlanActivity.kt');
  if (f) {
    const src = fs.readFileSync(f, 'utf8');
    const idx = src.indexOf('private fun finishWithResult()');
    if (idx < 0) problems.push('RoutePlanActivity.kt: 未找到 finishWithResult()');
    else {
      const end = src.indexOf('\n    private fun cancelAndFinish', idx);
      const body = src.slice(idx, end > 0 ? end : src.length);
      if (/Thread\s*\{/.test(body)) {
        problems.push('RoutePlanActivity.kt: finishWithResult() 里出现了后台线程（完成只做校验与回传）');
      }
    }
  }
}
  // 测试文件不得引用真 Key / 发真实请求
  const poiTest = testKt.find((p) => path.basename(p) === 'AmapClientPoiTest.kt');
  if (!poiTest) problems.push('未找到 AmapClientPoiTest.kt');
  else {
    const src = fs.readFileSync(poiTest, 'utf8');
    for (const m of src.matchAll(/(?<![\w.])key\s*=\s*"([^"]{12,})"/g)) {
      problems.push(`AmapClientPoiTest.kt: 疑似硬编码长 Key -> ${m[1].slice(0, 4)}…（测试不得含真 Key）`);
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

// 高德 SDK 相机与 Mercator 偏移形状守卫：本机没有 Android SDK / Gradle，编译不了，
// 这几个调用的形状只能靠文本锁住，被误改时好及时报错。
// 最终版不再依赖 MapView 首帧的投影矩阵：先用四参 newLatLngBounds 按可见区定缩放，
// 再用纯数学 Web Mercator 正反算把相机中心向北偏移 d 像素；相机操作统一 post 延后一帧。
// 2026-11-10 真机实证（f2e6abd/ac4f953）：MapView 刚创建时 moveCamera 会静默失败、相机停在 SDK
// 默认位置（北京 zoom 10），post 一帧不够 —— 相机更新必须等 setOnMapLoadedListener 回调，
// 未就绪时把整段相机操作存进 pendingCamera，回调触发时执行最新那份。
// 同日第二次实证（ac4f953 冷热启动）：四参 newLatLngBounds(bounds,w,h,pad) 在 10.0.600 真机上
// 就绪后也不生效（zoom 恒为默认整数 10.00、中心恒在北京），而 newLatLngZoom 生效 ——
// 缩放改为自己按 Web Mercator 反推 world = min(可见宽·360/经度跨度, 可见高/y跨度)，全部走 newLatLngZoom。
// 下面「必须存在」逐条锁住新算法，「必须不存在」逐条禁止旧投影反算与无效/废弃写法。
{
  const f = ktFiles.find((p) => path.basename(p) === 'RouteEditActivity.kt');
  if (!f) problems.push('未找到 RouteEditActivity.kt');
  else {
    const src = fs.readFileSync(f, 'utf8');
    const countOf = (s) => src.split(s).length - 1;

    // 必须存在：新算法的关键形状，缺一条都说明被回退或漏改
    for (const shape of [
      'newLatLngZoom(center, zoomNeeded)',
      'worldNeeded',
      '- 0.15f',
      'getCameraPosition()',
      'Math.sinh',
      'Math.log(Math.tan',
      'coerceIn(-85.0, 85.0)',
      'visibleW <= 0 || visibleH <= 0',
      'resources.displayMetrics.density',
      'setOnMapLoadedListener',
      'pendingCamera',
      'mapLoaded',
    ]) {
      if (!src.includes(shape)) problems.push(`RouteEditActivity.kt: 缺少高德 SDK 相机/Mercator 形状 ${shape}`);
    }
    // 出现次数下限：shiftedNorth 1 处定义 + 2 处调用；多点 / 单点各有一处 post 与销毁守卫
    for (const [shape, min] of [
      ['shiftedNorth(', 3],
      ['mercatorYn(', 4],
      ['binding.mapContainer.post {', 2],
      ['if (destroyed) return@post', 2],
    ]) {
      const n = countOf(shape);
      if (n < min) problems.push(`RouteEditActivity.kt: ${shape} 出现 ${n} 次，应至少 ${min} 次`);
    }

    // 量纲修正必须真的落在 shiftedNorth 函数体内：全文搜 resources.displayMetrics.density
    // 会被 dp() / circleIcon() 里的既有用法掩盖（51af01b 就有这两处），那样守卫会空过。
    // 这里按大括号配平切出函数体再判一次，才锁得住「world 乘 density」这条修正。
    const defIdx = src.indexOf('private fun shiftedNorth(');
    if (defIdx < 0) {
      problems.push('RouteEditActivity.kt: 未找到 shiftedNorth 定义');
    } else {
      const open = src.indexOf('{', defIdx);
      let depth = 0, end = open;
      for (let i = open; i < src.length; i++) {
        if (src[i] === '{') depth++;
        else if (src[i] === '}' && --depth === 0) { end = i; break; }
      }
      const fnBody = src.slice(open, end + 1);
      if (!fnBody.includes('resources.displayMetrics.density')) {
        problems.push('RouteEditActivity.kt: shiftedNorth 内缺少 resources.displayMetrics.density 量纲修正（d 是设备像素，world 必须乘 density）');
      }
    }

    // 必须不存在：旧投影反算 / 废弃写法，出现即回归
    // 注意不要用裸子串 'Point(' —— 会命中模型构造 RoutePoint("", "")
    // bounds.center / getCenter( 的依据：本机 .tmp/3dmap.jar 解出的
    // com/amap/api/maps/model/LatLngBounds.class 常量池里只有 northeast / southwest / latitude 等符号，
    // 高德 10.0.600 并没有 getCenter()，Kotlin 的 Java-getter 属性语法 .center 也就无从映射
    // （CI 42743829114 在 compileDebugKotlin 报过 Unresolved reference: center）。
    // 这一对专门防止再按「Java / Google Maps 惯例猜 SDK API」造成同类回归。
    for (const shape of [
      'fromScreenLocation',
      'android.graphics.Point',
      'Point(cx,',
      'anchorY',
      'newLatLngBoundsRect',
      'extraNorth',
      'FALLBACK_TOP_RATIO',
      'bounds.center',
      'getCenter(',
      'DEFAULT_CENTER',
      // 带调用括号才能匹配：KDoc/行内注释里「newLatLngBounds 四参不生效」的说明不带括号，不应误伤
      'newLatLngBounds(',
    ]) {
      if (src.includes(shape)) problems.push(`RouteEditActivity.kt: 出现已废弃 / 不存在的高德 SDK 写法 ${shape}`);
    }
    // 英文 projection 字样（大小写不敏感）：KDoc 里是中文「投影矩阵」，不会误伤；
    // 命中说明又引入了 SDK 投影对象（fromScreenLocation 的宿主）
    if (/projection/i.test(src)) {
      problems.push('RouteEditActivity.kt: 出现 projection 字样（旧投影反算写法回归？）');
    }
  }
}

console.log(`扫描：${ktFiles.length} 个主源 .kt，${testKt.length} 个测试 .kt，${layouts.length} 个 layout`);
if (problems.length === 0) console.log('✅ 静态自检通过：R.* / binding.* / AmapClient 调用签名 / 高德 SDK 相机与 Mercator 偏移形状 / 日志脱敏 全部无问题');
else {
  console.error(`❌ 发现 ${problems.length} 个问题：`);
  problems.forEach((p) => console.error('  - ' + p));
  process.exitCode = 1;
}
