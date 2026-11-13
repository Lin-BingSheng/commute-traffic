# 通勤路况 · 设置模块系统化技术方案（arch-settings / 高见远）

> 交付对象：team-lead → 转交工程师实现。
> 范围：基于产品 IA「单一设置主页 + 提醒日唯一下钻」做**纯设计**，不改动任何 `.kt`/`.xml` 代码文件。
> 已核实现状：分支 `feat/remind-day-modes`，HEAD `e0edd3e`，工作树干净；提醒日三模式**已实现**（见 §0）。

---

## 0. 现状摘要（已亲自核实，务必以此为准）

| 项 | 结论 |
|---|---|
| 仓库 / 包名 | `com.example.commutetraffic`（Kotlin + XML） |
| 构建约束 | 本机无 Gradle/Android SDK；验证靠 `node-ref/static_check.js` + GitHub Actions CI 出包 |
| minSdk / targetSdk / compileSdk | 26 / 34 / 34（`app/build.gradle.kts`） |
| 提醒日三模式 | **已实现并落地**，不要重写：`model/HolidayTable.kt`（`enum RemindMode{EVERY_DAY,CUSTOM_WEEKDAYS,STATUTORY_WORKDAY}`）、`util/RemindPolicy.kt`（`shouldRemind` 纯函数）、`util/Prefs.kt`（键 `REMIND_MODE`/`WEEKDAYS_MASK` 等）、`res/layout/dialog_remind_mode.xml` + `MainActivity.openRemindModeDialog()` |
| 当前设置形态 | **平铺**：`MainActivity.openSettings()`（约 375–406 行）用 `AlertDialog.setItems` 弹单层 5 项；时间用 `pickTime()`（`TimePickerDialog`）；Key 用 `openAmapKeyDialog()`/`openMapKeyDialog()`；入口为 `activity_main.xml` 的 `btnSettings`（第 60 行） |
| 导航 | 仅 MainActivity 顶部「设置」按钮；Manifest 只有 5 个 Activity；**无 SettingsActivity / Fragment，未引入 AndroidX Preference** |
| 复用资产 | 全部存储已落在 `Prefs` 单例；`ScheduleUtils.reschedule(ctx,direction)`；`NotificationHelper.canPostNotifications(ctx)`；`AmapClient.resolveKey(ctx)`；`HolidayStore.load` / `HolidayClient.checkFreshness` |

---

## 1. 技术选型：自定义设置列表 vs AndroidX Preference

**推荐：自定义设置列表**（`ScrollView` + 分组卡片 + 复用现有弹窗 / `TimePickerDialog`）。理由：

1. **当前未引入 Preference 库**：选 Preference 需新增 `androidx.preference:preference-ktx` 依赖、`build.gradle.kts` 改动、`PreferenceFragmentCompat` 与现有 Theme 适配，增量大、收益低。
2. **存储已全在 `Prefs`**：提醒日 / Key / 时间弹窗逻辑均已实现。改用 Preference 反而要绕过 `Prefs` 或做双向同步，重复且易错（`reschedule` 触发需塞进 `OnPreferenceChangeListener`）。
3. **无本地编译、靠 CI 验证**：自定义列表的所有 `R.string/color/layout/id` 引用都被 `static_check.js` 全覆盖；而 Preference 的 `app:defaultValue` / `app:key` 等 XML 属性 `static_check.js` **不扫**，只能靠 CI 才暴露拼写错误，风险更高。
4. **后续维护**：与现有 MainActivity 全手写风格一致，工程师改动成本低。

> 若选 Preference 的额外代价（仅陈述，不采用）：要加依赖 + `PreferenceScreen` XML + 迁移/桥接 `Prefs` + 新增针对 preference XML 的静态守卫。结论：**不引入 AndroidX Preference**。

---

## 2. 文件清单（相对 `app/src/main/`）

| 路径 | 新建/修改 | 职责 |
|---|---|---|
| `java/com/example/commutetraffic/SettingsActivity.kt` | **新建** | 设置主页：四张分组卡片（提醒设置 / 高德 Key / 通知与权限 / 关于），各设置项点击处理，内联时间/Key 弹窗，权限状态项，跳 `ReminderDayActivity` / `AboutActivity` |
| `java/com/example/commutetraffic/ReminderDayActivity.kt` | **新建** | 提醒日子页：复用 `dialog_remind_mode.xml` 的控件，保存写 `Prefs`（仅持久化，不 reschedule） |
| `java/com/example/commutetraffic/AboutActivity.kt` | **新建** | 关于页：可滚动隐私说明（复用 `privacy_message`）+ 版本号（`BuildConfig.VERSION_NAME`） |
| `java/com/example/commutetraffic/util/SettingsDialogs.kt` | **新建** | 迁出 `showAmapKeyDialog` / `showMapKeyDialog` / `pickTime`，供主页 Key 状态条与设置页共用 |
| `java/com/example/commutetraffic/util/SystemSettings.kt` | **新建** | 迁出 `openAppNotificationSettings` / `openExactAlarmSettings`，供主页状态条与设置页共用 |
| `java/com/example/commutetraffic/util/RemindModeUi.kt` | **新建** | 抽取提醒日编辑逻辑（RadioGroup + 星期掩码 + 过期黄字 + 保存），**避免与 `openRemindModeDialog` 重复** |
| `res/layout/activity_settings.xml` | **新建** | 设置主页：Toolbar（返回箭头 `ic_arrow_back` + 标题「设置」）+ ScrollView 四张分组卡片容器 |
| `res/layout/item_setting.xml` | **新建** | 可复用设置行模板（标题 / 值 / 右侧箭头），无中文字面量 |
| `res/layout/activity_reminder_day.xml` | **新建** | 提醒日子页：Toolbar + `<include layout="@layout/dialog_remind_mode"/>` + 底部「保存」按钮 |
| `res/layout/activity_about.xml` | **新建** | 关于页：可滚动 `TextView`（隐私）+ 版本行 |
| `AndroidManifest.xml` | **修改** | 新增 `SettingsActivity` / `ReminderDayActivity` / `AboutActivity`（`exported="false"`，可加 `parentActivityName=".SettingsActivity"`） |
| `java/.../MainActivity.kt` | **修改** | 删除 `openSettings()` 平铺列表与 `openAmapKeyDialog`/`openMapKeyDialog`/`openRemindModeDialog`/`pickTime`（迁出）；`btnSettings` → 启动 `SettingsActivity`；`tvKeyStatus` 点击 → `SettingsDialogs.showAmapKeyDialog`（零行为损失）；**保留** 主页 notify 状态条与权限逻辑（`refreshNotifyState` / `syncExactAlarmState` 等） |
| `res/values/strings.xml` | **修改** | 补缺失字符串（见 §5） |
| `res/layout/activity_main.xml` | 基本不变 | `btnSettings` 接线保持不变（仅其 `setOnClickListener` 内的 `openSettings()` 改为跳 `SettingsActivity`） |
| `node-ref/static_check.js` | **修改** | 将 `tvCurrentKey`/`etKey` 的「MainActivity 使用」校验改指 `SettingsDialogs.kt`（见 §7） |

> 新 Activity 不进 `bindingMap`（`static_check.js` 第 132–138 行），故用 `findViewById`/`LayoutInflater` 而非 viewBinding，避免守卫误报，也简化实现。

---

## 3. 复用映射（每个设置项 → 现有 API，避免重写存储）

| 设置项 | 复用现状 |
|---|---|
| 提醒日（下钻） | `ReminderDayActivity` → `RemindModeUi`：读 `Prefs.getRemindMode/setRemindMode`、`getWeekdaysMask/setWeekdaysMask`；`HolidayStore.load`、`RemindPolicy.shouldRemind`、`HolidayClient.checkFreshness(force=true)`；**仅持久化，不 reschedule**（与 `openRemindModeDialog` 一致，提醒日不改触发时刻） |
| 上班时间 | `SettingsDialogs.pickTime` → `Prefs.setWorkTime` → `ScheduleUtils.reschedule(this, DIR_WORK)` |
| 下班时间 | `SettingsDialogs.pickTime` → `Prefs.setHomeTime` → `ScheduleUtils.reschedule(this, DIR_HOME)` |
| 高德 Key（Web 服务） | `SettingsDialogs.showAmapKeyDialog` → `Prefs.getAmapKey/setAmapKey` + `AmapClient.resolveKey`（显示生效值，掩码前 4 后 4） |
| 地图 Key（Android 平台） | `SettingsDialogs.showMapKeyDialog` → `Prefs.getAmapAndroidKey/setAmapAndroidKey` |
| 通知权限状态 | `NotificationHelper.canPostNotifications(this)` 读状态；`SystemSettings.openAppNotificationSettings` 跳转 |
| 精确闹钟权限状态 | `AlarmManager.canScheduleExactAlarms()`（API≥S）读状态；`SystemSettings.openExactAlarmSettings` 跳转；状态回显后由主页 `onResume` 的 `syncExactAlarmState()` 负责重排 |
| 隐私说明 | 复用 `R.string.privacy_message`（可滚动 `TextView`） |
| 版本号 | `BuildConfig.VERSION_NAME`（`buildFeatures.buildConfig=true` 已开，勿硬编码） |

---

## 4. 导航接线

- **Manifest**：新增三个 Activity，均 `exported="false"`，无 `intent-filter`（MainActivity 仍为 launcher）。建议为 `ReminderDayActivity`/`AboutActivity` 加 `android:parentActivityName=".SettingsActivity"`，兼容系统返回栈。
- **btnSettings**（`activity_main.xml` 第 60 行）：保持 `setOnClickListener`，内部由 `openSettings()` 改为 `startActivity(Intent(this, SettingsActivity::class.java))`。
- **设置主页内**：提醒日行 → `ReminderDayActivity`；隐私说明行 → `AboutActivity`；时间/Key 项 → 内联弹窗；通知/精确闹钟项 → 状态展示 + 未授权跳系统设置。
- **子页 up/back**：返回箭头 `finish()` 回设置主页；配合 `parentActivityName` 系统返回键亦回主页。
- **权限跳转 API 等级**：通知设置用 `Settings.ACTION_APP_NOTIFICATION_SETTINGS` + `EXTRA_APP_PACKAGE`（API≥26 ✓）；精确闹钟用 `Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM`（API≥31），**低版本该项显示「已开启/不适用」且不提供跳转入口**（与 MainActivity 现有做法一致）。

---

## 5. 新增 strings 清单（合并 PM 列表去重）

**复用已有（不新增）**：`settings_amap_key`、`settings_map_key`、`remind_dialog_title`、`privacy_message`、`btn_save`、`btn_cancel`、`no_key`、`settings_remind_mode`（=「提醒日」，即 IA 里的 `settings_reminder_day`，**去重后不再新增**）、`map_picker_back`（=「返回」，作返回箭头 `contentDescription`）。

**新增**（key = 中文）：

| key | 值 | 用途 |
|---|---|---|
| `settings_cat_reminder` | 提醒设置 | 分组标题 |
| `settings_cat_keys` | 高德 Key | 分组标题 |
| `settings_cat_notifications` | 通知与权限 | 分组标题 |
| `settings_cat_about` | 关于 | 分组标题 |
| `settings_work_time_label` | 上班时间 | 时间项标题（值由代码填当前时刻） |
| `settings_home_time_label` | 下班时间 | 时间项标题 |
| `settings_notif_permission` | 通知权限 | 通知项标题 |
| `settings_exact_alarm_permission` | 精确闹钟权限 | 权限项标题 |
| `status_enabled` | 已开启 | 精确闹钟已授权态 |
| `status_disabled` | 未开启 | 精确闹钟未授权态 |
| `status_granted` | 已授权 | 通知已授权态 |
| `status_not_granted` | 未授权 | 通知未授权态 |
| `settings_about_privacy` | 隐私说明 | 关于项标题 + 关于页标题 |
| `settings_about_version` | 版本号 | 关于项标题（值为 `BuildConfig.VERSION_NAME`） |

> 法定工作日选项旁标注「含调休，自动跳过节假日」：现有 `remind_mode_statutory` =「法定工作日（放假不提醒，调休补班日提醒）」已表达该语义；如需额外一行小字，可后续在 `dialog_remind_mode.xml` 加 `TextView`（非必须，本方案不强制）。

---

## 6. 任务分解（有序，含依赖与优先级）

| 序 | 任务 | 依赖 | 优先级 | 产出 |
|---|---|---|---|---|
| ① | `strings.xml` 补 §5 全部新增串 + 确认去重项存在 | — | P0 | 字符串就位，后续引用不报守卫 |
| ② | `SettingsActivity` 骨架 + `activity_settings.xml` + `item_setting.xml` + Manifest 声明三个 Activity + `btnSettings` 接线 | ① | P0 | 可进入空设置页、返回主页 |
| ③ | 迁出 `SettingsDialogs`（Key 弹窗 + `pickTime`）+ `SystemSettings`（跳转）+ `MainActivity` 瘦身（删 `openSettings`/`openAmapKeyDialog`/`openMapKeyDialog`/`openRemindModeDialog`/`pickTime`，改 `tvKeyStatus` 点击） | ① | P0 | 主页与设置页共用弹窗/跳转，无重复 |
| ④ | `ReminderDayActivity` + `RemindModeUi` + `activity_reminder_day.xml`（`<include dialog_remind_mode/>`） | ①,③ | P1 | 提醒日唯一下钻，逻辑单点 |
| ⑤ | 通知 / 精确闹钟状态项（在 `SettingsActivity` 内：读 `NotificationHelper`/`AlarmManager`，未授权跳系统设置） | ②,③ | P1 | 设置为准的权限入口 |
| ⑥ | `AboutActivity` + `activity_about.xml`（隐私可滚动 + 版本号） | ② | P1 | 关于页 |
| ⑦ | Manifest/导航收尾 + 主页职责切分校验（状态条仅异常快捷、设置为权威入口） | ②–⑥ | P1 | 导航闭环 |
| ⑧ | `static_check.js` 守卫更新（§7）+ 本地 `node node-ref/static_check.js` 跑通 + CI 验证 | ①–⑦ | P0 | 守卫绿、CI 出包 |

> 实现顺序遵循 team-lead 既定 8 步；P0 为合入门禁（串/骨架/共用件/守卫），P1 为功能填充。

---

## 7. 静态守卫 / CI 注意点（已读 `node-ref/static_check.js`）

**现有守卫三类**：
1. **引用存在性**（第 49–77、79–128 行）：扫全部 `.kt` 的 `R.string/color/layout/id` 与全部 `layout/*.xml`、`values/*.xml` 的 `@string/@color/@style/@drawable/@mipmap/@layout` 引用，缺失即报错（这类缺失是 aapt 编译错误，`.kt` 扫描扫不到 XML，故双向都查）。
2. **布局中文字面量**（第 123–126 行）：任何 `android:text|hint|contentDescription` 含中文且非 `@string` 引用 → 报错。
3. **文件/函数级钉死**（第 130–151 viewBinding 映射、第 1061–1072 MainActivity 必须含 `lookWork.visibility`/`lookHome.visibility`、第 194–201 必须含 `tvCurrentKey`/`etKey` 使用）。

**新代码如何满足**：
- 所有新增 `.kt` 引用的 `R.string/*`、`R.layout/*`、`R.id/*` 都必须存在：本方案新增串全部写入 `strings.xml`；新增布局 `@+id` 被全局 `allIds` 自动收集；`activity_reminder_day` 经 `<include dialog_remind_mode/>` 复用其已有 `R.id.rgMode` 等（存在于全局集合，引用合法）。
- 新布局 **不得** 在 `text/hint/contentDescription` 写中文，一律 `@string`（已规划）。
- 新 Activity 不在 `bindingMap`，守卫不校验其 binding —— **不会误报**，但工程师需自保证 id 拼写；本方案用 `findViewById` 简化。
- **必须更新的守卫**：第 194–201 行「`MainActivity 未使用 R.id.tvCurrentKey / R.id.etKey`」——因 Key 弹窗迁出到 `SettingsDialogs.kt`，须把该块检查目标文件 `'MainActivity.kt'` 改为 `'SettingsDialogs.kt'`；`dialog_amap_key.xml` 的 id 存在性校验保留。**否则守卫会误报失败。**
- **不受影响**：MainActivity 仍保留 `lookWork.visibility`/`lookHome.visibility`（第 1066–1071）；`btnSettings` 仍被引用；viewBinding 映射不变。
- 与本次无关的守卫（如 `ScheduleUtils.scheduleSlot` 形参位置注释、RouteEdit/RoutePlan 结构守卫）**勿动**。

**CI**：本机无 SDK，所有改动须先 `node node-ref/static_check.js`（退出码 0）再过 GitHub Actions 出包。

---

## 8. 风险与待明确

- **R1 重复逻辑（重点）**：`ReminderDayActivity` 与 `openRemindModeDialog` 重复 → 用 `RemindModeUi` 抽取（§2/§3），逻辑单点。
- **R2 reschedule 时机**：提醒日只决定「今天响不响」、不改触发时刻，保存时**不** reschedule（与 `openRemindModeDialog` 一致）；仅时间项保存才 reschedule。误 reschedule 无害但多余，需明确。
- **R3 权限跳转 API 等级**：`ACTION_REQUEST_SCHEDULE_EXACT_ALARM` 仅 API≥31；minSdk 26，低版本该项显示「已开启」且不提供跳转。通知设置页 API≥26 可用。
- **R4 主页职责切分**：设置为准、主页仅异常快捷。`tvKeyStatus` 点击语义二选一：① 直接弹 Key 弹窗（本方案选此，零行为损失）；② 跳设置页。已与拍板口径一致（主页状态条仅异常时快捷）。
- **R5 守卫改动风险**：改 `static_check.js` 仅一处文件名，避免误伤其它检查；改完本地跑一遍。
- **R6 版本号取值**：`BuildConfig.VERSION_NAME`，勿硬编码。
- **R7 关于页文案**：复用 `privacy_message`；如要更长「关于」文案需新增 string（本方案未新增，版本号 + 隐私说明已满足 IA）。
- **R8 `include dialog_remind_mode`**：其内 `btnUpdate`（更新放假表）仍在；保存按钮在 `activity_reminder_day` 底部新增，二者不冲突；`tvExpired`/`btnUpdate` 可见性仍由 `RemindModeUi` 控制。
- **R9 `item_setting` 复用**：建议代码 `LayoutInflater` inflate 设置行并 `setText(R.string.x)` + 设值，避免 XML 写死多组 id；新布局无中文字面量。

---

## 9. 类图与调用流（另见 `docs/settings-class-diagram.mermaid` / `docs/settings-sequence-diagram.mermaid`）

- **类关系**：`SettingsActivity` 依赖 `SettingsDialogs`（时间/Key 弹窗）、`ReminderDayActivity`、`AboutActivity`、`SystemSettings`（权限跳转）、`NotificationHelper`/`AlarmManager`（状态）；`ReminderDayActivity` 依赖 `RemindModeUi` + `Prefs` + `HolidayStore`/`RemindPolicy`/`HolidayClient`；`SettingsDialogs` 依赖 `Prefs`/`AmapClient` 与 `ScheduleUtils`（时间保存后 reschedule）；`MainActivity` 改为依赖 `SettingsDialogs`/`SystemSettings`。
- **关键调用流**：进入设置 → 点提醒日下钻 → `RemindModeUi.bind` 回显并保存写 `Prefs`（仅持久化）；点上班/下班时间 → `pickTime` → `Prefs.setXxxTime` → `ScheduleUtils.reschedule`；点高德 Key → `showAmapKeyDialog` → `Prefs.setAmapKey`；点通知/精确闹钟状态 → `SystemSettings.openXxxSettings`。
