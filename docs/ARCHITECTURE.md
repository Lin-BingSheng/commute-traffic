# 通勤路况（commute-traffic）架构设计文档

> 本迭代核心：**mock 数据优先落地 + 真实数据可切换 + 核心纯逻辑可在无安卓 SDK 环境验证**
> 面向落地，供工程师（寇豆码）实现，架构师（高见远）输出。

## 0. 设计总览与硬约束

| 约束 | 结论 |
|---|---|
| 技术栈 | 沿用 **Kotlin + AndroidX** 原生安卓；不引入前端/后端框架 |
| 数据源开关 | 唯一开关 = `BuildConfig.AMAP_WEB_KEY` 是否为空；**不新增显式切换 UI**（P1 再做） |
| mock 插入位置 | 在 `AmapClient` 数据源层插分支；`evaluate()` / `AlarmReceiver` / `RouteDetailActivity` / `NotificationHelper` **全部复用**，不动展示与推送 |
| 数据模型 | **不新增数据模型**，仅给 `RouteTraffic` 增加一个 `degraded` 字段（为 Q4 降级标识所必需） |
| 本环境限制 | 无 Android SDK/模拟器，仅有 Node 18/22 与 Python 3.13；故把"纯逻辑"抽成可独立验证模块，并用 **Node 参考实现** 镜像同算法同契约供 QA 验证 |
| 验证边界 | **可在本环境验证**：纯逻辑 + Node 参考实现；**仅能在 Android Studio + 真机验证**：AlarmManager 闹钟、通知展示、UI Activity、地理编码网络调用 |

---

## 1. 实现方案 + 框架选型

### 1.1 架构思路（沿用既有，插数据源）

- **继续用 Kotlin + AndroidX**：`AmapClient`（单例 object）现有 `driving(route)` 在无 Key 时直接返回 `error`，本迭代改为：**无 Key → 调 `MockClient.driving` 返回模拟 `RouteTraffic`；有 Key → 真实 v5 调用，失败/配额用完 → 回退 `MockClient` 并置 `degraded=true`**。下游 `evaluate()`、`AlarmReceiver`、`RouteDetailActivity`、`NotificationHelper` 完全不改调用方式。
- **mock 分支插入点（AmapClient.driving）**：
  ```
  fun driving(route):
      key = BuildConfig.AMAP_WEB_KEY
      if key.isBlank():
          return MockClient.driving(route, today, hour)   // degraded=false
      // 有 Key：真实调用
      try { 真实 v5 → RouteTraffic }
      catch / status!=1 / 配额异常:
          return MockClient.driving(route, today, hour).copy(degraded = true)
  ```
- **Node 参考实现存放路径**：仓库根下新建 `node-ref/` 目录（与 `app/` 并列，不进安卓构建）。文件：`node-ref/index.js`（纯函数 + CLI 入口）、`node-ref/contract.md`（IO 契约 + 常量 + 哈希规范，Kotlin 与 Node 共守）、`node-ref/test.js`（QA 自测）、`node-ref/sample/amap_v5_sample.json`（样例输入）、`node-ref/package.json`（零依赖声明）、`node-ref/README.md`。

### 1.2 框架 / 库选型

| 层 | 选型 | 说明 |
|---|---|---|
| Android 网络 | 沿用 `HttpURLConnection`（原 `AmapClient.get`） | 本迭代不换库，避免引入 OkHttp 等新依赖 |
| Android UI | 沿用 ViewBinding + Material | 不改 |
| 纯逻辑（安卓侧） | 纯 Kotlin object 函数，零 Android 依赖 | `MockClient` / `TrafficUtils.buildNotificationContent` 不含 `android.*` 导入，便于 1:1 镜像 |
| Node 参考 | **零第三方依赖**，仅用 Node 内置 `crypto`(FNV 哈希用纯 JS 实现)、`fs`、`assert` | 本环境 `npm i` 免装包，直接 `node` 运行 |

### 1.3 纯逻辑核心（可在本环境验证的 4 个函数）

| 纯函数 | 安卓位置 | Node 镜像 | 说明 |
|---|---|---|---|
| `MockClient.driving(route, date, hour)` | `net/MockClient.kt` | `node-ref/index.js: mockDriving` | 确定性 mock：距离×速度×时段系数 → RouteTraffic |
| `parseAmapV5(jsonTree)` | 从 `AmapClient.driving` 抽出（纯解析） | `node-ref/index.js: parseAmapV5` | 高德 v5 JSON → RouteTraffic |
| `TrafficUtils.pickRecommended(list)` | `util/TrafficUtils.kt` | `node-ref/index.js: pickRecommended` | 推荐：耗时优先、其次更顺畅 |
| `TrafficUtils.buildNotificationContent(dir, list, timeLabel)` | 从 `NotificationHelper` 抽出（纯文案） | `node-ref/index.js: buildNotificationContent` | 生成通知四槽位文案（title/subText/contentText/bigText） |

> 关键：上述 4 个函数在安卓与 Node 中**算法与输出契约完全一致**（见 `node-ref/contract.md`），因此 Node 跑通即代表安卓纯逻辑正确，安卓专属部分（闹钟/通知/UI）才需真机验证。

---

## 2. 文件列表（相对路径，标注 新增 / 修改）

### 安卓（Kotlin）
| 路径 | 状态 | 说明 |
|---|---|---|
| `app/src/main/java/com/example/commutetraffic/model/Models.kt` | **修改** | `RouteTraffic` 增加 `degraded` 字段与派生 `congestedMeters`（拥堵里程）；不再有共享速度常量（原自由流估算已删除） |
| `app/src/main/java/com/example/commutetraffic/net/AmapClient.kt` | **修改** | 插入 mock 分支 + 真实失败回退（置 degraded）；抽出纯解析函数 `parseAmapV5`；`road_name`/`tmc_distance` 取值（回退 `road`/`distance`），私有 `tmcsOf` 两层兜底（`step.tmcs` → `step.cost.tmcs`） |
| `app/src/main/java/com/example/commutetraffic/net/MockClient.kt` | **新增** | 确定性 mock 生成，返回 `RouteTraffic`，`degraded=false` |
| `app/src/main/java/com/example/commutetraffic/util/TrafficUtils.kt` | **修改** | 新增纯函数 `buildNotificationContent(direction, results, timeLabel): NotificationContent`（四槽位）、`formatMeters`、`shortName`；`pickRecommended` 沿用 |
| `app/src/main/java/com/example/commutetraffic/util/NotificationHelper.kt` | **修改** | 改用 `buildNotificationContent` 取四槽位文案；`degraded=true` 时标题前缀 `⚠️` + 展开态末行追加降级提示 |
| `app/src/main/java/com/example/commutetraffic/RouteDetailActivity.kt` | **修改** | 渲染时若 `degraded` 显示降级徽标；其余渲染逻辑复用 |
| `app/src/main/res/values/strings.xml` | **修改** | 增加 `degraded_hint`（数据可能不准）字符串 |

> 本迭代**不改** `ScheduleUtils.kt` / `AlarmReceiver.kt` / `BootReceiver.kt` / `MainActivity.kt` / `RouteEditActivity.kt` / `Prefs.kt` / `RouteStore.kt` / `data/RouteStore.kt`，仅做真机验证（见 T05）。`RouteEditActivity` 无 Key 时坐标留空已可保存，满足 P0-6。

### Node 参考实现（新增目录 `node-ref/`）
| 路径 | 状态 | 说明 |
|---|---|---|
| `node-ref/package.json` | **新增** | 零依赖声明 + `scripts`（`test`、`run`） |
| `node-ref/contract.md` | **新增** | IO 契约 + 全部常量 + FNV-1a32 哈希规范（Kotlin/Node 共守单一真相源） |
| `node-ref/index.js` | **新增** | 4 个纯函数 + CLI 入口（`node index.js sample.json` / `--mock`） |
| `node-ref/test.js` | **新增** | QA 自测：断言三态可区分、20–60 分、稳定可复现、推荐有效 |
| `node-ref/sample/amap_v5_sample.json` | **新增** | 高德 v5 驾车路径规划样例响应 |
| `node-ref/README.md` | **新增** | 本环境运行说明 |

### 文档
| 路径 | 状态 | 说明 |
|---|---|---|
| `docs/ARCHITECTURE.md` | **新增** | 本文 |
| `docs/sequence-diagram.mermaid` | **新增** | 调用时序图 |
| `docs/class-diagram.mermaid` | **新增** | 类图 |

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
        +List~String~ congestedRoads
        +String error
        +boolean degraded   %% 新增：真实失败回退 mock 时 true
        +String worstStatus
        +int congestedMeters
        +int durationMin
    }

    class AmapClient {
        +RouteTraffic driving(Route route)
        +List~RouteTraffic~ evaluate(List~Route~ routes)
        +String geocode(String address)
        -JSONObject parseAmapV5(JSONObject json, Route route)
        -JSONArray tmcsOf(JSONObject step)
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
    note for RouteTraffic "degraded=true 表示真实调用失败回退 mock，数据可能不准"
```

**关系要点**
- `MockClient` 与 `AmapClient` **同返回 `RouteTraffic`**，下游 `evaluate()` 不感知数据来源。
- `AmapClient` 在无 Key 或真实调用异常时委托 `MockClient`，回退时把 `degraded` 置 `true`。

---

## 4. 程序调用流程（Mermaid 时序图）

```mermaid
sequenceDiagram
    participant Trigger as AlarmReceiver / RouteDetailActivity
    participant Amap as AmapClient
    participant Mock as MockClient
    participant TU as TrafficUtils
    participant NH as NotificationHelper / 详情页

    Trigger->>Amap: evaluate(routes)
    Amap->>Amap: BuildConfig.AMAP_WEB_KEY 是否为空?
    alt 无 Key（mock 模式）
        Amap->>Mock: driving(route, date, hour)
        Mock-->>Amap: RouteTraffic(degraded=false)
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
  - **真实路径**：给定 `node-ref/sample/amap_v5_sample.json`（高德 v5 响应树）→ 输出 `RouteTraffic` 各字段（`durationSec` / `distanceMeters` / `segments` / `congestedRoads` / `worstStatus` / `congestedMeters` / `durationMin`）+ 通知文案字符串。
  - **mock 路径**：给定 `route(id,name,direction,...)` + `date("YYYY-MM-DD")` + `hour(0-23)` → 输出同一结构 `RouteTraffic`（`degraded=false`）。
- **本环境运行方式**（Node 18/22）：
  ```
  cd node-ref
  node index.js sample/amap_v5_sample.json        # 真实路径解析演示
  node index.js --mock --id r1 --name 走环线 --dir 0 --date 2025-05-12 --hour 8   # mock 演示
  node test.js                                    # QA 断言：三态可区分/20-60分/稳定可复现/推荐有效
  ```
- **验收断言**（对应 PRD P0-1/P0-3）：同方向多候选至少出现两种状态且彼此可区分；`durationMin` 非空且在 20–60；相同 `(id,date,hour)` 多次结果一致；`pickRecommended` 能选出一条。

### 5.2 仅能在用户 Android Studio + 真机验证（不在本环境验证）
- `ScheduleUtils` 的 `AlarmManager` 精准闹钟（`setExactAndAllowWhileIdle`）、开机/更新重排；
- `AlarmReceiver` 到点拉取并触发通知；
- `NotificationHelper` 实际通知栏 `BigTextStyle` 展示与点击深链；
- `MainActivity` / `RouteDetailActivity` / `RouteEditActivity` 的 UI 与交互；
- `AmapClient.geocode` / 真实 v5 网络调用（需真实 Key + 真机网络）。

---

## 6. 任务列表（有序、含依赖、按实现顺序）

> 负责人统一为**寇豆码（工程师）**；`node-ref` 由工程师实现、QA 在本环境用 `node test.js` 验证。

| 任务 | 名称 | 源文件（新增/修改） | 依赖 | 优先级 | 负责 |
|---|---|---|---|---|---|
| **T01** | 项目基础设施与共享契约 | `model/Models.kt`[改]、`node-ref/package.json`[新]、`node-ref/contract.md`[新]、`node-ref/sample/amap_v5_sample.json`[新] | 无 | P0 | 寇豆码 |
| **T02** | 安卓侧核心纯逻辑（mock+解析+推荐+文案） | `net/MockClient.kt`[新]、`net/AmapClient.kt`[改]、`util/TrafficUtils.kt`[改] | T01 | P0 | 寇豆码 |
| **T03** | Node 参考实现（镜像纯逻辑，供 QA 本环境验证） | `node-ref/index.js`[新]、`node-ref/test.js`[新]、`node-ref/README.md`[新] | T01 | P0 | 寇豆码 |
| **T04** | 展示/推送/录入收口（复用既有，接降级标识） | `util/NotificationHelper.kt`[改]、`RouteDetailActivity.kt`[改]、`res/values/strings.xml`[改] | T02 | P0 | 寇豆码 |
| **T05** | 闹钟/通知/UI 联调（仅 Android Studio + 真机验证） | `util/ScheduleUtils.kt`[验证]、`AlarmReceiver.kt`[验证]、`BootReceiver.kt`[验证] | T04 | P0 | 寇豆码 |

### 任务说明
- **T01**：落 `RouteTraffic.degraded` 字段与共享常量；定义 `contract.md`（哈希、距离/拥堵系数、状态阈值、文案格式），这是安卓与 Node 的单一真相源；给出 v5 样例 JSON。
- **T02**：实现确定性 `MockClient.driving`（FNV-1a32 种子 → 距离 → 拥堵系数 → 分段状态）；`AmapClient` 插分支与回退；抽出 `parseAmapV5` 与 `buildNotificationContent` 纯函数。
- **T03**：按 `contract.md` 用纯 JS 镜像 4 个纯函数 + CLI；`test.js` 覆盖三态/量级/可复现/推荐断言。
- **T04**：`NotificationHelper` 用 `buildNotificationContent` 并补降级提示；`RouteDetailActivity` 渲染降级徽标；补 `strings.xml` 文案。
- **T05**：安卓专属部分真机验证（无代码改动为主），确认闹钟精准、通知点击深链、无 Key 全链路不崩。

---

## 7. 依赖包列表

- **Android**：本迭代**基本不新增第三方依赖**。沿用：`androidx.core:core-ktx:1.12.0`、`androidx.appcompat:appcompat:1.6.1`、`com.google.android.material:material:1.11.0`、`androidx.constraintlayout:constraintlayout:2.1.4`（`app/build.gradle.kts` 不变）。
- **Node 参考实现**：**零第三方依赖**，仅用 Node 内置模块（`fs`、`crypto` 仅备用、纯 JS 实现 FNV；`assert` 用于自测）。`node-ref/package.json` 无 `dependencies`。

---

## 8. 共享知识（跨文件约定）

1. **状态枚举取值**（与 `TrafficUtils.normalizeStatus` 一致）：`畅通` / `缓行` / `拥堵` / `严重拥堵` / `未知`。
2. **emoji 映射**：`🔴`=拥堵/严重拥堵，`🟡`=缓行，`🟢`=畅通，`⚪`=未知。
3. **label 映射**：严重拥堵→严重拥堵，拥堵→拥堵，缓行→缓行，畅通→**顺畅**，未知→未知。
4. **色值**（`res/values/colors.xml`）：`status_smooth=#2E7D32`、`status_slow=#F9A825`、`status_jam=#C62828`、`status_unknown=#9E9E9E`。
5. **Key 开关约定**：`BuildConfig.AMAP_WEB_KEY` 为空字符串 → mock；非空 → 真实。不新增显式开关（P1 再做）。
6. **降级标识约定**：`RouteTraffic.degraded == true` 表示"真实调用失败回退 mock，数据可能不准"；通知/详情在文案前加 `⚠️ 数据可能不准`。
7. **方向常量**：`DIR_WORK=0`、`DIR_HOME=1`。
8. **拥堵里程（替代已删除的自由流估算）**：`congestedMeters` = `segments` 中 `status ∈ {拥堵,严重拥堵}` 的 `distance` 之和（米），100% 来自高德 tmcs（`tmc_distance`）。原"用写死 43km/h 反推理论畅通耗时"的自造指标已删除——高德 v5 不提供理论畅通耗时字段，属自造指标。
9. **确定性 mock 算法（Kotlin 与 Node 必须一致，详见 `node-ref/contract.md`）**：
   - 种子：`FNV-1a32(UTF8("${route.id}|${date}|${hour}"))`，`date="YYYY-MM-DD"`（本地），`hour=当前小时(0-23)`。
   - `r1 = (seed mod 10000)/10000`，`r2 = ((seed>>>13) mod 10000)/10000`。
   - `distanceMeters = 14000 + floor(r1 * 14000)`（14.0–28.0 km）。
   - `baseSec = floor(distanceMeters / MOCK_BASE_SPEED_MPS)`（`MOCK_BASE_SPEED_MPS = 12.0`，仅 mock 内部用于编造合理耗时，非真实自由流速度、不对应任何高德字段）。
   - `congestion = 1.0 + r2*0.6`；若 `hour ∈ {7,8,17,18}`（早晚高峰）则 `+0.4`（峰值 ≤2.0）。
   - `durationMin = clamp(round(baseSec*congestion/60), 20, 60)`，`durationSec = durationMin*60`。
   - 状态阈值：`congestion<1.15`→畅通，`1.15≤congestion<1.45`→缓行，`≥1.45`→拥堵。
   - 分段：段数 `nSeg = 2 + (seed mod 3)`（2–4）；至少一段取整体状态（保证 `worstStatus` 一致），另选一段降一级显真实；`拥堵/严重拥堵` 段计入 `congestedRoads`（路名取自固定池按 `(seed+index)` 取模）。
10. **通知四槽位文案**（`TrafficUtils.buildNotificationContent(direction, results, timeLabel): NotificationContent`，纯函数，与 `node-ref/index.js: buildNotificationContent` 逐字对应；完整规则见 `docs/notification-redesign.md` §9）：
    - `title`：`{E} {durationMin}分 · {short(推荐名)}`（降级时由展示层前缀 `⚠️`）。
    - `subText`：`{上班/下班}路况 · {HH:mm}`。
    - `contentText`（折叠态）：有备选 → `备选 {E} {备选名} {durationMin}分 · {label}`；仅 1 条 → `全程{km} · 一路{label}`；全部失败 → `路况没取到，点开重试`。
    - `bigText`（展开态）：第 1 行 `{E} 建议走【{推荐名}】{durationMin}分 · {label}`＋（有拥堵）` · 堵{km}`；后续每个备选 `› 备选【{名}】{durationMin}分 · {label}`＋（有拥堵）` · 堵{km}`；失败行 `⚪ 【{名}】查询失败`。层级标记必须用可见符号 `›`（U+203A，Roboto 与 Noto Sans CJK 双侧覆盖）—— 行首空白不保证占位：实测 `U+3000` 与半角空格在行首均不占宽（行内空格正常），靠空白做缩进不可靠。
    - 记法：`{E}`=状态圆点；`{short(name)}`=超 12 字截断为前 11 字 + `…`；`{km}`=`formatMeters`（≥1000m→`3.2公里`，<1000m→`800米`）。
    - **硬约束**：`title` 与 `bigText` 第 1 行都取 `pickRecommended()` 结果，**非**列表第 0 条。
11. **推荐规则**（`pickRecommended`）：先过滤 `error==null`，再 `minBy(durationSec, 然后 worstStatus 等级)`，等级 畅通0<缓行1<拥堵2<严重拥堵3<未知4。

---

## 9. 待明确事项

- 无阻塞项。主理人已替客户拍板 Q1–Q8 的默认/确定值（见任务背景），本设计已落实：固定随机可演示、每方向不强制上限、IMPORTANCE_HIGH 不动、仅到点算一次、途经点支持但选填。
- 若后续 P1-1 做"强制模拟开关"，只需在 `AmapClient.driving` 开关判断前加一个 `Prefs` 强制位，不影响本迭代结构。
