# 通勤路况（commute-traffic）架构设计文档

> 覆盖：数据源（真实 / 模拟）切换与降级标识、核心纯逻辑的实现与验证边界、
> 模块与文件职责、跨文件共享约定。
> 面向落地，供工程师（寇豆码）实现，架构师（高见远）输出。
> 用户可见界面的通用约束见 `docs/UI-DESIGN-PRINCIPLES.md`（简洁 / 意图清晰 / 高效 / 心智负担低 / 渐进披露 / 减少耦合）。

## 0. 设计总览与硬约束

| 约束 | 结论 |
|---|---|
| 技术栈 | **Kotlin + AndroidX** 原生安卓；不引入前端/后端框架 |
| 数据源 | App 内「设置 → 高德 Key」填写的 Key 优先；未填写时用 `BuildConfig.AMAP_WEB_KEY`（编译期注入）兜底；两者都为空走 mock 并置 `degraded`。不提供「强制模拟」开关（P1-1） |
| mock 插入位置 | 在 `AmapClient` 数据源层插分支；`evaluate(ctx, routes)` / `AlarmReceiver` / `RouteDetailActivity` / `NotificationHelper` **全部复用**，不感知数据来源 |
| 数据模型 | 复用既有 `Route` / `TrafficSegment` / `RouteTraffic`；非真实路况用 `RouteTraffic.degraded` 标识 |
| 本环境限制 | 无 Android SDK/模拟器，仅有 Node 18/22；本机不跑 Gradle，编译与单测由 GitHub Actions CI 完成；静态自检 + 守卫负测用 `node node-ref/qa/run_all.js`，本机与 CI 都执行 |
| 验证边界 | **本机与 CI 都验证**：`node node-ref/qa/run_all.js` 静态自检与守卫负测；**仅能在 CI / Android Studio + 真机验证**：JVM 单测、AlarmManager 闹钟、通知展示、UI Activity、网络调用 |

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

### 1.2 框架 / 库选型

| 层 | 选型 | 说明 |
|---|---|---|
| Android 网络 | `HttpURLConnection`（`AmapClient.get`） | 不引入 OkHttp 等新依赖 |
| Android UI | ViewBinding + Material | 布局与主题沿用既有风格 |
| 纯逻辑（安卓侧） | 纯 Kotlin object 函数，零 Android 依赖 | `MockClient` / `TrafficUtils.buildNotificationContent` 不含 `android.*` 导入，由 JVM 单测覆盖 |

### 1.3 纯逻辑核心（由 JVM 单测覆盖）

| 纯函数 | 文件 | 说明 |
|---|---|---|
| `MockClient.driving(route, date, hour)` | `net/MockClient.kt` | 确定性 mock：距离×速度×时段系数 → RouteTraffic |
| `AmapClient.parseAmapV5(json, route)` | `net/AmapClient.kt`（纯解析，无 Android 依赖） | 高德 v5 JSON → RouteTraffic；tmcs 只读 `step.tmcs` |
| `TrafficUtils.pickRecommended(list)` | `util/TrafficUtils.kt` | 最快那条：耗时优先、其次更顺畅（排序后第一条即隐式推荐） |
| `TrafficUtils.buildNotificationContent(dir, list, timeLabel)` | `util/TrafficUtils.kt`（纯文案） | 生成通知四槽位文案（title/subText/contentText/bigText）；`subText` 已停用恒空串 |
| `TrafficUtils.statusLine(rt)` | `util/TrafficUtils.kt`（纯文案） | 详情页折叠态状态行 `{状态词} · 堵{km} · 最堵{路名}`，仅 `RouteDetailActivity` 使用，不在通知链。通知折叠态正文走 `statusShort`（拼路名、无「堵」字），展开态单条走 `notifSingleLine`、多路线行走 `notifRowLine`（无路名、无「堵」字）（见 §8.10） |
| `TrafficUtils.maskKey(key)` | `util/TrafficUtils.kt`（纯文本） | Key 掩码：前 4 + 固定 4 个 `*` + 后 4；长度 ≤ 8 全掩码 |

> 上述纯函数由 JVM 单测（`MockClientTest` / `AmapClientParseTest` / `TrafficUtilsTest`）覆盖，CI 执行 `gradle testDebugUnitTest`；安卓专属部分（闹钟/通知/UI）需真机验证。

---

## 2. 文件列表（相对路径与职责）

### 安卓（Kotlin）
| 路径 | 职责 |
|---|---|---|
| `app/src/main/java/com/example/commutetraffic/model/Models.kt` | `RouteTraffic` 含 `degraded`（非真实路况标识）与派生 `congestedMeters`（拥堵里程）；不设共享速度常量 |
| `app/src/main/java/com/example/commutetraffic/net/AmapClient.kt` | `resolveKey(ctx)` 解析 Key（App 内 → `BuildConfig` → 空）；`driving(route, key)` / `geocode(address, city, key)` / `searchPoi(keywords, city, key)` / `reverseGeocode(location, key)` 纯 Key 驱动，`evaluate(ctx, routes)` / `geocode(ctx, address, city)` / `searchPoi(ctx, keywords, city)` / `reverseGeocode(ctx, location)` 带 Context；纯解析函数 `parsePoiSearch` / `poiSubtitle` / `cleanAmapText` / `isLonLat`（地址录入链路）；mock 分支与真实失败回退统一置 `degraded=true`；纯解析函数 `parseAmapV5`（`road_name`/`tmc_distance` 取值，回退 `road`/`distance`）；私有 `tmcsOf` 只读 `step.tmcs`（单层） |
| `app/src/main/java/com/example/commutetraffic/net/MockClient.kt` | 确定性 mock 生成，返回 `RouteTraffic`，`degraded=false` |
| `app/src/main/java/com/example/commutetraffic/util/TrafficUtils.kt` | 纯函数 `buildNotificationContent(direction, results, timeLabel): NotificationContent`（四槽位）、`statusLine(rt)`（仅详情页折叠态状态行）、`statusShort(rt)`（折叠态正文主体与展开态单条同源，拼路名、无「堵」字）、`formatMeters`、`maskKey`（Key 掩码）、`pickRecommended`；`bandCells`（**仅通知栏色带**，折叠 4 格 / 展开 14 格，产品定的分段粒度、与设备无关）、`bandEmoji`（高德四级配色 🟩 畅通 / 🟨 缓行 / 🟧 拥堵 / 🟥 严重拥堵 / ⬜ 未知）、`bandColorRes`、`displayWidth`（**只服务详情页路段清单**，通知链不调用、不量色带） |
| `app/src/main/java/com/example/commutetraffic/widget/BandView.kt` | 连续路况色带（自定义 `View`）：`setSegments(List<TrafficSegment>)` 后按 `distance / total` 等比例 `drawRect`，段数不受格数限制（通知栏是量化色带：折叠 4 格、展开 14 格）；颜色走 `TrafficUtils.bandColorRes`，两端 2dp 圆角；不做「最小 1px」补偿 |
| `app/src/main/java/com/example/commutetraffic/util/NotificationHelper.kt` | 改用 `buildNotificationContent` 取四槽位文案；`degraded=true` 时标题前缀 `⚠️` + 展开态末行追加降级提示 |
| `app/src/main/java/com/example/commutetraffic/RouteDetailActivity.kt` | 紧凑列表（无卡片底色，条目间 1px 分隔线）：折叠态 = 名称+耗时 / `statusLine`（含「堵」与最堵路名）/ 连续色带；点条目展开全部拥堵路段清单 `roadsLine`（起点→终点顺序）；顶部提示位只放降级/加载/空态，**无推荐标识** |
| `app/src/main/java/com/example/commutetraffic/RoutePlanActivity.kt` | 行程单编辑：拖动排序 / 增删点 / 行内 POI 搜索 / 地图微调 / 我的位置 |
| `app/src/main/java/com/example/commutetraffic/MapPickerActivity.kt` | 地图选点：拖动地图、定位按钮，选完回传 `lng,lat` 给编辑页 |
| `app/src/main/java/com/example/commutetraffic/SettingsActivity.kt` | 四分组设置主页（提醒设置 / 高德 Key / 通知与权限 / 关于） |
| `app/src/main/java/com/example/commutetraffic/ReminderDayActivity.kt` | 提醒日子页，编辑逻辑在 `RemindModeUi` |
| `app/src/main/java/com/example/commutetraffic/AboutActivity.kt` | 关于页：隐私说明 + 版本号 |
| `app/src/main/java/com/example/commutetraffic/util/SettingsDialogs.kt` | 设置页时间 / Key 弹窗 |
| `app/src/main/java/com/example/commutetraffic/util/SystemSettings.kt` | 通知 / 精确闹钟系统设置跳转 |
| `app/src/main/java/com/example/commutetraffic/util/RemindPolicy.kt` | 提醒日三模式判定纯函数 |
| `app/src/main/java/com/example/commutetraffic/util/RemindModeUi.kt` | 提醒日编辑控件（RadioGroup + 星期掩码 + 过期提示 + 保存） |
| `app/src/main/java/com/example/commutetraffic/model/HolidayTable.kt` | 提醒日模式枚举与节假日表 |
| `app/src/main/java/com/example/commutetraffic/util/HolidayStore.kt` | 节假日表本地存取 |
| `app/src/main/java/com/example/commutetraffic/net/HolidayClient.kt` | 节假日表联网刷新与新鲜度检查 |
| `app/src/main/res/values/strings.xml` | `degraded_hint`（`当前路况不准确，请检查 Key 配置`）及设置页 / Key 弹窗文案 |

> `ScheduleUtils.kt` / `BootReceiver.kt` / `RouteStore.kt` 只做真机验证（见 §6）。`MainActivity` 的「设置」入口跳转 `SettingsActivity` 四分组（提醒设置 / 高德 Key / 通知与权限 / 关于），主页无 Key 状态行；`Prefs` 持久化时间与 Key；`AlarmReceiver` / `RouteDetailActivity` 调用 `evaluate(context, routes)`；`RoutePlanActivity` 经 POI / 地图选点录入并保存到本地存储（P0-6）。

### 本机 QA（`node-ref/qa/`）
| 路径 | 职责 |
|---|---|
| `node-ref/static_check.js` | 静态守卫：`R.*` / `binding.*` / 调用签名 / 日志脱敏 / 通知文案常量与 retired 符号 / 高德 SDK 原生相机路径 / 闹钟双槽位与 `intendedAt` 续排守卫等文本级自检；零第三方依赖，仅用 Node 内置 `fs` / `path`；由 `run_all.js` 调用，本机与 GitHub Actions CI 都会执行 |
| `node-ref/qa/run_all.js` | 统一入口：依次跑静态自检与守卫负测，汇总结果并把报告写入 `qa-artifacts/reports/` |
| `node-ref/qa/static_check_negative_test.js` | 守卫负测：在临时副本上逐个注入回归写法并断言守卫报错；自建副本、自还原、自清理，不碰业务源码 |

所有 QA 产物只落仓库内 `qa-artifacts/`，该目录被 `.gitignore` 排除；目录约定见 `node-ref/qa/README.md`。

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

    class CongestedRoad {
        +String name
        +int meters
    }

    class PolylineSegment {
        +String status
        +List~String~ points   %% "lng,lat" 逐点，至少 2 点
    }

    class PoiItem {
        +String name
        +String location
        +String address
        +String cityName
        +String district
        +String type
    }

    class RoutePoint {
        +String name
        +String location
        +String address
    }

    class RouteTraffic {
        +Route route
        +int durationSec
        +int distanceMeters
        +List~TrafficSegment~ segments
        +List~CongestedRoad~ congestedRoads
        +List~PolylineSegment~ polylineSegments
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
    RouteTraffic "1" o-- "*" CongestedRoad : congestedRoads
    RouteTraffic "1" o-- "*" PolylineSegment : polylineSegments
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
        NH-->>Trigger: 详情页紧凑列表(降级时顶部一行提示)
    end
```

---

## 5. 可在本环境验证 vs 仅 Android Studio 验证

### 5.1 可在本环境验证（静态自检 + 守卫负测）
- **本机 QA**：`node node-ref/qa/run_all.js`，退出码 0 即通过。先检查 `R.*` / `binding.*` / `AmapClient` 调用签名 / 原生相机路径 / 日志脱敏 / 通知文案常量与 retired 符号等文本级约定，再用 28 个注入用例验证守卫确实会报错；不依赖 Android SDK、不跑 Gradle，产物写入 `qa-artifacts/reports/`。
- **CI 上的验证**：GitHub Actions 执行 `node node-ref/qa/run_all.js`、`gradle testDebugUnitTest`、`assembleDebug`；本机不跑 Gradle。

### 5.2 仅能在用户 Android Studio + 真机验证（不在本环境验证）
- `ScheduleUtils` 的 `AlarmManager` 精准闹钟（`setExactAndAllowWhileIdle`）、开机/更新重排；
- `AlarmReceiver` 到点拉取并触发通知；
- `NotificationHelper` 实际通知栏 `BigTextStyle` 展示与点击深链；
- `MainActivity` / `RouteDetailActivity` / `RouteEditActivity` 的 UI 与交互；
- `AmapClient.geocode` / `searchPoi` / `reverseGeocode` 的真实网络调用（需真实 Key + 真机网络）；
- `RoutePlanActivity` / `MapPickerActivity` 的 POI 下拉与地图选点交互（防抖、单飞、竞态丢弃）—— 本机无 SDK，只能静态自检 + 真机人工验证。

---

## 6. 模块归属与验证方式

| 模块 | 关键文件 | 职责 | 验证方式 |
|---|---|---|---|
| 数据模型 | `model/Models.kt` | `Route` / `TrafficSegment` / `RouteTraffic`（含 `degraded`，派生 `worstStatus` / `congestedMeters` / `durationMin`） | JVM 单测 |
| 数据源 | `net/MockClient.kt`、`net/AmapClient.kt` | 确定性 mock；Key 解析（App 内 → `BuildConfig` 兜底）；真实 v5 调用与 mock 兜底；`parseAmapV5` 纯解析 | JVM 单测（`MockClientTest` / `AmapClientDrivingTest` / `AmapClientParseTest`） |
| 纯逻辑工具 | `util/TrafficUtils.kt` | 状态归一 / emoji / label / 推荐 / 通知四槽位文案 / `formatMeters` / `maskKey` | JVM 单测（`TrafficUtilsTest`） |
| 本地存储 | `data/RouteStore.kt`、`util/Prefs.kt` | 路线列表 JSON 存取；上班/下班时间、精准闹钟状态、高德 Key | 真机（JVM 单测不具备 `Context`） |
| 调度 | `util/ScheduleUtils.kt`、`AlarmReceiver.kt`、`BootReceiver.kt`、`ExactAlarmPermissionReceiver.kt` | 精准闹钟排程、到点拉取、开机与更新重排 | 真机 |
| 展示与推送 | `MainActivity.kt`、`RouteEditActivity.kt`、`RoutePlanActivity.kt`、`MapPickerActivity.kt`、`RouteDetailActivity.kt`、`SettingsActivity.kt`、`ReminderDayActivity.kt`、`AboutActivity.kt`、`util/NotificationHelper.kt`、`res/` | 主页路线列表（复制 / 删除撤销）、四分组设置页、POI / 地图选点录入、详情对比、通知四槽位与降级提示 | 真机 |
| 静态 QA | `node-ref/static_check.js`、`node-ref/qa/` | 文本级静态自检 + 守卫负测（28 个注入用例） | `node node-ref/qa/run_all.js`（退出码 0 = 通过）；本机与 CI 均执行 |

**验证边界**：纯逻辑由 JVM 单测覆盖（CI 执行）；闹钟、通知栏渲染、Activity 交互、真实网络调用只能真机验证；静态自检与守卫负测本机和 CI 都跑。

---

## 7. 依赖包列表

- **Android**：第三方依赖 `androidx.core:core-ktx:1.12.0`、`androidx.appcompat:appcompat:1.6.1`、`com.google.android.material:material:1.11.0`、`androidx.constraintlayout:constraintlayout:2.1.4`、`com.amap.api:3dmap:10.0.600`；单测 `junit:junit:4.13.2`、`org.json:json:20240303`。
- **本机 QA**：`node-ref/static_check.js` 与 `node-ref/qa/` 下脚本均零第三方依赖，仅用 Node 内置模块。

---

## 8. 共享知识（跨文件约定）

1. **状态枚举取值**（与 `TrafficUtils.normalizeStatus` 一致）：`畅通` / `缓行` / `拥堵` / `严重拥堵` / `未知`。
2. **emoji 映射**：`🔴`=拥堵/严重拥堵，`🟡`=缓行，`🟢`=畅通，`⚪`=未知。
3. **label 映射**：严重拥堵→严重拥堵，拥堵→拥堵，缓行→缓行，畅通→**顺畅**，未知→未知。
4. **色值**（`res/values/colors.xml`）：填充色 `status_smooth=#1BC34B`、`status_slow=#FF9F00`、`status_jam=#FF3B30`、`status_heavy=#B71C1C`、`status_unknown=#9E9E9E`；另有 `status_*_text` 深色供文字使用（`status_smooth_text=#2E7D32`、`status_slow_text=#B26A00`、`status_jam_text=#C62828`、`status_heavy_text=#8E0000`、`status_unknown_text=#757575`）。
5. **Key 来源约定**：`Prefs.getAmapKey(ctx)`（App 内「设置 → 高德 Key」填写，SharedPreferences 持久化）优先 → `BuildConfig.AMAP_WEB_KEY`（编译期注入）兜底 → 都为空走 mock。不提供「强制模拟」开关（P1-1）。掩码统一用 `TrafficUtils.maskKey`：前 4 位 + 固定 4 个 `*` + 后 4 位，长度 ≤ 8 时全掩码 `****`，空串返回空串；掩码前先 `trim`，不泄露真实长度。
6. **降级标识约定**：`RouteTraffic.degraded == true` 表示"非真实路况"，成因有两种——未配 Key 走 mock、真实调用失败回退 mock。展示层的提示文案是 `R.string.degraded_hint`（`当前路况不准确，请检查 Key 配置`），对两种成因都成立，**不写死单一成因**；通知标题额外加 `⚠️` 前缀，展开态末行追加该文案。
7. **方向常量**：`DIR_WORK=0`、`DIR_HOME=1`。
8. **拥堵里程**：`congestedMeters` = `segments` 中 `status ∈ {拥堵,严重拥堵}` 的 `distance` 之和（米），100% 来自高德 tmcs（`tmc_distance`）。高德 v5 的 `cost` 只有 `duration / tolls / toll_distance / toll_road / traffic_lights`，没有"理论畅通耗时"字段，故不设该类指标。
9. **确定性 mock 算法**：
   - 种子：`FNV-1a32(UTF8("${route.id}|${date}|${hour}"))`，`date="YYYY-MM-DD"`（本地），`hour=当前小时(0-23)`。
   - `r1 = (seed mod 10000)/10000`，`r2 = ((seed>>>13) mod 10000)/10000`。
   - `distanceMeters = 14000 + floor(r1 * 14000)`（14.0–28.0 km）。
   - `baseSec = floor(distanceMeters / MOCK_BASE_SPEED_MPS)`（`MOCK_BASE_SPEED_MPS = 12.0`，仅 mock 内部用于编造合理耗时，非真实自由流速度、不对应任何高德字段）。
   - `congestion = 1.0 + r2*0.6`；若 `hour ∈ {7,8,17,18}`（早晚高峰）则 `+0.4`（峰值 ≤2.0）。
   - `durationMin = clamp(round(baseSec*congestion/60), 20, 60)`，`durationSec = durationMin*60`。
   - 状态阈值：`congestion<1.15`→畅通，`1.15≤congestion<1.45`→缓行，`≥1.45`→拥堵。
   - 分段：段数 `nSeg = 2 + (seed mod 3)`（2–4）；至少一段取整体状态（保证 `worstStatus` 一致），另选一段降一级显真实；`拥堵/严重拥堵` 段计入 `congestedRoads`（路名取自固定池按 `(seed+index)` 取模，同名路段的米数累加）。
   - `polylineSegments`：为每个 mock 分段按 `seed` 确定性编一条 3 点折线（`PolylineSegment(status, points)`），坐标以路线起点为基准（起点无坐标时用北京附近），供地图页在未配 Key 时也能画出路线。
10. **通知四槽位文案**（`TrafficUtils.buildNotificationContent(direction, results, timeLabel): NotificationContent`，纯函数；完整规则见 `docs/notification-copy-spec.md`（**逐字唯一真相源**）；设计理由见 `docs/notification-redesign.md`）：
    - `title`：`{方向} {全名(最快那条)} {durationMin}分`，例：`上班 海翔大道 27分` —— **方向只写在 title**：`contentText` 在展开态不渲染，方向放别处只能折叠/展开看到一处。
      **不放状态 emoji**：折叠态第二行已有「状态词 + 色带」两个颜色信号。
      **方向钉在第 1 个字段**：通知栏从右往左省略，名字尾部和耗时可能被吃掉，方向一个字都没动。
      路线名用**全名、不主动截断、不做宽度自检**；能显示多少由系统决定。降级时由展示层前缀 `⚠️`。
    - `subText`：**恒空串，槽位停用** —— `NotificationHelper` 不再调 `setSubText`。
      Android 12+ 会把 subText 与 title 挤在同一行，停用后整行归 title；
      代价是通知头部不再显示「上班路况 · 08:05」（有意取舍）。
    - **通知链不做任何宽度判定**：不按像素算一行能放几个字，也不按设备决定输出几格。
      App 只输出固定字段顺序，一行放不下交给系统从右往左省略；只保证「结论在前、色带在后」，
      被截时先丢最不重要的色带尾段。色带格数（`NOTIF_BAND_CELLS_COLLAPSED = 4` / `NOTIF_BAND_CELLS = 14`）
      是产品定的分段粒度，与设备宽度、系统字号、ROM 通知模板无关，换机型不重新标定任何常量。
    - `contentText`（折叠态，锁屏唯一一行）：`statusShort(rt)` 即 `{状态词} · [路名]{里程}` + **两个半角空格** + 4 格色带（`NOTIF_BAND_CELLS_COLLAPSED`）。
      路名与里程紧贴、无「堵」字；拥堵带最堵路名 + 里程，缓行只有里程。
      色带在**行尾**：通知栏从尾部省略时先丢带子尾段、保住「拥堵」这个结论。
      色带为空（无分段 / 总距离 0）时退化为纯文字，**行尾不留空格**。
      锁屏**不出现总里程**，总里程只在详情页（`formatMeters` 规则不变）。全部失败 → `路况没取到，点开重试`。
    - `bigText`（展开态）：**行格式只看一个数 `shown.size`**（`shown` = 按 `sortByDuration` 升序后 `take(MAX_NOTIFICATION_ROUTES)`，**含失败路线**）——
      - `shown.size == 1`：走 `notifSingleLine(rt)`——畅通 → `全程没有堵点`，其余 → `statusShort(rt)` 即 `{状态词} · [路名]{里程}`（与折叠态同源，无「堵」字）。
        **不写路线名和耗时**（`title` 已说），这一行只补 `title` 里没有的「堵在哪」。这是唯一**允许折行**的展开态行，路名不截断。
      - `shown.size >= 2`：每条路线一行 `{名} {n}分 {状态词}[ {里程}]`（字段之间全部**单空格**，不是 ` · `；无「堵」字、不带路名）。
        多条时每行必须自报姓名和耗时，否则读者没法把行和路线对上。
        这一行不给路名：一行里已有「名字 / 耗时 / 状态 / 堵多少」四个固定字段，第五个字段
        既读不出来、又是最先被系统省略的尾段；路名由折叠态那一行给出。
        与设备宽度无关，代码里没有「放不放得下」的判断。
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

## 9. 补充约定

- 当前取值：固定随机可演示、每方向不强制上限、IMPORTANCE_HIGH 不动、仅到点算一次、途经点支持但选填。
- 不提供「强制模拟」开关（P1-1）；`AmapClient.resolveKey` 之后没有强制位。
- 通知不区分降级成因（未配 Key / 调用失败）是有意取舍：`degraded` 若携带成因需同步 `Models` 与单测；Key 配置状态在设置页显示，通知里"当前路况不准确，请检查 Key 配置"已把结论说清。
