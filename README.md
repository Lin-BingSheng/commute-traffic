# 通勤路况（CommuteTraffic）

一个只干一件事的安卓 App：**你预设几条常走路线的候选方案，每天到通勤时间，它在通知栏推一条给你——哪条顺畅、哪条堵、推荐走哪条。你扫一眼选好就上路，全程不用开导航声音，安静听书。**

去陌生地方时，照常用你原来的导航 App。这个 App 不抢导航的活，只负责"出发前一眼看拥堵"。

---

## 它解决什么痛点

开车通勤连蓝牙听书时，现有导航为了播报路况会一路出声打断你；可你又不敢彻底关掉声音——去陌生地方还得靠它。
本 App 把"熟路通勤"和"陌生路导航"拆开：熟路只需要出发前知道堵不堵，不需要全程语音。

- 🟢 顺畅 / 🟡 缓行 / 🔴 拥堵，三色一眼可辨
- 到点自动推送，**不用每天打开 App**，后台挂着就行
- 上班、下班两个场景各自设时间、各自一组候选路线（如：走环线 / 走地面）
- 点通知进详情，能看到通知栏塞不下的：**最堵哪一段**、按原始路况分段画的**连续色带**（三条路等宽并排对比）、以及**全部拥堵路段 + 各自米数**

---

## 工作原理

- 路线用**地点搜索（高德 `v3/place/text`）+ 下拉选择**录入（家 / 公司 / 途经点）：选定即锁定坐标，保存时不再解析地址（`v3/geocode/geo` 会把「中关村」解析到宁夏中卫且返回 `status=1`，已弃用）
- 到点用 `AlarmManager` 精准闹钟触发，后台调用**高德地图 Web 服务 API v5 驾车路径规划**（`show_fields=cost,tmcs`），拿到每条路的实时路况分段与考虑路况的预计耗时
- 把同方向的所有候选路线对比，生成一条通知推到通知栏
- 开机 / 应用更新后自动重新排程

数据全部存在本机（`SharedPreferences`），不上传任何服务器。

---

## 运行模式（数据源开关）

Key 的取值优先级是硬性的：

```
App 内「设置 → 高德 Key」填写的 Key（SharedPreferences 持久化）
   ↓ 为空时
BuildConfig.AMAP_WEB_KEY（编译期兜底：local.properties / CI Secret 注入）
   ↓ 仍为空
走 MockClient 模拟数据（并置 degraded = true，UI 与通知都会提示「当前为模拟数据」）
```

- **未填 Key（默认，开箱即用）**：自动走 **mock 模拟数据**，把「录入 → 到点推送 → 看详情」全链路跑通，可演示、可自测，无需任何外部依赖或网络。主页会有一条醒目提示告诉你在看模拟数据。
- **填入 Key**：自动切换到 **高德地图 Web 服务 v5 驾车路径规划**真实路况；若真实调用失败（配额用完 / 网络异常 / 状态非 1），自动回退 mock 并把 `degraded` 置 `true`，通知与详情都会标注 `⚠️ 当前为模拟数据，非真实路况`。

> 两种「假的」情况（没配 Key、调用失败）共用同一个 `degraded` 标识与同一句提示，
> 因为用户需要知道的只有一件事：**这不是真实路况**。

展示、推送、推荐逻辑在两种模式下完全一致，区别只在数据来源。

### 本机 QA

本机无 Android SDK、不跑 Gradle，统一运行 `node node-ref/qa/run_all.js`（退出码 0 = 通过）：先做当前实现的静态自检，再跑 28 个负向注入用例验证守卫确实能拦住回归写法，报告写入仓库内 `qa-artifacts/reports/`。同一条 QA 命令也在 GitHub Actions CI 执行，CI 另外跑 `gradle testDebugUnitTest` + `assembleDebug`，并把报告作为 `qa-reports` artifact 上传。详见 `node-ref/qa/README.md`。

---

## 申请高德 Key（免费，个人即可）

App 内「设置 → 如何申请 Key」有同样的三步引导，并可一键复制本应用的包名和签名 SHA1。

1. 打开 [高德开放平台](https://lbs.amap.com/) 注册并**实名认证（个人）**
2. 进入「控制台 → 应用管理 → 我的应用 → 创建应用」
3. 在应用下「添加 Key」，这个 App 需要**两把不同的 Key**，服务平台不能选错：

   | Key | 服务平台 | 用来做什么 | 额外要填 |
   |---|---|---|---|
   | Web 服务 Key | **Web服务** | 搜索地点、算路线路况 | 无 |
   | 地图 Key | **Android平台** | 显示地图、定位选点 | 本应用包名 + 你的签名证书 SHA1 |

   - ⚠️ 服务平台选错是最常见的坑：Android 平台 Key 拿去调 Web 服务接口会返回 `INVALID_USER_SCODE`，不是额度问题，是 Key 类型不对。
   - 包名和签名 SHA1 都在 App 的「设置 → 如何申请 Key」弹窗里一键复制，填到高德的 Package name / SHA1 即可。SHA1 读的是当前 APK 自己的签名，调试版和发布版是两个值，各自绑各自的，不用手动跑 keytool。
   - 一把 Key 只能给一个应用用，两把分别申请。

4. 把两把 Key 分别粘进 App 的「设置 → 高德 Key」和「设置 → 地图 Key」，保存即生效，不用重装。

> 配额口径以你高德控制台「计费说明」页为准（官方 FAQ 写的是日配额、计费页写的是月配额，两者口径不同，别拿其中一个当定论）。个人通勤每天调用量是个位数，免费额度远够用；真正要注意的是 QPS 限制，别让同一瞬间涌入太多请求。

## 自用与分享

这个 App 不内置任何 Key，也不上传你的数据：Key 由使用者在自己的高德账号下实名申请，路线、时间、偏好全部存在本机的 `SharedPreferences`。因此：

- **自己用**：按上面三步配好两把 Key 即可。
- **发给别人**：把 APK 给对方，让对方自己在他/她的高德账号下申请并填入两把 Key。对方打开 App 的「设置 → 如何申请 Key」，弹窗里会显示并支持一键复制**本应用包名**和**当前 APK 的实际签名 SHA1**——把这两项贴给对方，填到高德「Android 平台」Key 的 Package name / SHA1 即可。SHA1 是 App 从自身签名读出来的，调试版和发布版各自对应各自的值，不用手动跑 keytool。
- **编译期注入**（可选，给不想在 App 里填 Key 的场景）：在 `local.properties` 写 `AMAP_WEB_KEY=...`，仅在 App 内未填写时兜底。注意这只能注入 Web 服务 Key；地图 Key 无论如何都从 App 内读取。

---

## 配置与运行

Key 有两条录入路径，**推荐第 1 条**（不需要编译环境）。

### 路径 1（推荐）：装好 APK 后在 App 内填写

1. 推送代码触发 CI（`.github/workflows/android-ci.yml`），在 Actions 里下载 `reports` 和 `app-debug.apk` 产物
2. `adb install -r app-debug.apk` 装到手机（或直接把 APK 传到手机点安装）
3. 打开 App：主页顶部会有一条醒目提示「⚠️ 未配置高德 Key，当前显示的是模拟数据」
4. 点「设置 → 高德 Key」，把 Key 粘贴进去 → 保存
   - 已配置时只显示掩码（前 4 后 4，如 `0123****cdef`），不会明文回显
   - 若 Key 来自编译期注入（`local.properties` / CI Secret），弹窗会标注「来自编译期注入，清空后仍会使用它」，与主页状态条口径一致
   - 「清空」可随时回到模拟数据；保存后主页提示立即更新，**不需要重装**
5. 首次打开还会请求**通知权限**和**精准闹钟权限**，都允许
6. 在「设置」里设上班 / 下班时间，添加候选路线（至少一条），到点就会收到真实路况推送

> Key 存在 `SharedPreferences`（`commute_prefs/amap_web_key`），所以后台闹钟唤醒时（进程可能是全新的）也能读到。

### 路径 2（可选）：编译期注入兜底

**仅当你本地具备 Android SDK 与 JDK 17**（也就是能跑 Gradle）时才走这条路；App 内填写的 Key 优先级更高，会覆盖它。

1. 在项目根目录新建 `local.properties`（已被 `.gitignore` 覆盖，不会进版本库），写入：
   ```
   AMAP_WEB_KEY=你刚拿到的Key
   ```
   模板见 `local.properties.example`（该文件可以进版本库，里面 Key 留空）
2. 用 Android Studio 打开本目录（File → Open），等待 Gradle 同步，或命令行 `gradle assembleDebug`
3. 装到手机上，其余步骤同路径 1 的第 5～6 步

> 注意：本仓库本次改动**未在本机执行 Gradle 编译 / 单元测试**（本机无 Android SDK、无 gradle/gradlew、JDK 只有 8）。
> 编译与 JVM 单测由 CI 的 `testDebugUnitTest` + `assembleDebug` 负责。

---

## 使用流程

1. 主页点「+ 添加候选路线」→ 填名称，在起点/终点/（可选）途经点里输入关键词，**从下拉列表里点选地点**，选上班/下班 → 保存（没从列表选地点不允许保存，避免存进错坐标）
2. 同一个方向多加几条，比如上班加「走环线」「走地面」两条，让 App 帮你比
3. 设好时间，之后每天到点通知栏自动出结果
4. 随时点主页的「看一眼」也能立即刷新当前路况

---

## 目录结构

```
app/src/main/
├── AndroidManifest.xml
├── java/com/example/commutetraffic/
│   ├── MainActivity.kt          # 路线列表 + 时间设置 + 看一眼
│   ├── RouteEditActivity.kt     # 地点搜索录入（POI 下拉选择 + 坐标锁定）
│   ├── RouteDetailActivity.kt   # 各路线实时拥堵明细（接 degraded 降级提示）
│   ├── AlarmReceiver.kt         # 到点拉取并推送
│   ├── BootReceiver.kt          # 开机/更新后重排
│   ├── data/RouteStore.kt       # 路线本地存储
│   ├── net/AmapClient.kt        # 高德 POI 搜索/逆地理 + 驾车路径规划（含 parseAmapV5、parsePoiSearch 纯函数）
│   ├── net/MockClient.kt        # 确定性 mock 路况生成（纯 Kotlin）
│   ├── model/Models.kt          # 数据模型（RouteTraffic 增加 degraded 字段）
│   └── util/                    # 调度 / 通知 / 路况工具（含 buildNotificationContent 四槽位纯函数）
└── res/                         # 布局与资源

node-ref/                        # 本机 QA（不进安卓构建）
├── static_check.js              # 本机静态守卫：R.* / binding.* / 调用签名 / 日志脱敏
└── qa/                          # QA 统一入口与守卫负测，产物写 qa-artifacts/
```

---

## 注意事项

- **minSdk 26**（Android 8.0+），覆盖绝大多数在役机型
- 通知依赖系统通知渠道「通勤路况」，若收不到请检查系统通知设置里是否关了本应用
- 精准闹钟（Android 12+）若被系统收回，会退化为"非精准"闹钟，可能有几分钟偏差
- 高德 `tmcs` 路况仅在开通实时路况的城市可用；个别城市/路段可能返回"未知"
- 这是第一版（MVP），只做了"预设路线 → 一眼看拥堵 → 选路线"。后续可加：地图可视化、限行提醒、多个自定义场景
