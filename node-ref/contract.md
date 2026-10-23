# 通勤路况 · 共享契约（Kotlin 与 Node 共守的单一真相源）

> 本文件定义安卓侧（`app/...`）与 Node 参考实现（`node-ref/index.js`）必须**逐字一致**的常量、算法与输出契约。
> 任何一侧修改，必须同步另一侧，并以本文件为准。

---

## 1. 方向常量

| 名称 | 值 |
|---|---|
| `DIR_WORK`（上班） | `0` |
| `DIR_HOME`（下班） | `1` |

## 2. mock 耗时基准速度（非真实参数）

```
MOCK_BASE_SPEED_MPS = 12.0   // 米/秒，仅用于让 mock 输出稳定的"合理"耗时
```

- 该常量**只是 mock 内部用来编造耗时的数字**，不是真实世界的自由流速度，也不对应任何高德 API 字段。
- Kotlin 侧：`private const val MOCK_BASE_SPEED_MPS`（仅在 `MockClient` 内可见）；Node 侧：`const MOCK_BASE_SPEED_MPS`。
- **已删除** `FREE_FLOW_SPEED` 与派生指标 `extraMin`（详见第 5 节说明）。

## 3. 状态枚举、emoji 与 label

**状态取值**（5 种）：`畅通` / `缓行` / `拥堵` / `严重拥堵` / `未知`

| 状态 | emoji | label（展示名） | 等级 rank（越小越顺畅） |
|---|---|---|---|
| 严重拥堵 | 🔴 | 严重拥堵 | 3 |
| 拥堵 | 🔴 | 拥堵 | 2 |
| 缓行 | 🟡 | 缓行 | 1 |
| 畅通 | 🟢 | 顺畅 | 0 |
| 未知 | ⚪ | 未知 | 4 |

- `emoji` 映射：`🔴`=拥堵/严重拥堵，`🟡`=缓行，`🟢`=畅通，`⚪`=未知。
- `label` 映射：严重拥堵→严重拥堵，拥堵→拥堵，缓行→缓行，畅通→**顺畅**，未知→未知。
- `rank`（推荐用）：畅通 0 < 缓行 1 < 拥堵 2 < 严重拥堵 3 < 未知 4。

## 4. FNV-1a32（32 位无符号）

```
offset_basis = 2166136261
prime        = 16777619
hash = offset_basis
for each byte b in UTF8(text):
    hash = (hash XOR b) * prime     // 取低 32 位（无符号）
return hash (无符号 32 位)
```

- Kotlin：`UInt` 运算（`hash xor byte; hash * 16777619u`，自动取低 32 位）；无符号右移 `shr`。
- Node：`>>> 0` 保持无符号；乘法用 `Math.imul`。
- 两侧对**相同 UTF-8 字节序列**必须得出相同 32 位无符号值。

## 5. 确定性 mock 算法（mockDriving / MockClient.driving）

输入：`route.id`、`date`("YYYY-MM-DD")、`hour`(0-23)。
所有运算基于种子，保证同 `(id, date, hour)` 稳定可复现。

```
seed = FNV-1a32( UTF8( "${route.id}|${date}|${hour}" ) )   // 无符号 32 位
r1   = (seed        mod 10000) / 10000.0
r2   = ((seed >>> 13) mod 10000) / 10000.0

distanceMeters = 14000 + floor(r1 * 14000)        // 14000–28000 米
baseSec        = floor(distanceMeters / MOCK_BASE_SPEED_MPS)   // MOCK_BASE_SPEED_MPS = 12.0
congestion     = 1.0 + r2 * 0.6
if hour ∈ {7, 8, 17, 18}: congestion += 0.4       // 早晚高峰
congestion     = min(congestion, 2.0)              // clamp <= 2.0

durationMin    = clamp( round(baseSec * congestion / 60), 20, 60 )
durationSec    = durationMin * 60

整体状态 overall:
    congestion < 1.15        -> 畅通
    1.15 <= congestion < 1.45 -> 缓行
    >= 1.45                  -> 拥堵

分段 segments:
    nSeg = 2 + (seed mod 3)                      // 2–4 段
    downIndex = 1 + ((seed >>> 5) mod (nSeg - 1)) // 与第 0 段不同的某段
    第 0 段        = overall                      // 保证 worstStatus 与整体一致
    downIndex 段   = downgrade(overall)           // 降一级显真实
    其余段         = overall
    每段 distance   = floor(distanceMeters / nSeg)，余量逐段 +1 直至总和 = distanceMeters
    拥堵/严重拥堵段的路名计入 congestedRoads：
        roadName = ROAD_POOL[ (seed + index) mod ROAD_POOL.size ]
        ROAD_POOL = ["城市快速路","环线高架","主干道","某大桥","隧道"]

downgrade(status):
    缓行 -> 畅通
    拥堵 -> 缓行
    其余（畅通/严重拥堵/未知）-> 保留

clamp(v, lo, hi): 取 [lo, hi] 内的值（两端夹取）
degraded 默认 false
```

### RouteTraffic 派生字段（两侧一致）

- `worstStatus`：若 `error != null` 返回 `"未知"`；否则取 `segments` 中 rank 最高者（maxBy）。
- `durationMin`：`durationSec / 60`（整数除法）。
- `congestedMeters`：`segments` 中 `status ∈ {拥堵, 严重拥堵}` 的 `distance` 之和（米）。
  **100% 来自高德 tmc 分段，替代已删除的 `extraMin`**。

> **为何删除 `extraMin`**：高德 v5 的 `cost` 只有 `duration / tolls / toll_distance / toll_road / traffic_lights`，
> **没有任何"理论畅通耗时"字段**；原公式 `durationSec − distance/12.0`（12 m/s≈43 km/h 写死）是自造的，
> 对高速严重失真，违反"数据须由高德提供"的硬约束。改用 `congestedMeters`（纯来自 tmc 分段）。

## 6. 高德 v5 解析（parseAmapV5）

**输入 JSON 树**（省略号表示可省略）：
```
{
  "status": "1",
  "route": {
    "paths": [{
      "distance": "21000",
      "cost": { "duration": "1800" },
      "steps": [
        { "road_name": "东三环", "step_distance": "8000",
          "tmcs": [ { "tmc_status": "拥堵", "tmc_distance": "3000" } ] },
        { "road_name": "国贸桥",
          "tmcs": [ { "tmc_status": "缓行", "tmc_distance": "4000" } ] }
      ]
    }]
  }
}
```

**字段名（v5，修复要点）**：

- 道路名：优先 `step.road_name`；为空时回退旧字段 `step.road`（防御式）。
- tmc 分段距离：优先 `tmc.tmc_distance`；为空时回退旧字段 `tmc.distance`（防御式）。
- tmc 状态：`tmc.tmc_status`，为空时回退 `tmc.status`。
- `tmcs` 挂载层级（**单一层级**）：只读 `step.tmcs`（与 `cost` 同级）。
  1. 取 `step.tmcs`；缺失或非数组 -> 视为空数组；
  2. **不再**回退 `step.cost.tmcs`。

  > **已用真实响应确证**：`node-ref/sample/amap_v5_real.json`（望京→天安门，19595 米 / 4833 秒 /
  > 18 个 step / 196 个 tmc 分段 / 5 种状态）中，`tmcs` 全部挂在 step 下，`step.cost` 内只有
  > `duration / tolls / toll_distance / toll_road / traffic_lights`，**没有 `tmcs`**。
  > 历史上的「两层都试」源自第三方 Apifox 画的 v5 schema，该兜底已按其原注释的约定收敛为单一层级。

**输出 RouteTraffic**：

- `distanceMeters` = `path.distance` 整数。
- `durationSec` = `path.cost.duration` 整数。
- 遍历每个 step 的 tmc 数组：每个 tmc → 一个 `TrafficSegment(status, distance)`。
  - `status` = `normalizeStatus(tmc_status 或 status)`：
    - 含"严重拥堵"→严重拥堵；含"拥堵"→拥堵；含"缓行"→缓行；含"畅通"→畅通；否则未知。
  - 若 `status ∈ {拥堵, 严重拥堵}` 且 `road` 非空且未重复 → 加入 `congestedRoads`。
- `congestedMeters` = 上述分段的拥堵距离之和。
- `error`：无 `paths[0]` 时返回 `"无可用路线"`；否则 `null`。
- `degraded` 默认 `false`。

## 7. 通知文案格式（buildNotificationContent / NotificationHelper）

生成**四个槽位**（设计文档「方案 B」）：`title` / `subText` / `contentText`（折叠态）/ `bigText`（展开态）。

**通用拼装规则**（记法：`{E}`=状态圆点，`{short(name)}`=名字超 12 字则取前 11 字 +`…`，
`{km}`=里程（≥1000m→`3.2公里`，<1000m→`800米`），`{HH:mm}`=查询时间）：

| 槽位 | 规则 |
|---|---|
| `title` | `{E} {durationMin}分 · {short(推荐名)}` |
| `subText` | `{上班/下班}路况 · {HH:mm}` |
| `contentText` | 有备选 → `备选 {E2}{最优备选名} {durationMin}分 · {label}`；仅 1 条 → `全程{km} · 一路{label}`；全部失败 → `路况没取到，点开重试` |
| `bigText` | 第 1 行（推荐）`{E} 建议走【{推荐名}】{durationMin}分 · {label}`＋（仅 1 条时）` · 全程{km}`＋（有拥堵）` · 堵{km}`；其余成功行 `› 备选【{名}】{durationMin}分 · {label}`＋（有拥堵）` · 堵{km}`；失败行 `⚪ 【{名}】查询失败` |

**要点（写进验收）**：

- 折叠态正文（`contentText`）与展开态第 1 行**都取 `pickRecommended()` 的结果**，
  **不是**列表第 0 条（列表顺序是用户录入顺序，第一条 ≠ 推荐那条）。
- 全部失败时（`pickRecommended` 返回 `null`）：`title`=`⚪ {上班/下班}路况`、`subText`=`{HH:mm}`、
  `contentText`=`bigText`=`路况没取到，点开重试`（`bigText` 前置 `⚪ `）。
- 折叠态**不放**"堵{km}"（只会在展开态出现），保持一行可扫。
- **备选行的层级标记用可见符号 `›`（U+203A），不用任何空白字符做缩进**：行首空白不保证占位 ——
  实测 `U+3000` 与半角空格在行首均不占宽（**行内空格正常**），故空白缩进在设备上不可见。
  凡需表达"次级/缩进"处一律用符号，不用空白。
- 符号选择：`›`（U+203A）同时被主字体 Roboto 与 CJK fallback（Noto Sans CJK 等，General Punctuation 区全覆盖）
  两侧覆盖，故厂商替换 Roboto 后仍可渲染（已实测设备 `NotoSansCJK-Regular.ttc` 全部 5 个 face 均含 U+203A）。
  不要选只存在于 `NotoSansSymbols-*-Subsetted` 的字符（如 `↳` U+21B3），裁剪过的系统上可能缺失。
- `formatMeters(meters)`：里程格式化（≥1000m→`3.2公里`，<1000m→`800米`；整数公里不带小数，如 `22公里`，非整数保留一位小数）。
- `shortName(name)` **仅做纯字符数截断**，严禁"去方向词/缩写"的启发式改写。

**降级提示**（由 `NotificationHelper` 负责，**不在本函数内**）：
若任一结果 `degraded == true` → `title` 前缀 `⚠️`（如 `⚠️🟡 46分 · 上班走环线`），
并在 `bigText` **末行**追加 `R.string.degraded_hint`（当前文案：`⚠️ 当前为模拟数据，非真实路况`），**不挡结论**。

> `degraded` 有两种触发原因（见 §9），文案必须对两者都成立，故**不得写死**成因
> （旧文案「真实路况获取失败，已用模拟数据」在「未配 Key」时不成立，已废弃）。

**变体逐字样例**（示例数据：路线1「上班走环线」46分 缓行 堵3.2km；路线2「上班走四环」55分 拥堵 堵8.0km；
注：示例数据仅供格式参考，真实数据中 `congestedMeters>0` 的路线 `worstStatus` 必然∈{拥堵,严重拥堵}）：

- V1｜2 条正常：
  - title：`🟡 46分 · 上班走环线`
  - subText：`上班路况 · 8:05`
  - contentText：`备选 🔴上班走四环 55分 · 拥堵`
  - bigText：`🟡 建议走【上班走环线】46分 · 缓行 · 堵3.2公里\n› 备选【上班走四环】55分 · 拥堵 · 堵8.0公里`
- V2｜只有 1 条（全程 22km，一路缓行）：
  - contentText：`全程22公里 · 一路缓行`
  - bigText：`🟡 建议走【上班走环线】46分 · 缓行 · 全程22公里`
- V5｜全部失败：title `⚪ 上班路况`；subText `8:05`；contentText `路况没取到，点开重试`；bigText `⚪ 路况没取到，点开重试`。
- V6｜降级：title `⚠️🟡 46分 · 上班走环线`；bigText 末行追加 `⚠️ 当前为模拟数据，非真实路况`。

## 8. 推荐规则（pickRecommended）

1. 过滤 `error == null`。
2. 在候选中按 `(durationSec 升序, rank(worstStatus) 升序)` 取最小值（并列取更顺畅者）。
3. 无候选返回 `null`。

## 9. 数据源开关与降级约定

**Key 解析优先级（`AmapClient.resolveKey(ctx)`，硬性）**：

```
1. App 内运行时填写并持久化在 SharedPreferences（commute_prefs/amap_web_key）的 Key
     ↓ 为空时
2. BuildConfig.AMAP_WEB_KEY（编译期兜底：local.properties 的 AMAP_WEB_KEY / CI Secret 注入）
     ↓ 仍为空
3. "" -> 走 MockClient（并置 degraded = true）
```

- 必须读**持久化**存储，不能只放内存单例：`AlarmReceiver` 被闹钟唤醒时进程可能是全新的。
- `driving()` / `geocode()` 的内层实现**纯 Key 驱动**（`driving(route, key)` / `geocode(address, city, key)`），
  不读 `Context`/`Prefs`，以便在只有 `junit` + `org.json` 的 JVM 单测环境里直接测试；
  `Context` 只在最外层 `evaluate(ctx, routes)` / `geocode(ctx, address, city)` 出现一次。
  第 12 节的 `searchPoi` / `reverseGeocode` / `staticMap` 沿用同一分层：
  内层 `(…, key)` 纯 Key 驱动可测，外层 `(ctx, …)` 只负责解析 Key。
- **`geocode()` 的定位已收窄**：它只作为 `driving()` 里「旧数据没有坐标」的兜底，
  **不再承担地址录入**（录入一律走第 12 节的 POI 搜索）。
  新录入的路线坐标必然来自 POI 选定，因此正常路径上 `driving()` 不会触发 geocode。

**`degraded == true` 的两种原因（都表示「非真实路况」）**：

1. **未配 Key**（Key 为空）→ 直接走 mock；
2. **真实调用失败**（地理编码失败 / `status != "1"` / 配额用完 / 网络异常）→ 回退 mock。

> 旧实现里「未配 Key 走 mock」返回 `degraded = false`，导致 UI 与通知完全没有任何提示、
> 用户把假数据当真数据 —— 这是已修复的缺陷。现在两条路径**都**置 `degraded = true`。

## 10. IO 契约（本环境可验证）

| 路径 | 输入 | 输出 |
|---|---|---|
| 真实（构造样例） | `sample/amap_v5_sample.json`（高德 v5 响应树，step.tmcs 单一层级） | `RouteTraffic`（durationSec/distanceMeters/segments/congestedRoads/worstStatus/congestedMeters/durationMin）+ 通知四槽位 |
| 真实（实测响应） | `sample/amap_v5_real.json`（望京→天安门，真实 Key 实测，不含 Key） | 同上（19595m / 4833s / 196 段 / 5 种状态） |
| mock | `route(id,name,direction)` + `date("YYYY-MM-DD")` + `hour(0-23)` | 同结构 `RouteTraffic`（`degraded=false`） |

校验断言（见 `test.js`，须全过）：
1. 三态可区分：同 `(date,hour)` 多个不同 `id` 的 mock 中至少出现 2 种不同 `worstStatus`。
2. 量级：所有 `durationMin ∈ [20, 60]`。
3. 稳定可复现：同一 `(id,date,hour)` 两次调用输出完全一致。
4. 推荐有效：`pickRecommended` 在多候选中选中耗时最短者。
5. `parseAmapV5` 对样例解析出的 `durationMin`、`worstStatus`、`congestedRoads`（非空，含东三环/西大望路）、
   `congestedMeters`（= 拥堵分段距离之和）与人工预期一致。
6. **字段名守卫**：样例使用 v5 字段名（`road_name` / `tmc_distance`）；若被改回 v3（`road` / `distance`），
   `congestedRoads` 会为空、分段距离会为 0，断言立即失败。
7. **tmcs 单一层级**：`parseAmapV5` 只读 `step.tmcs`；`sample/amap_v5_sample.json` 的全部 step 均为
   `step.tmcs` 挂载。反向守卫：只把 `tmcs` 挂在 `step.cost.tmcs` 的输入必须解析出 **0** 个分段。
8. **真实响应交叉验证**：`sample/amap_v5_real.json`（望京→天安门，真实 Key 实测、已确认不含 Key）
   解析出 `distanceMeters=19595`、`durationSec=4833`、`segments=196`（18 个 step），
   状态分布 `未知33 / 畅通86 / 缓行23 / 拥堵38 / 严重拥堵16`（5 种状态全覆盖）。

## 11. Key 掩码（maskKey）

`TrafficUtils.maskKey` / `node-ref/index.js: maskKey`（纯函数，两侧逐字一致）：

| 输入 | 输出 | 说明 |
|---|---|---|
| `""` / 全空白 | `""` | 调用方据此判断「未配置」 |
| 长度 ≤ 8 | `"****"` | 前后 4 位会拼出完整 Key，一律全掩码 |
| 长度 > 8 | 前 4 位 + `"****"`（固定 4 个星）+ 后 4 位 | 例：32 位 Key `0123…cdef` → `0123****cdef` |

- 掩码前先 `trim()`，与 `Prefs.setAmapKey` 的 trim 一致。
- 中间星号**定长 4 个**，不随 Key 长度变化（不泄露真实长度）。
- **日志约束**：任何 `Log.*` 输出都不得包含完整 Key 或含 Key 的请求 URL；
  高德返回非 `status:"1"` 时只打 `info` / `infocode`。

---

## 12. 地点搜索与地址录入（v3/place/text + regeo + staticmap）

> **为什么必须换接口**：`v3/geocode/geo` 做的是「结构化地址标准化」，对口语化输入会返回
> `status:"1"` **却解析到外省市**，没有任何错误信号。真实 Key 实测：
>
> | 输入 | `v3/geocode/geo` | `v3/place/text` |
> |---|---|---|
> | 中关村 | `105.171972,37.494573`（宁夏中卫） | `116.321669,39.985266`（北京海淀） |
> | 建国路88号 | `82.064910,44.884557`（新疆博乐） | `116.475777,39.906089`（现代城） |
> | 望京SOHO | `116.470293,39.996171`（住宅区「望京」） | `116.481075,39.996743`（楼栋级） |
>
> 因此本模块的判据是：**坐标只能来自用户从 POI 下拉列表的选定**，不允许用文字直接 geocode 得到坐标。

### 12.1 三个接口

| 用途 | 请求 | 返回 |
|---|---|---|
| POI 搜索（核心） | `GET v3/place/text?key=&keywords=&offset=10&page=1[&city=&citylimit=true]` | JSON，`pois[]` |
| 逆地理（选中后确认显示） | `GET v3/geocode/regeo?key=&location={lon,lat}` | JSON，`regeocode.formatted_address` |
| 静态地图（按需视觉确认） | `GET v3/staticmap?key=&location={lon,lat}&zoom=16&size=400*300&markers=mid,,A:{lon,lat}` | **`image/png`（约 30KB，不是 JSON）** |

- 不带 `city` 也能排对（实测按热度排）；`city` 非空时加 `citylimit=true` 限定城市。
- 静态地图是二进制，**不能复用 JSON 的 `get()`**，需单独的字节流方法（Kotlin `bytes()`）。
- 个人 Key QPS 很紧：实测两条路线各 2 次 geocode 即触发 `CUQPS_HAS_EXCEEDED_THE_LIMIT`（`infocode=10021`）。
  故客户端必须：**防抖 400ms + 同关键词缓存去重 + 全页单飞（同一时刻只允许一个在途请求）**，
  静态地图只在用户点按钮时加载（不随输入自动加载）。

### 12.2 `PoiItem`（Kotlin `model/Models.kt`）

| 字段 | 来源（高德字段） | 说明 |
|---|---|---|
| `name` | `name` | 如 `望京SOHO T2B座` |
| `location` | `location` | `"lon,lat"`，**唯一可信坐标来源** |
| `address` | `address` | 门牌地址，可能为空（高德回 `[]`） |
| `cityName` | `cityname` | 如 `北京市` |
| `district` | `adname` | 如 `朝阳区` |
| `type` | `type` | 如 `商务住宅;写字楼`，展示时取首段 |

### 12.3 `parsePoiSearch(json) -> List<PoiItem>`

纯函数（Kotlin `AmapClient.parsePoiSearch` / Node `parsePoiSearch`，逐字对应）：

1. `status != "1"` → 空列表（失败，含 QPS 超限 `infocode=10021`；**无结果时 `status` 仍为 `"1"` 且 `pois` 为空数组**）；
2. `pois` 缺失 / 非数组（含个别网关返回的 `{}`）→ 空列表；
3. 逐项：`name` 为空、或 `location` 不是合法 `"lon,lat"` → **丢弃该项**；
4. 其余字段经 `cleanAmapText` 清洗后填入。

**`cleanAmapText(raw)`**：`trim` 后若为 `"[]"` 或 `"null"` → 空串。
高德对空值字段返回的是 JSON 数组字面量 `[]`（不是 null、也不是空串），`org.json` 的 `optString`
会把它取成字符串 `"[]"`，不清洗就会在 UI 上显示出一个「[]」。

**`isLonLat(s)`**：`split(",")` 恰好两段、两段都是十进制数、`0 < lon < 180`、`0 < lat < 90`。
（Node 侧用正则 `^[+-]?(\d+(\.\d*)?|\.\d+)$` 校验后再 `Number()`，与 Kotlin `toDoubleOrNull` 对齐，
不接受 `0x` 前缀 / `Infinity` / 空串。）

### 12.4 `poiSubtitle(poi)` —— 下拉列表第二行

记法：`{head} · {typeFirst}`，其中

```
typeFirst = poi.type.split(";")[0].trim()
region    = poi.cityName.trim() + poi.district.trim()
head      = region 非空 ? region : poi.address.trim()
```

- `head` 与 `typeFirst` 都空 → 空串（UI 隐藏第二行）；
- `typeFirst` 空 → 只显示 `head`；`head` 空 → 只显示 `typeFirst`。

样例：`北京市朝阳区 · 商务住宅`、`北京市海淀区`、`阜通西大街491号 · 商务住宅`。

### 12.5 录入与保存规则（安卓侧）

- 起点 / 终点 / 途经点均为「输入框 + 下拉候选」，防抖 400ms 后搜索；
- 点选某一项 → 回填名称、**锁定该行的 `location`**、收起列表、状态显示「✓ 已选定」，
  并异步 `regeo` 反查完整地址作为确认（best-effort，失败不影响坐标）；
- 用户改动已选定字段的文字 → 该字段坐标**立即作废**；
- 途经点支持多个，每个都必须从下拉列表选定；选中后追加到列表（可删除），
  保存时 `waypointsText` / `waypointsCoord` 均按 `;` 拼接；
- **保存时不发任何网络请求**；
- **配了 Key 时**：任一字段没有锁定坐标 → 阻止保存并指出是哪个字段（起点/终点/途经点）；
- **未配 Key 时**：允许纯文字保存（整条链路走 mock，本就不需要坐标，不能堵死演示路径），
  提示「已保存（未配 Key 时用模拟数据，坐标留空）」。

### 12.6 IO 契约与断言

| 路径 | 输入 | 输出 |
|---|---|---|
| POI 搜索 | `sample/amap_poi_zhongguancun.json`（构造 fixture，字段按官方文档；`address:"[]"` 为空值真实形状） | `PoiItem[]` + 副标题 |

校验断言（`test.js` 的 B-17 组，须全过）：

1. 样例解析出 3 条，第 1 条 `name=中关村`、`location=116.321669,39.985266`（**北京海淀，不是宁夏中卫**）、
   `cityName=北京市`、`district=海淀区`、`address=""`（`[]` 已归一）。
2. 副标题：`望京SOHO T2B座` → `北京市朝阳区 · 商务住宅`；`中关村` → `北京市海淀区 · 地名地址信息`。
3. `status:"0"`（QPS 超限）、`pois:[]`、`pois:{}`、`null` 输入 → 一律空列表。
4. 无坐标 / 缺一半 / 非数字 / 越界 / 无名字的条目被丢弃，只保留合法者；缺失的可选字段为空串。

> fixture 目前是**构造**的（不含任何 Key）。团队拿到真实脱敏响应后可替换
> `sample/amap_poi_zhongguancun.json`；断言只依赖上述语义，不依赖 `id` / `adcode` 细节。
