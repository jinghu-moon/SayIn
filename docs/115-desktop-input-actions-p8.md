# P8 手机输入操作与确认弹窗

2026-12-13 · 接续 [P7 动作协议](114-desktop-input-actions-p7.md)。对照 [107 第九节](107-desktop-input-actions-refactor.md) 和本地 `refer/windows-input/sayin_remote_input_sheet_spec.html`，复用 SayIn 主题、Miuix 底部弹窗和现有工具栏。

[图文卡片真机截图](ui-verification/115-input-sheet.png) 来自隔离包和合成内容，只截取弹窗内容区域。

## 改动与边界

| 入口 | 实现 |
| --- | --- |
| 说话页与快捷卡 | 共用 `InputToolButton`。清空、提交独立记住偏好。普通短按默认预检并预览，启用免确认后仍先检查目标，发出 `preview=false`。长按或无障碍长按强制打开，取消不改变设置。点击确认后立即收起 |
| 弹窗 | 标题与应用胶囊，动作说明及内容卡片，确认偏好，取消与主按钮。右上角仅展示应用图标和应用名称，未获取应用名时隐藏。短文最多三行，图文两行，支持展开，300 码点上限按字素边界截断。纯图保留对象提示，外挂附件可能留在框外。空文字仍可按 Enter |
| 强制边界 | 终端、无法验证全选的快捷键清空，以及 [Chromium 组字范围存疑](119-input-ime-review.md) 时的提交和可核验选区清空，每次确认。密码、权限不足、只读、明确组合中等受阻状态没有执行入口。执行前目标改变或确认过期仅展示重新检查。重新检查产生新 ref，重新预览。应用切换、IME 未知不会单独重置偏好 |
| 控制与恢复 | `InputCoordinator` 仅由仓库邮箱驱动。确认前核对接收范围，执行前按 hostId 和 pairId 保存动作 ID、动作和方法。5 秒未收到执行终态只查一次原 ID，未答复提示未知，重连先恢复普通收据再查询动作。未知不重发。取消、离开页面、断连和启动执行时释放预览 |
| 数据 | `InputCard.Readable` 没有输出正文的 toString，不可序列化。没有新桌面开关、正文缓存、动作 Outbox 或轮询。持久配置保留工具枚举的两个已有序列化名称，避免损坏设备上的整份加密工具布局。旧动作帧与旧手机状态机已删除 |

主要代码在 [InputActions](../android/app/src/main/java/seeyuer/sayin/data/InputActions.kt)、[InputCoordinator](../android/app/src/main/java/seeyuer/sayin/data/InputCoordinator.kt)、[SayInRepository](../android/app/src/main/java/seeyuer/sayin/data/SayInRepository.kt)、[InputActionSheet](../android/app/src/main/java/seeyuer/sayin/ui/InputActionSheet.kt) 和 [SpeakPage](../android/app/src/main/java/seeyuer/sayin/ui/SpeakPage.kt)。

## 验证

- 根目录运行 `python scripts/check_i18n.py`、`.\scripts\gradle.ps1 :app:assembleDebug :app:testDebugUnitTest :app:lintDebug`。JVM 340 通过、1 项需参数的导出测试跳过。Lint 0 错误、392 警告、9 提示。首轮发现 Toast 使用旧语言资源的风险，已改为在组合中解析文案后复测。
- `.\scripts\gradle.ps1 -Psayin.instrumentationBuildType=imageTest :app:assembleImageTest :app:assembleImageTestAndroidTest`。Redmi K40 的 `InputActionInstrumentedTest` 最终 6/6 通过。覆盖真实弹窗、八态及偏好、过期重检、重复确认和超时、模拟进程重建、长按、窄屏大字暗色、简中和英文资源、受限清空、密码与终端。英文横向布局用局部资源和受限尺寸验证，未更改手机系统语言或旋转设置。
- 在 desktop 设置 `SAYIN_TEST_DEVICE` 后运行 `cargo test -p sayin-transport --test network --locked android_to_foreground_edit -- --ignored --nocapture`，再设置 `SAYIN_VERIFY_PHYSICAL_LAN=1` 复测。两种拓扑均由独立身份连接测试窗口，先验证仓库直连，再验证触摸工具按钮、看到标记内容、触摸确认、收到反馈全链路。每次确认在测试中投递两次。目标各观察到 Enter 1 次、原生替换 1 次、Backspace 0 次，最终原框为空，历史、草稿与偏好均未出现合成正文。
- 首版触控测试直接等待通道，Compose 测试时钟停止推进，等待反馈超时。改用 `compose.waitUntil` 同步反馈，保留原有时限、目标计数和内容断言。测试不调用真实聊天、用户终端或日常配对。

| 路径 | 提交按钮到预览可见 | 确认提交到结果反馈 | 清空按钮到预览可见 | 确认清空到结果反馈 |
| --- | ---: | ---: | ---: | ---: |
| ADB 回环 | 276.00 ms | 60.80 ms | 171.89 ms | 65.41 ms |
| 真实 LAN | 292.96 ms | 72.63 ms | 161.90 ms | 76.38 ms |

从工具点击回调到测试检测正文可见、从确认回调到结果反馈回调计时。每条路径各一次，含界面和测试同步开销，不能当作分位数或精确按键时刻。无障碍服务、操作系统截屏、崩溃转储和进程内残留内存不在持久化断言范围内。

本机日志在 `docs/research/115-p8-20261213-0125` 和 `docs/research/116-p9-20261213-0140`。前者查 `app-two`、`input-phone*`。后者查 `app-final`、`input-phone*-final`、`jvm-final`，表格使用最后一轮结果。全量回归见 [P9](116-desktop-input-actions-p9.md)。
