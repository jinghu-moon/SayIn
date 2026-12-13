# SayIn 电脑输入操作 P4 聚焦内容快照与内嵌对象

2026-12-13 · Windows 11 x64 · Rust 1.99.1 · `windows` 0.62.2 · 基线为 `0f8b81d996478a8c7d4291802b50cc8d67f1bc06` 加 [P3 工作区](110-desktop-input-actions-p3.md)

**[107 方案](107-desktop-input-actions-refactor.md) 的 P4 已在 Windows 接收核心验证。** 清空和提交共用一次受保护的聚焦读取，可按需产生四态快照。旧 WSS 入口显式关闭预览，手机尚未接入。P5 再改清空、提交的执行策略。

## 实际行为对照

| 场景 | P3 及 P4 首次探测 | P4 验证结果 |
| --- | --- | --- |
| 普通输入框 | 对外预检只有应用名和票据或拒绝原因 | 接收核心按需返回卡片。单行、多行、空白、换行、组合字符通过，关闭预览时没有卡片 |
| 密码与受阻目标 | 密码框拒绝操作 | 密码卡只有 `kind=password`，原生密码框计数器的 WM_GETTEXT 及按键次数均为 0。只读或不可读返回 `unavailable`，动作结果独立判断 |
| RichEdit 纯 PNG | 原生 GT_RAWTEXT 有一个 U+FFFC。UIA Value 返回 6 个单元，Text 返回 5 个单元的对象说明 | Image 子范围覆盖说明，预览文字为空、对象数为 1。用户实际键入的同名文字完整保留 |
| Edge / Electron 同一张带说明的图片 | Edge 仅暴露 U+FFFC，Electron 仅暴露一个 Image 元素 | Edge 只有弱线索、确认数量 0，Electron 确认 1 项。两个样本均得到 `readable` 的无文字卡片 |
| 两张内嵌图、图文混排 | 同一对象可能同时有占位符和子元素 | 两种浏览器均确认 2 项。替换其中一个 DOM 图片节点后，编辑器身份及卡片相同，原动作内容校验失败 |
| 无说明的内嵌图、编辑框外的兄弟图片 | 两者均可能没有信号 | 两种浏览器在这两个样本中均为 `empty`。语义为未检测到文字或可识别的内嵌对象，外部附件仍未知 |
| 65,537 字 textarea | 两个浏览器的 Value 都仅返回 3,333 字。第一版仅依赖 Value 的检查错误地允许签发动作 | 同时核对得到的 Text 长度为 65,537。预览 300 字、标记截断，旧执行路径不签发动作。另一个 5,001 字样本只改最后一字，卡片相同、完整比对失败 |
| B10 非活动设备预检 | 非活动请求在鉴权前丢弃了活动手机的有效票据 | 先验授权和活动范围。拒绝第二台设备的预览请求后，第一台仍能用原凭据清空一次并撤销 |

## 数据流与边界

1. [worker.rs](../desktop/crates/receiver/src/worker.rs) 的 `inspect_target_action` 校验请求 ID、会话、活动设备和接收代次，在 P3 的单独 MTA 上探测。探测结束后复核权限和代次。过期会话、暂停或范围变化不能得到正文。探测预算为 150ms，覆盖 UIA 等待，无法强行终止挂起的第三方 COM 调用。拥堵、超时没有可执行票据，迟到结果直接丢弃。
2. [focus.rs](../desktop/crates/receiver/src/windows/focus.rs) 对清空、提交共用定位、密码保护、组合态判断、读取和读后焦点复核。预览与原文校验来自同一次检查。终端已识别窗口不提取正文，预览请求不触发旧控制台文件桥。尚未覆盖的内嵌终端分类留给 P6。
3. [uia.rs](../desktop/crates/receiver/src/windows/uia.rs) 只检查当前编辑范围。可写 Value 非空也会核对可用的 Text，防止静默截短。仍过滤由 Edge 用作空框正文的无障碍标签。读取上限为 65,536 个 UTF-16 单元，Text 请求多一个单元探测超限。Value 接口不能指定最大长度，只能在收到 BSTR 后限制保留量。删除后仍按 P3 的原提供者读回。
4. [snapshot.rs](../desktop/crates/receiver/src/windows/snapshot.rs) 分离原始内容与展示文本。使用已有锁定版本的 `unicode-segmentation` 1.13.3，按完整扩展字素簇取最多 300 个 Unicode 标量，保留空格和制表符，规范换行、移除视觉方向控制和对象占位符。完整 HMAC 绑定实际来源、未经显示处理的 UTF-16、存在差异的另一提供者内容、可验证的对象 ID 及范围。选区另比对原始文字。截断展示不会放宽执行检查。
5. 只从 DocumentRange 的 GetChildren 取最多 32 个子元素做检查。Image 必须能通过 RangeFromChild、端点包含、前缀与范围文本校验。按 RuntimeId 和非空范围去重，空范围允许不同 ID 并存。未关联的 U+FFFC 只置 `inline_object_hint`。检查超限、线索不确定或范围不可用时不能声称枚举完整。对象超出检查预算时，本阶段不签发依赖完整摘要的动作。不查找兄弟容器，不提取图片字节或子控件名称。UIA 节点原地更换像素且可观测属性完全不变时，无法识别替换。
6. [input_action.rs](../desktop/crates/receiver/src/input_action.rs) 的 `Inspection` 分开承载可选快照与动作结果。只有 `readable` 带文字、截断、确认数量、弱线索和检查完整性。其余三态只带类型。展示副本不进 SQLite 协调线程、票据、历史或产品日志，丢弃时清零 Rust 展示字符串。UIA 与系统分配的内存不在这项清零保证内。

## 验证方法

在仓库根目录使用 PowerShell，沿用隔离构建目录。修改前先运行工作区测试及已有五个前台专项。修改后增加 P4 原生预览入口，并扩展浏览器样本。所有前台夹具串行执行，使用临时测试数据。

```powershell
Set-Location desktop
$env:CARGO_TARGET_DIR = Join-Path $PWD 'target/107-baseline-220737'
cargo test --workspace --all-targets --locked
cargo test -p sayin-receiver --lib --locked -- --nocapture
$env:SAYIN_P2_ELECTRON = $null
cargo test -p sayin-receiver --lib --locked p3_modern_fields -- --ignored --nocapture
$env:SAYIN_P2_ELECTRON = (Resolve-Path '../docs/research/109-p2-20261212-2245/electron/electron.exe').Path
cargo test -p sayin-receiver --lib --locked p3_modern_fields -- --ignored --nocapture
$env:SAYIN_P2_ELECTRON = $null
cargo test -p sayin-transport --test network --locked input_action_cases::p4_preview_fixture -- --ignored --exact --nocapture
cargo test -p sayin-transport --test network --locked input_action_cases::p2_input_action_fixture -- --ignored --exact --nocapture
cargo test -p sayin-transport --test network --locked generic_input_actions_use_the_focused_field -- --ignored --exact --nocapture
cargo test --locked -p sayin-receiver --lib p2_terminal_pane_switch -- --ignored --nocapture
cargo test -p sayin-transport --test network --locked --no-run
cargo clippy --workspace --all-targets --locked -- -D warnings
cargo build --workspace --locked
cargo fmt -p sayin-desktop -p sayin-receiver -p sayin-pairing -p sayin-transport -- --check
Set-Location ..
python scripts/check_i18n.py
python scripts/check_desktop_dependencies.py
git diff --check -- desktop/crates desktop/Cargo.lock
```

## 验证结果

| 项目 | 结果 |
| --- | --- |
| Rust 全工作区 | 修改前 231 通过、0 失败、9 条件忽略，36.50 秒。最终 238 通过、0 失败、10 条件忽略，35.55 秒。新增一个需前台的独立预览入口 |
| 内容边界 | 0、1、299、300、301 个标量、65,536 单元及超限、中文、英文、换行、方向控制、Emoji、ZWJ、组合重音、无效 UTF-16、重复范围和超过 32 个子元素通过 |
| 接收核心 | 模拟阻塞时请求降级，未签发可执行凭据，不留历史。原队列测试本轮一次实测 131.16ms 退出。已有慢探测与普通文字并行、图片持久化、重连与不重放测试均通过 |
| Windows 原生 | [预览夹具](../desktop/crates/transport/tests/support/input_action_cases.rs) 10 个场景分别执行两种动作、开启和关闭预览。受保护框、只读、自绘、RichEdit、同名普通文字、长组合字符、过期会话、暂停和空历史通过。P2 原生与通用 WSS 入口也通过 |
| 浏览器 | [合成页](../desktop/crates/receiver/src/windows/sample.html) 从每端 8 个场景增加到 14 个。Edge、Electron 最终各 14 个通过，逐案核对清空和提交的预览一致性 |
| 旧 WSS | Edge 8/8、Notepad3 5/5，独立页面和临时文档核对目标实际内容。Windows Terminal 两窗格仍能复现旧 B09，出口拦截，无真实 Enter |
| 工程检查 | 工作区构建、Clippy 严格模式、限定格式、双语资源、依赖图和差异检查通过。用户恢复的 `desktop/yue-source.json` 与 Git HEAD 的 blob 同为 `a964ae2ad83a53cf37ed80f189d48dff2e5428fb`，直接运行原命令通过，三项本地补丁生效、7,010 个来源文件的记录匹配。未重录摘要，未改动原有 README 删除状态 |

**耗时观察。** 同一台机器在合成页和 UIA 焦点准备好后，普通、重建、富文本和可编辑 Document 各测清空及提交。基线 Edge 3–6ms、Electron 4–8ms，最后一轮开启预览后 Edge 4–15ms、Electron 6–11ms。新增 65,537 字场景分别为 47ms 和 9ms。以上为单轮本地观测，不能推断冷启动或双端时延。

**测试过程。** 首次长文检查发现 Value 静默截短，修正后保持超限拒绝断言。一次原生夹具丢失前台时主动停止，串行复跑通过。一次 Edge 未等到混排框焦点，测试页已串行加载步骤并允许恢复页内焦点，不重复替换图片。一次 Electron 样本多出一个输入字符，原断言检测到内容不同。已改为失败时不输出实际卡片和预览文本，保留相等性检查。后续 Edge 与 Electron 以及原生预览均已重新通过。

旧 WSS 使用 `--no-run` 生成的 network 测试程序，按 [P3 的前台驱动方式](110-desktop-input-actions-p3.md) 逐项执行 `clear_target_uses_the_focused_edge_edit` 和 `clear_target_uses_the_focused_notepad3_document`，使用独立目录与指定窗口校验。未对真实聊天或用户终端发送按键，未运行 AstraGram、旧 PSReadLine 集成、Android 或真实手机 LAN。既有真机证据见 [108](108-desktop-input-actions-baseline.md)。

本机原始日志在 Git 忽略目录 `docs/research/111-p4-20261213-0002/`。主要记录为 `before-tests`、`*-before`、`receiver-final`、`native-final`、`generic-final`、`terminal-final`、两组 `*-wss-final`、`edge-verified`、`electron-verified`、`preview-verified`、`restored-yue` 和 `verified-*` 的 log 与 JSON。

## 下一阶段

P5 仍需处理旧清空的 `CLEAR_ALREADY_EMPTY`、RichEdit 图片选区与 Value 表示差异、自绘框全选降级、AstraGram 非空白正文限制等。P6 处理终端输入面，P7 切换到 `input.actions.v1` 和 60 秒有效期，P8 接入手机弹窗。现阶段旧协议仍为 15 秒，预检帧不包含正文。
