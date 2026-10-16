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
| `index.js` | 纯函数（`mockDriving` / `parseAmapV5` / `pickRecommended` / `buildNotificationContent`）+ 文案工具（`formatMeters` / `shortName`）+ FNV-1a32 + CLI 入口 |
| `test.js` | QA 自测：三态可区分 / 耗时 20–60 / 稳定可复现 / 字段完整 / 推荐有效 / 样例解析 / 通知四槽位 |
| `contract.md` | 安卓与 Node 共守的算法 / 常量 / 输出契约（单一真相源） |
| `package.json` | 零依赖声明 + `scripts`（`test` / `run`） |
| `sample/amap_v5_sample.json` | 高德 v5 驾车路径规划响应样例 |

## 与安卓侧对应关系

| Node（`index.js`） | 安卓侧 | 说明 |
|---|---|---|
| `mockDriving(route, date, hour)` | `net/MockClient.kt: driving` | 确定性 mock：FNV-1a32 种子 → 距离 → 拥堵系数 → 分段 |
| `parseAmapV5(jsonTree, route)` | `net/AmapClient.kt: parseAmapV5` | 高德 v5 JSON → RouteTraffic |
| `pickRecommended(list)` | `util/TrafficUtils.kt: pickRecommended` | 推荐：耗时优先、其次更顺畅 |
| `buildNotificationContent(dir, results, timeLabel)` | `util/TrafficUtils.kt: buildNotificationContent` | 生成通知四槽位（title / subText / contentText / bigText） |

## 本环境运行方式

```bash
# 进入目录
cd node-ref

# 1) 运行自测（必须全过）
node test.js

# 2) 解析真实 v5 样例（演示 parseAmapV5）
node index.js sample/amap_v5_sample.json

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
- **派生字段**：`worstStatus` / `durationMin` / `congestedMeters` 口径两侧一致
  （`durationMin = durationSec/60`；`congestedMeters = Σ segments.distance where status ∈ {拥堵,严重拥堵}`）。
  > `extraMin`（自造的"比顺畅多X分"，基于写死的 12 m/s）已删除：高德 v5 `cost` 无对应字段，违反"数据须由高德提供"约束。
- **降级标识**：`degraded` 仅由安卓侧 `AmapClient` 在真实调用失败时置 `true`，
  mock 与真实成功均为 `false`；通知/详情的降级提示由展示层（NotificationHelper / RouteDetailActivity）负责，不在纯函数内。

## 验证边界

- ✅ 可在本环境验证：纯逻辑 + 本参考实现（`node test.js`）。
- ⏳ 仅能在 Android Studio + 真机验证（T05）：AlarmManager 精准闹钟、通知栏实际展示、
  UI Activity、真实 v5 网络调用、地理编码。
