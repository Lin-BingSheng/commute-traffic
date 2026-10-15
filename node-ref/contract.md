# 通勤路况 · 共享契约（Kotlin 与 Node 共守的单一真相源）

> 本文件定义安卓侧（`app/...`）与 Node 参考实现（`node-ref/index.js`）必须**逐字一致**的常量、算法与输出契约。
> 任何一侧修改，必须同步另一侧，并以本文件为准。

---

## 1. 方向常量

| 名称 | 值 |
|---|---|
| `DIR_WORK`（上班） | `0` |
| `DIR_HOME`（下班） | `1` |

## 2. 自由流速度

```
FREE_FLOW_SPEED = 12.0   // 米/秒 ≈ 43 km/h
extraMin = max(0, durationSec - floor(distanceMeters / 12)) / 60   // 整数除法，单位分钟
```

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
baseSec        = floor(distanceMeters / 12)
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
- `extraMin`：见第 2 节。

## 6. 高德 v5 解析（parseAmapV5）

**输入 JSON 树**（省略号表示可省略）：
```
{
  "status": "1",
  "route": {
    "paths": [{
      "distance": "21000",
      "cost": { "duration": "1500" },
      "steps": [
        { "road": "路名", "tmcs": [ { "tmc_status": "拥堵", "distance": "8000" } ] }
      ]
    }]
  }
}
```

**输出 RouteTraffic**：

- `distanceMeters` = `path.distance` 整数。
- `durationSec` = `path.cost.duration` 整数。
- 遍历 `steps[].tmcs[]`：每个 tmc → 一个 `TrafficSegment(status, distance)`。
  - `status` = `normalizeStatus(tmc_status 或 status)`：
    - 含"严重拥堵"→严重拥堵；含"拥堵"→拥堵；含"缓行"→缓行；含"畅通"→畅通；否则未知。
  - 若 `status ∈ {拥堵, 严重拥堵}` 且 `road` 非空且未重复 → 加入 `congestedRoads`。
- `error`：无 `paths[0]` 时返回 `"无可用路线"`；否则 `null`。
- `degraded` 默认 `false`。

## 7. 通知文案格式（buildNotificationText / NotificationHelper）

```
逐行（每条 route）：
    error != null  -> "⚠️ ${name}：获取失败"
    否则           -> "${emoji} ${name} ${durationMin}分·${label}${extraMin>0 ? '（多'+extraMin+'分）' : ''}"
末尾（若有推荐） -> "👉 推荐走${recommended.name}"
多行以 '\n' 拼接为 BigTextStyle 正文
```

- `recommended` = `pickRecommended(results)`；无可用推荐则不追加末尾行。
- **降级提示**（由 NotificationHelper / 详情页负责，不在本函数内）：
  若任一结果 `degraded == true`，在正文**最前面**加 `"⚠️ 数据可能不准\n"`。

## 8. 推荐规则（pickRecommended）

1. 过滤 `error == null`。
2. 在候选中按 `(durationSec 升序, rank(worstStatus) 升序)` 取最小值（并列取更顺畅者）。
3. 无候选返回 `null`。

## 9. 数据源开关与降级约定

- 唯一开关：`BuildConfig.AMAP_WEB_KEY` 是否为空 → 空走 mock，非空走真实。不新增显式开关。
- `degraded == true`：真实调用失败（配额/网络/状态非 1）回退 mock 时置位，表示"数据可能不准"。

## 10. IO 契约（本环境可验证）

| 路径 | 输入 | 输出 |
|---|---|---|
| 真实 | `sample/amap_v5_sample.json`（高德 v5 响应树） | `RouteTraffic`（durationSec/distanceMeters/segments/congestedRoads/worstStatus/extraMin/durationMin）+ 通知文案 |
| mock | `route(id,name,direction)` + `date("YYYY-MM-DD")` + `hour(0-23)` | 同结构 `RouteTraffic`（`degraded=false`） |

校验断言（见 `test.js`，须全过）：
1. 三态可区分：同 `(date,hour)` 多个不同 `id` 的 mock 中至少出现 2 种不同 `worstStatus`。
2. 量级：所有 `durationMin ∈ [20, 60]`。
3. 稳定可复现：同一 `(id,date,hour)` 两次调用输出完全一致。
4. 推荐有效：`pickRecommended` 在多候选中选中耗时最短者。
5. `parseAmapV5` 对样例解析出的 `durationMin`、`worstStatus`、`congestedRoads` 与人工预期一致（样例含"拥堵"段，`congestedRoads` 非空）。
