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

| 状态 | emoji | label（展示名） | 等级 rank（越小越顺畅） | 色带 emoji | 填充色（色带 / 折线） | 文字色 |
|---|---|---|---|---|---|---|
| 严重拥堵 | 🔴 | 严重拥堵 | 3 | 🟥 | `status_heavy` `#B71C1C` | `status_heavy_text` `#8E0000` |
| 拥堵 | 🔴 | 拥堵 | 2 | 🟧 | `status_jam` `#FF3B30` | `status_jam_text` `#C62828` |
| 缓行 | 🟡 | 缓行 | 1 | 🟨 | `status_slow` `#FF9F00` | `status_slow_text` `#B26A00` |
| 畅通 | 🟢 | 顺畅 | 0 | 🟩 | `status_smooth` `#1BC34B` | `status_smooth_text` `#2E7D32` |
| 未知 | ⚪ | 未知 | 4 | ⬜ | `status_unknown` `#9E9E9E` | `status_unknown_text` `#757575` |

- **配色分两套**（2026-11）：`bandColorRes` 给**填充色**（大面积色块 / 地图折线，对齐高德观感：更亮更饱和），
  `colorRes` 给**文字前景色**（深色调，保证浅底上的对比度 ≥ 4.5:1）。两者**不可互相替代** ——
  把亮色用于 14sp 状态文字会掉到 2~3:1；把深色画成色带会偏暗。
- `emoji` 映射：`🔴`=拥堵/严重拥堵，`🟡`=缓行，`🟢`=畅通，`⚪`=未知。
- `label` 映射：严重拥堵→严重拥堵，拥堵→拥堵，缓行→缓行，畅通→**顺畅**，未知→未知。
- `rank`（推荐用）：畅通 0 < 缓行 1 < 拥堵 2 < 严重拥堵 3 < 未知 4。
- `bandEmoji` 映射（色带用，见 §13）：畅通 🟩 / 缓行 🟨 / 拥堵 🟧 / 严重拥堵 🟥 / 未知 ⬜。
  **四级配色**（对齐高德路况图例：绿畅通 / 黄缓行 / 红拥堵 / 深红严重拥堵 / 灰无数据）：
  纯文本方块没有「深红」，故按色深递进用 🟧 表示拥堵、🟥 表示严重拥堵，两档必须可区分。
  这五个字符（🟩 U+1F7E9 / 🟨 U+1F7E8 / 🟧 U+1F7E7 / 🟥 U+1F7E5 / ⬜ U+2B1C）存在于设备字体 `NotoColorEmoji.ttf`。
  通知栏**只用 emoji 表达颜色**，与上面两套 hex 无关（改 hex 不需要动通知）。
- `bandColorRes` / `colorRes` 的逐状态映射见 §13.4。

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
    拥堵/严重拥堵段的路名计入 congestedRoads（结构见 §13.5，同一路名累加米数）：
        roadName = ROAD_POOL[ (seed + index) mod ROAD_POOL.size ]
        ROAD_POOL = ["城市快速路","环线高架","主干道","某大桥","隧道"]

downgrade(status):
    缓行 -> 畅通
    拥堵 -> 缓行
    其余（畅通/严重拥堵/未知）-> 保留

clamp(v, lo, hi): 取 [lo, hi] 内的值（两端夹取）
degraded 默认 false

polylineSegments（mock 也要有，否则未配 Key 时地图上只有标记、没有线）：
    每个 segment 编 3 个确定性虚构点（只由 seed 决定），status 与该 segment 相同
    base = route.originCoord（合法 "lon,lat" 时直接用）；否则用下面的默认值
    baseLng = 116.40 + (seed mod 1000) / 10000      // 仅 originCoord 非法时使用
    baseLat = 39.90 + ((seed >>> 10) mod 1000) / 10000
    第 n 个点 = format("%.6f,%.6f", baseLng + n*0.003, baseLat + n*0.002)   // n 从 0 递增
```

### RouteTraffic 派生字段（两侧一致）

- `worstStatus`：若 `error != null` 返回 `"未知"`；否则取 `segments` 中 rank 最高者（maxBy）。
- `durationMin`：`durationSec / 60`（整数除法）。
- `congestedMeters`：`segments` 中 `status ∈ {拥堵, 严重拥堵}` 的 `distance` 之和（米）。
  **100% 来自高德 tmc 分段，替代已删除的 `extraMin`**。
- `congestedRoads`：`List<CongestedRoad>`（`{ name, meters }`），按路名累加米数，保持首次出现顺序（详见 §13.5）。
- `polylineSegments`：`List<PolylineSegment>`（`{ status, points }`），**只增不改**：
  地图页用它按路况染色，通知与详情页不读；无 polyline 数据时为空列表。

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

**折线（polyline，v5 请求参数 `show_fields=cost,tmcs,polyline`）**：

- 解析粒度是 **tmc**，不是 step。实测（真实 Key 抓取，见 `sample/amap_v5_real.json`）：
  带 `polyline` 参数时，**每个 tmc 都自带 `tmc_polyline`**，与 `tmc_status` 成对出现。
  也就是说「哪一段堵」和「这一段在哪」天然一一对应，**不需要**自己算折线累计长度再按距离插值。
  该样例里 152 个 tmc 全部带折线，产出 152 段。
- 每个 tmc：`tmc_polyline` 按 `;` 拆点，逐点 `isLonLat` 校验；点数 `< 2` 的段丢弃（画不出线）。
- 该段的染色状态就是它自己的 `tmc_status`（不是 step 的最堵值）——这是按 tmc 解析的核心收益：
  同一个 step 内「先畅通后拥堵」会被画成两种颜色，而不是整段都红。
- **兜底**：若某个 step 里所有 tmc 都缺 `tmc_polyline`，退回到 `step.polyline`，
  状态取该 step `tmcs[]` 中最堵的那个（等级：严重拥堵 4 > 拥堵 3 > 缓行 2 > 畅通 1 > 未知 0）；
  `tmcs` 为空 -> `"未知"`。没有这层兜底，某些响应会一条线都画不出来（地图上只剩标记，像坏了）。
- 输出 `polylineSegments: [{ status, points: ["lng,lat", ...] }]`；整条路线一段都没有时为 `[]`
  （地图上不画线，标记仍显示）。

**输出 RouteTraffic**：

- `distanceMeters` = `path.distance` 整数。
- `durationSec` = `path.cost.duration` 整数。
- 遍历每个 step 的 tmc 数组：每个 tmc → 一个 `TrafficSegment(status, distance)`。
  - `status` = `normalizeStatus(tmc_status 或 status)`：
    - 含"严重拥堵"→严重拥堵；含"拥堵"→拥堵；含"缓行"→缓行；含"畅通"→畅通；否则未知。
  - 若 `status ∈ {拥堵, 严重拥堵}` 且 `road` 非空 → 把该段的 `dist` **累加**到 `congestedRoads` 里同名路名的 `meters`
    （首次出现时按出现顺序插入；**不是"见过就丢"**，同一路名有多段时必须相加）。
- `congestedMeters` = 上述分段的拥堵距离之和（应等于 `congestedRoads` 各 `meters` 之和）。
- `polylineSegments`：按 step 粒度输出 `[{ status, points }]`（规则见上）；无有效 polyline 时为 `[]`。
- `error`：无 `paths[0]` 时返回 `"无可用路线"`；否则 `null`。
- `degraded` 默认 `false`。

## 7. 通知文案格式（buildNotificationContent / NotificationHelper）

生成**四个槽位**：`title` / `subText` / `contentText`（折叠态）/ `bigText`（展开态）。

> **逐字真相源是 `docs/notification-copy-spec.md`**。本文与那份规格冲突时以规格为准；
> 本文的职责是把它落成「Kotlin ↔ Node ↔ 契约」三方必须一致、可判定的条款。

**三条原则（硬性，所有取舍都从这里来）+ 一条基准**：

1. **一个槽位只说一件事，且说这件事的那一半** —— `title` 说「谁 + 多久」，
   折叠态说「多难受」，展开态说「其他选项 + 堵在哪」。
2. **凡是折叠态和展开态都要看到的信息，只能写在 `title` 里** —— 展开态走 `BigTextStyle`，
   `contentText` 会被 `bigText` 顶掉而不再渲染。**「上班还是下班」属于这一类，所以它只在 `title`。**
3. **结论在前、颜色在后** —— 通知栏从右往左省略：丢色带尾段可以忍，丢「拥堵」这个词不行。

基准：**通知链不做任何宽度判定** —— 不按像素算一行能放几个字，也不按设备决定输出几格。
App 只输出固定字段顺序，一行放不下交给系统省略；格数是产品定的分段粒度，与设备无关，
换机型 / 换 ROM 通知模板 / 换系统字号都不需要重新标定任何常量。

**2026-10 第四次改版（当前口径）**：

1. **`title` = `{方向} {路线名全名} {durationMin}分`**（例：`上班 海翔大道 27分`）。**不放状态 emoji**：
   折叠态第二行已经有「状态词 + 色带」两个颜色信号。**方向钉在第 1 个字段**：通知栏从右往左省略，
   名字尾部和耗时可能被吃掉，方向在最前面就永远保得住。
   路线名**用全名、不主动截断、不做宽度自检**：能显示多少由系统决定。
2. **`subText` 槽位停用**：`NotificationHelper` **不再调 `setSubText`**，纯函数恒返回空串
   （Android 12+ 会把它与 `title` 挤在同一行并叠加系统时间标签）。
3. **`contentText` = `{状态词} · [{路名}]{里程}` + 两个半角空格 + 4 格色带**，色带**在行尾**。
   折叠态**不出现**「最堵{路名}」（路名是最先被系统省略的尾段，给了也看不见），
   也**不再**出现「全程{km}」（总里程对「通勤前看一眼」没有意义）。
   这里没有「放不放得下」的判断，输出顺序本身就是适配策略。
4. **`bigText` 按 `shown.size` 分两种行格式**（`shown = sorted.take(MAX_NOTIFICATION_ROUTES)`，**含失败路线**）：
   - `shown.size == 1`：`notifSingleLine(rt)`（畅通→`全程没有堵点`，其余→`statusShort(rt)`），下一行 14 格色带 —— **2 行**；
   - `shown.size >= 2`：每条 `{名}␣{n}分␣{状态}[␣{里程}]`，下一行 14 格色带 —— **每条 2 行**。
     多路线行**不给路名**（四个固定字段之外再加第五个既读不出来、又最先被系统省略；
     路名只在单条路线时才有意义）。
   两种格式都**不放状态 emoji**（颜色由紧跟其后的色带表达）。

**通用拼装规则**（记法：`{方向}` ∈ {上班, 下班}，`{名}` = 路线名原样（**不截断**），
`{n}` = `durationMin`，`{状态}` = `label(worstStatus)`（**畅通 → 顺畅**），`{km}` = `formatMeters()`，
`{路名}` = `worstCongestedRoad()` 的名字，`{band4}` / `{band14}` = `bandCells(segments, 4 / 14)` 拼出的色带，
`␣` = 一个**半角空格**，`␣␣` = **两个半角空格**，`⏎` = 换行）：

| 槽位 | 规则 |
|---|---|
| `title` | `{方向}␣{名}␣{n}分`（最快那条）；降级时前缀 `⚠️`（由 `NotificationHelper` 加） |
| `subText` | **恒空串**（槽位停用，不进通知） |
| `contentText` | `statusShort(rt)` +（色带非空时）`␣␣{band4}`；其中 `statusShort` 用「状态 · 里程」统一句式（`{状态词} · [{路名}]{里程}`）；全部失败 → `路况没取到，点开重试` |
| `bigText` | 见上第 4 条；错误路线 `⚪ {名} 没取到`（**1 行**、不画色带、排最后）；超过 3 条 → 前 3 条 + `另有 N 条更慢`（**降级时不输出该行**） |

**要点（写进验收）**：

- 内部先 `sortByDuration(results)`（§13.1）；`title` / `contentText` / `bigText` 的展示顺序**都以排序结果为准**，
  最快那条取 `pickRecommended()` 的结果，**不是**列表第 0 条（列表顺序是用户录入顺序）。排序后第一条即「隐式推荐」，
  不再给任何一条加箭头前缀。
- 全部失败时（`pickRecommended` 返回 `null`）：`title`=`⚪ {上班/下班}路况`、`subText`=`""`、
  `contentText`=`路况没取到，点开重试`、`bigText`=`⚪ 路况没取到，点开重试`。**此分支行为不变。**
- **`title` 的字段顺序就是适配策略**：`{方向}` 钉在第 1 个字段，路线名用全名、不主动截断。
  通知栏放不下时由系统从右往左省略（先丢名字尾部与「N分」），方向一个字都不会丢。
  代码不量 title 的宽度、也不设「路线名上限」—— 那是设备与系统字号的事，换机型不改任何常量。
- **`displayWidth()` 只剩详情页一个用途**：App 详情页「拥堵路段清单」`roadsLine()` 的截断判定
  （`ROADS_LINE_MAX_WIDTH = 24.0`）。**通知链零调用**：通知文案不做宽度判定，
  色带格数（折叠 4 / 展开 14）是产品定的分段粒度、与设备无关，绝不代进 `displayWidth()`。
- **展开态多路线行不给「最堵{路名}」**，理由与设备宽度无关：一行里已有
  「名字 / 耗时 / 状态 / 堵多少」四个字段，第五个字段既读不出来、又是最先被系统省略的尾段；
  而路名只在**单条路线**、用户想细看时才有意义（多条路线要的是横向比谁快、谁堵）。
  因此这条分支已整体删除，不再有「按宽度取舍」的路径，也不做 `…` 截断。
  「最堵{路名}」只保留在单条路线的 `statusLine()` 里。
- **分隔符（逐字照抄，不许自创）**：
  - `title`：`{方向}` / `{名}` / `{n}分` 之间各**一个空格**，**行首不放 emoji**；
  - `contentText`：`{状态词}` 与 `{里程}` 之间是 ` · `（路名紧贴里程前，中间不加空格），
    文字与色带之间是**两个半角空格**，色带在**行尾**；
  - `bigText` 多路线行：字段之间**全部单空格**（表格行字段多，每处 ` · ` 多花 1 个字）；
  - `bigText` 单路线行：直接用 `notifSingleLine(rt)`（= `statusShort(rt)`，畅通→`全程没有堵点`），它的 ` · ` 不改。
- **单条路线那一行允许折行**：`{路名}` 不截断（只有 1 条路线，折行不会打散上下对比）。
  这是唯一允许折行的展开态行。
- **色带方向**：`bandCells` 按 `segments` 的原始顺序（从出发地到目的地）切格，
  故色带**左端 = 出发地、右端 = 目的地**，不得反向。色带格子之间**不加空格**（连成一条带子）。
- **色带为空**（`segments` 空 / 总距离 0）：`contentText` 退化为 `{状态词} · {里程}`，**行尾不留空格**；
  `bigText` 里对应色带行**整行不输出**（不留空行）。
- **换行**：`bigText` 用 `\n` 连接，**行尾不留空格、行首不留空白**（实测行首空白不占宽）。
- **状态未知**：`{状态}` = `未知`、色带格 = ⬜，`title` 不因状态变化而多任何字符。
  普通路线行**不放 `⚪`**，只有「全部失败」的 `title` 与失败行 `⚪ {名} 没取到` 保留 `⚪`
  （那里没有色带也没有状态词，`⚪` 是唯一的形状信号）。
- `›`（U+203A）、`【…】查询失败`、以及推荐箭头（U+1F449）均已**废弃**，通知文案与 App 详情页代码中零残留。
- `formatMeters(meters)`：里程格式化（≥1000m→`3.2公里`，<1000m→`800米`；整数公里不带小数，如 `22公里`）。
- `shortName(name)` **仅做纯字符数截断**，严禁"去方向词/缩写"的启发式改写；
  **通知 `title` 已不再调用它**（路线名优先、全名展示），函数本身保留（契约与 node-ref 仍收录）。
- **已下线的符号**（三行格式被两行格式取代；新格式不给路名，也不做「截到 6 字 + …」）：
  `NOTIF_ROUTE_LINES` / `NAME_LINE_MAX_WIDTH` / `NAME_LINE_ROAD_CHARS` / `nameLine()` /
  `metricLine()` / `compactLine()` / `NOTIF_ROW_LINE_MAX_WIDTH`（按设备宽度裁字段的旧常量；
  通知链不做任何宽度判定，留一个没人读的常量就是假旋钮）。
- **新增的符号**（Kotlin 与 Node 同名同义）：`NOTIF_BAND_CELLS_COLLAPSED = 4`、
  `slowMeters(segments)`（仅统计 `status == "缓行"` 的分段距离之和；不改 `congestedMeters` 语义）、
  `statusShort()`（=`{状态词} · [{路名}]{里程}`，与 [notifSingleLine] / [notifRowLine] 共用同一里程 m）、
  `notifSingleLine()`（单条路线行：畅通→`全程没有堵点`，其余→`statusShort`）、
  `notifRowLine()`（多路线表格行：`{名} {n}分 {状态}[ {里程}]`，单空格、不带路名）、
  `bandLine(rt, cells = 14)`。
- **保留不动**：`formatMeters()` 规则、`label()` 词表、**`statusLine()` 函数本身**
  （详情页 `RouteDetailActivity` 还在用它）、色带方向、失败场景那套文案。
  `bandEmoji()` 本轮改为四级配色（见 §3），已不再「保留不动」。

**行数预算**（展开态实际渲染：`title` 1 行 + `bigText` N 行；`subText` 已停用、`contentText` 在标准
`BigTextStyle` 下不渲染）：

| 路线数 | bigText 行数 | + title | 降级（bigText +1 提示行） |
|---|---|---|---|
| 1 条 | 2 | 3 | 4 |
| 2 条 | 4 | 5 | 6 |
| 3 条 | 6 | 7 | 8 |
| 4 条以上 | 6 + `另有 N 条更慢` = 7 | 8 | 6（先裁「另有」行）+ 提示 = 7 |
| 含失败路线 | 失败那条只占 1 行（不画色带） | 相应减少 | 相应减少 |

> 旧的三行格式 3 条要 **10 行**，超过展开态常见的 6~8 行预算，**第三条的色带必被系统截掉** ——
> 这是本次改版（3 行/条 → 2 行/条）的主要动机。改版后 3 条 = 7 行、4 条 = 8 行，都在预算内。

**降级时的规则（`degraded == true`，取 `results.any { it.degraded }`）**：
**不删任何内容**——展开态的说明行（名字、耗时、状态、拥堵里程）照常显示。
唯一保留的降级裁剪是「另有 N 条更慢」（降级要追加末行提示，先裁掉这行最不值钱的截断提示）。
判定口径必须与 `NotificationHelper` 追加末行提示的条件一致。

**降级提示**（由 `NotificationHelper` 负责，**不在本函数内**）：
若任一结果 `degraded == true` → `title` 前缀 `⚠️`（如 `⚠️上班 海翔大道 27分`，
方向仍在最前面），
并在 `bigText` **末行**追加 `R.string.degraded_hint`（当前文案：`⚠️ 当前为模拟数据，非真实路况`），**不挡结论**。

> `degraded` 有两种触发原因（见 §9），文案必须对两者都成立，故**不得写死**成因
> （旧文案「真实路况获取失败，已用模拟数据」在「未配 Key」时不成立，已废弃）。

### 7.1 最堵路名（worstCongestedRoad）

`TrafficUtils.worstCongestedRoad(roads: List<CongestedRoad>): CongestedRoad?` /
`node-ref/index.js: worstCongestedRoad`（纯函数，两侧逐字一致，可 JVM 测试、可镜像）：

- 语义：**按 `meters` 取最大**的那一段路；列表为空（= 无拥堵）返回 `null`。
- 米数并列时保留**首次出现**的那条（Kotlin `maxByOrNull` 只在严格更大时替换，Node 用 `>`，行为一致）。
- 只在 `congestedMeters > 0` 时才被调用/拼接：`congestedMeters == 0` 时即使 `congestedRoads` 非空也不显示任何路名。
- 通知里**只有单条路线**时显示「最堵的那一条」（`statusLine`，允许折行）；多路线行不显示任何路名
  （四个固定字段之外不加第五个，与设备宽度无关），详情页照常显示全部拥堵路段（顺序不变）。

### 7.2 变体逐字样例

> **真相源：`docs/notification-copy-spec.md` §3（S1–S6）**。下面是同一批场景在契约里的落地版本，
> 供 `test.js` / Kotlin 单测逐字对照。色带字符由 `bandCells()` 按 `segments` 切格算出，**不许硬编码**。

样例数据（规格 §3.0，方向 = 上班）：

| # | 路线名 | 耗时 | 状态 | 拥堵里程 | 最堵路段 | 全程 |
|---|---|---|---|---|---|---|
| 1 | 海翔大道 | 27 分 | 畅通 | 0 | — | 19.3 公里 |
| 2 | 成功大道 | 31 分 | 拥堵 | 5.1 公里 | 仙岳路 3.2 公里 | 17.8 公里 |
| 3 | 环岛干道 | 38 分 | 严重拥堵 | 12.5 公里 | 演武大桥 6 公里 | 21.0 公里 |

- **S1｜单条 · 全程通畅**（只有路线 1）：
  - `title`：`上班 海翔大道 27分`
  - `subText`：`""`
  - `contentText`：`顺畅  🟩🟩🟩🟩`
  - `bigText`（2 行；全部失败之外的「无拥堵」单条场景）：
    ```
    全程没有堵点
    🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩
    ```
  - 行数 3（含 title）。
- **S2｜单条 · 有拥堵**（只有路线 2）：
  - `title`：`上班 成功大道 31分`
  - `contentText`：`拥堵 · 仙岳路5.1公里  🟨🟨🟨🟧`
  - `bigText`（2 行；单条路线行 = `notifSingleLine(rt)` = `statusShort(rt)`，**不带「堵」字、不带「最堵{路名}」**）：
    ```
    拥堵 · 仙岳路5.1公里
    🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟧🟧🟧🟧
    ```
- **S3｜多条 · 全部通畅**（3 条改成 27 / 31 / 38 分且全为畅通）：
  - `title`：`上班 海翔大道 27分`；`contentText`：`顺畅  🟩🟩🟩🟩`
  - `bigText`（6 行）：每条 `{名} {n}分 顺畅` + 14 格 🟩；行数 7（含 title）。
- **S4｜多条 · 其中有拥堵**（本文样例数据）：
  - `title`：`上班 海翔大道 27分`；`contentText`：`顺畅  🟩🟩🟩🟩`
  - `bigText`（6 行）：
    ```
    海翔大道 27分 顺畅
    🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩
    成功大道 31分 拥堵 5.1公里
    🟨🟨🟨🟨🟨🟨🟨🟨🟨🟨🟧🟧🟧🟧
    环岛干道 38分 严重拥堵 12.5公里
    🟨🟨🟨🟨🟨🟨🟥🟥🟥🟥🟥🟥🟥🟥
    ```
  - 多路线行**一律不带路名**：无论路线名长短，都只输出四个固定字段；
    即使路线名短到 3 字（`走环线 26分 拥堵 3公里`）也不拼，与设备宽度无关。
  - 行数 7（含 title）。
- **S5｜某条失败**（路线 1 正常、路线 2 `error != null`）：
  - `contentText`：`顺畅  🟩🟩🟩🟩`（只讲最快那条）
  - `bigText`（3 行；成功那条**仍带名字**，因为条目数 ≥ 2）：
    ```
    海翔大道 27分 顺畅
    🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩
    ⚪ 成功大道 没取到
    ```
  - 行数 4（含 title）。
- **S6｜全部失败**：`title`=`⚪ 上班路况`、`subText`=`""`、`contentText`=`路况没取到，点开重试`、
  `bigText`=`⚪ 路况没取到，点开重试`。**一个字都不改**（今天已经带方向、已经说清该怎么办）。
- **S7｜降级**（`degraded=true`）：`title`=`⚠️上班 海翔大道 27分`（`⚠️` 由 `NotificationHelper` 加），
  `bigText` 内容不变，仅末行追加 `⚠️ 当前为模拟数据，非真实路况`；`contentText` 不变。
- **S8｜状态未知**（单条，`worstStatus=未知`、无拥堵）：`title`=`上班 海翔大道 46分`
  （**title 不因状态多任何字符**）、`contentText`=`未知  ⬜⬜⬜⬜`、
  单条 `bigText` 首行 = `未知`（只有畅通才报「全程没有堵点」，未知走 `statusShort` → `未知`）、色带 = 14 个 ⬜。
- **S9｜> 3 条**（7 条，全畅通）：前 3 条各 2 行 + 末行 `另有 4 条更慢` = 7 行（+ title = 8 行）；
  降级时该行被裁掉（其余内容不变）。
  ```
  路线0 30分 顺畅
  🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩
  路线1 31分 顺畅
  🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩
  路线2 32分 顺畅
  🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩🟩
  另有 4 条更慢
  ```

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
5. `parseAmapV5` 对样例解析出的 `durationMin`、`worstStatus`、`congestedRoads`（非空，含东三环/西大望路，
   且 `meters` 分别为 3000 / 6000）、`congestedMeters`（= 拥堵分段距离之和）与人工预期一致。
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

### 12.1 四个接口

| 用途 | 请求 | 返回 |
|---|---|---|
| POI 搜索（核心） | `GET v3/place/text?key=&keywords=&offset=10&page=1[&city=&citylimit=true]` | JSON，`pois[]` |
| 周边搜索（地图选点） | `GET v3/place/around?key=&location={lon,lat}&radius=500&offset=8&page=1` | JSON，`pois[]`（**与 `place/text` 同构**） |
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

### 12.7 地图选点（MapView + `v3/place/around`）

需求背景：POI 候选只能当「参考位置」，用户要能把点**在地图上挪准**再带回编辑页。

**两把 Key，不能混用**：

| 偏好键 | 服务平台 | 用途 |
|---|---|---|
| `amap_web_key` | Web 服务 | HTTP 接口：`place/text`、`place/around`、`regeo`、`driving`、`staticmap` |
| `amap_android_key` | Android 平台（绑定 Package name + SHA1） | 地图 SDK 渲染：`MapsInitializer.setApiKey` / `AMapLocationClient.setApiKey` |

两者都只存 SharedPreferences（App 内填写），**任何被 git 跟踪的文件里都不出现 Key 明文**。

**隐私合规（顺序是硬要求）**：

```
MapsInitializer.updatePrivacyShow(ctx, true, true)
MapsInitializer.updatePrivacyAgree(ctx, true)      // 本项目两个 SDK 均为 boolean 重载
AMapLocationClient.updatePrivacyShow / updatePrivacyAgree（同上）
MapsInitializer.setApiKey(androidKey)              // 必须早于 MapView 创建
MapView(ctx).onCreate(savedInstanceState)         // 最后才创建
```

- 只在实际要显示地图时调用（不放在 `Application.onCreate`）；
- 用户拒绝 → `privacy_agreed=false`，其余功能不受影响，选点页展示「同意」闸门页（不构建 MapView，因此不会黑屏/崩溃）。

**选点页行为（`MapPickerActivity`）**：

- 入参：`location`（`"lon,lat"`，可缺省）；缺省且有定位权限 → 定位位置，否则默认天安门 `116.397463,39.909187`；缩放 17；
- 地图拖动**停止后**（`onCameraChangeFinish`）+ 400ms 防抖才发请求；拖动过程中不发；
- 一次刷新 = `regeo`（中心点地址）+ `place/around`（500 米、8 条）**串行执行、共用一道单飞闸门**；
- 出参：`location` / `name` / `address`，编辑页拿到后必须走 `PoiField.pick(poi)`（锁定坐标 + 回填名称），
  不允许绕过它直接改 `selected`（否则会与「文字变动即作废坐标」的机制打架）；
- 未配 Android Key → 显示提示文案而不是白屏；未配 Web 服务 Key → 地图可拖、可确认坐标，但不显示地址与附近地点。

**`searchAround` 的 Kotlin 签名（与 `searchPoi` 对齐）**：

```kotlin
fun searchAround(location: String, radius: Int, key: String): List<PoiItem>   // 纯 Key 驱动，JVM 可测
fun searchAround(ctx: Context, location: String, radius: Int = 500): List<PoiItem>
```

坐标一律是 `"lon,lat"` 单串，**不提供 `(lat, lng)` 重载**：高德所有接口都是经度在前，
拆成两个 Double 参数是这类 bug 的高发点。解析复用 `parsePoiSearch`（返回结构与 `place/text` 同构）。

---

## 13. 排序与色带（sortByDuration / statusLine / bandCells / bandEmoji / bandColorRes）

> 本节是通知栏与 App 详情页**共用**的展示层核心逻辑。Kotlin（`TrafficUtils`）与 Node（`index.js`）
> 必须**逐字对应**，包括并列规则与空格回填规则。
>
> **详情页的 UI 不需要镜像**（它不产生跨端契约）：详情页那条「连续色带」由 Kotlin 的
> `widget/BandView` 直接按原始 tmc 分段绘制，Node 侧没有对应实现，也不需要有。

### 13.1 `sortByDuration(list) -> List<RouteTraffic>`

```
排序键（升序）：(error != null ? 1 : 0) , durationSec , rank(worstStatus)
```

- `error != null` 的路线**没有有效耗时**，一律排最后（不参与"谁更快"的比较）。
- 耗时相同时取 `rank(worstStatus)` 更小者（更顺畅的排前面）。
- 完全并列时保持输入顺序（Kotlin `sortedWith` / JS `Array.prototype.sort` 都是稳定排序）。
- **返回新列表**，不修改入参。

### 13.2 `bandCells(segments, cells) -> List<String>`

把整条路按里程等分成 `cells` 个区间，每格用"占该格里程最多的状态"表示，得到一条色带。

```
1. total = Σ segment.distance
2. total <= 0 或 cells <= 0 -> []（空列表）
3. cellWidth = total / cells            // 浮点，不要整数除法
4. cursor = 0.0
   for seg in segments:
       segStart = cursor ; segEnd = cursor + seg.distance
       if seg.distance <= 0: cursor = segEnd ; continue
       for i in 0 until cells:
           cStart = i * cellWidth ; cEnd = (i+1) * cellWidth
           overlap = min(segEnd, cEnd) - max(segStart, cStart)
           if overlap > 0: votes[i][seg.status] += overlap     // Double 累加
       cursor = segEnd
5. 每格：取 votes 最大者；票数并列时取 rank 更大者（更堵，保守）
6. 空格回填（某格一个分段都没覆盖）：
       先向前找最近的非空格；找不到再向后找；都没有 -> "未知"
7. 返回 cells 个标准状态字符串（畅通/缓行/拥堵/严重拥堵/未知）
```

**必须遵守的细节**：

- 用 `Double`/`Number` 累加，**不要整数截断**；也不要四舍五入，避免浮点误差导致漏判。
- **1 米的拥堵段不能把整格染红**：票数是"里程"，1 米在千米级的格里必然输给其它状态。
- 「并列取更堵」是**保守**选择：宁可让用户以为更堵，也不要美化路况。
- 格数：**只有通知栏用格数** —— `NOTIF_BAND_CELLS = 14`（展开态，色带独占一行）、
  `NOTIF_BAND_CELLS_COLLAPSED = 4`（折叠态）。两个数字都是**产品定的分段粒度**：
  展开态要看得出红黄分布、锁屏只够瞄一眼；与设备宽度、系统字号、ROM 通知模板无关，
  换机型不重新标定。产品改粒度时两侧同步改这两个常量即可，代码里没有任何宽度判定。
  App 详情页**已不再压格**：改用 `widget/BandView` 按原始 tmc 分段等比例绘制（一条路 100~200 段，
  段宽 = 控件宽度 × 该段距离 / 总距离），因此 `DETAIL_BAND_CELLS = 20` 已**停用**
  （Kotlin 侧标 `@Deprecated`）：常量两侧仍保留，只为 `test.js` 的 20 格用例与
  `verify_iter2.js` 的三边常量核对继续成立，**不要再拿它做 UI**。
- `cells > total`（每格不足 1 米）时不得崩、不得越界。

### 13.3 `statusLine(rt) -> String`

状态行，**App 详情页折叠态**（`resStatus`）与**通知单条路线的展开态那一行**共用的同一套拼装：

```
s = label(worstStatus)                       // 畅通 -> 顺畅
if congestedMeters > 0:
    s += " · 堵" + formatMeters(congestedMeters)
    worst = worstCongestedRoad(congestedRoads)
    if worst != null: s += " · 最堵" + worst.name
```

- 无拥堵 → 只有状态词（详情页不加「全程」，因为展开明细的摘要行已经有「全程 X 公里」）。
- 有拥堵但路名缺失 → 只有「堵{km}」，**不输出半截的「最堵」**。
- **通知折叠态不用它**（改用 `statusShort`，即同样的前两段、去掉「最堵{路名}」）：
  锁屏这行固定是「结论 → 两个空格 → 色带」，路名是第五个信息、又是最先被系统省略的尾段；
  展开态多路线行同理 —— 所以「最堵{路名}」只剩**单条路线**这一个出口，与设备宽度无关。
  **本函数一个字都不改**（详情页依赖它）。
- 纯函数、无 android.* 依赖，与 `node-ref/index.js: statusLine` 逐字对应。

### 13.3b `statusShort(rt) -> String`

`label(worstStatus)` +（m > 0 时）`" · " + {路名} + formatMeters(m)`，**不带「堵」字、不带「最堵{路名}」**。
里程 m：`congestedMeters > 0` → 取 `congestedMeters`（拥堵分支，路名取 [worstCongestedRoad]）；
`worstStatus == "缓行"` → `slowMeters(segments)`（缓行段不记录路名，故不带路名）；其余 → 0。
路名缺位（[congestedRoads] 为空或路名为空串）退化为 `{状态词} · {里程}`。
只给通知折叠态正文（`contentText` 主体）与展开态单条路线行用，两者同源。与 `node-ref/index.js: statusShort` 逐字对应。

### 13.3c `slowMeters(segments) -> Int`

纯函数：只把 `status == "缓行"` 的分段 `distance` 加起来。不改数据模型、不改
[RouteTraffic.congestedMeters] 的语义（后者只统计拥堵 / 严重拥堵）。缓行段的路名不记录，
所以缓行里程拼进文案时**不带路名**，与 `notifRowLine` / `statusShort` 统一「状态 · 里程」句式。
与 `node-ref/index.js: slowMeters` 逐字对应（Kotlin 与 Node 同值）。

### 13.3d `notifSingleLine(rt)` / `notifRowLine(rt)`

- `notifSingleLine(rt)`：展开态**只有 1 条路线**时的那一行，与折叠态同源（同一个 [statusShort]）。
  畅通 → `全程没有堵点`（全通畅只剩一句确认）；其余 → `statusShort(rt)`。
  **只有畅通才报全通畅**，消除「纯缓行误报全程没有堵点」。
- `notifRowLine(rt)`：展开态 **2 条及以上**时每条路线的那一行：`{名}␣{n}分␣{状态}[␣{里程}]`
  （字段间单空格、不带路名、不含「堵」字）。与 [statusShort] 共用同一个里程 m。
- 两个函数与 `node-ref/index.js` 同名同义（`notifSingleLine` / `notifRowLine`）。

### 13.4 `bandEmoji(status)` / `bandColorRes(status)` / `colorRes(status)`

- `bandEmoji`：畅通 🟩 / 缓行 🟨 / 拥堵 🟧 / 严重拥堵 🟥 / 未知 ⬜。**返回单字符**，
  四档按色深递进（拥堵橙、严重拥堵红，必须可区分，对齐高德路况图例）。
  多格拼接由调用方做（通知里用 `cells.map(bandEmoji).join('')`，方块之间不加空格）。
- `bandColorRes`：**填充色**（`colors.xml` 的 `R.color.status_*`，Node 侧返回同色 hex：
  畅通 `#1BC34B` / 缓行 `#FF9F00` / 拥堵 `#FF3B30` / 严重拥堵 `#B71C1C` / 未知 `#9E9E9E`）。
  用于 `widget/BandView` 的色带与地图折线（`RouteEditActivity`）。
- `colorRes`：**文字色**（`R.color.status_*_text`，Node 侧 hex：
  畅通 `#2E7D32` / 缓行 `#B26A00` / 拥堵 `#C62828` / 严重拥堵 `#8E0000` / 未知 `#757575`）。
  只用于状态**文字**（详情页状态行、行程单行内状态、主页 Key 提示）。
- 两套色值**故意不同**：填充色更亮（对齐高德），文字色更深（对比度）。别把 `colorRes` 画成色带，
  也别拿 `bandColorRes` 给 14sp 文字上色。
- 通知栏**不读**这两套 hex：它用 `bandEmoji` 的 emoji 方块表达颜色。

### 13.5 `CongestedRoad`

```kotlin
/** 一段拥堵路段：路名 + 该路上的拥堵里程（米）。同一路名的多个 tmc 分段需累加。 */
data class CongestedRoad(val name: String, val meters: Int)
```

- `RouteTraffic.congestedRoads: List<CongestedRoad>`（**不再**是 `List<String>`）。
- 累加规则：遍历 tmc 时，`status ∈ {拥堵, 严重拥堵}` 且路名非空 → `map[road] += dist`；
  用 `LinkedHashMap`（Kotlin）/ 数组 + 线性查找（Node）保持**首次出现顺序**。
- 不变量：`congestedRoads.sumOf { meters } == congestedMeters`。
- App 详情页展示：`朝阳门内大街辅路 40米 · S12机场高速入口 1.2公里`（路名 + `formatMeters(meters)`）。

### 13.6 校验断言（`test.js` B-18 ~ B-21 / `verify_iter2.js` C31、C32 须全过）

1. `sortByDuration`：耗时升序、`error` 置底、同耗时取更顺畅、完全并列稳定、不修改入参。
2. `bandCells`：单状态全程 → 全同色；两段各半 → 前后各半；1 米分段不染色；空 / 总距离 0 / cells<=0 → `[]`；
   `cells > total` 不崩且长度正确；一格内票数并列 → 取更堵；「未知」段 → `未知`（⬜）。
3. 真实响应 196 段：14 格 / 20 格（20 仅回归用例，详情页已不用格数）均正常，且 14 格不能全红（畅通段必须体现出来）。
4. 通知文案：> 3 条路线时只显示前 3 条 + `另有 N 条更慢`（降级时不输出该行）；
   失败行 `⚪ {名} 没取到` 不画色带且排最后；**每条路线最多 2 行**（说明行 + 色带行），
   单条路线时说明行不写名字和耗时（`statusLine` 或 `全程没有堵点`）；
   `contentText` 以状态词开头、以 4 格色带结尾（无色带时行尾无空格）；
   `title` 以方向开头、路线名用全名（不做任何宽度自检）；
   展开态多路线行固定四字段且**不含「最堵」**（不做任何宽度判定）。
5. `congestedRoads`：同一路名的多段累加（样例：东三环 1000+2000+4000=7000，四惠桥 3000），
   顺序 = 首次出现顺序。
6. `worstCongestedRoad`：取 `meters` 最大者；空列表 → `null`；单条 → 它自己；并列取首次出现的那条。
