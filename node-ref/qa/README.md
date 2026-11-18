# 仓库内 QA

## 运行

在仓库根执行：

```
node node-ref/qa/run_all.js
```

统一入口依次跑两步，任一步失败即以非 0 退出码结束：

1. `node-ref/static_check.js` —— 当前实现的静态自检（资源引用、绑定名、相机路径、通知文案约束等）；
2. `node-ref/qa/static_check_negative_test.js` —— 静态守卫的负向测试：在 `qa-artifacts/.negtest-work` 建最小仓库副本，逐例注入一种回归写法，断言守卫报错且文案命中，跑完还原并删除副本。

## 本机模拟器验收（`emu_smoke.js`）

`node-ref/qa/emu_smoke.js` 把模拟器验收里**机械、可重复、结果可比对**的动作脚本化。它只负责「操作 + 取证 + 确定性断言」，不做视觉判断；截图留给人工 / AI 看。

```
node node-ref/qa/emu_smoke.js doctor                  # 环境自检（adb/包/run-as/dump/tap/通知）
node node-ref/qa/emu_smoke.js snap <tag>              # 抓一套快照：routes + prefs + UI dump + 截图 + 通知
node node-ref/qa/emu_smoke.js baseline save <tag>     # 存数据基线（routes + prefs）
node node-ref/qa/emu_smoke.js baseline load <tag>     # 恢复数据基线（force-stop 后写回）
node node-ref/qa/emu_smoke.js diff <tagA> <tagB>      # 比对两次快照的路线与 prefs，列出变化项
node node-ref/qa/emu_smoke.js notif <tag>             # 只抓本包通知文本
node node-ref/qa/emu_smoke.js tap id|text <value>     # 按 resource-id 或文字点真实控件
node node-ref/qa/emu_smoke.js assert text|absent|contains <value>  # 确定性文案断言
node node-ref/qa/emu_smoke.js count <resource-id>    # 统计某控件数量（如 btnDelete）
node node-ref/qa/emu_smoke.js data <tag>             # 只抓数据，快（限时窗口内取证用）
node node-ref/qa/emu_smoke.js input <text>           # 往焦点输入 ASCII 文字
```

### 端到端流程（`flow_routes.js`）

把原子命令串成一条完整验收，一条命令跑完「复制 → 保存 → 删除 → 撤销 → 数据比对」：

```
node node-ref/qa/flow_routes.js
```

- 每步都是确定性断言（页面标题、按钮文案、路线数、数据 diff），不做视觉判断；截图和 UI dump 逐步落地供人工 / AI 回看。
- 开始前存基线、`finally` 恢复基线，不污染用户数据。
- **实测经验**：Snackbar 撤销只有 6 秒。删除后先做「断言 + 点撤销」快动作，完整截图（`snap`）放到撤销之后；删除态只用轻量 `data` 取证，否则截图耗时会把撤销窗口耗掉。

- 设备默认 `127.0.0.1:7555`（MuMu），环境变量 `EMU_SERIAL` 可覆盖；adb 命令直接 spawn，不经 shell，规避 Git Bash 把 `/sdcard/` 改写成 Windows 路径。
- **可脚本化**：安装/启动、数据读写与比对、UI dump 文案断言、通知文本解析、截图归档、点击流程。
- **仍需人工 / AI**：布局是否顺眼、色带可读性、折行观感、地图标记遮挡、厂商 ROM 差异。脚本产出的截图和 dump 就是给这一步看的。
- 典型流程：`baseline save before` → 手动/ tap 操作 → `snap after` → `diff before after` → 需要回滚时 `baseline load before`。

## 产物落点

所有 QA 产物只写仓库内 `qa-artifacts/`，不写仓库外：

- `qa-artifacts/reports/` —— 每次运行生成的报告（`run-all-*.txt`、`negative-test-*.txt`、`doctor-*.txt`、`snap-*.txt`、`diff-*.txt`）；
- `qa-artifacts/emu-smoke/` —— 模拟器验收产物：`snapshots/<tag>/`（数据 + UI dump + 通知）、`shots/<tag>.png`（截图）、`baselines/<tag>/`（数据基线）、`reports/`；
- `qa-artifacts/unit-*` —— 各迭代的单元测试报告快照；
- `qa-artifacts/device-work/` —— 模拟器 / 真机验证时的临时数据与探针脚本；
- `qa-artifacts/ui-shots/` —— 各迭代的 UI 截图、UI dump（`ui*.xml`）、logcat 与设备数据快照，按 `route` / `copy` / `fav` / `undo` / `device*` 分组；
- `qa-artifacts/real-device-backup-20261117/` —— 真机安装前后的 preferences / routes 备份；
- `qa-artifacts/ci-final/` —— CI 下载的 APK 与测试报告；
- `qa-artifacts/qa4-tmp-a-group/`、`qa-artifacts/qa-eng-source-scripts/` —— 早期 QA 脚本原件，仅作留档，不参与运行。

`qa-artifacts/` 整体被 `.gitignore` 排除，不进版本库；本目录下的脚本会被提交。

## 约定

新增 QA 脚本放 `node-ref/qa/`，运行产物放 `qa-artifacts/`。负向测试必须自包含：自己建临时副本、自己还原、自己清理，不依赖仓库外路径，也不修改业务源码。
