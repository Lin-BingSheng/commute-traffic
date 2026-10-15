# node-ref · 核心算法 Node 参考实现

本目录是「通勤路况」App 核心纯逻辑的 **Node 参考实现**，与安卓侧
（`app/src/main/java/com/example/commutetraffic/...`）的算法、常量、输出契约**完全一致**，
单一真相源见 [`contract.md`](./contract.md)。

本机有 Node 18 / 22 即可验证核心算法，**无需 Android SDK / 模拟器**。

## 文件说明

| 文件 | 说明 |
|---|---|
| `index.js` | 4 个纯函数 `fnv1a32` / `mockDriving` / `parseAmapV5` / `pickRecommended` / `buildNotificationText` + CLI 入口 |
| `test.js` | QA 自测断言（三态可区分 / 20–60 分 / 稳定可复现 / 推荐有效 / 样例解析） |
| `contract.md` | Kotlin 与 Node 共守的单一真相源 |
| `sample/amap_v5_sample.json` | 高德 v5 驾车路径规划响应样例 |
| `package.json` | 零依赖声明 + `test` / `run` 脚本 |

## 运行方式

```bash
cd node-ref

# 1) 解析高德 v5 样例：输出 RouteTraffic 摘要 + 通知文案
node index.js sample/amap_v5_sample.json

# 2) 生成一条 mock 路线：输出摘要 + 通知文案
node index.js --mock --id r1 --name 走环线 --dir 0 --date 2026-05-12 --hour 8

# 3) 跑断言（QA 验收）
node test.js
# 或
npm test
```

## 断言说明（`test.js`）

1. **三态可区分**：同 `(date,hour)` 多个不同 `id` 的 mock 中至少出现 2 种不同 `worstStatus`。
2. **量级**：所有 `durationMin ∈ [20, 60]`。
3. **稳定可复现**：同一 `(id,date,hour)` 两次调用输出完全一致。
4. **推荐有效**：`pickRecommended` 在多候选中选中耗时最短者。
5. **样例解析**：`parseAmapV5` 对样例解析出的 `durationMin`、`worstStatus`、`congestedRoads` 与人工预期一致（`congestedRoads` 非空）。

> 任一项失败即以非零退出码终止，不会放宽断言；请优先修正算法或样例。
