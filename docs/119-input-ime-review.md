# Edge 中文上屏后的提交与清空

2026-12-13 · [输入动作方案](107-desktop-input-actions-refactor.md) · [真机弹窗截图](ui-verification/119-ime-submit.png)

## 复现与原因

在独立配置的 Edge 158.0.4370.61 打开[合成页](../desktop/crates/receiver/src/windows/sample.html)，用中文输入法输入拼音并按空格上屏。网页用 `compositionstart`、`compositionend` 和 `input` 独立记录阶段，只将阶段、按键计数和有无内容写到窗口标题。

修改前，网页已收到 `compositionend` 且正文非空，再等 250 ms，提交仍返回 `ime_composing`。手机只能取消或重新检查。原先的 8 个浏览器按键场景都通过，均没有经过真实组字。原因在于桌面焦点检查和动作规划都只给清空开放了核对路径，Android 也会拒绝同状态的提交。

上游实现解释了这组观测。

- [Chromium TSFTextStore](https://github.com/chromium/chromium/blob/main/ui/base/ime/win/tsf_text_store.cc#L1690-L1706) 在组字和上屏时都通知无障碍层，传入不同的提交标志。
- [AXPlatformNodeWin](https://github.com/chromium/chromium/blob/main/ui/accessibility/platform/ax_platform_node_win.cc#L818-L829) 在两种情况下都写入范围，事件另带提交标志。
- [AXPlatformNodeTextProviderWin](https://github.com/chromium/chromium/blob/main/ui/accessibility/platform/ax_platform_node_textprovider_win.cc#L282-L298) 的 `GetActiveComposition` 和 `GetConversionTarget` 使用相同的范围来源。事后查询第二个接口也不能可靠判断是否已上屏。

## 共用决策

| 聚焦输入框的证据 | 修改前 | 修改后 |
| --- | --- | --- |
| Chromium 返回非空组字范围 | 仅可核验全选的清空允许核对，提交一律阻止 | 提交和可核验选区的清空都可核对后继续 |
| 提供程序明确报告正在组字 | 阻止 | 仍阻止，不签发 ID |
| 无 TextEditPattern 或未报告有效范围 | 沿用普通流程 | 不增加弹窗，沿用各自偏好 |
| 从预检到执行，正文、目标或授权改变 | 作废 | 仍作废，不向新目标发键 |
| 超长输入超出完整校验上限 | 可返回截断预览，不可执行 | 65,537 个测试字符仍返回前 300 个，两个动作均拒绝执行 |

[Field::inspect](../desktop/crates/receiver/src/windows/focus.rs) 统一核对目标、密码、可编辑性、组字状态和内容，不接收动作参数。[动作规划](../desktop/crates/receiver/src/windows/actions.rs) 根据方法决定是否可供核对。预览仅按需创建，随后计算完整摘要。预检和执行之间只保留绑定、方法、可用性和可校验摘要。执行时复核同一目标、摘要及组字状态。普通预检后新出现的可疑范围不能沿用免确认许可。清空另核对选区与结果，提交只请求一次 Enter。

在 `input.actions.v1` 中，`confirm_ime_uncertain` 只配合普通或富文本的 `submit/enter` 和 `clear/selection_delete`。[Android](../android/app/src/main/java/seeyuer/sayin/data/InputActions.kt) 对二者共用确认规则，显示核对提示并保留动作风险说明，不显示免确认选项，不修改已保存偏好。若原请求为 `preview=false`，仍不回传正文。确认只发一次原 ID，重复事件不能重复按键。

Chromium 真实组字和已提交的缓存范围可能表现相同。仍有候选词时应先上屏，再重新发起操作。若此时手动确认，回车可能被输入法处理。提交回执 `requested` 仅表示已请求回车，最终发送或换行由应用决定。生产逻辑没有新增等待、轮询、全局监听或应用名单。

本机 Electron 33.4.11 虽然暴露 TextEditPattern，但在上述两个阶段都返回空范围指针。用 Edge 的预期在 Electron 上试跑时得到 `Ready`。独立对照 DOM 和 UIA 后，为这种情况添加了单独的 `Unknown` 用例。未知状态继续沿用免确认偏好，因此无法保证实际组字时拦截回车。Edge 和 Chrome 的用例仍严格要求 `ConfirmImeUncertain`。

## 验证

修改前在桌面运行 `composition` 两项单测和 `p5_browser_actions` 八个场景，在手机工程运行 `InputActionsTest` 八项，均通过。新增 `committed_ime_allows_both_actions` 在上屏后提交失败。修复后，组字期间取得的两个旧计划均在上屏后被拒，重新检查后页面恰好收到一次 Enter 和一次 Backspace，最终输入框为空。测试页拦截 Enter，未向真实对话发送消息。

前台测试使用[共用浏览器夹具](../desktop/tests/support/input_browser.rs)，核对浏览器子进程、随机窗口标题和原始聚焦元素。按键只送入本地合成输入框。组字场景需要默认可用的中文输入法，测试不改系统语言。手机测试使用独立配对和隔离包，预览必须包含当次随机标记，确认事件重复投递两次，核对页面计数和回执。

在 `desktop` 下运行以下命令，前台用例串行执行。

```powershell
cargo test -p sayin-receiver --lib --locked composition
cargo test -p sayin-receiver --lib --locked committed_ime_allows_both_actions -- --ignored --nocapture
cargo test -p sayin-receiver --lib --locked p3_modern_fields -- --ignored --nocapture
cargo test -p sayin-receiver --lib --locked p5_browser_actions -- --ignored --nocapture
cargo test -p sayin-transport --test network --locked p2_input_action_fixture -- --ignored --nocapture
cargo test -p sayin-transport --test network --locked p4_preview_fixture -- --ignored --nocapture
cargo test -p sayin-transport --test network --locked generic_input_actions_use_the_focused_field -- --ignored --nocapture
cargo run -p sayin-receiver --example native_input_fixture --locked
cargo run -p sayin-receiver --example native_input_fixture --locked -- --long-unicode
cargo test --workspace --all-targets --locked
cargo clippy --workspace --all-targets --locked -- -D warnings
cargo fmt -p sayin-desktop -p sayin-receiver -p sayin-pairing -p sayin-transport -- --check
cargo build --workspace --locked
cargo build -p sayin-transport --example android_fixture --locked
```

默认使用 Edge。另设 `SAYIN_TEST_CHROMIUM` 指向 Chrome 重跑三个浏览器用例。设 `SAYIN_P2_ELECTRON` 指向测试用 Electron 33 时，同样运行预览、按键两个用例，组字专项改跑 `electron_without_reported_range_allows_both_actions`。

在仓库根目录运行以下命令。仪器测试包使用独立的 `seeyuer.sayin.imagetest`，仅在本轮已构建并安装隔离包时使用 `-SkipBuild -SkipInstall`。

```powershell
python scripts/check_i18n.py
python scripts/check_desktop_dependencies.py
.\scripts\gradle.ps1 :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
.\scripts\gradle.ps1 '-Psayin.instrumentationBuildType=imageTest' :app:assembleImageTest :app:assembleImageTestAndroidTest
adb -s $deviceSerial shell am instrument -w -e class seeyuer.sayin.ui.InputActionInstrumentedTest seeyuer.sayin.imagetest.test/androidx.test.runner.AndroidJUnitRunner
.\scripts\verify_android_transport.ps1 -DeviceSerial $deviceSerial -SkipBuild -SkipInstall -UseExistingRootInstall -FullSuite
```

在 `desktop` 下设置 `$env:SAYIN_TEST_DEVICE = $deviceSerial` 后运行 `cargo test -p sayin-transport --test network --locked android_to_foreground_ -- --ignored --nocapture --test-threads=1`。默认通过 adb reverse 连接真实 Windows 输入服务。设置 `SAYIN_VERIFY_PHYSICAL_LAN=1` 后走物理网卡。

- 工作区 251 项通过，最终新增的 Electron 条件入口另以 receiver 单测核对。Clippy、限定格式、构建、双语和依赖检查通过。Edge 158、Chrome 157、Electron 33 各 14 个预检、8 个按键场景及对应的中文上屏专项通过。前台回归发现过一次超长预览丢失，已调整快照和摘要顺序并按原断言复验。
- Windows 原生控件、快照夹具和普通光标输入通过。真实 EDIT 收到完整的短文本与长 Unicode 文本，保留前缀，未追加回车或重放。RichEdit 合成图片的提交、清空、撤销通过。`native_input_fixture --image` 检出剪贴板非空后退出，没有清空剪贴板或验证真实图片粘贴。
- 真机弹窗 8 项通过，包括免确认偏好、强制核对、预览、确认去重、恢复、受限清空、终端选项与英文横屏。横屏断言同步当前无问号的英文标题，保留完整文本与可见性检查。截图使用合成正文。
- 手机经回环连接原生 EDIT、Edge 中文输入框与 Windows Terminal 记录器，3 项通过。本次 Edge 提交从点击至预览可见约 251 ms，从确认至结果约 43 ms，清空分别约 152 ms 和 89 ms。仅为单次样本，不代表延迟分位数。
- 真实局域网单独运行 `android_to_foreground_ime` 通过。手机读取含随机标记和上屏内容的预览，提交后返回 `requested`，清空后返回 `cleared`，DOM 记录一次 Enter、一次 Backspace。提交的两段耗时约 267 ms 和 93 ms，清空约 169 ms 和 76 ms。
- Android JVM 343 通过，未提供参数的离线标点导出测试跳过。Lint 0 错误、390 警告、9 提示。使用 `adb -s $deviceSerial install -r android/app/build/outputs/apk/debug/app-debug.apk` 覆盖安装日常包成功，核对安装文件和本地 APK 的 SHA-256 一致。
- 首轮全量遇到两处失败。图片卡片断言所用测试 APK 新于手机上的隔离应用，重新配套构建并核验两个包的 SHA-256 后，原断言单测和全量均通过。翻译模型切换首次失败，单独复测和第二轮全量均通过，未定位首次失败原因，未改翻译逻辑或断言。
- 最终 `-FullSuite` 文字与界面 236 通过、10 条件跳过，独立图片 5 通过、2 条件跳过，均为 0 失败。两个回环测试身份各观察到预期的 2 次、1 次模拟输入，未重放。此处不计入真实应用按键证据。
