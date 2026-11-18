# 通勤路况 · 设置模块系统化技术方案（arch-settings / 高见远）

> 交付对象：team-lead → 转交工程师实现。
> 范围：设置模块的结构与职责现状（单一设置主页 + 提醒日唯一下钻）。

---

## 0. 现状摘要（已亲自核实，务必以此为准）

| 项 | 结论 |
|---|---|
| 仓库 / 包名 | `com.example.commutetraffic`（Kotlin + XML） |
| 构建约束 | 本机无 Gradle/Android SDK；编译与单测由 GitHub Actions CI 跑 Gradle 任务，`node-ref/qa/run_all.js`（静态自检 + 守卫负测）本机与 CI 都执行 |
| minSdk / targetSdk / compileSdk | 26 / 34 / 34（`app/build.gradle.kts`） |
| 提醒日三模式 | `model/HolidayTable.kt`（`enum RemindMode{EVERY_DAY,CUSTOM_WEEKDAYS,STATUTORY_WORKDAY}`）、`util/RemindPolicy.kt`（`shouldRemind` 纯函数）、`util/Prefs.kt`（键 `REMIND_MODE`/`WEEKDAYS_MASK` 等）、`res/layout/dialog_remind_mode.xml`，编辑逻辑单点于 `util/RemindModeUi.kt`，页面入口为 `ReminderDayActivity` |
| 当前设置形态 | 独立 `SettingsActivity` 四分组（提醒设置 / 高德 Key / 通知与权限 / 关于）；时间 / Key 弹窗在 `util/SettingsDialogs.kt`，权限跳转在 `util/SystemSettings.kt`；入口为 `activity_main.xml` 的 `btnSettings` |
| 导航 | MainActivity 顶部「设置」按钮启动 `SettingsActivity`；Manifest 有 8 个 Activity；设置主页与子页均为 Activity，未引入 AndroidX Preference |
| 复用资产 | 全部存储已落在 `Prefs` 单例；`ScheduleUtils.reschedule(ctx,direction)`；`NotificationHelper.canPostNotifications(ctx)`；`AmapClient.resolveKey(ctx)`；`HolidayStore.load` / `HolidayClient.checkFreshness` |

---

## 1. 技术选型：自定义设置列表 vs AndroidX Preference

设置模块采用自定义设置列表（`ScrollView` + 分组卡片 + 复用现有弹窗 / `TimePickerDialog`），未引入 AndroidX Preference。理由：

1. **存储全在 `Prefs`**：提醒日 / Key / 时间弹窗逻辑都在 `Prefs` 与现有弹窗中，与自定义列表直接对接；引入 Preference 需要绕过 `Prefs` 或做双向同步（`reschedule` 触发需塞进 `OnPreferenceChangeListener`）。
2. **静态守卫覆盖**：自定义列表的 `R.string/color/layout/id` 引用由本地守卫 `static_check.js` 覆盖；Preference 的 `app:defaultValue` / `app:key` 等 XML 属性该守卫不扫。
3. **风格一致**：与现有 MainActivity 全手写风格一致。

> `androidx.preference:preference-ktx` 依赖、`PreferenceFragmentCompat` 与现有 Theme 的适配、`PreferenceScreen` XML 均不在当前工程内。

---

## 2. 文件清单（相对 `app/src/main/`）

| 路径 | 职责 |
|---|---|
| `java/com/example/commutetraffic/SettingsActivity.kt` | 设置主页：四张分组卡片（提醒设置 / 高德 Key / 通知与权限 / 关于），各设置项点击处理，内联时间 / Key 弹窗，权限状态项，跳 `ReminderDayActivity` / `AboutActivity` |
| `java/com/example/commutetraffic/ReminderDayActivity.kt` | 提醒日子页：复用 `dialog_remind_mode.xml` 的控件，经 `RemindModeUi` 回显与保存写 `Prefs`（仅持久化，不 reschedule） |
| `java/com/example/commutetraffic/AboutActivity.kt` | 关于页：可滚动隐私说明（复用 `privacy_message`）+ 版本号（`BuildConfig.VERSION_NAME`） |
| `java/com/example/commutetraffic/util/SettingsDialogs.kt` | 设置页的 Key 弹窗（`showAmapKeyDialog` / `showMapKeyDialog`）与时间弹窗（`pickTime`）；主页无 Key 状态条 |
| `java/com/example/commutetraffic/util/SystemSettings.kt` | 设置页与主页共用的权限跳转：`openAppNotificationSettings` / `openExactAlarmSettings` |
| `java/com/example/commutetraffic/util/RemindModeUi.kt` | 提醒日编辑逻辑（RadioGroup + 星期掩码 + 过期黄字 + 保存），设置入口与提醒日子页共用同一套 |
| `java/com/example/commutetraffic/util/Prefs.kt` | 提醒日 / 时间 / Key 的键值持久化 |
| `java/com/example/commutetraffic/util/RemindPolicy.kt` | `shouldRemind` 纯函数：按提醒日与节假日表判定当天是否提醒 |
| `java/com/example/commutetraffic/model/HolidayTable.kt` | `RemindMode` 枚举与节假日表 |
| `java/com/example/commutetraffic/util/HolidayStore.kt` | 节假日表本地存取 |
| `java/com/example/commutetraffic/net/HolidayClient.kt` | 节假日表联网刷新与新鲜度检查 |
| `res/layout/activity_settings.xml` | 设置主页：Toolbar（返回箭头 `ic_arrow_back` + 标题「设置」）+ ScrollView 四张分组卡片容器 |
| `res/layout/item_setting.xml` | 可复用设置行模板（标题 / 值 / 右侧箭头），无中文字面量 |
| `res/layout/activity_reminder_day.xml` | 提醒日子页：Toolbar + `<include layout="@layout/dialog_remind_mode"/>` + 底部「保存」按钮 |
| `res/layout/activity_about.xml` | 关于页：可滚动 `TextView`（隐私）+ 版本行 |
| `res/layout/dialog_remind_mode.xml` | 提醒日编辑控件，由提醒日子页 include |
| `AndroidManifest.xml` | 声明 8 个 Activity；`SettingsActivity` / `ReminderDayActivity` / `AboutActivity` 均 `exported="false"`，后两个带 `parentActivityName=".SettingsActivity"` |
| `java/.../MainActivity.kt` | `btnSettings` 启动 `SettingsActivity`；保留通知 / 精确闹钟权限状态条与重排逻辑 |
| `res/values/strings.xml` | 设置页各分组 / 项标题与状态值文案 |
| `res/layout/activity_main.xml` | 主页 `btnSettings` 接线保持不变（点击启动 `SettingsActivity`） |
| `node-ref/static_check.js` | 本地静态守卫；对 `tvCurrentKey`/`etKey` 的使用校验指向 `SettingsDialogs.kt` |

> 设置相关 Activity 不在 `bindingMap`（`static_check.js` 第 132–138 行），用 `findViewById` / `LayoutInflater` 而非 viewBinding。

---

## 3. 复用映射（每个设置项 → 现有 API，避免重写存储）

| 设置项 | 复用现状 |
|---|---|
| 提醒日（下钻） | `ReminderDayActivity` → `RemindModeUi`：读 `Prefs.getRemindMode/setRemindMode`、`getWeekdaysMask/setWeekdaysMask`；`HolidayStore.load`、`RemindPolicy.shouldRemind`、`HolidayClient.checkFreshness(force=true)`；仅持久化，不 reschedule（提醒日不改触发时刻） |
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

- **Manifest**：8 个 Activity；`SettingsActivity` / `ReminderDayActivity` / `AboutActivity` 均 `exported="false"`，无 `intent-filter`（MainActivity 仍为 launcher）；后两个带 `android:parentActivityName=".SettingsActivity"`。
- **btnSettings**（`activity_main.xml` 第 60 行）：`setOnClickListener` 内启动 `SettingsActivity`。
- **设置主页内**：提醒日行 → `ReminderDayActivity`；隐私说明行 → `AboutActivity`；时间/Key 项 → 内联弹窗；通知/精确闹钟项 → 状态展示 + 未授权跳系统设置。
- **子页 up/back**：返回箭头 `finish()` 回设置主页；配合 `parentActivityName` 系统返回键亦回主页。
- **权限跳转 API 等级**：通知设置用 `Settings.ACTION_APP_NOTIFICATION_SETTINGS` + `EXTRA_APP_PACKAGE`（API≥26 ✓）；精确闹钟用 `Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM`（API≥31），**低版本该项显示「已开启/不适用」且不提供跳转入口**（与 MainActivity 现有做法一致）。

---

## 5. strings 清单（合并 PM 列表去重）

**复用已有**：`settings_amap_key`、`settings_map_key`、`remind_dialog_title`、`privacy_message`、`btn_save`、`btn_cancel`、`no_key`、`settings_remind_mode`（=「提醒日」，即 IA 里的 `settings_reminder_day`，已去重）、`map_picker_back`（=「返回」，作返回箭头 `contentDescription`）。

**设置模块专用**（key = 中文）：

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

## 6. 模块构成

| 模块 | 职责 | 关键文件 |
|---|---|---|
| 设置主页 | 四分组设置项（提醒设置 / 高德 Key / 通知与权限 / 关于）的展示与点击分发 | `SettingsActivity.kt`、`activity_settings.xml`、`item_setting.xml` |
| 提醒日 | 三模式编辑与保存（仅持久化，不改触发时刻） | `ReminderDayActivity.kt`、`RemindModeUi.kt`、`activity_reminder_day.xml`、`dialog_remind_mode.xml` |
| 关于 | 隐私说明与版本号展示 | `AboutActivity.kt`、`activity_about.xml` |
| 弹窗 | 时间 / Key 输入弹窗，供设置页使用 | `SettingsDialogs.kt`、`dialog_amap_key.xml`、`dialog_map_key.xml` |
| 权限跳转 | 通知 / 精确闹钟系统设置跳转 | `SystemSettings.kt` |
| 提醒日判定 | 按模式与节假日表判定当天是否提醒 | `RemindPolicy.kt`、`HolidayTable.kt`、`HolidayStore.kt`、`HolidayClient.kt` |
| 持久化 | 提醒日 / 时间 / Key 的键值存储 | `Prefs.kt` |
| 主页入口 | 启动设置页，保留通知 / 精确闹钟状态条与重排 | `MainActivity.kt`、`activity_main.xml` |
| 静态守卫 | 引用存在性、布局中文字面量、文件 / 函数级钉死的本地校验 | `node-ref/static_check.js` |

---

## 7. 静态守卫 / CI 注意点

**现有守卫三类**：
1. **引用存在性**（第 49–77、79–128 行）：扫全部 `.kt` 的 `R.string/color/layout/id` 与全部 `layout/*.xml`、`values/*.xml` 的 `@string/@color/@style/@drawable/@mipmap/@layout` 引用，缺失即报错（这类缺失是 aapt 编译错误，`.kt` 扫描扫不到 XML，故双向都查）。
2. **布局中文字面量**（第 123–126 行）：任何 `android:text|hint|contentDescription` 含中文且非 `@string` 引用 → 报错。
3. **文件/函数级钉死**（第 130–151 viewBinding 映射、第 1061–1072 MainActivity 必须含 `lookWork.visibility`/`lookHome.visibility`、第 194–201 必须含 `tvCurrentKey`/`etKey` 使用）。

**设置模块代码满足守卫的方式**：
- 设置模块 `.kt` 引用的 `R.string/*`、`R.layout/*`、`R.id/*` 均存在：设置字符串写入 `strings.xml`；设置布局 `@+id` 由全局 `allIds` 自动收集；`activity_reminder_day` 经 `<include dialog_remind_mode/>` 复用其已有 `R.id.rgMode` 等（存在于全局集合，引用合法）。
- 设置布局 **不得** 在 `text/hint/contentDescription` 写中文，一律 `@string`。
- 设置相关 Activity 不在 `bindingMap`，守卫不校验其 binding；id 拼写由代码保证，用 `findViewById` / `LayoutInflater`。
- **Key 弹窗守卫**：第 194–201 行对 `R.id.tvCurrentKey` / `R.id.etKey` 的使用检查指向 `SettingsDialogs.kt`；`dialog_amap_key.xml` 的 id 存在性校验保留。
- **不受影响**：MainActivity 仍保留 `lookWork.visibility`/`lookHome.visibility`（第 1066–1071）；`btnSettings` 仍被引用；viewBinding 映射不变。
- 其它守卫（`ScheduleUtils.scheduleSlot` 形参位置注释、RouteEdit / RoutePlan 结构守卫）保持现状。

**CI**：本机无 SDK，编译与单测由 GitHub Actions 跑 Gradle 任务；`node node-ref/qa/run_all.js`（退出码 0）是静态自检 + 守卫负测入口，本机与 CI 都执行。CI 额外把 `qa-artifacts/reports/` 作为 `qa-reports` artifact 上传。

---

## 8. 实现约束

- **reschedule 时机**：提醒日只决定「今天响不响」、不改触发时刻，保存时不 reschedule；仅时间项保存才触发 `ScheduleUtils.reschedule`。
- **权限跳转 API 等级**：`ACTION_REQUEST_SCHEDULE_EXACT_ALARM` 仅 API≥31；minSdk 26，低版本该项显示「已开启」且不提供跳转。通知设置页 API≥26 可用。
- **版本号取值**：`BuildConfig.VERSION_NAME`，不硬编码。
- **关于页文案**：复用 `R.string.privacy_message`。
- **`include dialog_remind_mode`**：`btnUpdate`（更新放假表）与 `activity_reminder_day` 底部「保存」按钮并存，二者不冲突；`tvExpired` / `btnUpdate` 可见性由 `RemindModeUi` 控制。
- **`item_setting` 复用**：由 `LayoutInflater` inflate 设置行并 `setText(R.string.x)` + 设值，避免 XML 写死多组 id；布局无中文字面量。

---

## 9. 类图与调用流（另见 `docs/settings-class-diagram.mermaid` / `docs/settings-sequence-diagram.mermaid`）

- **类关系**：`SettingsActivity` 依赖 `SettingsDialogs`（时间 / Key 弹窗）、`ReminderDayActivity`、`AboutActivity`、`SystemSettings`（权限跳转）、`NotificationHelper` / `AlarmManager`（状态）；`ReminderDayActivity` 依赖 `RemindModeUi` + `Prefs` + `HolidayStore` / `RemindPolicy` / `HolidayClient`；`SettingsDialogs` 依赖 `Prefs` / `AmapClient` 与 `ScheduleUtils`（时间保存后 reschedule）；`MainActivity` 只依赖 `SystemSettings`。
- **关键调用流**：进入设置 → 点提醒日下钻 → `RemindModeUi.bind` 回显并保存写 `Prefs`（仅持久化）；点上班/下班时间 → `pickTime` → `Prefs.setXxxTime` → `ScheduleUtils.reschedule`；点高德 Key → `showAmapKeyDialog` → `Prefs.setAmapKey`；点通知/精确闹钟状态 → `SystemSettings.openXxxSettings`。
