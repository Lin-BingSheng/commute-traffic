# 第 2 轮独立验证报告（QA · 严过关）

- 项目：`D:\MyGithub\commute-traffic`（Android 原生 Kotlin + `node-ref/` JS 镜像）
- 验证对象：未提交工作区（实现改动 = 工程师本轮；文档在本轮验证期间被其它 teammate 并发更新）
- 独立验证脚本：`node-ref/verify_iter2.js`（新增，**30 项**对抗性断言）
- 运行命令：
  `cd D:/MyGithub/commute-traffic && "C:/Users/Administrator/.workbuddy/binaries/node/versions/22.22.2-6/node.exe" node-ref/verify_iter2.js`
- 结果：**30 / 30 通过，0 失败**（另：工程师自带 `test.js` 19 项、`qa_ext_check.js` 8 项也全过）
- 路由判定：**NoOne（未发现源码 Bug、未发现测试 Bug）**

> 过程说明：本报告初稿核对时，`docs/notification-redesign.md` 仍是旧版（含 `堵8.0公里` / 12 字截断 / `8:05` / contentText 缺 emoji）；验证期间该文档与 `ARCHITECTURE.md`/`PRD.md`/`*.mermaid` 被其它 teammate 并发更新为“已按实现逐字对齐”版。**本报告结论一律以“当前工作区文件”为准**，并已对新版文档重新逐字核对。

---

## 一、验证清单

| # | 验证项 | 结果 | 说明 |
|---|---|---|---|
| 一-1 | 推荐不在第 0 位时 contentText / bigText 第 1 行取推荐 | ✅ | 3 条路线、最短耗时在第 2 位；推荐在 bigText 中只出现 1 次、未混入“备选” |
| 一-2 | 推荐在第 0 位（对照组） | ✅ | 同 C1 |
| 一-3 | 耗时并列规则（durationSec → statusRank） | ✅ | 缓行 优先于 拥堵；完全并列取列表首个（与 Kotlin `minWithOrNull` 首个最小一致） |
| 二-4 | `tmcs=[]` + `cost.tmcs` 有值 → 兜底生效 | ✅ | 解析 2000m / congestedMeters=2000 |
| 二-5 | `tmcs` 与 `cost.tmcs` 都存在 → 取 `step.tmcs` | ✅ | 与 Kotlin `tmcsOf` 同序 |
| 二-6 | `road_name` null / 空串 / 缺失 → 无空串条目 | ✅ | congestedRoads 只含有效路名 |
| 二-7 | `tmc_status` 缺失 / 空串 → 归一化“未知”，不计入 congestedMeters | ✅ | 未知,未知,畅通 / cm=0 |
| 二-8 | `tmc_distance` = "0" / 缺失 / 非数字 → 0，不抛异常 | ✅ | dist=0,0,0 |
| 二-9 | `paths=[]` / route 缺失 / null 树 → error="无可用路线" | ✅ | 三种空输入均命中 |
| 三-10 | 全部失败 → 四槽位 = 设计稿 V5 逐字 | ✅ | 见 C18 |
| 三-11 | 单条路线 → 四槽位 = 设计稿 V2 逐字 | ✅ | 见 C18 |
| 三-12 | `congestedMeters=0` → bigText 不含“堵” | ✅ | 且 label 用“顺畅” |
| 三-13 | 备选自身 error → contentText="备选 X 查询失败" | ✅ | 仅当全部备选失败才显示；有成功备选时不误报 |
| 三-14 | 超长名（13 字）截断 + title 长度 | ✅ | `take(11)+…`（21 码元） |
| 四-15 | formatMeters 0/999/1000/1500/8000/22000 | ✅ | 0米/999米/1公里/1.5公里/8公里/22公里 |
| 四-16 | formatMeters 与 Kotlin `(m+50)/100` 整数运算 0–60000 全区间一致 | ✅ | 0 处差异（无 JS 浮点问题） |
| 五-17 | 设计稿 §9 V1/V3 逐字（全名 + emoji + 整数公里） | ✅ | 7 处逐字一致 |
| 五-18 | 设计稿 §9 V2/V5/V8 逐字（title 截断、bigText 全名） | ✅ | 一致 |
| 五-28 | 设计稿 §9 V4（某条失败）逐字 | ✅ | 一致 |
| 五-29 | 设计稿 §9 V6（降级）标题前缀 ⚠️ + 末行 degraded_hint | ✅ | 首行仍为结论 |
| 五-30 | 设计稿 §9 V7（状态未知）逐字 | ✅ | 未知条不显示“堵” |
| 五-27 | 域不变量：含拥堵分段 → worstStatus ∈{拥堵,严重拥堵} | ✅ | 文档 L222 已注明示例数据说明 |
| 六-19 | Kotlin bigText 备选行前缀 = U+3000 + 半角空格 | ✅ | 逐字节一致 |
| 六-20 | JS 备选行行首 = Kotlin 前缀 | ✅ | codePoint 0/1 = 0x3000 / 0x20 |
| 六-21 | 符号 `·` / `【】` / emoji / `⚠️` 位置 | ✅ | 一致 |
| 六-22 | 常量 / 函数名三边一致 | ✅ | 仅一处 Low（见下） |
| 六-23 | 源码（.kt/.js）中 extraMin/FREE_FLOW_SPEED/buildNotificationText 零命中 | ✅ | 仅注释提及 |
| 六-24 | RouteDetailActivity / Models 无残留引用 | ✅ | 仅注释 |
| 七-25 | Kotlin `pickRecommended` 用引用比较 `!==` 剔除推荐 | ✅ | 用 `!=` 会误剔除内容相同的两条 |
| 七-26 | 时间标签来源 SimpleDateFormat("HH:mm") → 真机补零 | ✅ | 纯函数正确透传；文档已对齐为 `08:05` |
| — | **Kotlin 编译 / JVM 单测 / 真机通知展示** | ⬜ **未验证** | 本机无 Gradle（无 `gradlew`/wrapper）、无 Android SDK（`ANDROID_HOME` 空）、JDK 仅 1.8；仅能读码核对。CI 负责 |

---

## 二、发现的问题（按严重度）

### P0 / P1 / P2：无（无源码 Bug、无测试 Bug）。

### Low（不阻断交付）

1. **`contract.md` 未以函数名提及 `formatMeters`**
   - 复现：`grep -n "formatMeters" node-ref/contract.md` → 无命中（仅 §7 以 `{km}` 记法描述规则；`shortName` 在 L175 有提及）
   - 影响：契约自称单一真相源，但里程工具函数名未列出。建议补一行。

2. **`RouteDetailActivity` 降级提示仍在“推荐条之上”（首行）**
   - `RouteDetailActivity.kt:56`：`if (anyDegraded) append("${getString(R.string.degraded_hint)}\n")` 位于推荐行之前。
   - 通知（NotificationHelper）已按设计把降级提示放**末行**；详情页未同步“结论永远第一行”。设计 §5 主要针对通知，故仅 Low。

> 原报告草稿中列出的 `docs/ARCHITECTURE.md` / `docs/PRD.md` / `docs/class-diagram.mermaid` / `docs/sequence-diagram.mermaid` 的陈旧引用（`extraMin`/`FREE_FLOW_SPEED`/`buildNotificationText`），在本次验证期间已被其它 teammate 更新清除 —— **现已全部解决，不再是问题**。`notification-redesign.md` §9 的逐字样例也已更新为与实现一致（本报告 C17/C18/C28/C29/C30 已对**新**版本复核通过）。

---

## 三、文档修正清单

**无必须修正项。** 当前工作区文档与实现逐字一致（见 C17/C18/C28/C29/C30）。
仅两条建议（Low，非阻断）：

| 文件 | 位置 | 建议 |
|---|---|---|
| `node-ref/contract.md` | §7（约 L154-176） | 补写 `formatMeters` 函数名（现仅有 `{km}` 记法） |
| `app/.../RouteDetailActivity.kt` | L54-61 | 与通知一致，把降级提示从首行移到推荐行之后 |

---

## 四、高德官方文档核对结果（独立拉取，不采信前序结论）

拉取 URL：
1. `https://lbs.amap.com/api/webservice/guide/api/newroute`（官方「路径规划 2.0」Web 服务 API 文档，更新于 2026-06-17）
2. 旁证（第三方，用于交叉验证层级说法）：`https://www.apifox.cn/apidoc/docs-site/759159/api-14580571`（Apifox 社区 schema）；`https://www.jumdata.com/product/code/route_planning`（含“上层”列）

### 逐条核对

| 待核对 | 官方文档原文 | 判定 |
|---|---|---|
| 道路名字段 | 返回结果：`road_name` — **分段道路名称** | ✅ v5 为 `road_name`（非 `road`） |
| 分段距离字段 | `tmc_distance` — 从当前坐标点开始 step 中路况相同的距离 | ✅ 为 `tmc_distance` |
| 分段状态字段 | `tmc_status` — 路况信息：未知/畅通/缓行/拥堵/严重拥堵 | ✅ 为 `tmc_status` |
| `cost` 对象字段 | 驾车 `cost` 仅：`duration` / `tolls` / `toll_distance` / `toll_road` / `traffic_lights` | ✅ **确无任何“理论畅通时长”字段** |
| `tmcs` 挂载层级 | 官方返回结果表中 `tmcs` 与 `cost` **同列（同级）**，即 `step.tmcs`；step 另有 `road_name`/`step_distance` | ⚠️ **官方仅一处写法 = `step.tmcs`** |

### 结论（本节为重要产出）

- **架构师“字段名”结论全部成立**：`road_name` / `tmc_distance` / `tmc_status` 正确；`cost` 确无“理论畅通时长” → 删除 `extraMin`/`FREE_FLOW_SPEED` 合规且必要。✅
- **前序“官方文档两处写法互相矛盾”这一措辞不准确**：官方（lbs.amap.com）只有**一处**写法 —— `step.tmcs`（与 `cost` 同级）。`step.cost.tmcs` 来自**第三方 Apifox schema**，并非高德官方文档；第三方 `jumdata` 的“上层”列也把 `tmcs` 的父级标为 `show_fields`（即与 `cost` 同级），与官方一致。
  - 即：真实分歧是「**官方文档 vs 第三方 schema**」，不是「官方文档自我矛盾」。
  - 即便如此，工程师的**两层兜底 `tmcsOf`（先 `step.tmcs`、空则 `step.cost.tmcs`）正确且安全**：官方层级优先，同时兼容第三方/历史响应，Kotlin 与 JS 行为一致。
  - 建议（Low）：把 `app/.../AmapClient.kt:128-134` 注释里的“官方文档两种写法且互相矛盾”改为“官方文档为 `step.tmcs`，第三方 Apifox schema 画在 `step.cost.tmcs`，故两层都试”。

---

## 五、Kotlin 侧逐行核对结论（读码，**编译未验证**）

| 核对项 | 结论 |
|---|---|
| `TrafficUtils.buildNotificationContent` 各分支与 `index.js` 逐字对应 | ✅ 含全角空格 U+3000、`【】`、`·`、emoji；无 `⚠️`（由展示层加） |
| `others = results.filter { it !== recommended }` 引用比较 | ✅ 正确；用 `!=`（结构比较）会把内容相同的两条一起剔除 |
| `NotificationHelper` 四槽位 | ✅ `setContentTitle`/`setSubText`/`setContentText`/`BigTextStyle.bigText` 全设 |
| 降级提示位置 | ✅ `content.bigText + "\n" + getString(R.string.degraded_hint)` 在**末行**；title 前缀 `"⚠️${content.title}"`（无空格，合 V6） |
| `Models.kt` / `RouteDetailActivity.kt` 残留 `extraMin`/`FREE_FLOW_SPEED` | ✅ 无非注释引用（仅 Models.kt:41-42 注释） |
| 全仓源码（.kt/.js）三符号零命中 | ✅ 零命中；仅 3 处注释提及（Models.kt:41,42；MockClientTest.kt:54） |
| `AmapClient` 请求含 `show_fields=cost,tmcs` | ✅ L67（否则拿不到 cost/tmcs） |

---

## 六、附录

- 独立脚本：`node-ref/verify_iter2.js`（30 用例，失败即非零退出）
- 未改动任何源码 / `test.js` / `qa_ext_check.js` / `index.js` / `contract.md` / 设计稿
