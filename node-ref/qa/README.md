# 仓库内 QA

## 运行

在仓库根执行：

```
node node-ref/qa/run_all.js
```

统一入口依次跑两步，任一步失败即以非 0 退出码结束：

1. `node-ref/static_check.js` —— 当前实现的静态自检（资源引用、绑定名、相机路径、通知文案约束等）；
2. `node-ref/qa/static_check_negative_test.js` —— 静态守卫的负向测试：在 `qa-artifacts/.negtest-work` 建最小仓库副本，逐例注入一种回归写法，断言守卫报错且文案命中，跑完还原并删除副本。

## 产物落点

所有 QA 产物只写仓库内 `qa-artifacts/`，不写仓库外：

- `qa-artifacts/reports/` —— 每次运行生成的报告（`run-all-*.txt`、`negative-test-*.txt`）；
- `qa-artifacts/unit-*` —— 各迭代的单元测试报告快照；
- `qa-artifacts/device-work/` —— 模拟器 / 真机验证时的临时数据与探针脚本；
- `qa-artifacts/ui-shots/` —— 各迭代的 UI 截图、UI dump（`ui*.xml`）、logcat 与设备数据快照，按 `route` / `copy` / `fav` / `undo` / `device*` 分组；
- `qa-artifacts/real-device-backup-20261117/` —— 真机安装前后的 preferences / routes 备份；
- `qa-artifacts/ci-final/` —— CI 下载的 APK 与测试报告；
- `qa-artifacts/qa4-tmp-a-group/`、`qa-artifacts/qa-eng-source-scripts/` —— 早期 QA 脚本原件，仅作留档，不参与运行。

`qa-artifacts/` 整体被 `.gitignore` 排除，不进版本库；本目录下的脚本会被提交。

## 约定

新增 QA 脚本放 `node-ref/qa/`，运行产物放 `qa-artifacts/`。负向测试必须自包含：自己建临时副本、自己还原、自己清理，不依赖仓库外路径，也不修改业务源码。
