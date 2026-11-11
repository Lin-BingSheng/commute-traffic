# 通勤路况（commute-traffic）架构设计文档

> 覆盖：数据源（真实 / 模拟）切换与降级标识、核心纯逻辑的 Kotlin/Node 双实现与验证边界、
> 模块与文件职责、跨文件共享约定。
> 面向落地，供工程师（寇豆码）实现，架构师（高见远）输出。

## 0. 设计总览与硬约束

| 约束 | 结论 |
|---|---|
| 技术栈 | **Kotlin + AndroidX** 原生安卓；不引入前端/后端框架 |
| 数据源 | App 内「设置 → 高德 Key」填写的 Key 优先；未填写时用 `BuildConfig.AMAP_WEB_KEY`（编译期注入）兜底；两者都为空走 mock 并置 `degraded`。不提供「强制模拟」开关（P1-1） |
| mock 插入位置 | 在 `AmapClient` 数据源层插分支；`evaluate(ctx, routes)` / `AlarmReceiver` / `RouteDetailActivity` / `NotificationHelper` **全部复用**，不感知数据来源 |
| 数据模型 | 复用既有 `Route` / `TrafficSegment` / `RouteTraffic`；非真实路况用 `RouteTraffic.degraded` 标识 |
| 本环境限制 | 无 Android SDK/模拟器，仅有 Node 18/22 与 Python 3.13；故把"纯逻辑"抽成可独立验证模块，并用 **Node 参考实现** 镜像同算法同契约供 QA 验证 |
| 验证边界 | **可在本环境验证**：纯逻辑 + Node 参考实现；**仅能在 Android Studio + 真机验证**：AlarmManager 闹钟、通知展示、UI Activity、地理编码网络调用 |

---

## 1. 实现方案 + 框架选型

### 1.1 架构思路

- **Kotlin + AndroidX**：`AmapClient`（单例 object）按 Key 分两条路：**无 Key → `MockClient.driving` 返回模拟 `RouteTraffic` 并置 `degraded=true`；有 Key → 真实 v5 调用，地理编码失败 / `status!="1"` / 配额用完 / 异常 → 回退 `MockClient` 并置 `degraded=true`**。下游 `evaluate(ctx, routes)`、`AlarmReceiver`、`RouteDetailActivity`、`NotificationHelper` 不感知数据来源。
- **分层（核心逻辑保持 JVM 可测）**：内层 `driving(route, key)` / `geocode(address, city, key)` / `searchPoi(keywords, city, key)` / `reverseGeocode(location, key)` 纯 Key 驱动、不碰 `Context`；外层 `resolveKey(ctx)` / `evaluate(ctx, routes)` / `geocode(ctx, address, city)` / `searchPoi(ctx, keywords, city)` 只负责取 Key。单测依赖只有 JUnit4 + `org.json`，构造不出 `Context`，故内层不得引入 Android 依赖。
- **Key 解析与数据源分支（AmapClient）**：
  ```
  fun resolveKey(ctx) =
      Prefs.getAmapKey(ctx).trim().ifBlank { BuildConfig.AMAP_WEB_KEY.trim() }   // 都为空 -> ""

  fun driving(route, key):
      if key.isBlank():
          return mockDegraded(route)          // MockClient.driving + degraded = true
      // 有 Key：真实调用
      try { 真实 v5 -> parseAmapV5(json, route) }
      编码失败 / status != 1 / 配额用完 / 异常:
          return mockDegraded(route)          // MockClient.driving + degraded = true

  fun evaluate(ctx, routes) = routes.map { driving(it, resolveKey(ctx)) }
  ```
- **Node 参考实现存放路径**：仓库根的 `node-ref/` 目录（与 `app/` 并列，不进安卓构建）。文件：`node-ref/index.js`（纯函数 + CLI 入口）、`node-ref/contract.md`（IO 契约 + 常量 + 哈希规范，Kotlin 与 Node 共守）、`node-ref/test.js`（QA 自测）、`node-ref/sample/amap_v5_sample.json`（构造样例）、`node-ref/sample/amap_v5_real.json`（真实响应，不含 Key）、`node-ref/static_check.js`（无 Gradle 时的编译期符号自检）、`node-ref/package.json`（零依赖声明）、`node-ref/README.md`。

### 1.2 框架 / 库选型

| 层 | 选型 | 说明 |
|---|---|---|
| Android 网络 | `HttpURLConnection`（`AmapClient.get`） | 不引入 OkHttp 等新依赖 |
| Android UI | ViewBinding + Material | 布局与主题沿用既有风格 |
| 纯逻辑（安卓侧） | 纯 Kotlin object 函数，零 Android 依赖 | `MockClient` / `TrafficUtils.buildNotificationContent` 不含 `android.*` 导入，便于 1:1 镜像 |
| Node 参考 | **零第三方依赖**，仅用 Node 内置 `crypto`(FNV 哈希用纯 JS 实现)、`fs`、`assert` | 本环境 `npm i` 免装包，直接 `node` 运行 |

### 1.3 纯逻辑核心（可在本环境验证的 4 个函数）

| 纯函数 | 安卓位置 | Node 镜像 | 说明 |
|---|---|---|---|
| `MockClient.driving(route, date, hour)` | `net/MockClient.kt` | `node-ref/index.js: mockDriving` | 确定性 mock：距离×速度×时段系数 → RouteTraffic |
| `AmapClient.parseAmapV5(json, route)` | `net/AmapClient.kt`（纯解析，无 Android 依赖） | `node-ref/index.js: parseAmapV5` | 高德 v5 JSON → RouteTraffic；tmcs 只读 `step.tmcs` |
| `TrafficUtils.pickRecommended(list)` | `util/TrafficUtils.kt` | `node-ref/index.js: pickRecommended` | 最快那条：耗时优先、其次更顺畅（排序后第一条即隐式推荐） |
| `TrafficUtils.buildNotificationContent(dir, list, timeLabel)` | `util/TrafficUtils.kt`（纯文案） | `node-ref/index.js: buildNotificationContent` | 生成通知四槽位文案（title/subText/contentText/bigText）；`subText` 已停用恒空串 |
| `TrafficUtils.statusLine(rt)` | `util/TrafficUtils.kt`（纯文案） | `node-ref/index.js: statusLine` | 状态行 `{状态词} · 堵{km} · 最堵{路名}`：**App 详情页折叠态与通知展开态「只有 1 条路线」那行共用**；通知折叠态正文不拼路名，走 `statusShort`，展开态多路线行走 `notifRowLine`（也不拼路名）（见 §8.10） |
| `TrafficUtils.maskKey(key)` | `util/TrafficUtils.kt`（纯文本） | `node-ref/index.js: maskKey` | Key 掩码：前 4 + 固定 4 个 `*` + 后 4；长度 ≤ 8 全掩码 |

> 关键：上述纯函数在安卓与 Node 中**算法与输出契约完全一致**（见 `node-ref/contract.md`），因此 Node 跑通即代表安卓纯逻辑正确，安卓专属部分（闹钟/通知/UI）才需真机验证。

---

## 2. 文件列表（相对路径与职责）

### 安卓（Kotlin）
| 路径 | 职责 |
|---|---|---|
| `app/src/main/java/com/example/commutetraffic/model/Models.kt` | `RouteTraffic` 含 `degraded`（非真实路况标识）与派生 `congestedMeters`（拥堵里程）；不设共享速度常量 |
| `app/src/main/java/com/example/commutetraffic/net/AmapClient.kt` | `resolveKey(ctx)` 解析 Key（App 内 → `BuildConfig` → 空）；`driving(route, key)` / `geocode(address, city, key)` / `searchPoi(keywords, city, key)` / `reverseGeocode(location, key)` / `staticMap(location, key)` 纯 Key 驱动，`evaluate(ctx, routes)` / `geocode(ctx, address, city)` / `searchPoi(ctx, keywords, city)` / `reverseGeocode(ctx, location)` / `staticMap(ctx, location)` 带 Context；纯解析函数 `parsePoiSearch` / `poiSubtitle` / `cleanAmapText` / `isLonLat`（地址录入链路，见 contract §12）；mock 分支与真实失败回退统一置 `degraded=true`；纯解析函数 `parseAmapV5`（`road_name`/`tmc_distance` 取值，回退 `road`/`distance`）；私有 `tmcsOf` 只读 `step.tmcs`（单层） |
| `app/src/main/java/com/example/commutetraffic/net/MockClient.kt` | 确定性 mock 生成，返回 `RouteTraffic`，`degraded=false` |
| `app/src/main/java/com/example/commutetraffic/util/TrafficUtils.kt` | 纯函数 `buildNotificationContent(direction, results, timeLabel): NotificationContent`（四槽位）、`statusLine(rt)`（详情页折叠态与通知展开态单条路线行共用的状态行）、`statusShort(rt)`（折叠态正文主体，不拼路名）、`formatMeters`、`shortName`、`maskKey`（Key 掩码）、`pickRecommended`；`bandCells`（**仅通知栏色带**，折叠 4 格 / 展开 14 格）、`bandEmoji`、`bandColorRes`、`displayWidth`（纯文字行宽度判定，**不量色带**） |
| `app/src/main/java/com/example/commutetraffic/widget/BandView.kt` | 连续路况色带（自定义 `View`）：`setSegments(List<TrafficSegment>)` 后按 `distance / total` 等比例 `drawRect`，段数不受格数限制（通知栏是量化色带：折叠 4 格、展开 14 格）；颜色走 `TrafficUtils.colorRes`，两端 2dp 圆角；不做「最小 1px」补偿 |
| `app/src/main/java/com/example/commutetraffic/util/NotificationHelper.kt` | 改用 `buildNotificationContent` 取四槽位文案；`degraded=true` 时标题前缀 `⚠️` + 展开态末行追加降级提示 |
| `app/src/main/java/com/example/commutetraffic/RouteDetailActivity.kt` | 紧凑列表（无卡片底色，条目间 1px 分隔线）：折叠态 = 名称+耗时 / `statusLine`（含最堵路名）/ 连续色带；点条目展开摘要 + 全部拥堵路段（起点→终点顺序）；顶部提示位只放降级/加载/空态，**无推荐标识** |
| `app/src/main/res/values/strings.xml` | `degraded_hint`（`⚠️ 当前为模拟数据，非真实路况`）、`no_key`（未配置 Key 的主页提示）及设置 / Key 弹窗文案 |

> `ScheduleUtils.kt` / `BootReceiver.kt` / `RouteStore.kt` 只做真机验证（见 §6）。`MainActivity` 承载「设置」入口（上班时间 / 下班时间 / 高德 Key）与主页 Key 状态条；`Prefs` 持久化时间与 Key；`AlarmReceiver` / `RouteDetailActivity` 调用 `evaluate(context, routes)`；`RouteEditActivity` 无 Key 时坐标留空仍可保存（P0-6）。

### Node 参考实现（`node-ref/`）
| 路径 | 职责 |
|---|---|---|
| `node-ref/package.json` | 零依赖声明 + `scripts`（`test`、`run`） |
| `node-ref/contract.md` | IO 契约 + 全部常量 + FNV-1a32 哈希规范（Kotlin/Node 共守单一真相源） |
| `node-ref/index.js` | 纯函数（`mockDriving` / `parseAmapV5` / `pickRecommended` / `buildNotificationContent` / `maskKey`）+ 文案工具（`formatMeters` / `shortName`）+ FNV-1a32 + CLI 入口 |
| `node-ref/test.js` | QA 自测：三态可区分、20–60 分、稳定可复现、推荐有效、tmcs 单层、真实响应交叉验证、`maskKey` |
| `node-ref/sample/amap_v5_sample.json` | 高德 v5 驾车路径规划构造样例（`tmcs` 挂在 step 下） |
| `node-ref/sample/amap_v5_real.json` | 高德 v5 真实响应（望京→天安门，19595 米 / 4833 秒 / 18 step / 196 tmc，不含 Key） |
| `node-ref/static_check.js` | 无 Gradle 时的编译期符号自检（`R.*` / `binding.*` / 调用签名 / 日志脱敏） |
| `node-ref/README.md` | 本环境运行说明 |

### 文档
| 路径 | 职责 |
|---|---|---|
| `docs/ARCHITECTURE.md` | 本文 |
| `docs/sequence-diagram.mermaid` | 调用时序图 |
| `docs/class-diagram.mermaid` | 类图 |

---

## 3. 数据结构与接口（Mermaid 类图）

```mermaid
classDiagram
    class Route {
        +String id
        +String name
        +int direction   %% DIR_WORK=0 / DIR_HOME=1
        +String originText
        +String destText
        +String originCoord
        +String destCoord
        +String waypointsText
        +String waypointsCoord
    }

    class TrafficSegment {
        +String status   %% 畅通/缓行/拥堵/严重拥堵/未知
        +int distance    %% 米
    }

    class RouteTraffic {
        +Route route
        +int durationSec
        +int distanceMeters
        +List~TrafficSegment~ segments
        +List~CongestedRoad~ congestedRoads
        +String error
        +boolean degraded   %% 非真实路况：未配 Key 走 mock、或真实失败回退 mock，两者皆为 true
        +String worstStatus
        +int congestedMeters
        +int durationMin
    }

    class AmapClient {
        +String resolveKey(Context ctx)
        +RouteTraffic driving(Route route, String key)
        +List~RouteTraffic~ evaluate(Context ctx, List~Route~ routes)
        +String geocode(Context ctx, String address, String city)
        +String geocode(String address, String city, String key)
        +RouteTraffic parseAmapV5(JSONObject json, Route route)
        -JSONArray tmcsOf(JSONObject step)
        +List~PoiItem~ searchPoi(Context ctx, String keywords, String city)
        +List~PoiItem~ searchPoi(String keywords, String city, String key)
        +List~PoiItem~ parsePoiSearch(JSONObject json)
        +String poiSubtitle(PoiItem poi)
        +String reverseGeocode(Context ctx, String location)
        +String reverseGeocode(String location, String key)
        +String staticMapUrl(String location, String key)
        +byte[] staticMap(Context ctx, String location)
        +String cleanAmapText(String raw)
        +boolean isLonLat(String value)
    }

    class MockClient {
        +RouteTraffic driving(Route route, String date, int hour)
        -int mockDistance(route, date, hour)
        -double congestion(route, date, hour)
        -String overallStatus(double congestion)
    }

    RouteTraffic "1" o-- "1" Route : route
    RouteTraffic "1" o-- "*" TrafficSegment : segments
    AmapClient ..> MockClient : 无Key / 真实失败回退
    AmapClient ..> RouteTraffic : 产出(真实)
    MockClient ..> RouteTraffic : 产出(mock)

    note for MockClient "与 AmapClient 同返回 RouteTraffic；degraded 默认 false"
    note for RouteTraffic "degraded=true 表示非真实路况：未配 Key 走 mock，或调用失败回退 mock"
```

**关系要点**
- `MockClient` 与 `AmapClient` **同返回 `RouteTraffic`**，下游 `evaluate(ctx, routes)` 不感知数据来源。
- `AmapClient` 在无 Key 或真实调用异常时委托 `MockClient`，两条路都把 `degraded` 置 `true`（未配 Key 的模拟数据同样要向用户明示）。

---

## 4. 程序调用流程（Mermaid 时序图）

```mermaid
sequenceDiagram
    participant Trigger as AlarmReceiver / RouteDetailActivity
    participant Amap as AmapClient
    participant Mock as MockClient
    participant TU as TrafficUtils
    participant NH as NotificationHelper / 详情页

    Trigger->>Amap: evaluate(ctx, routes)
    Amap->>Amap: resolveKey(ctx) 是否为空?（App 内 Key -> BuildConfig 兜底）
    alt 无 Key（mock 模式）
        Amap->>Mock: driving(route, date, hour)
        Mock-->>Amap: RouteTraffic(degraded=true)
    else 有 Key（真实）
        Amap->>Amap: driving() 调 v5（parseAmapV5）
        alt 成功
            Amap-->>Amap: RouteTraffic(degraded=false)
        else 失败/配额用完/异常
            Amap->>Mock: driving(route, date, hour)
            Mock-->>Amap: RouteTraffic(degraded=true)
        end
    end
    Amap-->>Trigger: List~RouteTraffic~
    Trigger->>TU: pickRecommended(results)
    TU-->>Trigger: 推荐 RouteTraffic
    alt 到点触发（AlarmReceiver）
        Trigger->>NH: notifyDirection(dir, results)
        NH->>TU: buildNotificationContent(dir, results, timeLabel)
        NH-->>Trigger: 四槽位通知 title/subText/contentText/bigText（降级加 ⚠️）
    else 手动刷新（详情页）
        Trigger->>NH: render(results)
        NH-->>Trigger: 详情页对比卡片(含降级徽标)
    end
```

---

## 5. 可在本环境验证 vs 仅 Android Studio 验证

### 5.1 可在本环境验证（纯逻辑 + Node 参考实现）
- **输入/输出契约**（详见 `node-ref/contract.md`）：
  - **真实路径**：给定 `node-ref/sample/amap_v5_sample.json`（构造样例）或 `node-ref/sample/amap_v5_real.json`（真实响应：望京→天安门，18 step / 196 tmc）→ 输出 `RouteTraffic` 各字段（`durationSec` / `distanceMeters` / `segments` / `congestedRoads` / `worstStatus` / `congestedMeters` / `durationMin`）+ 通知文案字符串。
  - **mock 路径**：给定 `route(id,name,direction,...)` + `date("YYYY-MM-DD")` + `hour(0-23)` → 输出同一结构 `RouteTraffic`；`MockClient.driving` 本身返回 `degraded=false`，`AmapClient` 在未配 Key 或真实失败回退时把它置为 `true`。
- **本环境运行方式**（Node 18/22）：
  ```
  cd node-ref
  node index.js sample/amap_v5_real.json          # 真实响应解析演示（196 个 tmc 分段）
  node index.js sample/amap_v5_sample.json        # 构造样例解析演示
  node index.js --mock --id r1 --name 走环线 --dir 0 --date 2025-05-12 --hour 8   # mock 演示
  node test.js                                    # QA 断言：三态可区分/20-60分/稳定可复现/tmcs 单层/真实响应交叉验证
  node static_check.js                            # 编译期符号静态自检（R.* / binding.* / 日志脱敏）
  ```
- **验收断言**（对应 PRD P0-1/P0-3）：同方向多候选至少出现两种状态且彼此可区分；`durationMin` 非空且在 20–60；相同 `(id,date,hour)` 多次结果一致；`pickRecommended` 能选出一条。

### 5.2 仅能在用户 Android Studio + 真机验证（不在本环境验证）
- `ScheduleUtils` 的 `AlarmManager` 精准闹钟（`setExactAndAllowWhileIdle`）、开机/更新重排；
- `AlarmReceiver` 到点拉取并触发通知；
- `NotificationHelper` 实际通知栏 `BigTextStyle` 展示与点击深链；
- `MainActivity` / `RouteDetailActivity` / `RouteEditActivity` 的 UI 与交互；
- `AmapClient.geocode` / `searchPoi` / `reverseGeocode` / `staticMap` 的真实网络调用（需真实 Key + 真机网络）；
- `RouteEditActivity` 的 POI 下拉交互（防抖、单飞、竞态丢弃）与静态地图解码显示 —— 本机无 SDK，只能静态自检 + 真机人工验证。

---

## 6. 模块归属与验证方式

| 模块 | 关键文件 | 职责 | 验证方式 |
|---|---|---|---|
| 数据模型 | `model/Models.kt` | `Route` / `TrafficSegment` / `RouteTraffic`（含 `degraded`，派生 `worstStatus` / `congestedMeters` / `durationMin`） | JVM 单测 + Node 镜像 |
| 数据源 | `net/MockClient.kt`、`net/AmapClient.kt` | 确定性 mock；Key 解析（App 内 → `BuildConfig` 兜底）；真实 v5 调用与 mock 兜底；`parseAmapV5` 纯解析 | JVM 单测（`MockClientTest` / `AmapClientDrivingTest` / `AmapClientParseTest`）+ `node test.js`（含真实响应样例） |
| 纯逻辑工具 | `util/TrafficUtils.kt` | 状态归一 / emoji / label / 推荐 / 通知四槽位文案 / `formatMeters` / `shortName` / `maskKey` | JVM 单测（`TrafficUtilsTest`）+ `node test.js` / `qa_ext_check.js` / `verify_iter2.js` |
| 本地存储 | `data/RouteStore.kt`、`util/Prefs.kt` | 路线列表 JSON 存取；上班/下班时间、精准闹钟状态、高德 Key | 真机（JVM 单测不具备 `Context`） |
| 调度 | `util/ScheduleUtils.kt`、`AlarmReceiver.kt`、`BootReceiver.kt`、`ExactAlarmPermissionReceiver.kt` | 精准闹钟排程、到点拉取、开机与更新重排 | 真机 |
| 展示与推送 | `MainActivity.kt`、`RouteEditActivity.kt`、`RouteDetailActivity.kt`、`util/NotificationHelper.kt`、`res/` | 主页列表与 Key 状态条、「设置」弹窗（时间 / 高德 Key）、路线录入、详情对比、通知四槽位与降级提示 | 真机 |
| 契约与参考实现 | `node-ref/` | `contract.md`（Kotlin 与 Node 共守的单一真相源）、纯逻辑镜像与自测、编译期符号静态自检 | `node test.js` / `verify_iter2.js` / `qa_ext_check.js` / `static_check.js` |

**验证边界**：纯逻辑由 JVM 单测与 Node 镜像双重覆盖；闹钟、通知栏渲染、Activity 交互、真实网络调用只能真机验证。

---

## 7. 依赖包列表

- **Android**：第三方依赖仅 `androidx.core:core-ktx:1.12.0`、`androidx.appcompat:appcompat:1.6.1`、`com.google.android.material:material:1.11.0`、`androidx.constraintlayout:constraintlayout:2.1.4`；单测 `junit:junit:4.13.2`、`org.json:json:20240303`。
- **Node 参考实现**：**零第三方依赖**，仅用 Node 内置模块（`fs`、`crypto` 仅备用、纯 JS 实现 FNV；`assert` 用于自测）。`node-ref/package.json` 无 `dependencies`。

---

## 8. 共享知识（跨文件约定）

1. **状态枚举取值**（与 `TrafficUtils.normalizeStatus` 一致）：`畅通` / `缓行` / `拥堵` / `严重拥堵` / `未知`。
2. **emoji 映射**：`🔴`=拥堵/严重拥堵，`🟡`=缓行，`🟢`=畅通，`⚪`=未知。
3. **label 映射**：严重拥堵→严重拥堵，拥堵→拥堵，缓行→缓行，畅通→**顺畅**，未知→未知。
4. **色值**（`res/values/colors.xml`）：`status_smooth=#2E7D32`、`status_slow=#F9A825`、`status_jam=#C62828`、`status_unknown=#9E9E9E`。
5. **Key 来源约定**：`Prefs.getAmapKey(ctx)`（App 内「设置 → 高德 Key」填写，SharedPreferences 持久化）优先 → `BuildConfig.AMAP_WEB_KEY`（编译期注入）兜底 → 都为空走 mock。不提供「强制模拟」开关（P1-1）。掩码统一用 `TrafficUtils.maskKey`：前 4 位 + 固定 4 个 `*` + 后 4 位，长度 ≤ 8 时全掩码 `****`，空串返回空串；掩码前先 `trim`，不泄露真实长度。
6. **降级标识约定**：`RouteTraffic.degraded == true` 表示"非真实路况"，成因有两种——未配 Key 走 mock、真实调用失败回退 mock。展示层的提示文案是 `R.string.degraded_hint`（`⚠️ 当前为模拟数据，非真实路况`），对两种成因都成立，**不写死单一成因**；通知标题额外加 `⚠️` 前缀，展开态末行追加该文案。
7. **方向常量**：`DIR_WORK=0`、`DIR_HOME=1`。
8. **拥堵里程**：`congestedMeters` = `segments` 中 `status ∈ {拥堵,严重拥堵}` 的 `distance` 之和（米），100% 来自高德 tmcs（`tmc_distance`）。高德 v5 的 `cost` 只有 `duration / tolls / toll_distance / toll_road / traffic_lights`，没有"理论畅通耗时"字段，故不设该类指标。
9. **确定性 mock 算法（Kotlin 与 Node 必须一致，详见 `node-ref/contract.md`）**：
   - 种子：`FNV-1a32(UTF8("${route.id}|${date}|${hour}"))`，`date="YYYY-MM-DD"`（本地），`hour=当前小时(0-23)`。
   - `r1 = (seed mod 10000)/10000`，`r2 = ((seed>>>13) mod 10000)/10000`。
   - `distanceMeters = 14000 + floor(r1 * 14000)`（14.0–28.0 km）。
   - `baseSec = floor(distanceMeters / MOCK_BASE_SPEED_MPS)`（`MOCK_BASE_SPEED_MPS = 12.0`，仅 mock 内部用于编造合理耗时，非真实自由流速度、不对应任何高德字段）。
   - `congestion = 1.0 + r2*0.6`；若 `hour ∈ {7,8,17,18}`（早晚高峰）则 `+0.4`（峰值 ≤2.0）。
   - `durationMin = clamp(round(baseSec*congestion/60), 20, 60)`，`durationSec = durationMin*60`。
   - 状态阈值：`congestion<1.15`→畅通，`1.15≤congestion<1.45`→缓行，`≥1.45`→拥堵。
   - 分段：段数 `nSeg = 2 + (seed mod 3)`（2–4）；至少一段取整体状态（保证 `worstStatus` 一致），另选一段降一级显真实；`拥堵/严重拥堵` 段计入 `congestedRoads`（路名取自固定池按 `(seed+index)` 取模，同名路段的米数累加）。
10. **通知四槽位文案**（`TrafficUtils.buildNotificationContent(direction, results, timeLabel): NotificationContent`，纯函数，与 `node-ref/index.js: buildNotificationContent` 逐字对应；完整规则见 `docs/notification-copy-spec.md`（**逐字唯一真相源**）与 `node-ref/contract.md` §7 / §13；设计理由见 `docs/notification-redesign.md`）：
    - `title`：`{方向} {全名(最快那条)} {durationMin}分`，例：`上班 海翔大道 27分` —— **方向只写在 title**：`contentText` 在展开态不渲染，方向放别处只能折叠/展开看到一处。
      **不放状态 emoji**：emoji 是代理对，会白白吃掉路线名 2 字宽；折叠态第二行已有「状态词 + 色带」两个颜色信号。
      路线名用**全名、不主动截断**（`shortName` 不参与通知；真被系统截断时丢的是末尾「N分」）。降级时由展示层前缀 `⚠️`。
      宽度：展开态 title 独占 780px（`android:id/title` bounds 204→984）；锁屏上 title 与系统时间标签
      （`android:id/time`，实测 `• 17 分钟前` 占 136px）**共用 660px 列** → 路线名上限约 **7 字**，
      超了由系统省略名字尾部（有 `⚠️` 时再少 1 字）。`font_scale 1.3` 实测 title 被截成
      `⚠️ 上班 环岛干道… · 16分钟` —— 名字尾部和耗时被吃掉、**方向一个字没动**，这就是「方向钉在第一字段」的实测依据。
    - `subText`：**恒空串，槽位停用** —— `NotificationHelper` 不再调 `setSubText`。
      Android 12+ 会把 subText 与 title 挤在同一行，停用后整条宽度归 title；
      代价是通知头部不再显示「上班路况 · 08:05」（有意取舍）。
    - `contentText`（折叠态，锁屏唯一一行）：`{状态词}[ · 堵{km}]` + **两个半角空格** + 4 格色带（`NOTIF_BAND_CELLS_COLLAPSED`）。
      色带在**行尾**：窄屏或系统字号调大时系统从尾部截，先丢带子尾段、保住「拥堵」这个结论。
      色带为空（无分段 / 总距离 0）时退化为纯文字，**行尾不留空格**。
      **不拼「最堵{路名}」**：锁屏正文容器 **660px**（SystemUI 布局树 `android:id/text` bounds = [204,798][864,858]，
      x 864 起就是展开箭头栏、与文字列紧贴；汉字步进 43px、色块步进 52px），最坏文字「严重拥堵 · 堵12.5公里」
      + 两个半角空格 = 431px，加 4 格 208px = 639px 余 21px；5 格 260px = 691px 超 31px、最右一格被截。
      路名在折叠态和展开态多路线行都放不下，只给单条路线。
      锁屏**不出现总里程**，总里程只在详情页（`formatMeters` 规则不变）。全部失败 → `路况没取到，点开重试`。
    - `bigText`（展开态）：**行格式只看一个数 `shown.size`**（`shown` = 按 `sortByDuration` 升序后 `take(MAX_NOTIFICATION_ROUTES)`，**含失败路线**）——
      - `shown.size == 1`：有拥堵 → `statusLine(rt)` 即 `{状态词} · 堵{公里} · 最堵{路名}`；无拥堵 → `全程没有堵点`。
        **不写路线名和耗时**（`title` 已说），这一行只补 `title` 里没有的「堵在哪」。这是唯一**允许折行**的展开态行，路名不截断。
      - `shown.size >= 2`：每条路线一行 `{名} {n}分 {状态词}[ 堵{公里}]`（字段之间全部**单空格**，不是 ` · `）。
        多条时每行必须自报姓名和耗时，否则读者没法把行和路线对上。
        **这一行不给路名**：容器 780px（`android:id/big_text` bounds 204→984）、汉字步进 42px，实测 19.5 字不折、20.0 字折，
        固定部分已是 12.0~16.5，再加 ` 最堵{路名}` 最少 5.5 字 —— 只有「路线名 ≤3 字且路名 ≤3 字」才放得下，
        真实路名普遍 3~6 字，这条分支线上永不触发，已删除（不再有 26 字预算常量）。
        残余风险：路线名 ≥7 字时该行仍会折成 2 行（名字长度决定的，行内无可砍字段）。
      - 两种格式的说明行后面都紧跟**它自己那一行 14 格色带**（`NOTIF_BAND_CELLS`，独占一行、格子之间不加空格，左端=出发地、右端=目的地）——
        故**每条路线 2 行**：1 / 2 / 3 条 = 2 / 4 / 6 行，加 `title` 共 3 / 5 / 7 行。
      - 两种格式都**不放状态 emoji**（颜色由紧挨着的色带表达）；行首不留空白。
      - 失败路线 `⚪ {名} 没取到`：**只占 1 行**、不画色带（画一条空白带会被读成「全程未知」）、排最后。
        超过 `MAX_NOTIFICATION_ROUTES` 条时只显示前 3 条 + 末行 `另有 N 条更慢`（降级时该行被裁掉）。
    - **「推荐」标识已取消**：排序后第一条就是最快的，排序本身即推荐，不再给某一条加箭头前缀。
    - 记法：`{方向}`=上班 / 下班；`{km}`=`formatMeters`（≥1000m→`3.2公里`，<1000m→`800米`）；
      `{worst}`=`worstCongestedRoad(congestedRoads)`（按 `meters` 取最大，空列表返回 `null`）。
      `⚪` 只出现在失败文案里（`⚪ 上班路况` / `⚪ {名} 没取到`），是字面量、不是 `emoji()` 调用。
    - **硬约束**：`title` / `contentText` / `bigText` 第一条都取 `pickRecommended()` 结果，**非**列表第 0 条；
      都基于 `sortByDuration(results)` 之后的结果。
    - **降级**：`results.any { it.degraded }` 为 true 时**不删任何内容**（说明行的名字/耗时/状态/堵多少是核心信息），
      只裁掉「另有 N 条更慢」给末行提示腾位置；判定口径与 `NotificationHelper` 追加提示的条件一致。
    - **行数预算**：3 条 = 6 行，加 `title` 共 7 行；再叠一行降级提示共 8 行，仍在展开态常见预算内。
      若真机仍被截断：先把 `MAX_NOTIFICATION_ROUTES` 改 2 —— 每条路线已是 2 行（说明行 + 色带行），没有更省的下一档。
11. **推荐规则**（`pickRecommended`）：先过滤 `error==null`，再 `minBy(durationSec, 然后 worstStatus 等级)`，等级 畅通0<缓行1<拥堵2<严重拥堵3<未知4。

---

## 9. 待明确事项

- 无阻塞项。主理人已替客户拍板 Q1–Q8 的默认/确定值（见任务背景），本设计已落实：固定随机可演示、每方向不强制上限、IMPORTANCE_HIGH 不动、仅到点算一次、途经点支持但选填。
- 若后续 P1-1 做"强制模拟开关"，只需在 `AmapClient.resolveKey` 之后加一个 `Prefs` 强制位，不影响现有结构。
- 通知不区分降级成因（未配 Key / 调用失败）是有意取舍：`degraded` 若携带成因需同步 `Models`、契约、Node 镜像与单测；而主页红字提示已明确告知"未配置高德 Key"，通知里"当前为模拟数据"已把结论说清。
