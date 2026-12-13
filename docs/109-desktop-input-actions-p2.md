# SayIn 电脑输入操作 P2 缺陷复现与前台夹具

2026-12-12 · Windows 11 x64 · Rust 1.99.1 · 基线提交 `0f8b81d996478a8c7d4291802b50cc8d67f1bc06`

**P2 已完成旧版行为验证，尚未修复生产缺陷。** 按 [107 方案第 13.3、13.5 节](107-desktop-input-actions-refactor.md) 建立可重复运行的场景，承接 [108 升级前基线](108-desktop-input-actions-baseline.md)。复现测试通过表示观察到了相应旧行为。B02 有真实反例，B05 只验证判定函数，B07、B08、B13 含故障注入。后续替换实现时要按新契约修改旧结果断言，保留目标端的按键、内容、撤销和相邻框断言。

本轮只涉及 Windows 测试与等价的函数抽取。生产使用的预检、选区校验、按键、15 秒票据、账本和协议语义均未切换。未运行手机套件、真实聊天发送或 LAN 图文专项，未改动系统剪贴板。

## 1. B01 至 B13 结果

| 编号 | 检验方式 | 观察到的旧行为与边界 |
| --- | --- | --- |
| B01 | 真实 Edge，可编辑 Document | 无 Win32 caret 和 Value，Text 可读，文本范围的 `IsReadOnly=false`。已读到预置正文，旧清空和提交仍返回 `CLEAR_NO_INPUT`、`SUBMIT_NO_INPUT`。准入检查在使用 Text 前就已拒绝 |
| B02 | 真实 Electron 与局部模拟 | 本机 Electron 同一 Document 也无 caret，却有可写 Value，两项预检均通过。对真实普通输入框仅隐藏 Value 后，无 caret 被拒，有 caret 时保留 Text 却无法读正文或校验选区。没有证据表明所有 Electron 应用都会失败 |
| B03 | Edge、Electron、原生 RichEdit | 浏览器的两种纯内嵌图均被判 `CLEAR_ALREADY_EMPTY`。RichEdit 允许预检，实际全选后仍报 `clear_selection_failed`，图片保留。两种失败原因见第 2 节 |
| B04 | 页面空 input 旁放置图片 | 两个浏览器都返回 `CLEAR_ALREADY_EMPTY`，通用提交预检允许。只记录附件位于输入框外的结构差异，未测真实网站上传或发送 |
| B05 | AstraGram 专用判定函数 | 空串、空白组合、全角空格均报 `SUBMIT_EMPTY`，单个 U+FFFC 可通过。该函数只接收文字，无法反映外部附件。没有在 AstraGram 实际附图或发消息 |
| B06 | 自绘框吞全选、EDIT 吞删除 | 自绘框收到一次 Ctrl+A 和一次退格，`abc` 变为 `ab`，回执 `clear_requested_unverified`。EDIT 收到一次退格但文字未变，回执 `uncertain / clear_readback_not_empty` |
| B07 | 真实密码框、UIA 保留值与错误注入 | 真实密码控件被拒。只在合成页密码查询处注入 `E_FAIL` 后，旧代码把整个 UIA 结果丢为 None，模拟有 caret 时仍允许建立 Field。该分支未读密码、未执行按键 |
| B08 | 同步探测回调延迟 220ms | 单次阻塞超过目标 150ms 后仍采纳迟到结果。旧重试循环仅处理返回后的 `NoInput`。没有模拟 COM 进程挂死，也没有测得新版超时性能 |
| B09 | 真实 Windows Terminal 两窗格 | 在 A 预检后分出 B，两次前台窗口身份相同、窗格标题不同。旧策略仍到达 Enter 出口。测试替换按键出口并返回 `NotSent`，未向终端发送 Enter。清空预检为 `CLEAR_WINDOWS_TERMINAL` |
| B10 | WSS 活动设备与同一接收器的第二个认证会话 | 非活动设备预检返回 `CLEAR_INACTIVE_DEVICE`，原有效确认随后返回 `CLEAR_CHANGED`。协调线程先清票据后查作用域。原文保留 |
| B11 | 临时 SQLite 账本关闭再打开 | 清空未知回执无 `uncertain_scope`、无核对票据，配对替换却在重启前后均报 `PAIR_REPLACE_BLOCKED`。原配对仍有效 |
| B12 | 真实 WSS 查询同一清空 UUID | 动作结果为 `cleared`，普通 `query` 把同一 UUID 报为 `injected / unicode`。目标端已撤销恢复，查询未重放删除 |
| B13 | 真实串行输入循环与测试专用 panic | 动作分支 panic 导致线程退出、结果通道断开、没有 `Finished`，账本仍为 `executing`。单独驱动该循环，避免整个协调器停机等待。没有让日常 SayIn 崩溃 |

## 2. 控件实测与后续设计依据

### 2.1 现代编辑器和附件

[合成页](../desktop/crates/receiver/src/windows/sample.html) 在独立配置的 Edge 158.0.4370.61 与 Electron 33.4.11 上各运行 3 轮，每轮 7 个场景。按子进程 PID、随机窗口标题和聚焦元素标签绑定，全程只做预检。每个样本均无 Win32 caret，均提供 Text 和 TextEdit。普通 input 与富文本 textbox 的两项预检均通过，密码框均拒绝。

| 合成页面，焦点始终在输入框 | Edge 的 U+FFFC / 范围子元素数 | Electron 的 U+FFFC / 范围子元素数 | 两端旧版结果 |
| --- | --- | --- | --- |
| 纯内嵌图，`alt=""` | 无 / 0 | 无 / 0 | 清空报已空，提交预检允许 |
| 同图，有替代文字 | 有 / 0 | 无 / 1 | 清空报已空，提交预检允许 |
| 空框旁的兄弟图片 | 无 / 0 | 无 / 0 | 清空报已空，提交预检允许 |

只对聚焦字段取 `DocumentRange.GetText(64)` 和 `GetChildren()`。同一图片可能仅在一种 API 中留下证据，也可能两者都不可见。范围子元素数不等于图片数。P4 只报告有依据的对象线索，不能凭空文字或零子元素断言无附件。P5 不据此阻断提交、不跨到兄弟容器删除附件，回执按可验证范围表达。

### 2.2 原生 EDIT、RichEdit 与受限控件

[独立窗口](../desktop/crates/transport/tests/support/input_action_fixture.rs) 使用内存 RTF 和 PNG，不依赖剪贴板。父进程运行真实 WSS、接收器和原生输入，子进程独立记录按键、文字、选区、图片及撤销。测试期间需保持窗口前台，Win32 全局按键仍存在最后检查与实际分派间的竞态。

- 单行 EDIT 经旧清空路径读回空，撤销恢复原文。提交收到一次 Enter，文字保留。多行 EDIT 只新增一次换行。同窗从单行切到多行后确认，收到 `clear_target_changed`，两框原文保留，零退格。原通用测试另覆盖改文拒绝、重复确认不重放、自绘提交事件和非输入按钮。
- 密码和只读框两项预检均被拒，无票据、无全选、退格或 Enter。密码框子类在预检区间观察到 0 次 `WM_GETTEXT`。该计数仅证明这一条消息路径，不能证明 Provider 内部所有访问都为零。
- RichEdit 纯图在目标端 `WM_GETTEXT` 为一个空格，`GT_RAWTEXT` 有一个 U+FFFC。旧版两项预检允许。清空后原生选区已是 `[0,1]`，UIA Value 与选区文本分别长 6、5 个 UTF-16 单元，摘要无法匹配。仅收到一次全选，零退格，图片仍在。后续必须区分范围覆盖和不同接口的文本表示。
- 在夹具进程内用 `EM_SETSEL` 和可撤销的 `EM_REPLACESEL` 删除后，`EM_UNDO` 能恢复图片，也能恢复多行和加粗。这里只验证目标控件的原生能力，跨进程路径仍待验证。
- B06 说明无选区验证的清空可能只删一字。按已确认方案，仅在确认可编辑、缺少选区能力且用户明确确认时允许一次降级，返回 `requested` 并提示核对。能验证且已发现部分选区时禁止删除。

### 2.3 密码、IME 与探测时限

生产所用 `CUIAutomation8` 客户端按聚焦元素调用 `GetCurrentPropertyValueEx(IsPassword, true)` 和 `CheckNotSupported`。Edge、Electron、原生普通 EDIT、只读 EDIT、自绘框、RichEdit 均得到明确 false，密码框得到 true。原生普通 EDIT 和自绘框缺 TextEdit，旧路径仍可工作。普通 IME 未知不单独增加确认，明确组合中仍须阻止误操作。

一次独立对照用 .NET UIA 客户端按 HWND 取元素，对本次普通、密码 EDIT 均返回 `NotSupported`。客户端及定位方式均不同，不能把该结果外推到 SayIn 的焦点路径。UIA 自带的保留值已经在单测中与显式布尔值区分。**本次未取得由真实现代控件向 SayIn 返回 `NotSupported` 的样本**，也未观察真实 Provider 自发返回密码查询异常。

P3 应分开处理明确 true、false、未实现、查询异常。未实现本身不拦截，继续核对编辑范围及原生密码信号。明确密码、`ES_PASSWORD`、`EM_GETPASSWORDCHAR` 命中或查询异常均禁止读正文和操作，不退回光标路径。将 150ms 等待上限放在只读探测调用方，用有界任务和请求代次丢弃迟到结果。该上限不能终止已进入第三方 Provider 的调用，更不能成为重试写入的理由。

## 3. 测试入口与复跑

- P2 复用旧 `windows_field.rs` 的聚焦、密码查询、准入和等待逻辑。慢速与缺失能力使用回调或局部遮蔽。P3 已迁移[现代控件与探测测试](../desktop/crates/receiver/src/windows/tests.rs)，当前复跑命令见 [110](110-desktop-input-actions-p3.md)。
- [终端测试](../desktop/crates/receiver/src/windows_submit/terminal_test.rs) 使用独立命名窗口和两个仅运行 25 秒 `Start-Sleep` 的非交互进程。生产 [提交](../desktop/crates/receiver/src/windows_submit.rs) 仍调用原按键函数。
- [WSS 场景](../desktop/crates/transport/tests/support/input_action_cases.rs) 与 [原通用用例](../desktop/crates/transport/tests/network.rs) 共用一个子进程入口，原 `input_field_target.rs` 已扩展为 `input_action_fixture.rs`。没有引入额外的 COM Provider。
- [账本](../desktop/crates/receiver/src/ledger.rs) 与 [输入循环](../desktop/crates/receiver/src/worker.rs) 复用临时数据库和真实队列，panic 分支只在测试构建中存在。新增 Windows 特性仅在 dev-dependencies 中启用。

在 `desktop/` 的独立 PowerShell 窗口执行。为避开日常进程占用的可执行文件，沿用 P1 的独立构建目录。前台专项逐条运行，勿切窗或同时操作键盘。Electron 使用已解压的本机测试运行时，换机时替换路径。

```powershell
$env:CARGO_TARGET_DIR = Join-Path $PWD 'target/107-baseline-220737'
cargo test -p sayin-receiver --lib --locked p2_

$env:SAYIN_P2_ELECTRON = $null
cargo test -p sayin-receiver --lib --locked p2_modern_fields -- --ignored --nocapture
$env:SAYIN_P2_ELECTRON = (Resolve-Path '../docs/research/109-p2-20261212-2245/electron/electron.exe').Path
cargo test -p sayin-receiver --lib --locked p2_modern_fields -- --ignored --nocapture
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
git diff --check -- desktop/crates
```

## 4. 结果、异常与未覆盖项

| 检查 | P1 | P2 |
| --- | --- | --- |
| Rust 工作区全部目标 | 214 通过，0 失败，6 忽略 | 220 通过，0 失败，9 忽略，最终增量运行 32.67 秒。新增 6 项自动测试已计入 |
| 独立前台入口 | 旧入口见 108 | 新增 3 个默认忽略入口均单独执行。现代控件在两种运行时分别连续 3 轮通过，原生 WSS 夹具、Windows Terminal 和原通用测试均通过。子进程不重复计数 |
| 构建、Clippy、限定格式、双语资源 | 通过 | 通过。工作区含文字和图片回执、图片顺序、网络恢复、重连不重放等既有测试 |
| Yue 依赖检查 | 工作区缺记录 | 原命令仍在读取 `desktop/yue-source.json` 时失败。与 P1 相同，用 Git HEAD 原文件在独立进程执行原 `check()` 通过，7010 个来源文件匹配，未恢复文件或重录摘要 |

初期 DIB 样本未在 RichEdit 生成对象，改为 PNG 并先断言存在一个对象。原先预计图片可清除的断言失败后，增加了真实选区、按键、两种文本表示和撤销检查，保留实际失败作为升级前证据。浏览器夹具早期修正过窗口关闭参数和前台定位，一次 Edge 启动时同 PID 更换 HWND 也导致严格检查中止。现在等窗口和 UIA 焦点同时匹配后才绑定，预检前后仍检查同一窗口。

本机日志、命令和退出码在 Git 忽略的 `docs/research/109-p2-20261212-2245/` 中。主要文件为 `unit-final.log`、`edge-bound-1..3.log`、`electron-bound-1..3.log`、`native-final.log`、`generic-final.log`、`terminal-final.log`、`metadata-1.log`、`bound-tests.log`、`bound-deps-worktree.log` 和 `final-deps-git.log`。

P1 的旧前台 Edge、Notepad3、AstraGram、脚本控制台专项沿用 108 的证据。本轮未验证真实聊天附件发送、终端实际执行、IDE 与第三方终端、其他 Qt 客户端、手机预览或升级后延迟。P3 先替换焦点与只读 UIA 探测，P4 至 P7 再分别改变内容、动作、终端及协议账本的预期结果。
