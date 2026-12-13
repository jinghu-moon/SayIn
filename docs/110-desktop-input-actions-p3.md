# SayIn 电脑输入操作 P3 Windows 焦点与 UIA

2026-12-12 · Windows 11 x64 · Rust 1.99.1 · `windows` 0.62.2 · 基线提交 `0f8b81d996478a8c7d4291802b50cc8d67f1bc06` 加 P2 工作区

**P3 已完成。** [107 方案](107-desktop-input-actions-refactor.md) 的普通输入框清空和提交已接入新的焦点探测、内容来源校验和有界预检。对照 [109 旧版复现](109-desktop-input-actions-p2.md)，原来被拒绝的 Edge 可编辑 Document 现在能通过预检，密码查询异常不再降级到光标路径，慢探测不能签发迟到的动作。

## 1. 实际行为对照

| 项目 | P2 与本轮改动前 | P3 最终实测 |
| --- | --- | --- |
| B01 Edge 可编辑 Document | 无 Win32 caret 和 Value，Text 可读且范围可写，清空、提交均报无输入 | 两项预检通过，读回预置文本。只使用当前控件的范围 |
| B02 Electron | 同一合成 Document 具备可写 Value，两项预检通过 | 保持通过。两端所有合成样本都没有自己的原生 HWND。销毁并重建同值 DOM 输入框后，原生焦点相同，UIA 身份不同 |
| B07 密码与异常 | 密码属性失败可退回裸光标 | 原生和浏览器密码框均拒绝。E_FAIL、错误类型和 Win32 查询失败均停止探测。UIA 保留的 NotSupported 与 false 分开处理，前者继续检查编辑范围 |
| B08 阻塞 | 220ms 模拟查询仍能成功返回 | 阻塞回调保持未返回，调用方 10 轮在 130.57–143.29ms 内放弃。旧结果不会串入后续请求，取消排队项时未执行其回调 |
| 提交前切框或改文 | 拒绝 | 保持拒绝，摘要另绑定实际读取来源。新增同值换来源、变更第 301 字测试 |
| 普通编辑器 IME 未知 | 原生 EDIT 缺少 TextEdit | 仍可清空和提交，明确组合中阻止操作。状态分支有单测，未实录真实 IME 组合过程 |
| 文字、图片、连接恢复 | Rust 工作区 220 通过，9 个条件入口 | 231 通过，0 失败，9 个条件入口。另在只读线程持续阻塞时验证真实账本和模拟普通文字输入均能完成 |

## 2. 实现

删除 `windows_field.rs`，模块位于 [receiver/src/windows](../desktop/crates/receiver/src/windows/)。旧动作仍使用现有传输契约。

- [focus.rs](../desktop/crates/receiver/src/windows/focus.rs) 保留前台进程创建时间、会话、输入桌面、完整性和修饰键校验。真实子窗口可以跨进程，需验证根窗口、所属进程和权限。原生焦点、UIA 进程与 RuntimeId、控件类型及读取策略参与目标复核。普通文字和图片仍通过原同进程 `focused_control` 校验。
- [uia.rs](../desktop/crates/receiver/src/windows/uia.rs) 以 MTA 管理 COM 和 CUIAutomation8。首次缓存只取焦点、保护和归属等元数据，不含正文。无 HWND 时沿原始树最多上查 16 层，只用于验证宿主。非原生 Document 须为聚焦、可聚焦且有上层 Document 的编辑区，范围只读属性明确为 false。没有向上提升读取网页根节点。
- 原生 EDIT / RichEdit 先查 `ES_PASSWORD`、限时 `EM_GETPASSWORDCHAR` 和只读样式。UIA 缓存和实时查询都忽略属性默认值，明确保护、属性异常及异常类型不会进入正文读取。自绘框额外要求聚焦子控件、原生 caret 和处理文字或对话框按键的信号。单凭 caret 无法授权读取。
- [snapshot.rs](../desktop/crates/receiver/src/windows/snapshot.rs) 将实际使用的 Value 或 Text 来源和原始 UTF-16 内容一起绑定到本次动作，保留本地 65,536 单元上限。Text 最多请求上限加一，Value 只能在取得 BSTR 后检查长度。初读可按能力降级，删除后严格回到原提供者。没有截取前 300 字代替完整校验。
- [probe.rs](../desktop/crates/receiver/src/windows/probe.rs) 与 [worker.rs](../desktop/crates/receiver/src/worker.rs) 为每个支持动作的接收器保留一个只读线程，一个运行项和至多一个排队项。每次使用独立一次性回复通道，队满、超时、取消、线程内 Rust panic 都不会返回可确认的旧结果。预检不再按请求创建线程。执行仍在串行输入线程重新探测，写入不会因探测超时被重试。
- [keyboard.rs](../desktop/crates/receiver/src/windows/keyboard.rs) 承接原发键原语。提交和清空共用焦点模型。旧 AstraGram 路径复用已检查的输入控件。预检获取应用名无需额外读取窗口标题、提取和编码图标。
- 使用工作区已锁定的 `async-io` 2.6.0 和 `futures-lite` 2.6.1 提供与执行器无关的计时等待。`Cargo.lock` 仅新增接收器对这两项已有包的引用。Windows API 签名按本机 0.62.2 源码核对。

## 3. 验证中发现的边界

**Edge 的三种空值。** 在独立测试页里，空 Value 对应的 Text 可能恰好是 49 或 51 单元的无障碍标签。标签不会被当作正文。旧 WSS 页拦截 Ctrl+A 后，UIA 补全选区，实际已清空，Text 仍给出一个 U+FFFC。起初回执误报读回非空，按原提供者读回后 8 个场景全部通过。P4 必须把占位符当作线索，不能凭单个 U+FFFC 断言存在一张图。

**冷树、并发和消息泵。** Edge 冷启动曾返回无输入。只在同一原生焦点且缺编辑证据时短暂重查，首轮后按 15ms 间隔检查，重查窗口为 85ms，外侧仍有总预算。并发创建 UIA 缓存时复现 E_FAIL，仅串行化本地 `CreateCacheRequest`。原生夹具固定每轮休眠 10ms，跨进程调用累积至 173–184ms。改为等待消息唤醒并保留 10ms 文件轮询，无需放宽任何内容、按键或超时断言。

**等待边界。** 直接在 150ms 到期时唤醒曾实测 150.72–164.93ms。现为调度预留 20ms，约 130ms 起可降级，150ms 后不采纳结果。该预算覆盖只读探测，不含认证、账本往返、网络传输或写入。操作系统调度没有硬实时保证。永久挂死的第三方 COM 调用仍可占用该只读线程，后续请求会限时失败。Rust panic 恢复不代表能处理原生进程崩溃。

## 4. 复跑与证据

先按 109 复跑升级前工作区、两种现代控件、原生 WSS、通用输入框和终端窗格。改动前工作区 220 通过，0 失败，9 忽略，耗时 34.84 秒。改动后在 `desktop/` 使用下列命令。使用独立构建目录，未替换运行中的日常 SayIn。前台专项逐条执行，保持自建测试窗口前台。

```powershell
$env:CARGO_TARGET_DIR = Join-Path $PWD 'target/107-baseline-220737'
cargo test --locked -p sayin-receiver --lib 'windows::' -- --nocapture
cargo test --locked -p sayin-receiver --lib slow_focus_probe -- --nocapture
$env:SAYIN_P2_ELECTRON = $null
cargo test -p sayin-receiver --lib --locked p3_modern_fields -- --ignored --nocapture
$env:SAYIN_P2_ELECTRON = (Resolve-Path '../docs/research/109-p2-20261212-2245/electron/electron.exe').Path
cargo test -p sayin-receiver --lib --locked p3_modern_fields -- --ignored --nocapture
$env:SAYIN_P2_ELECTRON = $null
cargo test -p sayin-transport --test network --locked input_action_cases::p2_input_action_fixture -- --ignored --exact --nocapture
cargo test -p sayin-transport --test network --locked generic_input_actions_use_the_focused_field -- --ignored --exact --nocapture
cargo test --locked -p sayin-receiver --lib p2_terminal_pane_switch -- --ignored --nocapture
cargo clippy --workspace --all-targets --locked -- -D warnings
cargo build --workspace --locked
cargo test --workspace --all-targets --locked
cargo fmt -p sayin-desktop -p sayin-receiver -p sayin-pairing -p sayin-transport -- --check
Set-Location ..
python scripts/check_i18n.py
python scripts/check_desktop_dependencies.py
git diff --check -- desktop/crates desktop/Cargo.lock
```

| 专项 | 最终结果 |
| --- | --- |
| Rust 工作区 | 231 通过，0 失败，9 默认忽略，39.19 秒。构建、Clippy、限定格式、双语资源、差异检查通过 |
| Windows 单测 | 13 项连续 10 轮通过，另一个前台入口单独运行。含队满 100 次、逾期、取消、模拟故障后恢复和来源变化 |
| Edge 158.0.4370.61、Electron 33.4.11 | [合成页](../desktop/crates/receiver/src/windows/sample.html) 各 3 轮，每轮 8 场景。普通、同值重建、富文本、Document、两种内嵌图、外部附件、密码。只预检 |
| 原生与自绘 | 两个独立 WSS 入口通过。真实按键、相邻框、密码和只读拒绝、撤销、重复确认、单次 Enter 等目标端断言保留 |
| Edge 旧 WSS | 8/8。正常清空、切框、改文、吞全选、吞退格、密码、只读、删除后转焦 |
| Notepad3 旧 WSS | 5/5。正常、改文、切窗、只读、空文档。逐字节核对合成文档和相邻文档，并在正常与改文后撤销 |
| Windows Terminal | 独立两窗格旧行为仍可复现，出口截断，没有发 Enter。窗格身份策略留给 P6 |
| Yue | 工作区缺少原有 `desktop/yue-source.json`，原检查在第 78 行失败。用 Git HEAD 原记录在独立进程运行原 `check()` 通过，7010 个来源文件一致，未重录或恢复文件 |

两组旧 WSS 专项用 `cargo test -p sayin-transport --test network --locked --no-run` 生成的 network 测试程序逐项执行 `clear_target_uses_the_focused_edge_edit` 与 `clear_target_uses_the_focused_notepad3_document`，参数为 `--ignored --exact`。按 107 第 13.2 节的场景设置 `SAYIN_CLEAR_FIXTURE_ACTION` 和独立同步目录，增加 `SAYIN_CLEAR_FIXTURE_HWND` 核对目标窗口。测试程序之外另核对临时页面状态或文档实际内容。

**本地预检耗时。** 每个浏览器取三轮普通、重建、富文本、Document 的清空与提交共 24 个样本，毫秒取整后按最近秩统计。Edge p50/p95/p99 为 4/8/11ms，Electron 为 4/6/7ms。样本在页面和 UIA 焦点已经就绪后采集，不能用于推断冷启动、手机到电脑总时延或长期性能。

本机日志位于 Git 忽略的 `docs/research/110-p3-20261212-2321/`。核验文件包括 `before-tests.log`、`unit-final1..10.log`、`first-isolation.log`、两种浏览器的 `repeat1`、`repeat2`、`final` 日志、`edge-wss-4.log`、`notepad-wss-1.log`、`native-final.log`、`generic-final.log`、`terminal-final.log` 和 `final-*.log`。初次失败和纠正过程也在同一目录。

## 5. 阶段边界

- 本轮现代控件的 UIA 元素没有独立 HWND，但 PID 与宿主一致。跨 PID 的根与进程校验、真实控件未返回的 NotSupported、属性错误和持续阻塞主要靠单元测试覆盖。未测试任意真实跨进程嵌入应用。
- 旧版预检超时返回现有不支持原因且不签发票据。传统控制台旧文件桥单独保留 1.75 秒等待。15 秒票据、动作回执语义、终端策略和 Android 未在本阶段切换。P7 需要按既定方案切换到 60 秒及新协议。
- RichEdit 纯图全选仍会发生原有表示不一致，缺乏可验证选区的自绘框仍存在只删一字的风险，外部附件和无标记图片不能由纯文本判定。B05、B09–B13 的旧问题仍按 [109](109-desktop-input-actions-p2.md) 分阶段处理。只读预检的 panic 隔离没有替代串行动作执行线程的保护。
- 未向真实聊天或终端发送内容，未重跑旧 PSReadLine 脚本、AstraGram、Android 或真实 LAN。工作区含既有文字图片、重连与不重放测试。实际 LAN 图文证据仍以 [108](108-desktop-input-actions-baseline.md) 为准。P4 再实施快照四态、300 字预览及对象证据。
