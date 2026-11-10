# node-ref · 通勤路况核心纯逻辑（Node 参考实现）

本目录是安卓侧核心纯逻辑的 **Node 参考实现**，与 `app/src/main/java/...`
下的 Kotlin 代码算法、常量、输出契约 **逐字一致**，以 [`contract.md`](./contract.md)
为单一真相源。

> 因本机无 Android SDK / 模拟器，无法编译 Kotlin，故把"纯逻辑"抽成零依赖 Node
> 模块，用 `node test.js` 在本环境即可验证核心算法正确性。Node 跑通即代表安卓
> 纯逻辑正确；安卓专属部分（闹钟 / 通知展示 / UI / 真实网络调用）仍需 Android
> Studio + 真机验证（见 T05）。

## 目录结构

| 文件 | 说明 |
|---|---|
| `index.js` | 纯函数（`mockDriving` / `parseAmapV5` / `pickRecommended` / `sortByDuration` / `bandCells` / `bandEmoji` / `bandColorRes` / `buildNotificationContent`）+ POI 链路（`parsePoiSearch` / `poiSubtitle` / `cleanAmapText` / `isLonLat`）+ 文案工具（`formatMeters` / `shortName` / `maskKey`）+ FNV-1a32 + CLI 入口 |
| `test.js` | QA 自测：三态可区分 / 耗时 20–60 / 稳定可复现 / 字段完整 / 推荐有效 / 样例解析 / 通知四槽位 / 排序 / 色带（`bandCells` 边界）/ 通知截断 / `congestedRoads` 米数累加 / tmcs 单一层级 / 真实响应交叉验证 / `maskKey` / POI 解析 |
| `verify_iter2.js` | 严过关（QA 第 2 轮）独立对抗性验证：推荐位置 / 文案逐字 / 三边一致性 / Kotlin 单测期望值与 JS 镜像比对 / 色带不变量 |
| `qa_ext_check.js` | QA 扩展断言（PRD 5 条 + 降级约定 + 样例） |
| `contract.md` | 安卓与 Node 共守的算法 / 常量 / 输出契约（单一真相源） |
| `static_check.js` | 本机无 Gradle 时的静态自检（退出码 0 = 通过）：`R.*` / `binding.*` 引用 / `AmapClient` 调用签名 / 日志脱敏 / **高德 SDK 相机调用形状** / **线路编辑页通栏面板与地图标记规格** |
| `package.json` | 零依赖声明 + `scripts`（`test` / `run`） |
| `sample/amap_v5_sample.json` | 高德 v5 驾车路径规划响应**构造**样例（`step.tmcs` 单一层级） |
| `sample/amap_v5_real.json` | 高德 v5 **真实**响应（望京→天安门，19595 米 / 4833 秒 / 18 step / 196 tmc；已确认不含 Key） |
| `sample/amap_poi_zhongguancun.json` | 高德 `v3/place/text` **构造**样例（字段按官方文档；空值字段取 `[]` 是高德真实形状），供 POI 解析断言 |

## 与安卓侧对应关系

| Node（`index.js`） | 安卓侧 | 说明 |
|---|---|---|
| `mockDriving(route, date, hour)` | `net/MockClient.kt: driving` | 确定性 mock：FNV-1a32 种子 → 距离 → 拥堵系数 → 分段 |
| `parseAmapV5(jsonTree, route)` | `net/AmapClient.kt: parseAmapV5` | 高德 v5 JSON → RouteTraffic |
| `pickRecommended(list)` | `util/TrafficUtils.kt: pickRecommended` | 推荐：耗时优先、其次更顺畅 |
| `sortByDuration(list)` | `util/TrafficUtils.kt: sortByDuration` | 展示排序：耗时升序、`error` 置底、同耗时取更顺畅 |
| `bandCells(segments, cells)` | `util/TrafficUtils.kt: bandCells` | 路况分段 → 固定格数色带（**仅通知栏** 14 格；详情页已改为 `widget/BandView` 连续色带，不再压格） |
| `statusLine(rt)` | `util/TrafficUtils.kt: statusLine` | 状态行 `{状态词} · 堵{km} · 最堵{路名}`（通知折叠态正文与详情页折叠态共用） |
| `bandEmoji(status)` | `util/TrafficUtils.kt: bandEmoji` | 色带单元 → 🟩/🟨/🟥/⬜（单字符） |
| `bandColorRes(status)` | `util/TrafficUtils.kt: bandColorRes` | 色带单元 → 颜色（Node 返回 hex，与 colors.xml 一致） |
| `worstCongestedRoad(roads)` | `util/TrafficUtils.kt: worstCongestedRoad` | 最堵的那一段路（按 meters 取最大；空列表 → `null`） |
| `buildNotificationContent(dir, results, timeLabel, routeLines)` | `util/TrafficUtils.kt: buildNotificationContent` | 生成通知四槽位（title / subText / contentText / bigText）；展开态每条路线 3 行（名 + 最堵路名 / 耗时 + 状态 + 拥堵 / 14 格色带） |
| `maskKey(key)` | `util/TrafficUtils.kt: maskKey` | Key 掩码：前 4 + 固定 4 个 `*` + 后 4；长度 ≤ 8 全掩码 |
| `parsePoiSearch(jsonTree)` | `net/AmapClient.kt: parsePoiSearch` | 高德 `v3/place/text` → `PoiItem[]`（丢弃无合法坐标的条目） |
| `poiSubtitle(poi)` | `net/AmapClient.kt: poiSubtitle` | 下拉第二行：`城市+区 · 类型首段` |
| `cleanAmapText(raw)` | `net/AmapClient.kt: cleanAmapText` | 空值字段（高德回 `[]`）归一为空串 |
| `isLonLat(value)` | `net/AmapClient.kt: isLonLat` | `lon,lat` 合法性（0<lon<180、0<lat<90） |

## 本环境运行方式

```bash
# 进入目录
cd node-ref

# 1) 运行自测（必须全过）
node test.js

# 1b) 编译期符号静态自检（本机无 Gradle 时的替代，退出码 0 = 通过）
node static_check.js

# 2) 解析 v5 构造样例
node index.js sample/amap_v5_sample.json

# 2b) 解析真实响应（196 个 tmc 分段）
node index.js sample/amap_v5_real.json

# 2c) 解析 POI 搜索样例（地址录入链路）
node index.js --poi

# 3) 生成一条 mock 路况（演示 mockDriving）
node index.js --mock --id r1 --name 走环线 --dir 0 --date 2025-05-12 --hour 8
```

也可通过 `npm` 脚本：

```bash
npm test      # 等价于 node test.js
npm run run   # 等价于 node index.js
```

## 契约一致性说明

- **FNV-1a32**：Kotlin 用 `UInt` 运算（`hash xor byte; hash * 16777619u`，自动取低 32 位）；
  Node 用 `Math.imul` + `>>> 0` 保持 32 位无符号。两侧对相同 UTF-8 字节序列产出相同无符号值。
- **确定性**：所有输出仅由 `(route.id, date, hour)` 派生，同输入稳定可复现。
- **派生字段**：`worstStatus` / `durationMin` / `congestedMeters` / `congestedRoads` 口径两侧一致
  （`durationMin = durationSec/60`；`congestedMeters = Σ segments.distance where status ∈ {拥堵,严重拥堵}`；
  `congestedRoads = [{ name, meters }]`，同一路名的多个 tmc 分段**累加米数**、保持首次出现顺序）。
  > `extraMin`（自造的"比顺畅多X分"，基于写死的 12 m/s）已删除：高德 v5 `cost` 无对应字段，违反"数据须由高德提供"约束。
- **降级标识**：`degraded == true` 表示「非真实路况」，两种原因——
  ① 未配 Key（走 mock）；② 真实调用失败（地理编码失败 / `status != "1"` / 配额 / 网络）回退 mock。
  纯函数内的 mock / parse 结果本身恒为 `false`，`true` 由安卓侧 `AmapClient` 在包装 mock 兜底时置位；
  通知/详情的降级提示由展示层（NotificationHelper / RouteDetailActivity）负责，不在纯函数内。

## 静态自检的写法约定（`static_check.js`）

在这个仓库里，`static_check.js` 是唯一的自动防线，所以它的**断言方式**本身要经得起推敲。
四条已经踩过坑、必须遵守的约定：

1. **「某函数体内必须含 X」一律用大括号配平切出函数体再判**（`fnBody()`），
   不要整文件 `includes()`。整文件匹配会被注释里的说明文字掩盖成假通过。
2. **「代码里不得出现 X」先去掉注释再判**（`stripKotlinComments()`）。
   本仓库的注释**故意**写着被禁写法的名字来解释原因（例如
   「必须用持续监听而不是一次性的 `doOnLayout`」「跟随 `scaledDensity` 会把数字放大」），
   裸子串匹配会立刻假阳。同理，判断 drawable 是否自带 `android:tint` 前要去掉 XML 注释 ——
   `ic_map_pin.xml` 的注释里就逐字写着 `android:tint="?attr/colorOnSurfaceVariant"`。

3. **反向断言（「某条守卫不再报错」）必须按 problem 文本匹配，不要看整体 exit code**。
   注入用例往往会同时触发别的守卫（典型例子：把按钮塞进 `topPanel` 会同时撞
   ③「topPanel 内出现 MaterialButton」和 ⑧「出现 `app:` 属性」），
   这时若拿 `exit != 0` 断言「⑭ 也不报」，就会把「⑭ 根本没修好、但被别人的报错掩盖」
   当成通过 —— **噪音掩盖下的假通过**。正确写法是断言输出里**不含** ⑭ 的那句文案
   （见 `_qa_negtest.js` 的 N26 `expectAbsent`）。

4. **证据跑必须自报身份，不能只报 exit code。**
   任何「我验过了」的结论，输出里必须包含：**被测目录的 `realpath`** +
   **被测关键文件的内容指纹**（sha256 前 12 位即可）。
   - 路径只给 **node 盘符路径**或**仓库内相对路径**；不要给 `/tmp` 这类在 Git Bash /
     PowerShell 下会指向不同目录的写法。
   - 写进汇报或文档的复现命令，**必须注明在哪个 shell 下跑** —— 同一条命令在两个 shell 下
     可能验的是两棵不同的树（本机实测：Git Bash 下 MSYS 会把 `/tmp/x` 改写成 `%TEMP%\x`，
     PowerShell 下 node 原样收到 `/tmp/x` 并 resolve 到 `C:\tmp\x`；`C:\tmp` 真实存在，
     所以 `existsSync` 兜不住）。
   - 引用「字节一致」时必须带**文件名 + 指纹**，不能写无限定的「HEAD 字节一致」——
     这句话会被下一分钟的改动悄悄作废（本轮已发生过一次：导出时成立，改了一行 README 后失效）。

   顺带一条：**自检代码本身不经验证，就是新的假安心来源**。本仓库那条「拒绝 MSYS 路径」的
   正则就只在 PowerShell 下真触发，Git Bash 下是被「目录不存在」挡掉的 —— 断言结果对了，
   理由却想错了。凡是写来防人的检查，自己也要被测一次。

两条双向 + 一条反向，共三类负测都做过：只写注释必须仍通过（防假阳）、删掉真码只留注释必须仍失败（防假通过）、
修好了反而不该再报（防噪音掩盖）。改守卫时请保持这三类，否则守卫会从「防线」变成「噪音」。

## 验证边界

- ✅ 可在本环境验证：纯逻辑 + 本参考实现（`node test.js`）。
- ⏳ 仅能在 Android Studio + 真机验证（T05）：AlarmManager 精准闹钟、通知栏实际展示、
  UI Activity（含 POI 下拉交互、静态地图显示）、真实 v5 网络调用、地点搜索（`place/text` / `regeo` / `staticmap`）。
