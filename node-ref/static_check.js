'use strict';
/**
 * static_check.js —— 本机无 Android SDK / Gradle 时的「编译期符号」静态自检
 * ---------------------------------------------------------------------------
 * 本机 JDK 只有 8、没有 gradlew/SDK，跑不了 testDebugUnitTest。为弥补这个盲区，
 * 用纯文本扫描代替编译器，检查那些**只有编译器才会报错**的问题：
 *   1. R.string.* / R.color.* / R.layout.* / R.id.* / R.drawable.* 引用是否都真实存在
 *      （含布局 XML 里的 @string/*）
 *   2. viewBinding 属性（binding.addWork 等）是否在对应布局里有同名 @+id/
 *   3. AmapClient.evaluate / geocode 的调用点是否都传了 Context（防止漏改签名）
 *   4. Log.* 里是否可能打印出 Key 或含 Key 的 URL（密钥脱敏）
 *   5. 线路编辑页「通栏顶部面板 + 地图标记」的结构与绘制公式（防止退回浮卡 / 大灰点）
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
// 两个填 Key 弹窗：输入框 + 「如何申请 Key」文字入口必须存在且接线。
// 状态行（当前 Key）只允许在设置页摘要出现一次，弹窗内不得重复。
{
  const dlgFile = ktFiles.find((p) => path.basename(p) === 'SettingsDialogs.kt');
  const main = dlgFile ? fs.readFileSync(dlgFile, 'utf8') : '';
  const pairs = [
    ['dialog_amap_key.xml', 'etKey'],
    ['dialog_map_key.xml', 'etMapKey'],
    ['dialog_amap_key.xml', 'tvAmapKeyGuide'],
    ['dialog_map_key.xml', 'tvMapKeyGuide'],
  ];
  for (const [lay, id] of pairs) {
    const src = fs.readFileSync(path.join(RES, 'layout', lay), 'utf8');
    if (!src.includes(`@+id/${id}`)) problems.push(`${lay} 缺少 @+id/${id}`);
    if (!main.includes(`R.id.${id}`)) problems.push(`SettingsDialogs 未接线 R.id.${id}（点了没反应）`);
  }
  for (const [lay, src] of [
    ['dialog_amap_key.xml', fs.readFileSync(path.join(RES, 'layout/dialog_amap_key.xml'), 'utf8')],
    ['dialog_map_key.xml', fs.readFileSync(path.join(RES, 'layout/dialog_map_key.xml'), 'utf8')],
  ]) {
    if (/@\+id\/(tvCurrentKey|tvMapKeyCurrent)/.test(src)) {
      problems.push(`${lay}: 状态行只允许在设置页摘要出现一次，弹窗内不得重复`);
    }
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
  // POI / 逆地理：UI 层只能调「带 Context」的重载，禁止让 UI 直接持有 Key
  for (const name of ['searchPoi', 'reverseGeocode']) {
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

// 高德 SDK 相机调用形状守卫：本机没有 Android SDK / Gradle，编译不了，
// 这几个调用的形状只能靠文本锁住，被误改时好及时报错。
//
// 2026-11-10 多轮真机实证得到的最终方案（SDK 原生优先）：
// 1. 遮挡问题用布局解决：给 mapContainer 设 topMargin = 浮层卡片实测高度，地图控件边界就是可见区边界；
// 2. 相机用官方两参 newLatLngBounds(bounds, padding) 让 SDK 自己算缩放与居中，
//    不再自写 Web Mercator 缩放/纬度偏移（那套在 10.0.600 上既多余又易错，已删净）；
// 3. 未就绪时先存 pendingAction，onMapLoaded 后执行最新一份；
// 4. 引擎未真正就绪时动画会被取消，靠 animateCamera 的 onCancel 有限重试。
//
// 「必须存在」锁住 SDK 原生调用路径；「必须不存在」同时禁止旧投影反算、不存在的 API、
// 以及已删除的自写数学回潮（用户明确要求：优先用 SDK 能力，不要自己重写）。
{
  const f = ktFiles.find((p) => path.basename(p) === 'RouteEditActivity.kt');
  if (!f) problems.push('未找到 RouteEditActivity.kt');
  else {
    const src = fs.readFileSync(f, 'utf8');

    // 必须存在：SDK 原生相机路径 + 布局避让 + 就绪门控
    for (const shape of [
      'newLatLngBounds(bounds, pad)',
      'animateCamera(',
      'AMap.CancelableCallback',
      'override fun onCancel()',
      'runWhenMapReady',
      'pendingAction',
      'topMargin = cardH',
      'setOnMapLoadedListener',
    ]) {
      if (!src.includes(shape)) problems.push(`RouteEditActivity.kt: 缺少 SDK 原生相机路径 ${shape}`);
    }

    // applyFit 函数体内必须真的走两参 newLatLngBounds + animateCamera：
    // 防止函数壳子还在、内部被换回 moveCamera 或四参版而空过。
    const fitIdx = src.indexOf('private fun applyFit(');
    if (fitIdx < 0) {
      problems.push('RouteEditActivity.kt: 未找到 applyFit 定义');
    } else {
      const open = src.indexOf('{', fitIdx);
      let depth = 0, end = open;
      for (let i = open; i < src.length; i++) {
        if (src[i] === '{') depth++;
        else if (src[i] === '}' && --depth === 0) { end = i; break; }
      }
      const fnBody = src.slice(open, end + 1);
      for (const inner of ['animateCamera(', 'newLatLngBounds(bounds, pad)']) {
        if (!fnBody.includes(inner)) problems.push(`RouteEditActivity.kt: applyFit 内缺少 ${inner}`);
      }
    }

    // 必须不存在：旧投影反算 / 不存在的 API / 已删的自写数学，出现即回归
    // 注意不要用裸子串 'Point(' —— 会命中模型构造 RoutePoint("", "")
    // bounds.center/getCenter( 依据：.tmp/3dmap.jar 的 LatLngBounds.class 常量池只有
    // northeast/southwest/latitude，没有 getCenter()（CI 42743829114 报过 Unresolved reference: center）。
    // 四参 newLatLngBounds(bounds, visibleW, ...) 收窄到带 visibleW 的特征串，
    // 这样注释里提「四参版不生效」的说明文字不会误伤。
    for (const shape of [
      'fromScreenLocation',
      'android.graphics.Point',
      'Point(cx,',
      'anchorY',
      'newLatLngBoundsRect',
      'newLatLngBounds(bounds, visibleW',
      'bounds.center',
      'getCenter(',
      'DEFAULT_CENTER',
      'shiftedNorth',
      'mercatorYn',
      'worldNeeded',
      'zoomNeeded',
      'spanYn',
      'overlappedTopPx',
      'overlappedBottomPx',
      'SIDE_GUTTER_DP',
    ]) {
      if (src.includes(shape)) problems.push(`RouteEditActivity.kt: 出现已废弃/不存在/自写数学的写法 ${shape}`);
    }
    // 英文 projection 字样（大小写不敏感）：命中说明又引入了 SDK 投影对象
    if (/projection/i.test(src)) {
      problems.push('RouteEditActivity.kt: 出现 projection 字样（旧投影反算写法回归？）');
    }
  }
}

// ===========================================================================
// 顶部面板 + 地图标记守卫
// ===========================================================================
// 依据（用户原话）：路线编辑页的行程单是「白底圆角卡片飘在 colorSurface 上，左右留白，
// 卡片下方另起一行再飘两个按钮」，观感像一张贴纸贴在色块上，整块约 214dp 把地图压掉大半屏；
// 途经点的深灰圆点是 40dp、比 18dp 的起点/终点大一圈，和起终点不像同一套标记。
//
// 于是页面改成三段式（高德地图那种「头部面板 / 地图 / 底部面板」），标记统一成
// 「实心圆 + 白描边」，途经点只比起终点略大一点、圆内放白色序号。
//
// 这一批约束有个共同特点：**全都能编译、能跑起来**，编译器与 lint 一个字都不会报，
// 错的表现只是「又变回贴纸卡片」「又变成大灰点」。所以只能靠文本锁。
// 改布局/改绘制的同学：请连同这里的守卫一起改，不要删守卫让它变绿 ——
// 守卫变绿应该是「样式真的对了」，不是「守卫不拦了」。
//
// XML 定位用「标签深度扫描」而不是正则硬匹配整段：属性顺序调整、多一个换行、注释挪位置
// 都不应该误报，只有真正换了控件/换了属性才拦。

/**
 * 去掉 Kotlin 源码里的注释，只留代码。
 *
 * 为什么必须有这一步：本文件多处注释**故意写了被禁写法的名字**（例如
 * 「必须用持续监听而不是一次性的 doOnLayout」「跟随 scaledDensity 会把数字放大」），
 * 用裸子串 / 整文件正则在原文上判「不得出现 X」，会立刻被这类说明文字假阳；
 * 反过来，判「必须出现 X」时注释也可能把真缺失掩成假通过。
 * 所以「代码形状」类断言一律在去注释后的文本上做。
 *
 * 只处理行注释与块注释。已知边界（工程师核对过）：
 *   · URL 字面量安全 —— `https://restapi.amap.com` 里 `//` 前是冒号没有空白，
 *     不会被第 3 条规则当行注释切掉；
 *   · 只有两种极端写法会被误伤：「字符串里出现『空格 + //』」和「字符串里出现 /*」。
 *     真要拿含 URL / 查询串的文件（如 AmapClient.kt）做代码形状断言，
 *     请改用 fnBody() 切函数体后判，别依赖这里的全局替换。
 */
function stripKotlinComments(s) {
  return s
    .replace(/\/\*[\s\S]*?\*\//g, ' ')
    .replace(/^\s*\/\/.*$/gm, '')
    .replace(/\s\/\/[^\n]*/g, '');
}

/**
 * 取某个 `@+id/xxx` 所在控件的**开标签本身**（`<ImageView ... >`），不含任何子元素。
 * 属性级检查（layout_width / margin / padding / elevation）必须只看开标签，
 * 否则子控件的 margin 会被误当成父容器的 margin —— 那是最典型的守卫误报来源。
 */
function elementTag(src, id) {
  const m = new RegExp('@\\+id/' + id + '"').exec(src);
  if (!m) return null;
  const tagStart = src.lastIndexOf('<', m.index);
  if (tagStart < 0) return null;
  let quote = '';
  for (let i = tagStart; i < src.length; i++) {
    const c = src[i];
    if (quote) {
      if (c === quote) quote = '';
    } else if (c === '"' || c === "'") {
      quote = c;
    } else if (c === '>') {
      return src.slice(tagStart, i + 1);
    }
  }
  return null;
}

/**
 * 取某个 `@+id/xxx` 所在控件的完整 XML 片段（含该控件自己的闭合标签）。
 * @returns 片段字符串；找不到返回 null。
 */
function elementBlock(src, id) {
  const m = new RegExp('@\\+id/' + id + '"').exec(src);
  if (!m) return null;
  const tagStart = src.lastIndexOf('<', m.index);
  if (tagStart < 0) return null;
  const tagRe = /<\/?([A-Za-z0-9_.]+)([^>]*?)(\/?)>/g;
  tagRe.lastIndex = tagStart;
  let depth = 0;
  let first = true;
  let tok;
  while ((tok = tagRe.exec(src))) {
    const isClose = src[tok.index + 1] === '/';
    const isSelfClose = tok[3] === '/';
    if (isClose) {
      if (--depth === 0) return src.slice(tagStart, tok.index + tok[0].length);
    } else if (isSelfClose) {
      // 自闭合控件（<View />、<TextView />）本身就是完整片段
      if (first && depth === 0) return tok[0];
    } else {
      depth++;
    }
    first = false;
  }
  return null;
}

/**
 * 取某个函数（用签名前缀定位）花括号体的完整文本，用于检查函数内部是否真的做了某事。
 * 与上面 applyFit 的检查同一套思路：防止「函数壳子还在、内部被掏空」。
 */
function fnBody(src, signature) {
  const i = src.indexOf(signature);
  if (i < 0) return null;
  const open = src.indexOf('{', i);
  if (open < 0) return null;
  let depth = 0;
  for (let j = open; j < src.length; j++) {
    if (src[j] === '{') depth++;
    else if (src[j] === '}' && --depth === 0) return src.slice(open, j + 1);
  }
  return null;
}

/**
 * 取一对括号**内部**的文本：从 src 的 openIdx（该位置必须是左括号）向后扫，
 * 跳过字符串字面量内部的括号与嵌套的 () / [] / {}，配对到对应的右括号为止。
 *
 * 为什么不能拿 fnBody() 干这件事：fnBody 只数花括号、也不跳过字符串，
 * 用它切实参列表时，`f(a, "x,y")` 或 `f(g(1, 2), b)` 里的逗号/括号都会被数错。
 * @param {string} src 被扫描的源码（已去注释）
 * @param {number} openIdx 左括号所在下标
 * @returns {string|null} 括号内的文本（不含两侧括号）；括号没配对返回 null
 */
function callArgText(src, openIdx) {
  let depth = 0;
  let quote = '';
  for (let i = openIdx; i < src.length; i++) {
    const c = src[i];
    if (quote) {
      if (c === '\\') i++;
      else if (c === quote) quote = '';
      continue;
    }
    if (c === '"' || c === "'") {
      quote = c;
    } else if (c === '(' || c === '[' || c === '{') {
      depth++;
    } else if (c === ')' || c === ']' || c === '}') {
      depth--;
      if (depth === 0) return src.slice(openIdx + 1, i);
      if (depth < 0) return null;
    }
  }
  return null;
}

/**
 * 按**顶层**逗号切分实参列表。
 * 括号 / 方括号 / 花括号内部、以及字符串字面量内部的逗号都不算分隔符
 * （`am, ctx, "main,spare", listOf(a, b)` 必须切成 4 段，而不是 6 段）。
 * @param {string} s 实参列表文本（不含两侧括号）
 * @returns {string[]} 各实参文本，已去掉首尾空白
 */
function splitTopLevelArgs(s) {
  const out = [];
  let cur = '';
  let depth = 0;
  let quote = '';
  for (let i = 0; i < s.length; i++) {
    const c = s[i];
    if (quote) {
      cur += c;
      if (c === '\\' && i + 1 < s.length) {
        cur += s[i + 1];
        i++;
      } else if (c === quote) {
        quote = '';
      }
      continue;
    }
    if (c === '"' || c === "'") {
      quote = c;
      cur += c;
    } else if (c === '(' || c === '[' || c === '{') {
      depth++;
      cur += c;
    } else if (c === ')' || c === ']' || c === '}') {
      depth--;
      cur += c;
    } else if (c === ',' && depth === 0) {
      out.push(cur);
      cur = '';
    } else {
      cur += c;
    }
  }
  out.push(cur);
  return out.map((a) => a.trim());
}

/**
 * 把实参文本解析成一个确定的整数。
 *   · 纯数字（含负号）直接取值；
 *   · 标识符（偏移被提成常量的等价写法，如 offsetMain / offsetSpare）
 *     就到整个 .kt 源码里找 `const val X = 123` 或 `val X = 123`（允许 private 前缀）。
 * 认不出来返回 null —— 守卫宁可报「读不出」，也不猜一个数接着往下判。
 * @param {string} src 整个 .kt 源文件内容（已去注释）
 * @param {string} expr 实参文本
 * @returns {number|null} 解析出的整数；解析不出返回 null
 */
function resolveIntConstant(src, expr) {
  const e = String(expr == null ? '' : expr).trim();
  if (/^-?\d+$/.test(e)) return Number(e);
  if (!/^[A-Za-z_][A-Za-z0-9_]*$/.test(e)) return null;
  const m = new RegExp(
    `(?:private\\s+)?(?:const\\s+)?val\\s+${e}\\s*(?::\\s*Int\\s*)?=\\s*(-?\\d+)(?![0-9A-Za-z_])`
  ).exec(src);
  return m ? Number(m[1]) : null;
}

{
  const editPath = path.join(RES, 'layout/activity_route_edit.xml');
  const edit = fs.readFileSync(editPath, 'utf8');

  // -------------------------------------------------------------------------
  // ① 通栏顶部面板：匹配宽 + 贴顶 + 与页面同底色，且**不许有任何 margin**
  //    margin 是浮卡时代的产物（卡片要靠 margin 和屏幕边缘拉开），
  //    一旦有人给它加回 layout_margin，视觉上立刻退回「色块上贴一张卡片」。
  // -------------------------------------------------------------------------
  if (edit.includes('@+id/overlayRoot')) {
    problems.push('activity_route_edit.xml: 仍有 @+id/overlayRoot（浮层容器已改名 topPanel，改一半会编译失败）');
  }
  const panel = elementBlock(edit, 'topPanel');
  const panelTag = elementTag(edit, 'topPanel');
  if (!panel || !panelTag) {
    problems.push('activity_route_edit.xml: 缺少 @+id/topPanel（通栏顶部面板被退回浮层？）');
  } else {
    for (const must of [
      'android:layout_width="match_parent"',
      'android:layout_gravity="top"',
      'android:background="?attr/colorSurface"',
    ]) {
      if (!panelTag.includes(must)) {
        problems.push(`activity_route_edit.xml: topPanel 缺少 ${must}（通栏贴边面板被破坏）`);
      }
    }
    if (/android:layout_margin/.test(panelTag)) {
      problems.push('activity_route_edit.xml: topPanel 出现 android:layout_margin（通栏面板必须贴边，有 margin 就又是浮卡）');
    }
    // 左右各 4dp + 上 4dp = 面板内边距；不能用四边同值的 android:padding
    // （那会让面板底边与分隔线之间多出下内边距，面板与地图的接缝变糊）
    for (const must of [
      'android:paddingStart="4dp"',
      'android:paddingEnd="4dp"',
      'android:paddingTop="4dp"',
    ]) {
      if (!panelTag.includes(must)) problems.push(`activity_route_edit.xml: topPanel 缺少 ${must}`);
    }
    if (panelTag.includes('android:padding="')) {
      problems.push('activity_route_edit.xml: topPanel 用了四边同值的 android:padding（应分别写 paddingStart/End/Top）');
    }

    // -----------------------------------------------------------------------
    // ② 面板底边 1dp 分隔线，且必须是面板的**最后一个**子元素。
    //    代码里 mapContainer.topMargin = topPanel.height 是「地图从面板下沿开始」的唯一依据，
    //    若分隔线后面又挂了别的东西，面板实际高度会包含那部分，地图就会再多让出一截。
    // -----------------------------------------------------------------------
    const lastView = panel.lastIndexOf('<View');
    if (lastView < 0) {
      problems.push('activity_route_edit.xml: topPanel 内缺少面板底边 <View>（面板与地图的分界线没了）');
    } else {
      const tail = panel.slice(lastView);
      if (!tail.includes('android:layout_height="1dp"')) {
        problems.push('activity_route_edit.xml: topPanel 底边 <View> 高度必须是 1dp');
      }
      if (!tail.includes('@color/divider')) {
        problems.push('activity_route_edit.xml: topPanel 底边 <View> 底色必须是 @color/divider');
      }
      // <View 之后（跳过 "View" 这 5 个字符）不应再出现任何开标签，只允许 </LinearLayout>
      if (/<[A-Za-z]/.test(panel.slice(lastView + 5))) {
        problems.push('activity_route_edit.xml: topPanel 底边 <View> 之后还有别的元素（分隔线必须是面板最后一个子元素）');
      }
    }

    // -----------------------------------------------------------------------
    // ③ 按钮必须「内联进行内」，不能回到「卡片下方另起一行浮两个 MaterialButton」。
    //    btnSave 在 bottomPanel，所以 topPanel 里出现 MaterialButton 一定就是旧按钮行回来了。
    // -----------------------------------------------------------------------
    if (panel.includes('com.google.android.material.button.MaterialButton')) {
      problems.push('activity_route_edit.xml: topPanel 内出现 MaterialButton（卡片下方那排浮空按钮行回来了？按钮应改成行内 40dp ImageButton）');
    }
  }

  // -------------------------------------------------------------------------
  // ④ 两个行内按钮：必须是 40dp×40dp 的 ImageButton，且分别长在 rowOrigin / rowWaypoints 里。
  //    40dp = 触控区下限（48dp 会让行高超过文字两行）；padding 9dp 留出约 22dp 的图标内容区，
  //    与 24dp 的矢量图缩放后基本 1:1，不会糊。
  //    —— 为什么不用 MaterialButton + 文字 "↑↓"/"+"：文字宽度依赖字体，「↑↓」在部分机型
  //    会挤成两个叠在一起的箭头，且 backgroundTint 让按钮自带一圈底色，在通栏面板上很显眼。
  // -------------------------------------------------------------------------
  for (const [btn, row] of [['btnSwap', 'rowOrigin'], ['btnAddWaypoint', 'rowWaypoints']]) {
    const b = elementTag(edit, btn);
    if (!b) {
      problems.push(`activity_route_edit.xml: 缺少 @+id/${btn}`);
      continue;
    }
    if (!/^<ImageButton\b/.test(b)) {
      problems.push(`activity_route_edit.xml: ${btn} 应为 ImageButton（不再用带文字 / backgroundTint 的 MaterialButton）`);
    }
    for (const must of ['android:layout_width="40dp"', 'android:layout_height="40dp"']) {
      if (!b.includes(must)) {
        problems.push(`activity_route_edit.xml: ${btn} 缺少 ${must}（40dp 触控区，图标内容区约 22dp）`);
      }
    }
    const r = elementBlock(edit, row);
    if (!r) {
      problems.push(`activity_route_edit.xml: 缺少 @+id/${row}`);
    } else if (!r.includes(`@+id/${btn}"`)) {
      problems.push(`activity_route_edit.xml: ${btn} 没有内联在 ${row} 内（操作按钮必须收进该行尾部）`);
    }
  }
  // 同一控件出现两次 = 旧的浮空按钮行没删干净（两个同 id 控件只有一个能拿到点击事件）
  for (const id of ['topPanel', 'btnSwap', 'btnAddWaypoint']) {
    const n = (edit.match(new RegExp('@\\+id/' + id + '"', 'g')) || []).length;
    if (n > 1) {
      problems.push(`activity_route_edit.xml: @+id/${id} 出现 ${n} 次（控件被复制，浮空按钮行没删干净？）`);
    }
  }

  // -------------------------------------------------------------------------
  // ⑤ 三行文案必须 layout_width="0dp" + layout_weight="1"。
  //    行内多了一个 40dp 按钮后，若文字仍写 match_parent，就会把按钮顶出屏幕右侧
  //    （LinearLayout 里 match_parent 的子项会先占满再溢出），按钮等于点不到。
  // -------------------------------------------------------------------------
  for (const id of ['tvOriginRow', 'tvWaypointsRow', 'tvDestRow']) {
    const b = elementTag(edit, id);
    if (!b) {
      problems.push(`activity_route_edit.xml: 缺少 @+id/${id}`);
      continue;
    }
    if (!b.includes('android:layout_width="0dp"')) {
      problems.push(`activity_route_edit.xml: ${id} 的 layout_width 必须 0dp（配合 layout_weight，否则行内按钮被挤出屏幕）`);
    }
    if (!b.includes('android:layout_weight="1"')) {
      problems.push(`activity_route_edit.xml: ${id} 缺少 android:layout_weight="1"`);
    }
  }

  // -------------------------------------------------------------------------
  // ⑭ 白色填充的矢量图必须有上色来源，否则就是「浅底 + 白图标」= 看不见。
  //
  //    仓库既有约定（不是为某个图标临时发明的规则，验证过全仓库现状都满足）：
  //    `fillColor = @android:color/white` 只是占位，真正颜色由承载控件给 ——
  //    ic_arrow_back / ic_add / ic_swap_vert 自己不带 tint，靠 ImageButton 的 android:tint；
  //    ic_my_location 在 MaterialButton 上靠 app:iconTint。
  //    静默失效场景：90b9d52 把 ic_add / ic_swap_vert 的自带 tint 删掉、统一由 ImageView 上色后，
  //    谁把布局里那条看着像冗余的 android:tint="?attr/colorOnSurfaceVariant" 顺手删掉，
  //    这三个按钮就白底白图、彻底看不见 —— 不报错、不崩溃、check 还照样绿。
  //
  //    为什么 `app:icon`（MaterialButton 的图标位）比 `android:src` 更值得盯：
  //    ImageView 漏写 tint 至少还是「白图标贴浅底」的可见痕迹；而 `app:icon` 走的是
  //    MaterialButton 自己的 iconTint 逻辑，M3 的 `Widget.Material3.Button.*` 各变体
  //    **并不总是给 iconTint 兜底**，某些按钮下图标直接不可见 —— 且 IDE 预览、lint、
  //    本脚本三处都不会报。所以引用形式必须三种都认：
  //    `android:src` / `android:background` / `app:icon`（漏一种就漏判一类）。
  //
  //    这里写成**通用规则**而不是硬编码三个 id：本页以后新增图标也会被自动覆盖。
  //    只扫本页布局（activity_route_edit.xml），**刻意不跨页扫** —— 别的页面存在
  //    代码侧上色（MapPickerActivity.kt:398 `ImageViewCompat.setImageTintList` 给
  //    ivCenterMarker 运行时改绿/红），静态 XML 扫描看不见代码，跨页扫必然假报。
  //    上色来源三选一即可：drawable 自带 android:tint / 控件 android:tint / app:tint|app:iconTint。
  //
  //    注意：判断「drawable 是否自带 tint」必须去 XML 注释 —— ic_map_pin.xml 的注释里
  //    逐字写着 `android:tint="?attr/colorOnSurfaceVariant"`（解释为什么 tint 不写在这里），
  //    用原文 grep 会把注释当属性，误判成「自带 tint」，把没上色的图标放过去。
  // -------------------------------------------------------------------------
  {
    const drawDir = path.join(RES, 'drawable');
    const stripXmlComments = (s) => s.replace(/<!--[\s\S]*?-->/g, '');
    const whiteVectors = new Set();
    const ownTint = new Set();
    for (const n of fs.readdirSync(drawDir).filter((x) => x.endsWith('.xml'))) {
      const s = fs.readFileSync(path.join(drawDir, n), 'utf8');
      // 「矢量图 + 白色填充」= 颜色必须由外部提供
      if (!/<vector\b/.test(s) || !/@android:color\/white/.test(s)) continue;
      const name = path.basename(n, '.xml');
      whiteVectors.add(name);
      if (/android:tint\s*=/.test(stripXmlComments(s))) ownTint.add(name);
    }
    const editCode = stripXmlComments(edit);
    const elementRe = /<([A-Za-z0-9_.]+)((?:\s+[A-Za-z0-9_:.-]+\s*=\s*"[^"]*")*)\s*\/?>/g;
    let t;
    while ((t = elementRe.exec(editCode))) {
      const tagName = t[1];
      const attrs = t[2] || '';
      // 引用形式有三种，缺一种就会漏判：
      //   android:src / android:background（ImageView / ImageButton）
      //   app:icon（MaterialButton 的图标位）—— 仓库里 ic_my_location 就是走这条，
      //   漏掉 app:icon 的话「MaterialButton + 白图标 + 没写 app:iconTint」会静默放过
      const ref = /(?:android:(?:src|background)|app:icon)\s*=\s*"@drawable\/([A-Za-z0-9_]+)"/.exec(attrs);
      if (!ref) continue;
      const icon = ref[1];
      if (!whiteVectors.has(icon)) continue;   // 不是白色占位图标，不管
      if (ownTint.has(icon)) continue;         // 来源①：图标自带（已去注释判定）
      if (/android:tint\s*=/.test(attrs)) continue;          // 来源②：控件 android:tint
      if (/app:(?:tint|iconTint)\s*=/.test(attrs)) continue;  // 来源③：Material 的 app:tint / app:iconTint
      problems.push(
        `activity_route_edit.xml: <${tagName}> 引用 @drawable/${icon}（白色填充矢量图）却没有上色来源` +
        `（图标自带 tint / android:tint / app:iconTint 三选一）—— 浅底白图标会彻底看不见`
      );
    }
  }

  // -------------------------------------------------------------------------
  // ⑥ cardRoot 只是三行的竖向容器了：不许再挂着圆角卡片底色与投影。
  //    这两样是「贴纸感」的根源 —— 圆角 + 左右留白 + 6dp 投影叠在 colorSurface 上。
  // -------------------------------------------------------------------------
  const card = elementTag(edit, 'cardRoot');
  if (!card) {
    problems.push('activity_route_edit.xml: 缺少 @+id/cardRoot');
  } else {
    if (card.includes('bg_route_card')) {
      problems.push('activity_route_edit.xml: cardRoot 又用回 @drawable/bg_route_card（圆角白卡回归）');
    }
    if (/android:elevation=/.test(card)) {
      problems.push('activity_route_edit.xml: cardRoot 又有 android:elevation（卡片投影回归）');
    }
  }
  // 6dp 投影是改造前那张圆角卡片专用档位（改前实测 elevation=6dp）。
  // 整个布局里出现这一档，说明卡片投影以某种形式回来了 ——
  // 注意不要误伤 topPanel 的 2dp 与 bottomPanel 的 8dp，所以只钉 "6dp" 这一个值。
  if (edit.includes('android:elevation="6dp"')) {
    problems.push('activity_route_edit.xml: 出现 android:elevation="6dp"（改造前卡片投影的档位，圆角卡片回归）');
  }

  // -------------------------------------------------------------------------
  // ⑦ bg_route_card 这张 drawable 已删；留着文件或留着引用都是「改了一半」：
  //    引用侧 aapt 会直接报资源不存在，文件侧则是下一个人又把它挂回去。
  // -------------------------------------------------------------------------
  if (fs.existsSync(path.join(RES, 'drawable/bg_route_card.xml'))) {
    problems.push('drawable/bg_route_card.xml 仍存在（改通栏后已无人引用，留着会被误挂回去）');
  }
  for (const f of [...ktFiles, ...xmls]) {
    if (fs.readFileSync(f, 'utf8').includes('bg_route_card')) {
      problems.push(`${path.relative(ROOT, f).replace(/\\/g, '/')}: 仍引用 bg_route_card（该 drawable 已删除，aapt 会报资源不存在）`);
    }
  }

  // -------------------------------------------------------------------------
  // ⑧ 布局不该再声明 xmlns:app / 使用 app: 属性。
  //    原来只有那两个 MaterialButton 用 app:backgroundTint，按钮改成 ImageButton 后
  //    整个命名空间就是死代码。出现 app: 说明旧按钮写法的某一部分又回来了。
  // -------------------------------------------------------------------------
  if (/xmlns:app=/.test(edit)) {
    problems.push('activity_route_edit.xml: 又声明了 xmlns:app（app: 属性已随浮空 MaterialButton 一起删掉，不该回来）');
  }
  if (/\sapp:[A-Za-z]/.test(edit)) {
    problems.push('activity_route_edit.xml: 出现 app: 命名空间属性（原 app:backgroundTint 已随按钮删除）');
  }

  // -------------------------------------------------------------------------
  // ⑨ 标记尺寸：WAYPOINT_ICON_DP 与 WAYPOINT_TEXT_SP
  //    用户原话是「途经点的点位应该尽可能小一点，跟起止点类似大小和风格」——
  //    「类似」不等于「更小」，所以区间要**两头都钉住**：
  //      上界 24dp：不许回到 40dp 的「大灰点」（那是用户明确抱怨的点，改前实测 40dp/18sp）；
  //      下界 >18dp：起终点 circleIcon 是 18dp，途经点若不严格大于 18dp，11sp 的数字会顶到
  //                  白描边上、实心区放不下；22 vs 18 这个差值本身就是设计意图。
  //    字号 9–12sp：随 22dp 的圆一起缩，数字才不会顶到白边上（改前 18sp）。
  // -------------------------------------------------------------------------
  const actFile = ktFiles.find((p) => path.basename(p) === 'RouteEditActivity.kt');
  if (!actFile) {
    problems.push('未找到 RouteEditActivity.kt');
  } else {
    // 只在这段「面板 + 标记」守卫里用去注释文本：本文件的注释故意写了
    // doOnLayout / scaledDensity 这些被禁写法的名字来解释原因，
    // 在原文上判「不得出现」会被这些说明文字假阳。相机守卫那段不受影响。
    const src = stripKotlinComments(fs.readFileSync(actFile, 'utf8'));

    // 面板改名必须整条链路一起改：XML 改了 topPanel、代码还在 binding.overlayRoot 就编译失败。
    // 这里是「补 1 — 代码侧绑定名」：布局侧由 ① 的 @+id/overlayRoot 锁，
    // 代码侧必须单独锁 binding.overlayRoot / binding.topPanel ——
    // 只改布局不改代码、或只改代码不改布局，都会编译错，两边都要拦。
    // 依据：setupMapIfReady() 里 binding.topPanel.addOnLayoutChangeListener {
    // lp.topMargin = cardH } 是「遮挡改布局解决」的唯一落点，这个绑定名一断，相机可见区就跟着错。
    if (/binding\.overlayRoot\b/.test(src)) {
      problems.push('RouteEditActivity.kt: 仍有 binding.overlayRoot（面板已改名 topPanel，代码侧没跟着改会编译失败）');
    }
    if (!/binding\.topPanel\b/.test(src)) {
      problems.push('RouteEditActivity.kt: 未见 binding.topPanel（顶部面板绑定名断了，mapContainer.topMargin = cardH 就没有落点，相机可见区会错）');
    }

    // -----------------------------------------------------------------------
    // ⑫ topMargin 必须**持续**跟随面板高度，不能退回一次性回调。
    //    面板高度是变的：renderCard() 在 swapEnds()/addWaypoint()/从行程单页返回后都会重设文案，
    //    某行从 1 行变 2 行时面板长高约 20dp。一次性 doOnLayout 只在注册那一刻算一次，
    //    之后 topMargin 停在旧值 → 地图顶部被面板压住，而且相机还会把被压住那条算进可见区，
    //    表现为「适配后最上面的点贴着面板下沿」。这是真机可复现的缺陷（7e7d1e3 修掉），锁住防回退。
    //
    //    形状全部切 setupMapIfReady 函数体再判，**不用整文件 includes**：
    //    类里其它地方/注释都可能出现同样的字样（比如 "不是一次性的 doOnLayout" 这句注释），
    //    整文件匹配会被注释文字掩盖成假通过或假报错。
    // -----------------------------------------------------------------------
    const setupBody = fnBody(src, 'private fun setupMapIfReady(');
    if (!setupBody) {
      problems.push('RouteEditActivity.kt: 未找到 setupMapIfReady 函数体（面板避让逻辑的家）');
    } else {
      if (!setupBody.includes('binding.topPanel.addOnLayoutChangeListener {')) {
        problems.push('RouteEditActivity.kt: topPanel 没有持续的布局变化监听（面板高度随文案行数变化，一次性 doOnLayout 会让 mapContainer.topMargin 过期，地图顶部被面板压住）');
      }
      // 高度没变就不写 layoutParams：不写死这句，每次布局都会回写一次，白耗一次布局
      if (!setupBody.includes('if (bottom - top == oldBottom - oldTop) return@addOnLayoutChangeListener')) {
        problems.push('RouteEditActivity.kt: 面板布局监听缺少「高度未变就早退」（if (bottom - top == oldBottom - oldTop)）');
      }
      // 首帧 top/bottom 可能都为 0：不给这道门，会拿 cardH=0 去写 topMargin
      if (!setupBody.includes('if (cardH <= 0) return@addOnLayoutChangeListener')) {
        problems.push('RouteEditActivity.kt: 面板布局监听缺少「高度非法就早退」（if (cardH <= 0)）');
      }
      // 自激防护：只在 topMargin 与实测高度不等时才回写 layoutParams。
      // 少了这个判断，回写会再触发一次布局 → 高度又不等 → 再回写，容易自激。
      if (!/lp\.topMargin\s*!=\s*cardH/.test(setupBody)) {
        problems.push('RouteEditActivity.kt: 回写 mapContainer.layoutParams 前没有判断 lp.topMargin != cardH（会自激：回写触发再次布局）');
      }
    }
    // 一次性回调本身不许回来。注意用带 binding. 前缀的完整形状匹配 ——
    // 第 217 行那句注释「必须用持续监听而不是一次性的 doOnLayout」不含 binding. 前缀，
    // 所以不会被误命中；这里也不能退化成裸 includes('doOnLayout')。
    if (/binding\.topPanel\.doOnLayout/.test(src)) {
      problems.push('RouteEditActivity.kt: binding.topPanel.doOnLayout 是一次性的，面板长高后 topMargin 不会更新（应改为 addOnLayoutChangeListener）');
    }
    // doOnLayout 换掉后这条 import 就没人用了；留着只是失效代码，但会误导下一个人以为还在用
    if (/import\s+androidx\.core\.view\.doOnLayout\b/.test(src)) {
      problems.push('RouteEditActivity.kt: 仍有 import androidx.core.view.doOnLayout（已改用 addOnLayoutChangeListener，这个 import 是死代码）');
    }

    // -----------------------------------------------------------------------
    // ⑬ 途经点序号字号必须只乘 density，不能乘 scaledDensity。
    //    位图尺寸是固定像素（WAYPOINT_ICON_DP dp），字号若跟着系统字体缩放（scaledDensity），
    //    fontScale > 1.76 时数字 cap 高就会超过圆的内圈净空、压到白描边上
    //    （开车族里中老年用户常开大号字体，不是理论问题）。7e7d1e3 已修，锁住防回退。
    //
    //    **不能写成 includes('scaledDensity') → 报错**：本文件 scaledDensity 目前出现 3 次，
    //    全部在注释里（解释为什么不乘它），朴素子串守卫会立刻假阳。所以这里按**行**判：
    //    取 waypointIcon 体内那行 textSize 赋值，既要求命中 density 形状，又要求同一行没有 scaledDensity。
    // -----------------------------------------------------------------------
    const wpBodyForText = fnBody(src, 'private fun waypointIcon(');
    if (wpBodyForText) {
      const textSizeLine = wpBodyForText.split('\n').find((ln) => /textSize\s*=/.test(ln) && !/^\s*\/\//.test(ln.trim()));
      if (!textSizeLine) {
        problems.push('RouteEditActivity.kt: waypointIcon 体内找不到 textSize 赋值行');
      } else {
        if (!/textSize\s*=\s*WAYPOINT_TEXT_SP\s*\*\s*resources\.displayMetrics\.density/.test(textSizeLine)) {
          problems.push(`RouteEditActivity.kt: waypointIcon 的字号必须乘 density，实际：${textSizeLine.trim()}`);
        }
        if (textSizeLine.includes('scaledDensity')) {
          problems.push('RouteEditActivity.kt: waypointIcon 的字号乘了 scaledDensity（会随系统字体放大到压住白描边，应只乘 density）');
        }
      }
    }

    const iconDp = /WAYPOINT_ICON_DP\s*=\s*(\d+)/.exec(src);
    if (!iconDp) {
      problems.push('RouteEditActivity.kt: 未找到 WAYPOINT_ICON_DP');
    } else {
      const n = Number(iconDp[1]);
      if (n > 24) {
        problems.push(`RouteEditActivity.kt: 途经点图标过大 —— WAYPOINT_ICON_DP = ${n}dp > 24dp（用户要求「尽可能小」，不得回到 40dp 的大灰点）`);
      }
      if (n <= 18) {
        problems.push(`RouteEditActivity.kt: 途经点图标过小 —— WAYPOINT_ICON_DP = ${n}dp 未严格大于起终点的 18dp（放不下序号；用户要求「类似」不等于「更小」）`);
      }
    }
    const textSp = /WAYPOINT_TEXT_SP\s*=\s*([\d.]+)f/.exec(src);
    if (!textSp) {
      problems.push('RouteEditActivity.kt: 未找到 WAYPOINT_TEXT_SP');
    } else {
      const v = Number(textSp[1]);
      if (v > 12) problems.push(`RouteEditActivity.kt: 途经点序号过大 —— WAYPOINT_TEXT_SP = ${v}sp > 12sp（数字会顶出 22dp 圆的白边）`);
      if (v < 9) problems.push(`RouteEditActivity.kt: WAYPOINT_TEXT_SP = ${v}sp < 9sp（序号小到看不清）`);
    }

    // -----------------------------------------------------------------------
    // ⑩ 描边公式：waypointIcon 必须和 circleIcon 用**同一条**公式
    //    `strokeWidth = size / 8f` + 半径 `center - size / 8f`。
    //    半径收进去半个描边宽度，白边才不会被位图边界裁掉；两处公式一致，
    //    两类标记才会看起来像一套（用户要的就是这个）。
    //    waypointIcon 里半径公式必须出现两次 —— fill 一次、stroke 一次，
    //    少画 stroke 那次就是「只有深灰圆、没有白边」。
    // -----------------------------------------------------------------------
    const wpBody = fnBody(src, 'private fun waypointIcon(');
    const ciBody = fnBody(src, 'private fun circleIcon(');
    for (const [name, body] of [['waypointIcon', wpBody], ['circleIcon', ciBody]]) {
      if (!body) {
        problems.push(`RouteEditActivity.kt: 未找到 ${name} 函数体`);
        continue;
      }
      if (!body.includes('Paint.Style.STROKE')) {
        problems.push(`RouteEditActivity.kt: ${name} 内没有 Paint.Style.STROKE（白描边那支画笔不见了）`);
      }
      if (!body.includes('strokeWidth = size / 8f')) {
        problems.push(`RouteEditActivity.kt: ${name} 缺少白描边 strokeWidth = size / 8f`);
      }
      if (!body.includes('center - size / 8f')) {
        problems.push(`RouteEditActivity.kt: ${name} 的圆半径必须是 center - size / 8f（白边才不被裁掉）`);
      }
    }
    if (wpBody) {
      const hits = (wpBody.match(/center - size \/ 8f/g) || []).length;
      if (hits < 2) {
        problems.push(`RouteEditActivity.kt: waypointIcon 半径公式只出现 ${hits} 次（应 fill + stroke 各一次，缺 stroke 就没有白边）`);
      }
      if (!/circleIcon\(R\.color\.status_smooth\)/.test(src)) {
        problems.push('RouteEditActivity.kt: 经/起点标记不再用 circleIcon(R.color.status_smooth)（起终点绿点被改坏？）');
      }
    }

    // -----------------------------------------------------------------------
    // ⑪ redrawMap 的绘制顺序：先全部途经点 → 再起点 → 最后终点。
    //    顺序即层叠顺序（后画的压住先画的）：起点与第一个途经点在地图上常常挤在一起，
    //    按 index 从小到大单趟画时途经点会盖住起点，等于「起点看不见」。
    //    外层 if (clean.isNotEmpty())：刚进页面时起点/终点都是空占位，没有标记可画。
    // -----------------------------------------------------------------------
    const rmBody = fnBody(src, 'private fun redrawMap(');
    if (!rmBody) {
      problems.push('RouteEditActivity.kt: 未找到 redrawMap 函数体');
    } else {
      if (!rmBody.includes('if (clean.isNotEmpty())')) {
        problems.push('RouteEditActivity.kt: redrawMap 缺少 if (clean.isNotEmpty()) 空列表保护（空路线会拿着 clean[0] 崩）');
      }
      const loop = 'for (index in 1 until clean.size - 1)';
      const iWp = rmBody.indexOf(loop);
      // 锚点用**真实调用串**而不是裸 `clean[0]`：裸子串会命中注释里的说明文字，
      // 造成「位置比对了但比对的是注释」的假通过（applyFit 那条历史上差点栽在这上面）。
      const iOrigin = rmBody.indexOf('addPointMarker(map, clean[0]');
      const iDest = rmBody.indexOf('addPointMarker(map, clean[lastIndex]');
      if (iWp < 0) {
        problems.push(`RouteEditActivity.kt: redrawMap 缺少「先画途经点」的 ${loop}`);
      }
      if (iOrigin < 0) {
        problems.push('RouteEditActivity.kt: redrawMap 未见 addPointMarker(map, clean[0] …)（起点标记不见了）');
      }
      if (iDest < 0) {
        problems.push('RouteEditActivity.kt: redrawMap 未见 addPointMarker(map, clean[lastIndex] …)（终点标记不见了）');
      }
      if (iWp >= 0 && iOrigin >= 0 && iWp > iOrigin) {
        problems.push('RouteEditActivity.kt: redrawMap 里途经点画在起点之后（起点会被第一个途经点盖住，顺序必须 途经点 → 起点 → 终点）');
      }
      if (iOrigin >= 0 && iDest >= 0 && iOrigin > iDest) {
        problems.push('RouteEditActivity.kt: redrawMap 里终点画在起点之前（终点会被起点盖住）');
      }
      const calls = (rmBody.match(/addPointMarker\(/g) || []).length;
      if (calls !== 3) {
        problems.push(`RouteEditActivity.kt: redrawMap 调用了 ${calls} 次 addPointMarker（应为 3 处：途经点循环 + 起点 + 终点）`);
      }
      if (!rmBody.includes('map.clear()')) {
        problems.push('RouteEditActivity.kt: redrawMap 缺少 map.clear()（不先全清会残留旧标记/折线）');
      }
    }
    if (!fnBody(src, 'private fun addPointMarker(')) {
      problems.push('RouteEditActivity.kt: 未找到 addPointMarker 定义（标记绘制未抽出，红/绿/灰三套逻辑会再次重复）');
    }
  }
}

// ===========================================================================
// 主页「看路况」入口守卫
// ===========================================================================
// 依据（产品意图）：主页每个方向区块右上角的「看路况」进去看到的是该方向的**全部**候选
// 路线，所以 0 条候选时点进去必然落到 detail_no_routes 空页 —— 而主页此刻唯一该做的动作
// 是「+ 添加候选路线」。按钮随第一条路线出现（因果可见，可发现性不丢），这是有意设计。
//
// 为什么值得锁：这段逻辑只是 refreshLists() 里的两行 visibility 赋值，
// **删掉它不报错、不崩溃、lint 一个字都不吭**，唯一后果是把一个必然空页的入口又放了回去。
// 一次重构（把绑定改到 adapter / 重写 refreshLists / 把显隐挪进 fillContainer）就可能顺手带走。
//
// 只锁两个绑定名，**不锁具体写法**：if / when / 三元 / 抽成私有函数都算通过 ——
// 守卫要防的是「整段消失」，不是把实现风格钉死。
// 判「必须出现」必须在去掉注释的文本上做：注释里顺手写出 lookWork.visibility 这几个字，
// 会把真缺失掩成假通过（见 stripKotlinComments 的说明，这正是它存在的两类理由之一）。
{
  const mainFile = ktFiles.find((p) => path.basename(p) === 'MainActivity.kt');
  if (!mainFile) {
    problems.push('未找到 MainActivity.kt');
  } else {
    const mainSrc = stripKotlinComments(fs.readFileSync(mainFile, 'utf8'));
    if (!/lookWork\.visibility/.test(mainSrc)) {
      problems.push('MainActivity.kt: 「看路况」入口缺少显隐控制（0 条路线时应隐藏，否则点进去是空页）');
    }
    if (!/lookHome\.visibility/.test(mainSrc)) {
      problems.push('MainActivity.kt: 下班方向「看路况」入口缺少显隐控制');
    }
  }
}

// ===========================================================================
// 详情页标题守卫：标题文案必须来自 strings.xml
// ===========================================================================
// 为什么值得锁：标题写死在代码里时**不报错、不崩溃、lint 一声不吭**，只是这一页
// 永远停在中文 —— strings.xml 里查不到它，翻译的人也就没机会译它。
// 唯一能被发现的时机是「换了个语言打开这一页」，而那通常已经太晚。

/**
 * 取赋值号右侧的整条表达式，用来判断「右边到底是什么」。
 *
 * 为什么不能整文件 includes('getString(')：RouteDetailActivity 里 getString 出现好几次
 * （detail_loading / detail_no_routes / degraded_hint），标题就算写回字面量，
 * 整文件匹配照样通过 —— 那是假通过，比没有守卫更糟。
 *
 * @param {string} src 已去注释的源码
 * @param {number} at 赋值语句里 `=` 之前的位置（通常传匹配到的左值下标）
 * @returns {string|null} 右侧表达式文本；读不出来返回 null
 */
function rhsExpression(src, at) {
  const eq = src.indexOf('=', at);
  if (eq < 0) return null;
  let i = eq + 1;
  while (i < src.length && /\s/.test(src[i])) i++;
  const start = i;
  if (src[i] === '"') {
    // 字符串字面量：一直取到配对结束的引号（跳过 \" 转义），这样报错信息里能原样贴出它
    i++;
    while (i < src.length && src[i] !== '"') i += src[i] === '\\' ? 2 : 1;
    return src.slice(start, Math.min(i + 1, src.length)).trim();
  }
  // 括号配平：`=` 后面换行再写 getString(…) 的跨行写法也要整条拿到；
  // 配平回到 0 之后的第一个换行就算表达式结束。
  let depth = 0;
  for (; i < src.length; i++) {
    const c = src[i];
    if (c === '(' || c === '[' || c === '{') depth++;
    else if (c === ')' || c === ']' || c === '}') { if (depth === 0) break; depth--; }
    else if (c === '\n' && depth === 0) break;
  }
  return src.slice(start, i).trim();
}

{
  const f = ktFiles.find((p) => path.basename(p) === 'RouteDetailActivity.kt');
  if (!f) {
    problems.push('未找到 RouteDetailActivity.kt');
  } else {
    const src = stripKotlinComments(fs.readFileSync(f, 'utf8'));

    // ① 去注释后的代码里不许再有这两个标题字面量：文案只能活在 strings.xml。
    //    为什么值得锁：写死在代码里的中文不会进 strings.xml，翻译的人根本看不到它，
    //    换语言时这一页会突兀地留一句中文，且没有任何编译/运行期提示。
    //    删掉它会怎样：下一个人为了「改个字快一点」把标题写回代码，一路绿灯。
    for (const lit of ['"上班路况', '"下班路况']) {
      if (src.includes(lit)) {
        problems.push(`RouteDetailActivity.kt: 详情页标题仍有硬编码字面量 ${lit}…（文案必须走 strings.xml 的 detail_title_work / detail_title_home）`);
      }
    }

    // ② 光「没有字面量」不够：写成空串或别的东西也绕得过去，所以正面要求右边就是 getString(…)。
    //    允许「先存变量再赋值」，但那个变量本身必须来自 getString。
    let assigned = 0;
    for (const m of src.matchAll(/binding\.tvTitle\.text/g)) {
      assigned++;
      const rhs = rhsExpression(src, m.index);
      if (rhs == null) {
        problems.push('RouteDetailActivity.kt: binding.tvTitle.text 的赋值读不出右侧表达式');
        continue;
      }
      if (/^getString\s*\(/.test(rhs)) continue;
      const asVar = /^[A-Za-z_]\w*$/.test(rhs) &&
        new RegExp(`(?:val|var)\\s+${rhs}\\s*(?::\\s*String\\s*)?=\\s*getString\\s*\\(`).test(src);
      if (!asVar) {
        problems.push(`RouteDetailActivity.kt: 详情页标题必须来自 getString(R.string.*)，实际右侧是 ${JSON.stringify(rhs)}`);
      }
    }
    if (assigned === 0) {
      problems.push('RouteDetailActivity.kt: 未见 binding.tvTitle.text 赋值（详情页标题没了？）');
    }
  }
}

// ===========================================================================
// 闹钟「0 条候选路线」守卫
// ===========================================================================
// 为什么值得锁：那个空判断删掉之后一切照常运行 —— 不崩、不报错、lint 不吭声，
// 只是每天到点推一条「路况没取到，点开重试」，点进去却是「这个方向还没有候选路线」
// 的空页。通知是「不打开 App、只等通知」这种主要用法的唯一出口，坏了没人会发现。

{
  const f = ktFiles.find((p) => path.basename(p) === 'AlarmReceiver.kt');
  if (!f) {
    problems.push('未找到 AlarmReceiver.kt');
  } else {
    const src = stripKotlinComments(fs.readFileSync(f, 'utf8'));

    // 不钉死函数名：处理放在 handleAlarm（现在这样）或直接写在 onReceive 里都算通过，
    // 但「0 条路线」那个判断必须落在某个**函数体**内，才能整段切出来看它到底做了什么。
    let body = null;
    for (const sig of ['private fun handleAlarm(', 'override fun onReceive(']) {
      const b = fnBody(src, sig);
      if (b && /routes\.isEmpty\(\)/.test(b)) { body = b; break; }
    }

    if (!body) {
      problems.push('AlarmReceiver.kt: 没有任何函数体里出现 routes.isEmpty() 判断（0 条候选路线会继续走到 notifyDirection，推一条「路况没取到」，点进去是空页）');
    } else {
      // 必须是**单独一条带大括号的分支**，不能是 `if (routes.isEmpty()) emptyList() else …`
      // 那种表达式写法 —— 后者正是老代码的形状：它只是算出了空列表，代码照样往下
      // 走到 notifyDirection。所以要求 `if (routes.isEmpty())` 后面紧跟的就是 `{`：
      // 不满足时报的是「写法不对」，而不是让后面几条检查拿着别人的花括号瞎判断。
      const IF_TEST = 'if (routes.isEmpty())';
      const ifIdx = body.indexOf(IF_TEST);
      const isBlock = ifIdx >= 0 && /^\s*\{/.test(body.slice(ifIdx + IF_TEST.length));
      const emptyIf = isBlock ? fnBody(body, IF_TEST) : null;
      if (!emptyIf) {
        problems.push('AlarmReceiver.kt: routes.isEmpty() 没有写成带大括号的独立分支（旧写法 `if (routes.isEmpty()) emptyList() else …` 只是算出空列表，代码仍会走到 notifyDirection，必须改成提前退出）');
      } else {
        if (!/pending\.finish\(\)/.test(emptyIf)) {
          problems.push('AlarmReceiver.kt: routes.isEmpty() 分支里没有 pending.finish()（goAsync 收不了尾，系统要等到超时才认为广播处理完）');
        }
        // 这一条是核心：0 条候选路线时不许发通知。
        if (/notifyDirection/.test(emptyIf)) {
          problems.push('AlarmReceiver.kt: routes.isEmpty() 分支里仍然调了 notifyDirection（0 条候选路线没有「失败」，推「路况没取到」是假话，点进去是空页）');
        }
        if (!/cancelDirection/.test(emptyIf)) {
          problems.push('AlarmReceiver.kt: routes.isEmpty() 分支里没有 cancelDirection（把某方向的路线删光后，通知栏里那条旧通知还挂着，点进去也是空页）');
        }
        // 必须真的「退出」：分支内有 return，或者分支结束后紧跟 else / return。
        // 少了这一步，isEmpty() 只是白算一次，代码照样往下走到 notifyDirection。
        // 注意 (?!@)：`return@post` 之类的局部返回不算退出这个函数/行为分支。
        const at = body.indexOf(emptyIf);
        const afterIf = body.slice(at + emptyIf.length).trimStart();
        const exits = /(^|[^\w.])return(?![@\w])/.test(emptyIf) ||
          /^else\b/.test(afterIf) || /^return(?![@\w])/.test(afterIf);
        if (!exits) {
          problems.push('AlarmReceiver.kt: routes.isEmpty() 分支结束后没有退出（缺 return / else），0 条候选路线照样会走到 notifyDirection');
        }
      }
      // 反方向也拦一下：别为了让上面几条变绿，直接把发通知整段删掉。
      if (!/notifyDirection/.test(body)) {
        problems.push('AlarmReceiver.kt: 找不到 notifyDirection 调用（有路线时也不推通知了？）');
      }
      // 重排必须在 finally 里，这不是洁癖：上面那条提前 return 只有在 finally 里
      // 排闹钟时才安全；一旦挪到 try 末尾，0 条路线的用户可以永久收不到任何提醒，
      // 而且这种缺失完全静默（用户只会以为「今天就是没推」，不会去查）。
      // 调的是 rescheduleAfterFire（按「这次本该响的时刻」往后推），不是 reschedule
      // （从"现在"重算）—— 后者在提前触发的 ROM 上会让同一天响两次。
      if (!/finally\s*\{[^}]*ScheduleUtils\.rescheduleAfterFire\(/.test(body)) {
        problems.push('AlarmReceiver.kt: ScheduleUtils.rescheduleAfterFire 不在 finally 里（0 条路线提前 return 会把下一次闹钟一起跳过，此后永久静默）');
      }
    }
  }
}

// ===========================================================================
// 详情页「拥堵路段清单常显」守卫
// ===========================================================================
// 依据（用户拍板 + 真机实测）：以前这段藏在灰底明细块里，点一下才出来；那一块里另有一行摘要
// 「预计 48 分钟 · 全程 19.6 公里 · 堵 6.9 公里」，三个数字里两个上面两行已经写了。
// 现在的切点是「有价值的常显（哪几段堵、各堵多长）、重复的删掉（摘要行）」，
// **不是**「默认全展开」—— 真机 3 条路线折叠间距 81.2dp、全展开 146.5dp，
// 全展开会把「色带上下紧挨、横向对比红色分布」这个页面存在的理由拉散。
//
// 为什么值得锁：把灰底明细块加回来、或者把摘要行塞回去，**编译能过、运行不崩**，
// 只是又退回「每次进来先点一下、点开只多两行字」。这类回退没有别的防线。

{
  const layPath = path.join(RES, 'layout/item_result.xml');
  if (!fs.existsSync(layPath)) {
    problems.push('缺少布局 layout/item_result.xml');
  } else {
    // 先剥 XML 注释：本文件的注释里逐字写着「灰底 / 摘要行」这些被禁东西的原因，
    // 原始文本上匹配会立刻假阳（README 约定第 2 条，同样的坑 ic_map_pin.xml 踩过）。
    const xml = fs.readFileSync(layPath, 'utf8').replace(/<!--[\s\S]*?-->/g, '');

    // ① 旧明细块的三件套不许复活：容器 resDetail、摘要行 resDetailSummary、明细行 resDetailRoads
    if (/@\+id\/resDetail/.test(xml)) {
      problems.push('item_result.xml: 又出现 @+id/resDetail*（会折叠的灰底明细块已删除：摘要行与上面两行重复，路段行改为常显）');
    }
    if (/#F7F8FA/i.test(xml)) {
      problems.push('item_result.xml: 又出现 #F7F8FA 灰底（明细块的底色，一出现就说明旧那块东西回来了）');
    }

    // ② 常显的路段行必须在，且位置在色带之后、分隔线之前
    //    （挪到色带上面会把「第 2 行说状态、第 3 行看色带」的读法打断）
    const iBand = xml.indexOf('@+id/resBand');
    const iRoads = xml.indexOf('@+id/resRoads');
    const iDiv = xml.indexOf('@+id/resDivider');
    if (iRoads < 0) {
      problems.push('item_result.xml: 缺少 @+id/resRoads（拥堵路段清单那一行，这一页唯一「不看就不知道」的信息）');
    } else {
      if (iBand >= 0 && iRoads < iBand) {
        problems.push('item_result.xml: resRoads 出现在 resBand 之前（路段清单要紧跟在色带下面）');
      }
      if (iDiv >= 0 && iRoads > iDiv) {
        problems.push('item_result.xml: resRoads 出现在 resDivider 之后（会画到分隔线下面去）');
      }
    }
  }

  // ③ 摘要行的两条字符串必须删净：留着就会被下一个人挂回去，而且它本来就与上面两行重复
  for (const name of ['detail_summary', 'detail_summary_jam']) {
    if (stringNames.has(name)) {
      problems.push(`strings.xml: ${name} 仍存在（摘要行已删除，这条字符串没有调用方了）`);
    }
  }

  // ④ 代码侧：不许再引用已删除的字符串与绑定名，且必须真的给 resRoads 写字
  //    （ItemResultBinding 的属性不在 bindingMap 那套校验里，布局与代码两边都要单独锁）
  const f = ktFiles.find((p) => path.basename(p) === 'RouteDetailActivity.kt');
  if (!f) {
    problems.push('未找到 RouteDetailActivity.kt');
  } else {
    const src = stripKotlinComments(fs.readFileSync(f, 'utf8'));
    if (/R\.string\.detail_summary/.test(src)) {
      problems.push('RouteDetailActivity.kt: 仍引用 R.string.detail_summary*（该字符串已删除，编译会报资源不存在）');
    }
    if (/resDetail/.test(src)) {
      problems.push('RouteDetailActivity.kt: 仍引用 resDetail* 绑定（布局里已删除，编译会失败）');
    }
    if (!/ib\.resRoads\.text\s*=/.test(src)) {
      problems.push('RouteDetailActivity.kt: 没有给 ib.resRoads 赋值（路段清单那一行没画出来）');
    }
  }
}

// ===========================================================================
// 到点通知「发不出去时不许静默」守卫
// ===========================================================================
// 真机（Android 15 / API 35）实测：`POST_NOTIFICATIONS` 被拒时，闹钟照触发、
// `AlarmReceiver` 照跑、`notify()` 照调，而 `NotificationManager.notify()` 是静默空操作 ——
// 不抛异常、不回调、logcat 一行痕迹都没有，用户只看到「到点没通知」。
// 所以这次的修复是「发之前量一次能不能发 + 在主页给用户一个能点回系统设置的入口」。
//
// 为什么值得锁：把 `canPostNotifications` 那行删掉、或把主页状态条的刷新从 onResume 拿掉，
// 编译能过、运行不崩、现有所有断言全绿，只是又退化成「用户永远不知道自己为什么收不到」。
// 这类回退没有别的防线。

{
  const helperFile = ktFiles.find((p) => path.basename(p) === 'NotificationHelper.kt');
  if (!helperFile) {
    problems.push('未找到 NotificationHelper.kt');
  } else {
    const src = stripKotlinComments(fs.readFileSync(helperFile, 'utf8'));

    // ① 判「能不能发」本身必须真的量两个开关，不能退化成 return true
    const canBody = fnBody(src, 'fun canPostNotifications(');
    if (!canBody) {
      problems.push('NotificationHelper.kt: 未找到 canPostNotifications 函数体');
    } else {
      if (!canBody.includes('areNotificationsEnabled()')) {
        problems.push('NotificationHelper.kt: canPostNotifications 没有量 areNotificationsEnabled()（App 级通知权限被关时 notify() 会被静默丢弃）');
      }
      if (!canBody.includes('NotificationManager.IMPORTANCE_NONE')) {
        problems.push('NotificationHelper.kt: canPostNotifications 没有量渠道 IMPORTANCE_NONE（用户单独关掉渠道时同样一条都发不出来）');
      }
    }

    // ② 发通知那条路径必须真的先判，且必须真的还调 notify（防「为了让守卫变绿把发送删了」）
    const notifyBody = fnBody(src, 'fun notifyDirection(');
    if (!notifyBody) {
      problems.push('NotificationHelper.kt: 未找到 notifyDirection 函数体');
    } else {
      if (!notifyBody.includes('canPostNotifications(')) {
        problems.push('NotificationHelper.kt: notifyDirection 没有先判 canPostNotifications（通知发不出去时又会变成一行日志都没有的静默失败）');
      }
      if (!/mgr\.notify\(/.test(notifyBody)) {
        problems.push('NotificationHelper.kt: notifyDirection 里没有 mgr.notify(（别为了让守卫变绿把发送本身删掉）');
      }
    }
  }

  const mainFile = ktFiles.find((p) => path.basename(p) === 'MainActivity.kt');
  if (!mainFile) {
    problems.push('未找到 MainActivity.kt');
  } else {
    const src = stripKotlinComments(fs.readFileSync(mainFile, 'utf8'));
    const onResume = fnBody(src, 'override fun onResume(');
    if (!onResume || !onResume.includes('refreshNotifyState()')) {
      problems.push('MainActivity.kt: onResume 没有刷新通知状态条（用户从系统设置页回来后，提示不会收起，也不会重新判断）');
    }
    if (!fnBody(src, 'override fun onRequestPermissionsResult(')) {
      problems.push('MainActivity.kt: 缺少 onRequestPermissionsResult（用户在通知权限框里刚点完允许，状态条不会马上变）');
    }
    const stateBody = fnBody(src, 'private fun refreshNotifyState(');
    if (!stateBody || !stateBody.includes('NotificationHelper.canPostNotifications(')) {
      problems.push('MainActivity.kt: refreshNotifyState 没有复用 NotificationHelper.canPostNotifications（主页和发送侧会慢慢说出不一样的话）');
    }

    // ③ 通知权限只主动问一次：不能退回「每次启动都弹系统权限框」那种骚扰，
    //    也不能把「用户拒绝后 App 里再无入口」又放回来（入口由上面的状态条常驻提供）
    const askBody = fnBody(src, 'private fun requestNotifyPermission(');
    if (!askBody || !askBody.includes('Prefs.isNotifyPermissionPrompted(')) {
      problems.push('MainActivity.kt: requestNotifyPermission 缺少一次性询问的判断（会变成每次启动都弹权限框骚扰，用户拒绝后更没有入口）');
    }
  }

  // ④ 权限恢复后能自动重排：即使在系统设置里开了「闹钟和提醒」而用户不回 App，
  //    这条系统广播接收器也要把降级闹钟覆盖成精准闹钟；不许被删掉或改成空实现。
  const permFile = ktFiles.find((p) => path.basename(p) === 'ExactAlarmPermissionReceiver.kt');
  if (!permFile) {
    problems.push('未找到 ExactAlarmPermissionReceiver.kt');
  } else {
    const permSrc = stripKotlinComments(fs.readFileSync(permFile, 'utf8'));
    const permBody = fnBody(permSrc, 'override fun onReceive(');
    if (!permBody || !permBody.includes('ScheduleUtils.scheduleAll(')) {
      problems.push('ExactAlarmPermissionReceiver.kt: 权限恢复广播里没有 scheduleAll（用户不回界面时，降级闹钟不会被升级成精准闹钟）');
    }
  }

  const mainLay = path.join(RES, 'layout/activity_main.xml');
  if (!fs.existsSync(mainLay)) {
    problems.push('缺少布局 layout/activity_main.xml');
  } else if (!fs.readFileSync(mainLay, 'utf8').replace(/<!--[\s\S]*?-->/g, '').includes('@+id/tvNotifyStatus')) {
    problems.push('activity_main.xml: 缺少 @+id/tvNotifyStatus（用户看不到「通知被关了」，也没有一键进设置的入口）');
  }
}

// ===========================================================================
// 闹钟续约加固守卫（双份预排 + 系统时间/时区变化重排）
// ===========================================================================
// 背景（这是本次要堵的洞）：续约原本只挂在 AlarmReceiver.handleAlarm 的
// `finally { ScheduleUtils.reschedule() }` 上。主槽位到点那一刻，如果进程被系统杀掉、
// finally 没跑，下一次的闹钟就没排上，此后再也不会响 —— **而且不报错、不崩溃、
// lint 一个字都不吭**，唯一表现是「App 从此永久静默」。这类回退没有任何别的防线：
// 把 scheduleSlot 的第二次调用删掉、把 plusDays 参数去掉、把 BootReceiver 那两个 action 删掉，
// 全部都能编译通过、现有断言全绿，只是兜底没了。
//
// 守卫分三层：
//   A. 两个方向都存在备用 requestCode（1003 / 1004），且 schedule() 真的排了两个槽位；
//      两个槽位的 plusDays / reqCode / slot 标签按**实参位置**逐个校验（不靠搜标点，
//      否则偏移写反、被一行诱饵骗过、把偏移提成常量这三种情况它都判不准）；
//   B. nextTrigger 带 plusDays 偏移，且 scheduleSlot 两个槽位共用同一套 canExact 判断；
//   C. BootReceiver 处理 TIME_SET / TIMEZONE_CHANGED，Manifest 也声明了这两个 action。
// 外加两条硬约束的反向守卫：不许用 setAlarmClock（用户明确不要系统闹钟语义），
// 以及 schedule 那行日志的前缀必须原样保留（外部脚本靠它取证）。
{
  const f = ktFiles.find((p) => path.basename(p) === 'ScheduleUtils.kt');
  if (!f) {
    problems.push('未找到 ScheduleUtils.kt');
  } else {
    const src = stripKotlinComments(fs.readFileSync(f, 'utf8'));

    // ---- A. 备用 requestCode 必须存在且取值正确 ----
    // 取值写死：1001/1002 已被主槽位占用，备用槽位若复用同一个数字，
    // PendingIntent.getBroadcast 会互相覆盖，等于只排了一个闹钟，兜底白做。
    for (const [name, want] of [['REQ_WORK_SPARE', 1003], ['REQ_HOME_SPARE', 1004]]) {
      const m = new RegExp(`const\\s+val\\s+${name}\\s*=\\s*(\\d+)`).exec(src);
      if (!m) {
        problems.push(`ScheduleUtils.kt: 未找到 ${name}（备用槽位被删掉后，主槽位 finally 没跑就永久静默）`);
      } else if (Number(m[1]) !== want) {
        problems.push(`ScheduleUtils.kt: ${name} = ${m[1]}，应为 ${want}（与主槽位 1001/1002 撞号会互相覆盖 PendingIntent）`);
      }
    }
    // 主槽位也必须还在（防「为了加备用把主槽位删了」）
    for (const [name, want] of [['REQ_WORK', 1001], ['REQ_HOME', 1002]]) {
      const m = new RegExp(`const\\s+val\\s+${name}\\s*=\\s*(\\d+)`).exec(src);
      if (!m) problems.push(`ScheduleUtils.kt: 未找到 ${name}（主槽位不见了）`);
      else if (Number(m[1]) !== want) {
        problems.push(`ScheduleUtils.kt: ${name} = ${m[1]}，应为 ${want}（改号会让系统里已存的旧闹钟对不上，且可能与备用槽位撞号）`);
      }
    }

    // ---- A2. schedule() 真的排了两个槽位，且两个槽位的实参逐个对上 ----
    const schedBody = fnBody(src, 'fun schedule(');
    if (!schedBody) {
      problems.push('ScheduleUtils.kt: 未找到 schedule() 函数体');
    } else {
      for (const name of ['REQ_WORK_SPARE', 'REQ_HOME_SPARE']) {
        if (!schedBody.includes(name)) {
          problems.push(`ScheduleUtils.kt: schedule() 里没有用到 ${name}（备用槽位没排上，等于只排了一个闹钟）`);
        }
      }
      const slots = (schedBody.match(/scheduleSlot\s*\(/g) || []).length;
      if (slots !== 2) {
        problems.push(`ScheduleUtils.kt: schedule() 只排了 ${slots} 个槽位（应为 2：主槽位 + 备用槽位）`);
      }

      // 这里按**实参位置**校验，不再在函数体里搜「, 0 ,」这种标点。搜标点有三个毛病：
      //   · 漏 —— 把主/备用偏移交换成 main→1、spare→0，两个数字都还在，守卫照样全绿；
      //   · 骗 —— 函数体里随便写一行 intArrayOf(9, 0, 9, 1, 9) 就能让它满意；
      //   · 误伤 —— 把 0 / 1 提成常量（语义完全等价、还更好读）就再也搜不到了。
      // 所以把每个 scheduleSlot(...) 的实参切出来逐个对位。下标对应 scheduleSlot 的形参顺序：
      //   3 = reqCode，6 = plusDays，8 = slot 标签。
      const ARG_REQ = 3;
      const ARG_PLUS_DAYS = 6;
      const ARG_SLOT = 8;
      const slotCalls = [];
      const callRe = /scheduleSlot\s*\(/g;
      let callMatch;
      while ((callMatch = callRe.exec(schedBody)) && slotCalls.length < 2) {
        const openIdx = callMatch.index + callMatch[0].length - 1;
        const argText = callArgText(schedBody, openIdx);
        if (argText === null) {
          problems.push('ScheduleUtils.kt: schedule() 里有个 scheduleSlot( 的括号没配对（数不出实参，就没法确认两个槽位排对了）');
          break;
        }
        slotCalls.push(splitTopLevelArgs(argText));
      }

      // 每个槽位的正确身份：偏移、requestCode、日志标签三者必须互相对得上。
      // 只要求「有一个 0 有一个 1」是不够的 —— 偏移和 requestCode / 标签错位同样会毁掉冗余：
      // 备用槽位被排成 plusDays = 0 时，它自己到点后 reschedule 会把两个槽位都算成「明天」，
      // 此后每天同一时刻双触发，冗余也就没了。
      const SLOT_SPEC = {
        0: { req: 'mainReq', label: '"main"', what: 'plusDays = 0 的主槽位' },
        1: { req: 'spareReq', label: '"spare"', what: 'plusDays = 1 的备用槽位' },
      };
      const offsets = [];

      slotCalls.forEach((args, i) => {
        const which = `schedule() 里第 ${i + 1} 个 scheduleSlot 调用`;
        if (args.length !== 9) {
          problems.push(`ScheduleUtils.kt: ${which}的实参个数不对，实有 ${args.length} 个、应为 9 个（少传或多传一个，后面的实参全部错位，排出来的就不是预期那个槽位）`);
          return;
        }
        const plusDays = resolveIntConstant(src, args[ARG_PLUS_DAYS]);
        if (plusDays === null) {
          problems.push(`ScheduleUtils.kt: ${which}的 plusDays 实参是 ${args[ARG_PLUS_DAYS]}，守卫认不出它是几（读不出偏移，就没法确认主槽位排「下一次」、备用槽位排「下一次 + 1 天」）`);
          return;
        }
        if (plusDays !== 0 && plusDays !== 1) {
          problems.push(`ScheduleUtils.kt: ${which}的 plusDays = ${plusDays}，只能是 0（主槽位）或 1（备用槽位）（两个槽位不再相差一天，主槽位没排上时备用槽位也接不上，兜底就废了）`);
          return;
        }
        offsets.push(plusDays);
        const spec = SLOT_SPEC[plusDays];
        if (args[ARG_REQ] !== spec.req) {
          problems.push(`ScheduleUtils.kt: ${spec.what}的 reqCode 实参是 ${args[ARG_REQ]}，应为 ${spec.req}（两个槽位撞同一个 requestCode 会互相覆盖 PendingIntent，等于只排了一个闹钟，兜底白做）`);
        }
        if (args[ARG_SLOT] !== spec.label) {
          problems.push(`ScheduleUtils.kt: ${spec.what}的 slot 标签实参是 ${args[ARG_SLOT]}，应为 ${spec.label}（两个槽位标签一样，线上就分不清响的是主槽位还是兜底）`);
        }
      });

      // 两个槽位的天数偏移必须恰好是 {0, 1}：一个 0 一个 1，谁都不能缺。
      if (offsets.length === 2) {
        const shown = offsets.join(' / ');
        if (!offsets.includes(0)) {
          problems.push(`ScheduleUtils.kt: 两个槽位的 plusDays 分别是 ${shown}，没有一个是 0（主槽位没排「下一次」，最近的那一次提醒直接不响，用户要等到下一天才有通知）`);
        }
        if (!offsets.includes(1)) {
          problems.push(`ScheduleUtils.kt: 两个槽位的 plusDays 分别是 ${shown}，没有一个是 1（两个闹钟同一时刻都响，每天推两条通知，备用槽位也白排了）`);
        }
      }
    }

    // ---- B. nextTrigger 的 plusDays 参数与 scheduleSlot 的共用判断 ----
    if (!/private\s+fun\s+nextTrigger\s*\(\s*hour:\s*Int\s*,\s*minute:\s*Int\s*,\s*plusDays:\s*Int\s*=\s*0\s*\)/.test(src)) {
      problems.push('ScheduleUtils.kt: nextTrigger 签名必须是 (hour, minute, plusDays: Int = 0)（没有 plusDays 就排不出「下一次 + 1 天」）');
    }
    const trigBody = fnBody(src, 'private fun nextTrigger(');
    if (!trigBody) {
      problems.push('ScheduleUtils.kt: 未找到 nextTrigger 函数体');
    } else {
      // 「今天已过就挪到明天」这段是主槽位与备用槽位共同的地基，不许被顺手带走
      if (!/timeInMillis\s*<=\s*System\.currentTimeMillis\(\)/.test(trigBody)) {
        problems.push('ScheduleUtils.kt: nextTrigger 丢失「已过点则加一天」判断（会排到一个过去时刻，闹钟立刻触发）');
      }
      if (!/if\s*\(\s*plusDays\s*>\s*0\s*\)\s*add\s*\(\s*Calendar\.DAY_OF_MONTH\s*,\s*plusDays\s*\)/.test(trigBody)) {
        problems.push('ScheduleUtils.kt: nextTrigger 没有 if (plusDays > 0) add(Calendar.DAY_OF_MONTH, plusDays)（备用槽位的天数偏移没生效）');
      }
    }

    // 真正碰 AlarmManager 的代码在 scheduleSlotAt 里（scheduleSlot 现在只是「钟点 + 偏移 →
    // 时刻」的薄封装）。这几条检查必须跟着挪过去，否则查的是一个已经没有排程代码的空壳。
    const slotBody = fnBody(src, 'private fun scheduleSlotAt(');
    if (!slotBody) {
      problems.push('ScheduleUtils.kt: 未找到 scheduleSlotAt 函数体（主/备用两个槽位应复用同一套排程逻辑）');
    } else {
      // 两个槽位必须走同一套 canExact 判断：精准 / 降级两条分支都要在
      if (!slotBody.includes('canExact')) {
        problems.push('ScheduleUtils.kt: scheduleSlotAt 没有 canExact 判断');
      }
      if (!slotBody.includes('setExactAndAllowWhileIdle(')) {
        problems.push('ScheduleUtils.kt: scheduleSlotAt 里没有 setExactAndAllowWhileIdle（有精准权限时应走精准闹钟）');
      }
      if (!slotBody.includes('setAndAllowWhileIdle(')) {
        problems.push('ScheduleUtils.kt: scheduleSlotAt 里没有 setAndAllowWhileIdle 降级分支（没有精准权限时会排不上闹钟）');
      }
      // 日志前缀是取证接口：外部脚本靠 "scheduled dir=… at h:m exact=…" 判断排程是否发生。
      // 前半段格式一个字都不许动，只允许在后面追加（现在是 slot=main / slot=spare）。
      if (!slotBody.includes('Log.i(TAG, "scheduled dir=$direction at $hour:$minute exact=$canExact')) {
        problems.push('ScheduleUtils.kt: schedule 日志前缀被改动（外部脚本靠 "scheduled dir=… at h:m exact=…" 取证，只允许在后面追加字段）');
      }
      // 两个槽位都要留下可区分的标记，否则线上分不清响的是主槽位还是兜底。
      // 标记可以是写在日志行里的字面量（slot=main / slot=spare），也可以是
      // 由 schedule() 传进来的 slot 参数 —— 只在末尾追加，前缀已经在上面锁住了。
      if (!/exact=\$canExact\s+slot=/.test(slotBody)) {
        problems.push('ScheduleUtils.kt: schedule 日志里没有追加槽位标记（形如 "... exact=$canExact slot=…"），线上分不清排的是主槽位还是备用槽位');
      }
      // scheduleSlotAt 的职责只有「把传进来的时刻放进去」。它一旦自己从"现在"重算，
      // 闹钟随身带来的应响时刻就白带了 —— 提前触发的 ROM 又会让同一天响两次。
      if (/System\.currentTimeMillis\s*\(/.test(slotBody)) {
        problems.push('ScheduleUtils.kt: scheduleSlotAt 里出现 System.currentTimeMillis()（它只该把给定时刻放进系统闹钟；从"现在"重算会让早触发的 ROM 同一天响两次）');
      }
    }
    // scheduleSlot 必须仍然是薄封装：从「钟点 + 偏移」算出时刻，再交给 scheduleSlotAt。
    // 少这一步，schedule() 排出来的就不是按偏移算好的时刻了。
    const slotWrapBody = fnBody(src, 'private fun scheduleSlot(');
    if (!slotWrapBody) {
      problems.push('ScheduleUtils.kt: 未找到 scheduleSlot 函数体（schedule() 靠它把两个槽位排出去）');
    } else if (!/scheduleSlotAt\s*\(\s*am\s*,\s*ctx\s*,\s*direction\s*,\s*reqCode\s*,\s*nextTrigger\s*\(\s*hour\s*,\s*minute\s*,\s*plusDays\s*\)\s*,/.test(slotWrapBody)) {
      problems.push('ScheduleUtils.kt: scheduleSlot 没有把 nextTrigger(hour, minute, plusDays) 的结果交给 scheduleSlotAt（排程路径断了，或者又绕回从"现在"重算）');
    }
    // 「槽位标签存在且互不相同」已经在 A2 里按实参位置校验过了（main ↔ plusDays 0、
    // spare ↔ plusDays 1），这里不再单独搜字符串 —— 按位置绑定比搜存在性严格得多。
  }

  // ---- 硬约束：不许把闹钟做成「系统闹钟」 ----
  // 用户明确不要 AlarmClockInfo 那套语义（响铃 / 全屏 / 贪睡 / 状态栏闹钟图标）。
  // setAlarmClock 编译能过、运行也「更可靠」，正因为它看起来更好，才必须拿守卫钉住。
  for (const kf of ktFiles) {
    const s = stripKotlinComments(fs.readFileSync(kf, 'utf8'));
    const rel = path.relative(ROOT, kf).replace(/\\/g, '/');
    if (/setAlarmClock\s*\(/.test(s)) {
      problems.push(`${rel}: 出现 setAlarmClock(（用户明确不要系统闹钟语义，只能 setExactAndAllowWhileIdle / setAndAllowWhileIdle）`);
    }
    if (/AlarmClockInfo/.test(s)) {
      problems.push(`${rel}: 出现 AlarmClockInfo（系统闹钟专属 API，本 App 不使用）`);
    }
  }

  // ---- C. 系统改时间 / 换时区后重排 ----
  // RTC_WAKEUP 是绝对墙钟时间：用户手改时间或跨时区飞行后，已排的闹钟会漂到错误钟点。
  // 这两个广播少了，表现就是「到点没响」或「半夜响」，同样不报错。
  {
    const bf = ktFiles.find((p) => path.basename(p) === 'BootReceiver.kt');
    if (!bf) {
      problems.push('未找到 BootReceiver.kt');
    } else {
      const bsrc = stripKotlinComments(fs.readFileSync(bf, 'utf8'));
      const body = fnBody(bsrc, 'override fun onReceive(');
      if (!body) {
        problems.push('BootReceiver.kt: 未找到 onReceive 函数体');
      } else {
        for (const [action, label] of [
          ['Intent.ACTION_TIME_CHANGED', '系统改时间（TIME_SET）'],
          ['Intent.ACTION_TIMEZONE_CHANGED', '换时区'],
        ]) {
          if (!body.includes(action)) {
            problems.push(`BootReceiver.kt: 没有处理 ${action}（${label}后已排闹钟会漂到错误钟点，到点不响）`);
          }
        }
        // 原有两条也不许被替换掉
        for (const action of ['Intent.ACTION_BOOT_COMPLETED', 'Intent.ACTION_MY_PACKAGE_REPLACED']) {
          if (!body.includes(action)) {
            problems.push(`BootReceiver.kt: 不再处理 ${action}（开机 / 应用更新后闹钟不会重排）`);
          }
        }
        if (!body.includes('ScheduleUtils.scheduleAll(')) {
          problems.push('BootReceiver.kt: onReceive 里没有 ScheduleUtils.scheduleAll（收到广播但没重排，等于没接）');
        }
      }
    }

    // Manifest 侧必须声明这两个 action，否则系统根本不会把广播投给 BootReceiver
    const manPath = path.join(ROOT, 'app/src/main/AndroidManifest.xml');
    if (!fs.existsSync(manPath)) {
      problems.push('缺少 app/src/main/AndroidManifest.xml');
    } else {
      const man = fs.readFileSync(manPath, 'utf8').replace(/<!--[\s\S]*?-->/g, '');
      const at = man.indexOf('.BootReceiver');
      const seg = at < 0 ? '' : man.slice(at, man.indexOf('</receiver>', at) + 1);
      if (!seg) {
        problems.push('AndroidManifest.xml: 未找到 BootReceiver 的 <receiver> 声明');
      } else {
        for (const action of ['android.intent.action.TIME_SET', 'android.intent.action.TIMEZONE_CHANGED']) {
          if (!seg.includes(action)) {
            problems.push(`AndroidManifest.xml: BootReceiver 的 <intent-filter> 缺少 ${action}（系统不会投递该广播，代码里处理了也不生效）`);
          }
        }
        for (const action of ['android.intent.action.BOOT_COMPLETED', 'android.intent.action.MY_PACKAGE_REPLACED']) {
          if (!seg.includes(action)) {
            problems.push(`AndroidManifest.xml: BootReceiver 的 <intent-filter> 缺少 ${action}（原有重排入口被删）`);
          }
        }
      }
    }
  }
}

// ===========================================================================
// 闹钟「按应响时刻续排」守卫（早触发不许同一天响两次 / 晚触发不许连发）
// ===========================================================================
// 背景（这是本次要堵的洞）：某些厂商 ROM 会**提前**触发闹钟（真机实测：23:25 的闹钟在
// 23:24:39.5 就响了）。老实现响完之后用 nextTrigger(hour, minute) 从"现在"算下一次：
// 那一刻「今天 23:25」还在未来 → 不加一天 → 主槽位被排成 20 秒后再响一次，同一天触发两次；
// 每次都提前触发的话会反复重触发，真正的下一次永远排不出去，备用槽位被永久压在"明天"，
// 冗余一并失效。反方向也坏：关机 / 深度休眠几天后才响时，只加一天会落在一个过去的时刻，
// AlarmManager 立刻再触发 → 连发。
//
// 修法：把「这次本该响的时刻」随 PendingIntent 一起带过去，响完按它往后推，而不是按"现在"。
// 这类改动的危险之处在于它**完全没有可见故障**：编译能过、现有断言全绿、运行也不崩，
// 区别只是「一天响一次」还是「一天响两次」，用户根本不知道该报什么。所以拿守卫钉住：
//   A. 应响时刻真的被带上了（常量 + pendingIntent 的 extra + 形参）；
//   B. scheduleSlotAt 只放「给定时刻」，不许出现 System.currentTimeMillis()（在上一段查）；
//   C. nextAfterFire 有补推循环（晚几天才响时不会排一个过去的时刻）；
//   D. rescheduleAfterFire 按 firedAtMs 推，且在"用户改过时间"时退回从现在就重算；
//   E. AlarmReceiver 读 extra、把它一路传到 finally 里的 rescheduleAfterFire，并把
//      「设定 / 被叫醒 / 通知发出」三个时刻落盘（真机上「晚十分钟」要靠这三个时刻定性）；
//   F. 主页真的把这三个时刻**和延迟**显示出来，且挂在 onResume 上刷新
//      （记下来不看等于没记；不刷新，用户看到的永远是旧数据）。
{
  const f = ktFiles.find((p) => path.basename(p) === 'ScheduleUtils.kt');
  if (!f) {
    problems.push('未找到 ScheduleUtils.kt');
  } else {
    const src = stripKotlinComments(fs.readFileSync(f, 'utf8'));

    // ---- A. 应响时刻必须随闹钟带过去 ----
    if (!/const\s+val\s+EXTRA_SCHEDULED_AT\s*=\s*"scheduled_at"/.test(src)) {
      problems.push('ScheduleUtils.kt: 缺少 const val EXTRA_SCHEDULED_AT = "scheduled_at"（闹钟不带应响时刻，响完只能从"现在"重算，提前触发的 ROM 会让同一天响两次）');
    }
    const piSigOk = /private\s+fun\s+pendingIntent\s*\(\s*ctx:\s*Context\s*,\s*direction:\s*Int\s*,\s*reqCode:\s*Int\s*,\s*triggerAt:\s*Long\s*\)/.test(src);
    if (!piSigOk) {
      problems.push('ScheduleUtils.kt: pendingIntent 签名必须是 (ctx, direction, reqCode, triggerAt: Long)（少了 triggerAt 就没法把应响时刻写进 extra）');
    }
    const piBody = fnBody(src, 'private fun pendingIntent(');
    if (!piBody) {
      problems.push('ScheduleUtils.kt: 未找到 pendingIntent 函数体');
    } else if (!/putExtra\s*\(\s*EXTRA_SCHEDULED_AT\s*,/.test(piBody)) {
      problems.push('ScheduleUtils.kt: pendingIntent 没有 putExtra(EXTRA_SCHEDULED_AT, …)（应响时刻没带上，AlarmReceiver 只能读到 0L，又退回从"现在"重算）');
    }

    // ---- C. nextAfterFire：签名（含 internal 与可注入的 nowMs）+ 补推循环 ----
    if (!/internal\s+fun\s+nextAfterFire\s*\(\s*firedAtMs:\s*Long\s*,\s*plusDays:\s*Int\s*,\s*nowMs:\s*Long\s*=\s*System\.currentTimeMillis\(\)\s*\)/.test(src)) {
      problems.push('ScheduleUtils.kt: nextAfterFire 必须是 internal fun (firedAtMs: Long, plusDays: Int, nowMs: Long = System.currentTimeMillis())（签名对不上，单测就注入不了 now，补推逻辑等于没测）');
    }
    const nafBody = fnBody(src, 'internal fun nextAfterFire(');
    if (!nafBody) {
      problems.push('ScheduleUtils.kt: 未找到 nextAfterFire 函数体（缺了它，响完只能从"现在"重算 → 提前触发会一天响两次）');
    } else {
      if (!/add\s*\(\s*Calendar\.DAY_OF_MONTH\s*,/.test(nafBody)) {
        problems.push('ScheduleUtils.kt: nextAfterFire 没有 add(Calendar.DAY_OF_MONTH, …)（按毫秒数硬加，夏令时切换日会偏一小时）');
      }
      // 补推循环：只加一天可能仍落在过去 → AlarmManager 立刻再触发 → 连发
      const whileOnNow = /while\s*\([^)]*<=\s*nowMs/.test(nafBody);
      const whileAddsDay = /while\s*\([\s\S]{0,200}?\)\s*\{[\s\S]{0,160}?add\s*\(\s*Calendar\.DAY_OF_MONTH\s*,\s*1\s*\)/.test(nafBody);
      if (!whileOnNow || !whileAddsDay) {
        problems.push('ScheduleUtils.kt: nextAfterFire 没有「一直加天直到晚于 nowMs」的补推循环（关机几天后才响时会排一个已经过去的时刻，AlarmManager 立刻再触发 → 连发好几条）');
      }
      // 循环得有上限，否则 now 给到很远的未来会转很久
      if (!/<=\s*nowMs\s*&&[^\n]*guard\s*</.test(nafBody)) {
        problems.push('ScheduleUtils.kt: nextAfterFire 的补推循环没有次数上限（万一 now 给到很远的未来，循环会一直转下去）');
      }
    }

    // ---- D. rescheduleAfterFire：按 firedAtMs 推，改过时间则退回从现在就重算 ----
    if (!/fun\s+rescheduleAfterFire\s*\(\s*ctx:\s*Context\s*,\s*direction:\s*Int\s*,\s*firedAtMs:\s*Long\s*\)/.test(src)) {
      problems.push('ScheduleUtils.kt: 未找到 fun rescheduleAfterFire(ctx: Context, direction: Int, firedAtMs: Long)（响完之后没有"按应响时刻续排"的入口）');
    }
    const rafBody = fnBody(src, 'fun rescheduleAfterFire(');
    if (!rafBody) {
      problems.push('ScheduleUtils.kt: 未找到 rescheduleAfterFire 函数体');
    } else {
      if (!/nextAfterFire\s*\(\s*firedAtMs\b/.test(rafBody)) {
        problems.push('ScheduleUtils.kt: rescheduleAfterFire 没有拿 firedAtMs 调 nextAfterFire（从"现在"重算 = 提前触发时同一天会响两次，这次修复就白做了）');
      }
      // 用户在这中间改了提醒时间（23:25 → 07:30）时必须从现在就重算，
      // 否则下一次会被排到"明天 07:30"，把今天 07:30 白丢一天。
      if (!/HOUR_OF_DAY/.test(rafBody) || !/Calendar\.MINUTE/.test(rafBody) || !/nextTrigger\s*\(/.test(rafBody)) {
        problems.push('ScheduleUtils.kt: rescheduleAfterFire 没有「先比一下应响时刻的钟点、不一致就从现在重算」那条分支（用户改了提醒时间后，下一次会被排到明天，白丢一天）');
      }
      if (!/canScheduleExactAlarms\s*\(/.test(rafBody)) {
        problems.push('ScheduleUtils.kt: rescheduleAfterFire 没有 canExact 判断（响完这一次之后，降级/精准闹钟就不一致了）');
      }
      // 两个槽位都得排上，而且标签不能撞车 —— 按 scheduleSlotAt 的实参位置看，
      // 下标 4 = trigger、6 = slot 标签（形参顺序：am, ctx, direction, reqCode, trigger, canExact, slot）。
      const slotAtCalls = [];
      const slotAtRe = /scheduleSlotAt\s*\(/g;
      let sm;
      while ((sm = slotAtRe.exec(rafBody))) {
        const openIdx = sm.index + sm[0].length - 1;
        const inner = callArgText(rafBody, openIdx);
        if (inner === null) break;
        slotAtCalls.push(splitTopLevelArgs(inner));
      }
      if (slotAtCalls.length !== 2) {
        problems.push(`ScheduleUtils.kt: rescheduleAfterFire 里只排了 ${slotAtCalls.length} 个槽位（应为 2：主槽位 + 备用槽位）（少排一个，冗余兜底就没了）`);
      } else {
        const labels = [];
        slotAtCalls.forEach((args, i) => {
          const which = `rescheduleAfterFire 里第 ${i + 1} 个 scheduleSlotAt 调用`;
          if (args.length !== 7) {
            problems.push(`ScheduleUtils.kt: ${which}的实参个数不对，实有 ${args.length} 个、应为 7 个（am, ctx, direction, reqCode, trigger, canExact, slot）`);
            return;
          }
          if (/^-?\d+$/.test(args[4])) {
            problems.push(`ScheduleUtils.kt: ${which}的 trigger 实参是写死的数字 ${args[4]}（闹钟会永远指向那一刻，之后再也不往前走）`);
          }
          const label = /^"([^"]*)"$/.exec(args[6]);
          labels.push(label ? label[1] : args[6]);
        });
        const uniq = [...new Set(labels)].sort();
        if (uniq.length !== 2 || uniq[0] !== 'main' || uniq[1] !== 'spare') {
          problems.push(`ScheduleUtils.kt: rescheduleAfterFire 两个槽位的标签是 ${labels.join(' / ')}，应恰好是 main / spare 各一个（标签撞车就分不清响的是主槽位还是兜底）`);
        }
      }
    }
  }

  // ---- E. AlarmReceiver 侧：读两个时刻 → 传参 → finally 里按「应响时刻」续排 → 落盘 ----
  const af = ktFiles.find((p) => path.basename(p) === 'AlarmReceiver.kt');
  if (!af) {
    problems.push('未找到 AlarmReceiver.kt');
  } else {
    const asrc = stripKotlinComments(fs.readFileSync(af, 'utf8'));
    const recvBody = fnBody(asrc, 'override fun onReceive(');
    if (!recvBody) {
      problems.push('AlarmReceiver.kt: 未找到 onReceive 函数体');
    } else {
      if (!/getLongExtra\s*\(\s*ScheduleUtils\.EXTRA_SCHEDULED_AT\s*,/.test(recvBody)) {
        problems.push('AlarmReceiver.kt: onReceive 没有 getLongExtra(ScheduleUtils.EXTRA_SCHEDULED_AT, …)（读不到应响时刻，响完只能从"现在"重算 → 提前触发会一天响两次）');
      }
    }

    // ★ 本轮最容易犯、后果最严重的一条：finally 里续排必须用 intendedAt，不许用 wokeAt。
    // 拿叫醒时刻去续排 = 把「早触发导致一天响两次」那个 bug 原样装回去，而且完全没有
    // 可见症状（不崩、不报错、现有断言全绿）。所以按实参位置取，不搜名字。
    const rafRe = /ScheduleUtils\.rescheduleAfterFire\s*\(/g;
    const rafMatch = rafRe.exec(asrc);
    if (!rafMatch) {
      problems.push('AlarmReceiver.kt: 找不到 ScheduleUtils.rescheduleAfterFire( 调用（响完之后没人排下一次 → 只响一次就永久静默）');
    } else {
      const rafArgs = splitTopLevelArgs(
        callArgText(asrc, rafMatch.index + rafMatch[0].length - 1) || ''
      );
      if (rafArgs.length !== 3) {
        problems.push(`AlarmReceiver.kt: rescheduleAfterFire(...) 传了 ${rafArgs.length} 个实参，应为 3 个（context, direction, intendedAt）`);
      } else if (rafArgs[2] !== 'intendedAt') {
        problems.push(`AlarmReceiver.kt: rescheduleAfterFire 的第 3 个实参是 ${rafArgs[2]}，应为 intendedAt 应响时刻（拿叫醒时刻 wokeAt 去续排，等于把「早触发导致同一天响两次」那个 bug 装回去：提前触发的 ROM 会把下一次排成 20 秒后再响一次）`);
      }
      if (!/finally\s*\{[^}]*ScheduleUtils\.rescheduleAfterFire\(/.test(asrc)) {
        problems.push('AlarmReceiver.kt: rescheduleAfterFire 不在 finally 里（0 条路线提前 return 会把下一次闹钟一起跳过，此后永久静默）');
      }
    }

  }
}

// ===========================================================================
// 到点通知文案守卫（docs/notification-copy-spec.md 的落地钉子）
// ===========================================================================
// 背景：真机三条投诉 + 一条补充 —— ① 锁屏没有色带；② 锁屏显示「全程19.3公里」（对通勤前看一眼
// 没有意义）；③ 展开态把 title 里的路线名和耗时念了第二遍；④ 折叠态和展开态都看不到「上班/下班」。
// 改版把「谁 + 多久」钉在 title、「多难受」钉在折叠态、「其他选项 + 堵在哪」钉在展开态。
//
// 这类改动最容易被**下一次**顺手推翻，而且推翻之后编译能过、跑起来也不崩、现有断言还全绿，
// 只有用户的四条意见原封不动地回来。所以拿守卫钉住这五条：
//   1. title 必须带方向标签（方向钉在第 1 个字段，被系统省略时永远轮不到它），
//      且 buildNotificationContent 整段不许再出现 emoji(（折叠态已有「状态词 + 色带」两个颜色信号）；
//   2. 折叠态正文必须带折叠态格数常量 + **两个**半角空格，且不许再出现「全程{km}」；
//   3. 折叠态状态函数用 statusShort 统一「状态 · 里程」句式（允许拉 worstCongestedRoad 的路名，但不许调 statusLine）；
//   4. 折叠态格数必须等于产品定的 4（与设备宽度无关，换机型不重新标定）；
//   5. 反向：旧三行格式 / 按宽度裁字段的常量必须绝迹（留着就是留了半条废弃路径）。
{
  const f = ktFiles.find((p) => path.basename(p) === 'TrafficUtils.kt');
  if (!f) {
    problems.push('未找到 TrafficUtils.kt');
  } else {
    const src = stripKotlinComments(fs.readFileSync(f, 'utf8'));

    // ---- 4. 折叠态格数常量必须等于 4 ----
    // 4 是产品定的「锁屏看几段」的粒度，与设备无关；换机型不重新标定，也不做宽度判定。
    if (!/const\s+val\s+NOTIF_BAND_CELLS_COLLAPSED\s*=\s*4(?![0-9])/.test(src)) {
      problems.push('TrafficUtils.kt: NOTIF_BAND_CELLS_COLLAPSED 必须等于 4（产品定的锁屏分段粒度，不是设备宽度的推算结果）');
    }
    // 展开态 14 格是另一回事，别被顺手改成 4（那会让色带看不出「哪一段红」）
    if (!/const\s+val\s+NOTIF_BAND_CELLS\s*=\s*14(?![0-9])/.test(src)) {
      problems.push('TrafficUtils.kt: 展开态色带格数 NOTIF_BAND_CELLS 必须保持 14（产品定的展开态分段粒度，与设备无关；别和折叠态的 4 混成一个常量）');
    }
    // ---- 4b. 展开态多路线行不许再拼「最堵{路名}」 ----
    // 一行里已有四个固定字段，第五个字段既读不出来、又是最先被系统省略的尾段；
    // 路名只在单条路线时才有意义。与设备宽度无关。
    const rowLineBody = fnBody(src, ' fun notifRowLine(');
    if (!rowLineBody) {
      problems.push('TrafficUtils.kt: 未找到 private fun notifRowLine（展开态多路线行就是它拼的；找不到说明有人改名或删了）');
    } else if (rowLineBody.includes('最堵')) {
      problems.push('TrafficUtils.kt: notifRowLine 又在拼「最堵{路名}」了（多路线行只给四个固定字段；路名只在单条路线的 statusLine 里给）');
    }
    // ---- 4c. 四级配色：拥堵（橙）与严重拥堵（红）必须可区分 ----
    const emojiBody = fnBody(src, 'fun bandEmoji(');
    if (!emojiBody) {
      problems.push('TrafficUtils.kt: 未找到 fun bandEmoji（通知色带的状态映射）');
    } else {
      if (!/"拥堵"\s*->\s*"🟧"/.test(emojiBody)) {
        problems.push('TrafficUtils.kt: bandEmoji 的「拥堵」必须映射到 🟧（高德四级配色，与严重拥堵区分）');
      }
      if (!/"严重拥堵"\s*->\s*"🟥"/.test(emojiBody)) {
        problems.push('TrafficUtils.kt: bandEmoji 的「严重拥堵」必须映射到 🟥（高德四级配色，与拥堵区分）');
      }
    }

    const body = fnBody(src, 'fun buildNotificationContent(');
    if (!body) {
      problems.push('TrafficUtils.kt: 未找到 buildNotificationContent 函数体');
    } else {
      // ---- 1. title：方向打头 ----
      const titleLine = (/(?:^|\n)\s*val\s+title\s*=\s*([^\n]*)/.exec(body) || [])[1];
      if (titleLine == null) {
        problems.push('TrafficUtils.kt: buildNotificationContent 里找不到 `val title = …`（title 是唯一在折叠态和展开态都渲染的槽位，方向只能放它）');
      } else if (!/dirLabel/.test(titleLine)) {
        problems.push('TrafficUtils.kt: title 没有方向标签（用户第 4 条意见就是「不知道上班还是下班」；方向写不进 contentText —— 展开态里 contentText 不渲染，写了也只有锁屏能看到）');
      }
      // ---- 1'. 整段不许再出现状态 emoji ----
      if (/emoji\s*\(/.test(body)) {
        problems.push('TrafficUtils.kt: buildNotificationContent 里又出现 emoji( 了（折叠态第二行已经有「状态词 + 色带」两个颜色信号，标题再来一个是第三个）');
      }

      // ---- 2. 折叠态正文：4 格色带 + 两个半角空格，且不许再出现「全程{km}」 ----
      if (!/NOTIF_BAND_CELLS_COLLAPSED/.test(body)) {
        problems.push('TrafficUtils.kt: 折叠态正文没有用 NOTIF_BAND_CELLS_COLLAPSED（锁屏色带必须在，这是用户第 1 条意见）');
      }
      if (!/" {2}"/.test(body)) {
        problems.push('TrafficUtils.kt: 折叠态正文里找不到「两个半角空格」字面量（emoji 自带左右留白不均匀，紧贴一个空格时色带和汉字会粘在一起；规格 §4 要求硬编码两个半角空格）');
      }
      if (/formatMeters\s*\(\s*recommended\.distanceMeters\s*\)/.test(body) || body.includes('全程')) {
        problems.push('TrafficUtils.kt: 折叠态正文又出现「全程{km}」了（用户原话：公里数对于通勤前看一眼路况来说是没有意义；总里程只在详情页保留）');
      }
      if (!/statusShort\s*\(/.test(body)) {
        problems.push('TrafficUtils.kt: buildNotificationContent 没有用 statusShort( 拼折叠态正文（折叠态与展开态要说的话不一样，不能又退回 statusLine）');
      }
    }

    // ---- 3. 折叠态状态函数（statusShort）：改用「状态 · 里程」统一句式，路名由 worstCongestedRoad 拉来 ----
    // 用户拍板：缓行与拥堵统一「状态 · 里程」，删「堵」字。折叠态这行现在**允许**带路名（拥堵时）。
    // 所以要保留的钉子：① 用 label( 取状态词（畅通→顺畅）；② 不得调用 statusLine(（它会带「最堵{路名}」且折叠态放不下）；
    // ③ 用 worstCongestedRoad 拉路名（这是新句式的来源，不是违规）。
    const shortBody = fnBody(src, ' fun statusShort(');
    if (!shortBody) {
      problems.push('TrafficUtils.kt: 未找到 private fun statusShort（折叠态正文的状态词+里程就是它拼的；找不到说明有人把它改名或删了）');
    } else {
      if (/label\s*\(/.test(shortBody) === false) {
        problems.push('TrafficUtils.kt: statusShort 没有用 label( 取状态词（畅通必须显示成「顺畅」，直接拼 worstStatus 会让折叠态和详情页说出不一样的话）');
      }
      if (/statusLine\s*\(/.test(shortBody)) {
        problems.push('TrafficUtils.kt: statusShort 调用了 statusLine(（它必然带「最堵{路名}」，折叠态放不下；statusLine 保留给详情页和单条路线的展开态）');
      }
      if (!/worstCongestedRoad/.test(shortBody)) {
        problems.push('TrafficUtils.kt: statusShort 没有用 worstCongestedRoad 拉路名（统一句式下，有拥堵里程时要在状态词后紧跟路名+里程）');
      }
      if (/堵/.test(shortBody)) {
        problems.push('TrafficUtils.kt: statusShort 又出现「堵」字了（统一句式是「状态 · 里程」，状态词已说明这串数字是什么，不要再补「堵」）');
      }
    }

    // ---- 3b. 多路线行（notifRowLine）与单路线行（notifSingleLine）的「堵」字守卫 ----
    // 多路线行：禁「堵」、禁「最堵」（对比表不逐条报路名，也不重复状态词之外的修饰）。
    // 单路线行：只许「堵」出现在字面量「全程没有堵点」里（那是唯一合法的「堵」字出处）。
    const rowBody = fnBody(src, ' fun notifRowLine(');
    if (!rowBody) {
      problems.push('TrafficUtils.kt: 未找到 private fun notifRowLine（展开态多路线行就是它拼的）');
    } else if (/堵/.test(rowBody)) {
      problems.push('TrafficUtils.kt: notifRowLine 又出现「堵」字了（多路线行统一「{名} {n}分 {状态} {里程}」，不写「堵」）');
    }
    const singleBody = fnBody(src, ' fun notifSingleLine(');
    if (!singleBody) {
      problems.push('TrafficUtils.kt: 未找到 private fun notifSingleLine（展开态单路线行就是它拼的）');
    } else if (singleBody.replace('全程没有堵点', '').includes('堵')) {
      problems.push('TrafficUtils.kt: notifSingleLine 出现了「全程没有堵点」之外的「堵」字（除全通畅确认句外，其余走 statusShort 不应有「堵」）');
    }

    // ---- 5. 反向：旧三行格式必须绝迹 ----
    const retired = [
      ['NOTIF_ROUTE_LINES', '三行格式的「每条几行」开关（现在是「按 shown.size 分流」，不再有这个开关）'],
      ['nameLine(', '三行格式的第 1 行「路线名 + 最堵路名」'],
      ['metricLine(', '三行格式的第 2 行「耗时 + 状态 + 拥堵」'],
      ['compactLine(', '旧的两行退版格式（一条路线一行说明，会折行）'],
      ['NOTIF_ROW_LINE_MAX_WIDTH', '按设备宽度裁字段的旧常量（通知链不做任何宽度判定，格数是产品粒度）'],
    ];
    for (const g of ktFiles.concat(testKt)) {
      const gs = stripKotlinComments(fs.readFileSync(g, 'utf8'));
      const rel = path.relative(ROOT, g).replace(/\\/g, '/');
      for (const [sym, why] of retired) {
        if (gs.includes(sym)) {
          problems.push(`${rel}: 仍残留 ${sym}（${why}；两行格式已取代它，留着就是留了半条旧路径）`);
        }
      }
    }
  }
}

// ===========================================================================
// 主页减法回潮守卫（「上次提醒」与主页 Key 状态行彻底删除）
// ===========================================================================
// 产品已拍板：主页不再展示「上次提醒」三时刻（排查性质），也不再展示高德 Key 状态行
// （红字与灰字一起撤，Key 只在设置页配置）。删除后最怕的是后续有人「顺手加回来」，
// 且加回来之后编译能过、现有断言全绿。这里用否定守卫钉死：
//   1. 主源 .kt 与全部 res/*.xml 里不得再出现 tvLastFire / tvKeyStatus / last_fire_* /
//      LastFireRecord / recordFire / refreshLastFire / get/setLastFireRecord；
//   2. strings.xml 不得再有名为 no_key 的 string，源码不得再引用 R.string.no_key
//      （必须精确串名匹配，子串会误伤仍保留的 poi_no_key / route_edit_no_key / saved_no_key）；
// 同时用正向守卫确认「设置页仍在用 key_status_configured」没被一起误删。
// 扫描范围只含 ktFiles + xmls，绝不扫 static_check.js 自身与 docs —— 否则守卫里的这些
// 字符串常量会让自己误报。
{
  const removedTokens = [
    ['tvLastFire', '主页「上次提醒」行'],
    ['tvKeyStatus', '主页高德 Key 状态行'],
    ['last_fire_', '上次提醒三时刻的 Prefs 键'],
    ['LastFireRecord', '上次提醒三时刻的数据类'],
    ['recordFire', '上次提醒的落盘函数'],
    ['refreshLastFire', '主页刷新上次提醒的函数'],
    ['getLastFireRecord', '上次记录的读方法'],
    ['setLastFireRecord', '上次记录的写方法'],
  ];
  const scanFiles = ktFiles.concat(xmls);
  for (const f of scanFiles) {
    const src = fs.readFileSync(f, 'utf8');
    const rel = path.relative(ROOT, f).replace(/\\/g, '/');
    for (const [tok, why] of removedTokens) {
      if (src.includes(tok)) {
        problems.push(`${rel}: 仍残留 ${tok}（${why} 已按产品决策删除，不得回潮）`);
      }
    }
  }

  // no_key 必须精确匹配串名与 R.string 引用；子串匹配会误伤仍保留的
  // poi_no_key / route_edit_no_key / saved_no_key。
  if (/<string\s+name="no_key"/.test(stringsXml)) {
    problems.push('strings.xml: 仍残留 <string name="no_key">（主页 Key 状态行已删除；poi_no_key / route_edit_no_key / saved_no_key 保留）');
  }
  for (const f of ktFiles) {
    const src = fs.readFileSync(f, 'utf8');
    if (/R\.string\.no_key\b/.test(src)) {
      problems.push(`${path.relative(ROOT, f).replace(/\\/g, '/')}: 仍引用 R.string.no_key（主页 Key 状态行已删除）`);
    }
  }

  // 正向守卫：key_status_configured 必须仍在，且设置页仍在用（SettingsActivity.kt 的 Key 摘要）。
  if (!/<string\s+name="key_status_configured"/.test(stringsXml)) {
    problems.push('strings.xml: 缺少 key_status_configured（设置页「高德 Key」分组还要用它显示掩码 Key）');
  }
  const settings = ktFiles.find((p) => path.basename(p) === 'SettingsActivity.kt');
  if (!settings) {
    problems.push('未找到 SettingsActivity.kt（无法确认 key_status_configured 仍被设置页使用）');
  } else if (!/R\.string\.key_status_configured\b/.test(fs.readFileSync(settings, 'utf8'))) {
    problems.push('SettingsActivity.kt: 不再引用 R.string.key_status_configured（设置页的 Key 摘要被误删）');
  }
}

// ===========================================================================
// 复制为新路线守卫（通用复制按钮，不分方向：复制 -> 编辑页 -> 另存）
// ===========================================================================
// 复制绝不传 route_id（否则编辑页 editingId 非 null → save() 走 update 覆盖源路线），
// 靠 copy_points / copy_name 把点序列与名称带进编辑页。这类「误带 route_id」的回归
// 编译能过、其余断言全绿，但会静默覆盖用户数据，所以用守卫把按钮/接线/函数体钉死。
{
  const mainSrc = ktFiles.find((p) => path.basename(p) === 'MainActivity.kt');
  const mainRaw = mainSrc ? fs.readFileSync(mainSrc, 'utf8') : '';
  const s = stripKotlinComments(mainRaw);
  const copyBody = fnBody(s, 'private fun copyRoute');
  if (copyBody == null) {
    problems.push('MainActivity.kt: 缺少 copyRoute()（复制为新路线的实现不存在）');
  } else {
    if (/putExtra\(\s*"route_id"/.test(copyBody)) {
      problems.push('MainActivity.kt: copyRoute() 不得 putExtra("route_id")（会覆盖源路线，必须另存为新路线）');
    }
    if (!/copy_points/.test(copyBody) || !/copy_name/.test(copyBody)) {
      problems.push('MainActivity.kt: copyRoute() 必须同时带 copy_points 与 copy_name');
    }
  }
  // 条目按钮来自 ItemRouteBinding（ib.btnCopy），不是 Activity 的 binding.btnCopy
  if (!/\bbtnCopy\s*\.\s*setOnClickListener/.test(s)) {
    problems.push('MainActivity.kt: btnCopy 未接线（复制按钮存在但没绑点击）');
  }
  const itemSrc = path.join(RES, 'layout/item_route.xml');
  if (!fs.existsSync(itemSrc) || !fs.readFileSync(itemSrc, 'utf8').includes('@+id/btnCopy')) {
    problems.push('item_route.xml: 缺少 @+id/btnCopy（候选路线行没有复制按钮）');
  }
  if (!/<string\s+name="btn_copy"/.test(stringsXml)) {
    problems.push('strings.xml: 缺少 btn_copy');
  }
  const editSrc = ktFiles.find((p) => path.basename(p) === 'RouteEditActivity.kt');
  const e = editSrc ? stripKotlinComments(fs.readFileSync(editSrc, 'utf8')) : '';
  if (!/EXTRA_COPY_POINTS\s*=\s*"copy_points"/.test(e)) {
    problems.push('RouteEditActivity.kt: 缺少 EXTRA_COPY_POINTS = "copy_points"（勿复用 EXTRA_POINTS，那是行程单回传协议）');
  }
  if (!/EXTRA_COPY_NAME\s*=\s*"copy_name"/.test(e)) {
    problems.push('RouteEditActivity.kt: 缺少 EXTRA_COPY_NAME = "copy_name"');
  }
  if (!/getSerializableExtra\(\s*EXTRA_COPY_POINTS\s*\)/.test(e)) {
    problems.push('RouteEditActivity.kt: copyPointsFromIntent 未读取 EXTRA_COPY_POINTS');
  }
}

// ===========================================================================
// 主页起终点按需显示守卫（不常驻；同方向路线真不一样时才逐条显示）
// ===========================================================================
// 起终点只有「同方向里几条路线真的不一样」时才带信息：全部一致时它是一列全都相同的值，
// 分组标题「上班 / 下班」已经说清两头是哪儿，再写一遍只是多占一行；1 条时同理。
// 路径文字必须统一走 R.string.route_path_format，不许写死 "${originText} → ${destText}"：
// 写死的拼接一旦在某处漏改，各卡片之间的格式就会分家。
{
  const mainSrc = ktFiles.find((p) => path.basename(p) === 'MainActivity.kt');
  const s = mainSrc ? stripKotlinComments(fs.readFileSync(mainSrc, 'utf8')) : '';
  if (/\$\{[^}]*originText[^}]*\}\s*→\s*\$\{[^}]*destText[^}]*\}/.test(s)) {
    problems.push('MainActivity.kt: 仍有写死的 "${originText} → ${destText}" 拼接（应统一用 getString(R.string.route_path_format, …)）');
  }
  if (!/R\.string\.route_path_format/.test(s)) {
    problems.push('MainActivity.kt: 未使用 R.string.route_path_format（卡片路径必须用统一格式串）');
  }
  if (!/<string\s+name="route_path_format"/.test(stringsXml)) {
    problems.push('strings.xml: 缺少 route_path_format');
  }
  // 起终点按需显示：去重后种类 > 1 才逐条显示（不再是「全部一致时折叠成一行」）
  if (!/distinct\(\)\.size\s*>\s*1/.test(s)) {
    problems.push('MainActivity.kt: 缺少「起终点不一致才显示」判定（distinct().size > 1）');
  }
  // 分组级路径行已删除：layout 里不得再出现 tvWorkPath / tvHomePath（防回潮）
  const mainLay = path.join(RES, 'layout/activity_main.xml');
  if (fs.existsSync(mainLay)) {
    const lay = fs.readFileSync(mainLay, 'utf8');
    for (const id of ['tvWorkPath', 'tvHomePath']) {
      if (lay.includes(`@+id/${id}`)) problems.push(`activity_main.xml: 仍存在 @+id/${id}（分组级路径行已删除，起终点不再常驻显示，不得回潮）`);
    }
  }
}

// ===========================================================================
// 编辑页标题守卫（新增 / 编辑两态，标题文案必须走 strings.xml）
// ===========================================================================
// 标题只表示状态，不跟随方向单选。文案写死在代码里不会进 strings.xml，翻译的人看不到，
// 换语言时这一页会突兀地留一句中文，且没有任何编译/运行期提示。
{
  const f = ktFiles.find((p) => path.basename(p) === 'RouteEditActivity.kt');
  if (!f) {
    problems.push('未找到 RouteEditActivity.kt');
  } else {
    const src = stripKotlinComments(fs.readFileSync(f, 'utf8'));
    // ① 去注释后的代码里不许出现这两个标题字面量：文案只能活在 strings.xml
    for (const lit of ['"新增路线', '"编辑「']) {
      if (src.includes(lit)) {
        problems.push(`RouteEditActivity.kt: 标题仍有硬编码字面量 ${lit}…（文案必须走 strings.xml 的 route_edit_title_new / route_edit_title_edit）`);
      }
    }
    // ② 正面要求两态标题都来自 strings.xml（写成空串或别的东西绕不过去）
    if (!/R\.string\.route_edit_title_new/.test(src) ||
        !/R\.string\.route_edit_title_edit/.test(src)) {
      problems.push('RouteEditActivity.kt: 未同时引用 R.string.route_edit_title_new 与 route_edit_title_edit（新增 / 编辑两态标题）');
    }
  }
}

// ===========================================================================
// 路线名 8 字上限守卫（录入侧硬限制 + hint 文案一致）
// ===========================================================================
// 名称会进通知 title 与多路线行；多路线行一行约 19.5 字、固定部分占约 13 字，
// 留给名字约 6 字，8 字是极限，超长会把拥堵里程挤出行外。
// 三处必须一致：integers.xml 的执行上限、布局的 maxLength 引用、hint 的说明数字。
{
  const integersPath = path.join(RES, 'values/integers.xml');
  let maxValue = null;
  if (!fs.existsSync(integersPath)) {
    problems.push('缺少 values/integers.xml（路线名上限 route_name_max 的定义文件）');
  } else {
    const im = fs.readFileSync(integersPath, 'utf8').match(/<integer\s+name="route_name_max"\s*>\s*(\d+)\s*<\/integer>/);
    if (!im) problems.push('integers.xml: 缺少 <integer name="route_name_max">');
    else maxValue = im[1];
  }
  const editLayPath = path.join(RES, 'layout/activity_route_edit.xml');
  if (fs.existsSync(editLayPath)) {
    const etNameTag = elementTag(fs.readFileSync(editLayPath, 'utf8'), 'etName');
    if (!etNameTag) {
      problems.push('activity_route_edit.xml: 找不到 etName');
    } else if (!etNameTag.includes('android:maxLength="@integer/route_name_max"')) {
      problems.push('activity_route_edit.xml: etName 缺少 android:maxLength="@integer/route_name_max"（路线名会无上限）');
    }
  }
  const hintMatch = stringsXml.match(/<string\s+name="hint_name"\s*>([^<]*)<\/string>/);
  if (!hintMatch) {
    problems.push('strings.xml: 缺少 hint_name');
  } else if (maxValue != null) {
    const num = hintMatch[1].match(/(\d+)\s*个字/);
    if (!num) {
      problems.push('strings.xml: hint_name 未写明「N 个字」的路线名上限');
    } else if (num[1] !== maxValue) {
      problems.push(`strings.xml: hint_name 写的上限 ${num[1]} 与 integers.xml route_name_max=${maxValue} 不一致`);
    }
  }
}

// ===========================================================================
// 用户可见文案 / 按钮接线守卫（Key 引导重构后新增）
// ===========================================================================
// 这些回归都「编译能过、现有断言全绿」，只是用户看到的是死按钮、假链接或内部黑话：
//   1. 用户可见 <string> 不得出现 mock / 注入等内部概念；
//   2. 教程弹窗三个按钮必须接线，官网必须真的能打开浏览器；
//   3. 填 Key 弹窗只允许取消 / 保存两个按钮；
//   4. 设置页分组标题不得与自己的条目标题重复；
//   5. 详情页必须有能点的返回控件。
{
  const banned = ['模拟数据', '编译期注入', '清空后仍会使用', 'App 内 Key', '非真实路况'];
  for (const f of xmls) {
    const src = fs.readFileSync(f, 'utf8');
    for (const m of src.matchAll(/<string[^>]*>([\s\S]*?)<\/string>/g)) {
      for (const word of banned) {
        if (m[1].includes(word)) {
          problems.push(`${path.relative(ROOT, f).replace(/\\/g, '/')}: 用户可见文案含内部概念「${word}」`);
        }
      }
    }
  }

  const dlgFile = ktFiles.find((p) => path.basename(p) === 'SettingsDialogs.kt');
  const dlgSrc = dlgFile ? fs.readFileSync(dlgFile, 'utf8') : '';
  const guideLay = fs.readFileSync(path.join(RES, 'layout/dialog_key_guide.xml'), 'utf8');
  // 官网入口与两个复制图标都必须接线；官网入口是文字链接，不是按钮
  for (const id of ['btnCopyPackage', 'btnCopySha1', 'tvOpenSite']) {
    if (!guideLay.includes(`@+id/${id}`)) problems.push(`dialog_key_guide.xml: 缺少 @+id/${id}`);
    if (!dlgSrc.includes(`R.id.${id}`)) problems.push(`SettingsDialogs: R.id.${id} 未接线（死按钮）`);
  }
  const siteTag = elementTag(guideLay, 'tvOpenSite');
  if (!siteTag) {
    problems.push('dialog_key_guide.xml: 找不到官网入口 tvOpenSite');
  } else {
    if (!/^<TextView[\s>]/.test(siteTag)) {
      problems.push('dialog_key_guide.xml: 官网入口必须是普通 TextView 文字链接，不能做成按钮');
    }
    for (const attr of [
      'android:text="@string/key_guide_site"',
      'android:textColor="?attr/colorPrimary"',
      'android:clickable="true"',
      '?android:attr/selectableItemBackground'
    ]) {
      if (!siteTag.includes(attr)) problems.push(`dialog_key_guide.xml: 官网文字链接缺少 ${attr}`);
    }
  }
  if (/TonalButton/.test(guideLay)) {
    problems.push('dialog_key_guide.xml: 教程弹窗里出现按钮形态的官网入口（TonalButton）');
  }
  for (const name of ['key_guide_link', 'key_guide_site']) {
    const m = stringsXml.match(new RegExp(`<string\\s+name="${name}"\\s*>([\\s\\S]*?)</string>`));
    if (!m) {
      problems.push(`strings.xml: 缺少 ${name}`);
    } else if (!m[1].includes('<u>') || !m[1].includes('</u>')) {
      problems.push(`strings.xml: ${name} 必须是带下划线的文字链接（用 <u> 包裹）`);
    }
  }
  if (!/Intent\(Intent\.ACTION_VIEW/.test(dlgSrc) ||
      !/Uri\.parse\(\s*["']https:\/\/lbs\.amap\.com/.test(dlgSrc)) {
    problems.push('SettingsDialogs: 官网不是真链接（需要 ACTION_VIEW + https://lbs.amap.com）');
  }
  if (!/resolveActivity\(/.test(dlgSrc)) {
    problems.push('SettingsDialogs: 打开官网前没有 resolveActivity 守卫（无浏览器时会崩）');
  }

  for (const f of [dlgFile, ktFiles.find((p) => path.basename(p) === 'SettingsActivity.kt')]) {
    if (!f) continue;
    const s = fs.readFileSync(f, 'utf8');
    if (/setNeutralButton|R\.string\.(amap_key_clear|map_key_clear)/.test(s)) {
      problems.push(`${path.basename(f)}: 填 Key 弹窗出现第三个按钮（只允许取消 / 保存）`);
    }
  }

  const catKeys = (stringsXml.match(/<string name="settings_cat_keys">([^<]*)<\/string>/) || [])[1];
  const itemTitles = ['settings_amap_key', 'settings_map_key'].map(
    (n) => (stringsXml.match(new RegExp(`<string name="${n}">([^<]*)</string>`)) || [])[1]
  );
  if (catKeys && itemTitles.includes(catKeys)) {
    problems.push('strings.xml: 设置页「高德 Key」分组标题与自己的条目标题重复');
  }

  const detailLay = fs.readFileSync(path.join(RES, 'layout/activity_route_detail.xml'), 'utf8');
  const detailKtFile = ktFiles.find((p) => path.basename(p) === 'RouteDetailActivity.kt');
  const detailKt = detailKtFile ? fs.readFileSync(detailKtFile, 'utf8') : '';
  if (!detailLay.includes('@+id/btnBack')) problems.push('activity_route_detail.xml: 缺少返回控件 btnBack');
  if (!/R\.id\.btnBack[\s\S]{0,120}finish\(\)/.test(detailKt)) {
    problems.push('RouteDetailActivity.kt: btnBack 未接线 finish()（详情页没有返回）');
  }
}

console.log(`扫描：${ktFiles.length} 个主源 .kt，${testKt.length} 个测试 .kt，${layouts.length} 个 layout`);
if (problems.length === 0) console.log('✅ 静态自检通过：R.* / binding.* / AmapClient 调用签名 / SDK 原生相机路径 / 日志脱敏 全部无问题');
else {
  console.error(`❌ 发现 ${problems.length} 个问题：`);
  problems.forEach((p) => console.error('  - ' + p));
  process.exitCode = 1;
}
