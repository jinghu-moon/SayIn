# 终端清除当前行

2026-12-13 · [输入动作方案](107-desktop-input-actions-refactor.md) · [之前的终端行为](113-desktop-input-actions-p6.md)

## 使用

普通命令行默认按一次 Esc。在 Codex 编辑草稿时，打开手机上的「清空终端输入」弹窗，选中「清除当前行」，然后点 **清空**。切换分段只更新说明，不发送按键。每次操作都要确认，选择不会沿用到下一个窗格或请求。电脑只提供一种清空方式时，手机直接显示该方式的说明。

[提交终端输入](ui-verification/118-terminal-submit.png) · [默认清空](ui-verification/118-terminal-escape.png) · [清除当前行](ui-verification/118-terminal-line.png) · [原版清空](ui-verification/118-terminal-clear.png)。右上角胶囊只显示本次预检的应用图标和名称。终端不提供可靠的命令预览，提交前请先在电脑上核对命令。

| 场景 | 之前 | 现在 |
| --- | --- | --- |
| 普通终端 | 一次 Esc | 默认仍为一次 Esc |
| Codex 在行中编辑 | Esc 可能保留草稿或中断任务 | 清行时先移动到行尾，再删除至行首 |
| Codex 自动折行 | Esc 不保证清空 | 同一逻辑行可以一起清掉 |
| Codex 手动换行 | 无法保证清空 | 其他行可以保留，空行可能与上一行合并 |
| 只识别到第三方宿主窗口 | 仅允许提交 | 仍只允许确认一次 Enter |
| 普通编辑框、终端搜索框 | 按聚焦控件处理 | 无终端选项 |

## 识别和执行

Windows Terminal 的 [TermControlAutomationPeer](https://github.com/microsoft/terminal/blob/main/src/cascadia/TerminalControl/TermControlAutomationPeer.cpp) 在 HelpText 暴露该窗格的标题。仅在已经验证输入表面且通过密码检查的清空请求中，检查标题开头的独立应用标识。传统控制台使用前台进程文件名和有限的标题前缀。支持 `Codex`、`Codex CLI`、`codex.exe`，以及后接 ` - ` 的标题。只保留预选清行与否，不传输标题，不读取命令或滚屏。IDE 的窗口标题和全局进程列表不参与判断。

标题可自定义，不能证明正在运行的程序或编辑模式。[Codex 0.177.3 默认标题](https://github.com/openai/codex/blob/rust-v0.177.3/codex-rs/tui/src/chatwidget/status_surfaces.rs#L28) 可以只显示活动、会话和项目名。此时默认仍是 Esc，需在手机选择清行。窗口标题同名也可能误选，确认前应查看弹窗中的按键说明。

在 `input.actions.v1` 内，只有 `clear` + `terminal` 签发互斥的两种操作。一个预检对应一个绑定和一个 60 秒有效期。

| 字段 | 用途 |
| --- | --- |
| `method` + `id` | 预选的 `terminal_escape` 或 `terminal_line` |
| `alternate_id` | 同一目标另一种清空方式的执行 ID |
| `availability` | 始终为 `confirm_required` |
| `snapshot` | 仅请求预览时出现，内容为 `{"kind":"unavailable"}` |

`input.execute` 仍只提交选中的 ID。电脑一次消费整个预检，执行标记先落账，重复请求只返回同一收据。未选 ID 立即失效。手机只保存已选 ID、动作和方法用于恢复查询，不自动重发。

清行使用扩展 End 键，在 Ctrl+U 前再次核对有效期、暂停、连接、前台、窗格身份、提示标识、密码、组合与修饰键。若 End 后目标改变，停止并按结果不确定处理。部分按键注入只补释放，不补第二次按下。成功派发仅报告 `requested`。不自动再按 Esc、Backspace、Ctrl+C 或 Enter。全局键盘输入仍存在最后一次检查与发键之间的竞争窗口。

## 手机分段器改版验证

弹窗使用 `miuix-design` 的 `SegmentedControl.kt` 中的 `SegmentSelector`。两段说明按实际字号和可用宽度共同决定高度，只有选中项的说明对用户和读屏工具可见。强制确认时隐藏「不再询问」。长按只请求本次预览，取消和终端操作都保留普通输入框偏好。

- 改前定向运行 `InputActionInstrumentedTest` 中的 6 个相关用例。普通预览通过，4 个用例发现强制确认时仍有禁用的勾选框，1 个发现长按预检直接删除了偏好。改后相同 6 项全部通过，增加两种预选方向、重复点选、按钮位置、单一方式、窗口级警告和回执恢复断言。
- 设置 `SAYIN_TEST_DEVICE` 和 `SAYIN_CAPTURE_INPUT_SHEET=1`，运行下方 `android_to_foreground_terminal`。真机通过 ADB 回环连接隔离的 Windows Terminal 记录器。三次确认各重复投递，记录器严格依次收到 End、Ctrl+U、Esc、Enter，没有向交互式 Shell 执行命令。三张截图取自这次联调。
- `python scripts/check_i18n.py`、`./scripts/gradle.ps1 :app:assembleDebug :app:lintDebug` 通过。日常 Debug 包以 `adb install -r` 覆盖安装，首次安装时间保留，设备 APK 与本地构建的 SHA-256 相同。

## 初版清行验证记录与复跑命令

1. 改动前在 desktop 运行 `cargo test -p sayin-receiver --lib --locked windows::`，26 通过，5 个条件入口。下列记录器单独运行，两个宿主均收到一次 Esc 和一次 Enter。根目录运行 `.\scripts\gradle.ps1 :app:assembleDebug :app:testDebugUnitTest --tests seeyuer.sayin.data.InputActionsTest`，7 项通过。
2. 改动后 Windows Terminal、conhost 隔离记录器都收到 Esc、Enter、End、Ctrl+U 各一次。首次有一次记录器未取得前台而中止，重新单独执行及最终复测通过。尝试另一 ID 被拒，重复已选 ID 得到原收据。模拟发出 End 之后在真实 Windows Terminal 切换分窗，Ctrl+U 出口未被调用。记录器脚本只由测试夹具启动。
3. 独立临时配置、回环离线提供方、只读工作目录的 Codex CLI 0.177.3 伪终端，未提交提示词。输入合成文字后 Esc 保留草稿。光标左移、End、Ctrl+U 后恢复空框提示。中文自动折行同样清空。粘贴两行后清行保留第一行，空行再执行会合并换行。此项验证默认快捷键，未对用户会话发键。
4. Android 隔离包 `InputActionInstrumentedTest` 7/7 通过。回环和真实 LAN 分别在手机触摸操作普通 EDIT 与 Windows Terminal 记录器。重复投递确认，两次独立清空分别观察到一组 End → Ctrl+U 和一次 Esc。普通 EDIT 观察到一次 Enter、一次原生替换、零次退格。此项验证按键传递，未向真实 Shell 提交命令。
5. Rust 工作区 250 通过，14 个条件入口，相关前台测试另跑。Clippy、限定格式、工作区构建、桌面依赖和双语检查通过。Android 最后一次 JVM 343 通过、1 跳过，Lint 0 错误、390 警告、9 提示。隔离 `-FullSuite` 常规 234 通过、10 条件跳过，图片 5 通过、2 条件跳过。该套件用两个独立身份和模拟输入验证图文、重连与不重放。未运行需额外模型、在线服务或专用拓扑的跳过项。
6. `native_input_fixture` 在真实 EDIT 上分别验证短文本和长 Unicode 文本，原前缀保留，未追加 Enter，重复请求未执行。`--image` 因系统剪贴板非空主动退出，未清除用户剪贴板，也未执行快速粘贴。独立 `p2_input_action_fixture` 直接加载合成 RTF，验证纯图 RichEdit 清空、撤销和普通控件边界。该测试不覆盖真实剪贴板图片粘贴。

在 desktop 执行，前台用例串行运行。最后两条需要已解锁的隔离测试手机，并设置 `SAYIN_TEST_DEVICE`。省略 `SAYIN_VERIFY_PHYSICAL_LAN` 走回环，设为 `1` 走真实局域网。

```powershell
$env:CARGO_TARGET_DIR = Join-Path $PWD 'target/107-baseline-220737'
cargo test --workspace --all-targets --locked
cargo clippy --workspace --all-targets --locked -- -D warnings
cargo fmt -p sayin-desktop -p sayin-receiver -p sayin-pairing -p sayin-transport -- --check
cargo build --workspace --locked
cargo run -p sayin-receiver --example native_input_fixture --locked
cargo run -p sayin-receiver --example native_input_fixture --locked -- --long-unicode
cargo test -p sayin-transport --test network --locked p2_input_action_fixture -- --ignored --nocapture
cargo test -p sayin-receiver --lib --locked terminal_keys_reach_disposable_recorders_once -- --ignored --nocapture
cargo test -p sayin-receiver --lib --locked terminal_pane_switch_invalidates_both_keys -- --ignored --nocapture
cargo test -p sayin-transport --test network --locked android_to_foreground_edit -- --ignored --nocapture
cargo test -p sayin-transport --test network --locked android_to_foreground_terminal -- --ignored --nocapture
```

根目录使用下列入口。完整套件仅使用隔离包。日常包通过 `adb install -r` 覆盖安装，设备 APK 和本地 APK 的 SHA-256 一致，首次安装时间保留。

```powershell
python scripts/check_i18n.py
python scripts/check_desktop_dependencies.py
.\scripts\gradle.ps1 :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
.\scripts\gradle.ps1 '-Psayin.instrumentationBuildType=imageTest' :app:assembleImageTest :app:assembleImageTestAndroidTest
.\scripts\verify_android_transport.ps1 -DeviceSerial $deviceSerial -FullSuite
```
