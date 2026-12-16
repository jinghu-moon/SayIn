# SayIn 电脑输入框操作架构重构方案

**审计结论：建议整体重构「清空电脑输入框」和「提交电脑输入」，重新定义 Windows 输入能力模型、动作协议、执行流程及 Android 确认弹窗。**

本次已完成以下只读审计：

- 完整阅读 105 交接文档 (docs/105-desktop-input-actions-handoff.md)，回查 96 清空设计与实测 (docs/96-android-clear-target-input-design.md)、104 输入框操作设计与实测 (docs/104-android-desktop-input-actions-design.md)。
- 核对 Windows 接收核心、传输层、账本、Android Repository、工具栏、确认弹窗及相关测试。
- 定向查阅 OpenWhispr、terminator、uiautomation-rs、espanso、NVDA 五个本地参考库。
- 阅读你新提供的 sayin_remote_input_sheet_spec.html (refer/windows-input/sayin_remote_input_sheet_spec.html)，包括八个设计画板、联调模拟器、Rust/Kotlin 契约及交互说明。
- Context7 本次连接失败，相关 Windows API 行为已通过 Microsoft Learn 官方文档和本地源码交叉核对。

**2026-12-12 执行基线**　已确认采用 `input.actions.v1`、现有 `windows` crate 和 SayIn 主题的四模块弹窗。下文第 2 节描述升级前实现，第 4 至 12 节规定目标行为。P0、P1 先记录旧版证据，P2 再复现缺陷和验证能力边界。

**2026-12-13 实施索引**　下文保留方案决策与旧版对照。代码、命令、实测结果和未覆盖范围按以下记录核对。

- [P0、P1 升级前基线](108-desktop-input-actions-baseline.md) · [P2 缺陷复现](109-desktop-input-actions-p2.md)
- [P3 焦点和 UIA](110-desktop-input-actions-p3.md) · [P4 快照和内嵌对象](111-desktop-input-actions-p4.md) · [P5 清空和提交](112-desktop-input-actions-p5.md) · [P6 终端](113-desktop-input-actions-p6.md)
- [P7 协议与账本](114-desktop-input-actions-p7.md) · [P8 手机弹窗](115-desktop-input-actions-p8.md) · [P9 双端回归](116-desktop-input-actions-p9.md) · [P10 交付](117-desktop-input-actions-p10.md)
- [终端当前行清除与 Codex 验证](118-terminal-line-clear.md)
- [Edge 中文上屏后的提交与清空共用核对规则](119-input-ime-review.md)
- [清空和提交弹窗的图标来源及真机验证](120-input-action-icons.md)

------

# 一、总体架构决策

建议将现有实现收敛为以下模型。

| 设计项     | 当前实现                            | 建议新实现                                          |
| ---------- | ----------------------------------- | --------------------------------------------------- |
| 焦点探测   | Win32 HWND、光标、可写 Value        | UIA 焦点优先，Win32 补充，多种输入证据联合判断      |
| 内容读取   | 主要依赖 ValuePattern               | TextPattern、ValuePattern、标准 Win32 EDIT 分层读取 |
| 内容预览   | 仅返回应用名                        | 按需返回最多 300 字的聚焦内容快照                   |
| 图片识别   | 没有                                | 内嵌对象线索、数量估计、外部附件未知                |
| 清空       | 应用特判、Ctrl+A、Backspace、强读回 | 标准控件定向清空、可验证选区删除、结果分级          |
| 提交       | AstraGram 专用按钮、其他 Enter      | 通用单次 Enter，明确实际动作语义                    |
| 终端       | 两种窗口类、手动脚本                | 独立终端能力分类，无脚本的有限按键操作              |
| 双端协议   | 两套 prepare/commit/query/result    | 一套 `input.actions.v1` 协议                        |
| 票据       | 请求 UUID、随机票据、15 秒倒计时    | 单个服务端动作 ID，60 秒有效，手机不显示倒计时     |
| 回执       | 独立轮询及大量专用状态              | 统一持久回执、主动推送、断线查询                    |
| Android UI | 清空和提交共用旧清空弹窗            | 采用你提供的四模块确认弹窗                          |
| 确认偏好   | 每次确认                            | 分动作“不再询问”，长按重新打开                      |
| 执行安全   | 部分路径校验充分，部分路径较弱      | 统一目标验证、单次执行、禁止自动重放                |

新架构最重要的设计原则有四条。

1. **能读取内容、能识别输入框、能执行操作、能验证操作结果，是四种独立能力。**
2. **预览为空不能阻止清空或提交。**
3. **用户确认过的目标不能在执行阶段悄悄换成另一个目标。**
4. **应用是否真正发送消息、是否删除附件，不能通过 Windows 接收了按键来推断。**

------

# 二、现有实现深度诊断

## 2.1 焦点输入框模型存在根本性缺陷

核心文件为 windows_field.rs (desktop/crates/receiver/src/windows_field.rs)。

当前 `Field::focused()` 的准入逻辑可以简化理解为：

```
存在可写 ValuePattern
         或
存在属于焦点 HWND 的 Win32 光标
         ↓
认为这是输入框
```

随后才尝试获取 `TextPattern` 和 `TextEditPattern`。

这会造成三个问题。

### 问题 A：TextPattern 无法独立证明输入能力

目前代码即使面对一个具有以下能力的控件：

- 拥有 UIA 键盘焦点；
- 属于可编辑 Document；
- 提供完整 TextPattern；
- 可以读取正文；
- 可以获取和设置选区；

只要它没有可写 ValuePattern，且没有系统 Win32 光标，就可能直接返回 `NO_INPUT`。

以下控件容易受到影响：

- Chromium `contenteditable`；
- Electron 富文本输入区；
- Monaco 等代码编辑器；
- Qt 自绘编辑器；
- RichEdit 的部分实现；
- WinUI 自定义编辑控件。

**这是目前现代应用兼容性不足的主要根因之一。**

### 问题 B：UIA 探测失败被统一降级为缺失

`automation_focus()` 使用大量 `.ok()?`。

因此以下完全不同的情况可能都变成 `None`：

- 应用确实没有 UIA Provider；
- UIA 被拒绝访问；
- UIA 超时；
- 焦点已经变化；
- RuntimeId 获取失败；
- 密码属性查询失败；
- UIA 元素归属不一致。

后续只要存在 Win32 光标，仍可能进入通用执行路径。

尤其在新增正文回传能力后，必须严格区分这些原因。密码属性查询失败，不能被解释成普通输入框。

### 问题 C：Win32 焦点校验过于依赖同进程 HWND

windows_input.rs:328 (desktop/crates/receiver/src/windows_input.rs#L328) 的 `focused_control()` 强制要求焦点 HWND 所属进程与前台窗口进程一致。

这对经典 Win32 软件很有效，但对包含多进程托管控件、XAML Island、浏览器渲染宿主的应用存在局限。

建议保留前台进程、创建时间、桌面、完整性等级等保护，同时允许**经过 UIA 宿主关系验证的跨进程控件**。

不能简单删除进程检查，也不能继续把同进程当作所有现代控件的必要条件。

------

## 2.2 清空逻辑混合了四种不同的职责

相关文件：

- windows_clear.rs (desktop/crates/receiver/src/windows_clear.rs)
- windows_clear_edit.rs (desktop/crates/receiver/src/windows_clear_edit.rs)
- windows_clear_scintilla.rs (desktop/crates/receiver/src/windows_clear_scintilla.rs)
- Enable-SayInClearTarget.ps1 (scripts/Enable-SayInClearTarget.ps1)

当前实现同时处理：

1. 判断目标类型；
2. 获取内容；
3. 决定清空方式；
4. 验证执行结果。

导致每增加一种控件，都容易重新实现一整套逻辑。

### 当前通用清空路径

```
定位输入框
    ↓
读取 ValuePattern
    ↓
空字符串 → already_empty
    ↓
记录原文摘要
    ↓
用户确认
    ↓
重新定位、重新读取、比对摘要
    ↓
Ctrl+A
    ↓
等待选区验证
    ↓
200ms 后尝试 DocumentRange.Select()
    ↓
最多等待约 700ms
    ↓
Backspace
    ↓
最多等待约 600ms 读回
```

主要问题如下。

| 问题                                              | 实际影响                                |
| ------------------------------------------------- | --------------------------------------- |
| `value.is_empty()` 提前返回                       | 纯图片、外挂附件无法继续操作            |
| 必须同时有 TextPattern 和 ValuePattern 才验证选区 | TextPattern-only 编辑器能力没有利用起来 |
| 无可验证选区时仍发 Backspace                      | Ctrl+A 被拦截后可能只删除一个字符       |
| 优先全局快捷键，再尝试控件自身选区                | 放大跨应用快捷键差异及焦点竞态          |
| 频繁轮询同一控件                                  | 慢 Provider 会放大延迟                  |
| 把读回能力与动作支持绑定                          | 可执行但不支持读取的控件难以合理降级    |

### 不建议直接全面改用 `SetValue("")`

这个方案看起来非常简单，但项目已经有明确的反例。

clear_target_fixture.rs:483 (desktop/crates/receiver/examples/clear_target_fixture.rs#L483) 和 96 实测记录 (docs/96-android-clear-target-input-design.md) 已经证明：

- 经典 EDIT 使用 `SetValue("")` 后可能丢失原有撤销记录；
- 客户端 150ms 等待超时；
- UIA 事务超时设置为 250ms；
- 目标随后仍然应用了原写入。

因此，`SetValue` 可以作为经过验证的特定纯文本控件能力，但不适合作为所有输入框的默认清空方式。

------

## 2.3 Scintilla 专用实现有真实价值，也有明显成本

windows_clear_scintilla.rs:116 (desktop/crates/receiver/src/windows_clear_scintilla.rs#L116) 当前通过 `SCI_GETCHARAT` 逐字节读取内容并计算摘要。

对于 64 KiB 文档，单次完整摘要最多需要约 **65,536 次跨进程消息调用**，执行阶段还要重新读取。

这是有明确复杂度依据的性能问题。

另一方面，原实现具备以下通用方案未必能提供的能力：

- 绑定具体文档；
- 验证只读状态；
- 验证撤销支持；
- 定向删除指定范围；
- 真实 Notepad3 清空及撤销已经验证。

**建议删除当前逐字节读取实现。**

重构后先验证 Notepad3 是否能够通过统一 UIA/Win32 策略满足现有验收。如果不能，再决定是否保留一个小型、独立的 Scintilla 控件实现。

该实现只能负责确实无法由标准 API 提供的文档能力，不再拥有独立协议、独立票据或者独立状态机。

如果最终决定完全移除 Scintilla 专用支持，应明确记录 Notepad3 的实际功能变化。我不建议在未测试替代路径前，直接假定删除后仍然兼容。

------

## 2.4 AstraGram 专属提交路径建议彻底移除

windows_submit.rs:164–350 (desktop/crates/receiver/src/windows_submit.rs#L164) 包含大量针对 AstraGram 的实现。

包括：

- `AstraGram.exe` 判断；
- `HistoryView::ChatWidget.chatBar.compose`；
- `messageInput`；
- `Ui::InputField::Inner`；
- `sendButton`；
- `Ui::SendButton`；
- 父子控件层级；
- 按钮唯一性；
- 编辑器和按钮 RuntimeId；
- 非空白文本验证。

问题在于，控制层已经开始依赖一个具体应用的内部 UI 结构。

应用改版、控件重新组织、输入框变成图片预览、发送按钮语义变化，都可能令这套逻辑失效。

同时，当前 `PreparedButton::content()` 明确拒绝全部为空白的文本，这是 AstraGram 纯图片提交失败的直接原因。

### 建议

删除 AstraGram 产品专用分支，统一使用明确的单次 Enter。

需要同步接受一个真实的功能变化：

> 原先 AstraGram 即使配置为 Ctrl+Enter 发送，也可能通过原生按钮完成发送。改成通用 Enter 后，应用可能只插入换行。

因此这项变化必须纳入升级前后的实际对比测试。

我也不建议新增“搜索附近名称为发送、Send、Submit 的按钮并自动点击”的泛化方案。相邻按钮可能代表发送、停止生成、语音录制、上传、支付或其他操作，很难从通用 UIA 信息中证明其业务意义。

------

## 2.5 当前终端提交仅绑定顶层窗口，风险较高

windows_submit.rs:63 (desktop/crates/receiver/src/windows_submit.rs#L63) 当前通过两个窗口类判定终端：

```
ConsoleWindowClass
CASCADIA_HOSTING_WINDOW_CLASS
```

随后进入 `Strategy::Terminal`。

这条路径没有绑定：

- 当前终端标签页；
- 当前活动窗格；
- 实际终端输入控件；
- 当前运行的 Shell；
- 命令编辑状态；
- 当前命令内容；
- 是否正在运行其他交互程序。

甚至 Windows Terminal 自己的搜索框、设置界面等，也可能因为顶层窗口类匹配而走终端分支。

因此，现有终端提交的兼容性与安全性都需要重新设计。

------

## 2.6 票据和账本需要拆分职责

审计范围包括：

- worker.rs (desktop/crates/receiver/src/worker.rs)
- ledger.rs (desktop/crates/receiver/src/ledger.rs)
- protocol.rs (desktop/crates/receiver/src/protocol.rs)
- protocol_v3.rs (desktop/crates/receiver/src/protocol_v3.rs)
- server/clear_target.rs (desktop/crates/transport/src/server/clear_target.rs)

### 应当删除的复杂度

- 双动作各自的帧名称；
- `supports_clear_target()` 同时声明清空和提交；
- `clear_scope()` 实际同时管理清空和提交；
- 同一个动作使用请求 UUID 和随机票据两种身份；
- Android 维护票据、超时、轮询和多种重复阶段；
- 服务端固定返回 `ttl_ms = 15000`；
- 多套大小写不同、清空提交混用的错误码；
- 使用 `method` 字符串反推动作归属及核对策略。

### 必须保留的正确性保障

| 机制                       | 保留原因                 |
| -------------------------- | ------------------------ |
| 配对认证、活动设备检查     | 防止未授权设备执行操作   |
| 接收暂停代次               | 避免暂停后旧请求继续执行 |
| 目标身份绑定               | 避免用户确认 A 后操作 B  |
| 执行前持久化               | 防止崩溃恢复后重复操作   |
| 请求去重                   | 防止重复 Enter、重复删除 |
| 文字、图片和动作共享执行位 | 防止输入顺序混乱         |
| 断线后只查询               | 防止重新连接导致重复提交 |
| 未知结果处理               | 保护无法确定结果的操作   |

这些机制解决的是实际存在的跨设备执行问题，不能全部删除。

尤其提交动作可能真的发送消息或执行命令，持久去重仍然有必要。

------

## 2.7 审计发现的额外缺陷

以下问题是本次对照实际代码发现的，部分没有在交接文档中明确记录。

### ① 清空未知结果可能永久阻止配对替换

ledger.rs:1928 (desktop/crates/receiver/src/ledger.rs#L1928) 对未知清空结果设置空 `uncertain_scope`，使接收继续开放。

但 ledger.rs:969 (desktop/crates/receiver/src/ledger.rs#L969) 替换配对时检查所有 `uncertain`。

与此同时，本地核对只查找 `uncertain_scope IS NOT NULL` 的条目。

这意味着存在一种可能的状态：

```
清空结果未知
    ↓
允许继续接收
    ↓
无法进入本地核对
    ↓
替换配对一直被阻止
```

需要在重构前补充复现测试，并在新模型中彻底修正。

### ② 普通查询可能错误解释输入动作

server.rs:1163 (desktop/crates/transport/src/server.rs#L1163) 中，无法识别的执行方法会回落到 `Unicode`。

当前清空、提交的 `method` 没有对应的标准 v3 执行方法。

这可能导致同一动作通过专用查询和普通查询得到不一致的解释；部分无核对范围的未知清空结果还与 v3 状态验证约束冲突。

### ③ 非活动设备的预检可能影响已有票据

worker.rs:623 (desktop/crates/receiver/src/worker.rs#L623) 先清空全局 `target_ticket`，随后才通过 `clear_scope()` 验证活动设备。

应调整为完整授权成功后，再替换当前会话自己的待确认动作。

### ④ 预检缺少真正的整体等待上限

worker.rs:631 (desktop/crates/receiver/src/worker.rs#L631) 为每次预检创建新线程，随后直接等待结果。

UIA 连接和事务设置为 250ms，并不能保证整轮多次 COM 调用在 250ms 内完成。

同时，server.rs:1095 (desktop/crates/transport/src/server.rs#L1095) 在控制连接的事件处理循环内等待本次分发结束，慢速预检可能阻塞该连接上的其他控制消息。

### ⑤ 输入动作执行缺少普通输入已有的 panic 隔离

`Work::TargetAction` 直接调用动作实现；普通 `adapter.execute()` 则通过 `catch_unwind` 处理异常。

专用动作路径一旦 panic，可能影响共享输入线程及后续文字、图片发送。

应统一执行保护和异常收敛。

### ⑥ v3 通信内部仍带有 v2 解码转换

当前实际通信路径为：

```
/sayin/v3
/sayin/v3/images
```

但 server.rs:1281 (desktop/crates/transport/src/server.rs#L1281) 在处理普通 `submit` 时，将 JSON 版本临时改为 2 再交给旧解码器。

建议在本轮协议整理中删除这个内部转换，直接使用严格的 v3 解码模型。已有文字、图片的业务语义保持不变。

------

# 三、五个开源项目的参考结论

## 3.1 OpenWhispr

重点查阅：

- windows-text-monitor.c (refer/windows-input/openwhispr-main/resources/windows-text-monitor.c)
- windows-fast-paste.c (refer/windows-input/openwhispr-main/resources/windows-fast-paste.c)
- clipboard.js (refer/windows-input/openwhispr-main/src/helpers/clipboard.js)

### 值得直接借鉴的思路

其 Windows 文本探测首先尝试 ValuePattern，缺少该模式时尝试 TextPattern。

特别值得借鉴的是 `text_pattern_is_writable()`：

```
TextPattern
    ↓
DocumentRange
    ↓
GetAttributeValue(UIA_IsReadOnlyAttributeId)
    ↓
明确为可写
```

这使只有 TextPattern 的编辑器也有机会被识别。

还会结合：

- Edit / Document 控件类型；
- Enabled；
- KeyboardFocusable；
- Password；
- 当前选区。

其中“有选区就拒绝”的规则服务于其粘贴业务，不应直接移植到 SayIn 清空动作。

### 终端识别

本地 `windows-fast-paste.c` 实际包含 10 个窗口类和 4 个可执行文件名。

| 窗口类/进程                     | 典型场景         |
| ------------------------------- | ---------------- |
| `ConsoleWindowClass`            | 传统控制台       |
| `CASCADIA_HOSTING_WINDOW_CLASS` | Windows Terminal |
| `mintty`                        | Git Bash / MSYS2 |
| `VirtualConsoleClass`           | ConEmu 类        |
| `PuTTY`                         | PuTTY            |
| `Alacritty`                     | Alacritty        |
| `org.wezfurlong.wezterm`        | WezTerm          |
| `Hyper`                         | Hyper            |
| `TMobaXterm`                    | MobaXterm        |
| `kitty`                         | 对应终端窗口类   |
| `termius.exe`                   | Termius          |
| `tabby.exe`                     | Tabby            |
| `wave.exe`                      | Wave             |
| `rio.exe`                       | Rio              |

它主要通过普通应用 `Ctrl+V`、终端 `Ctrl+Shift+V` 分流来改善粘贴。

**这些识别信息适合用于判断终端宿主，不足以确定当前 Shell 的编辑模式和快捷键语义。**

OpenWhispr 还会恢复前台窗口、释放用户修饰键、在部分失败场景切换 PowerShell 粘贴。SayIn 应继续遵守自己的不抢焦点、不释放用户按键、不重复写入原则，避免照搬这些处理。

------

## 3.2 mediar-ai/terminator

重点查阅：

- element.rs (refer/windows-input/terminator-main/crates/terminator/src/element.rs)
- Windows engine.rs (refer/windows-input/terminator-main/crates/terminator/src/platforms/windows/engine.rs)
- Windows element.rs (refer/windows-input/terminator-main/crates/terminator/src/platforms/windows/element.rs)

值得借鉴的是职责划分：

```
获取焦点元素
    ↓
封装平台元素
    ↓
查询元素能力
    ↓
调用对应操作
```

它将 `get_focused_element()`、`get_value()`、`get_text()`、`set_value()` 等操作进行分离。

SayIn 可以借鉴这个设计，将 Windows 原生元素封装在单独模块中。

不过 terminator 的递归 `get_text(max_depth)` 会收集后代元素内容。对于 SayIn 的远程输入框预览，这可能读取到聊天历史、网页正文或其他无关内容。

**不建议引入整个 terminator，也不采用递归提取整个控件树正文的方式。**

------

## 3.3 uiautomation-rs

重点查阅：

- core.rs (refer/windows-input/uiautomation-rs-main/crates/uiautomation/src/core.rs)
- patterns.rs (refer/windows-input/uiautomation-rs-main/crates/uiautomation/src/patterns.rs)
- Cargo.toml (refer/windows-input/uiautomation-rs-main/crates/uiautomation/Cargo.toml)

该库已经封装：

- `UIValuePattern`
- `UITextPattern`
- `UITextEditPattern`
- `UITextRange`
- `get_document_range()`
- `get_selection()`
- `compare_endpoints()`
- `get_children()`
- `get_active_composition()`
- `get_runtime_id()`
- `get_focused_element_build_cache()`

封装方式成熟，能够减少裸 COM 调用。

### 是否建议直接引入？

**本轮暂不建议直接引入，优先保留项目现有 `windows` 依赖，集中封装必要的 UIA 能力。**

原因来自实际依赖核对：

| 项目                 | 当前依赖                                  |
| -------------------- | ----------------------------------------- |
| SayIn receiver       | `windows 0.62.2`                          |
| 本地 uiautomation-rs | `uiautomation 0.26.0`                     |
| 该参考库工作区       | `windows 0.101.0`、`windows-core 0.101.0` |

直接引入本地版本将增加另一组 Windows 类型和依赖。

此外，该库默认初始化路径使用 `CUIAutomation`，SayIn 当前使用 `CUIAutomation8 + IUIAutomation2` 配置事务超时。参考库 `core.rs` 中的 COM 初始化路径也没有看到与现有 `Apartment` 完全等价的配对释放设计。

建议借鉴它的类型封装，保留 SayIn 自己的：

- MTA 生命周期；
- Provider 超时；
- 保护属性判定；
- 有界读取；
- 短期元素身份；
- 执行授权检查。

如果后续有与项目当前 Windows 依赖一致的版本，可以通过独立小型验证重新评估。

------

## 3.4 espanso

重点查阅：

- espanso-inject/win32/native.cpp (refer/windows-input/espanso-dev/espanso-inject/src/win32/native.cpp)
- espanso-inject/win32/mod.rs (refer/windows-input/espanso-dev/espanso-inject/src/win32/mod.rs)
- espanso-detect/win32/mod.rs (refer/windows-input/espanso-dev/espanso-detect/src/win32/mod.rs)
- vscode_win.rs (refer/windows-input/espanso-dev/espanso/src/patch/patches/win/vscode_win.rs)

值得借鉴：

- 按键按下和释放成对组织；
- 快捷键按顺序按下、逆序释放；
- 批量注入和带间隔注入分离；
- 对特定环境提供有依据的时序调整；
- 区分软件生成事件与物理键盘事件。

本地 VS Code 补丁使用 Clipboard 后端和 10ms `key_delay`。

但本次定向审计没有发现能够可靠识别 PowerShell 当前整条命令并通用清空的专用实现。

espanso 可以退格删除已知的文本扩展触发字符，因为它掌握刚刚输入了什么。SayIn 面对的是任意已有内容，无法通过简单计算字符串长度保证退格次数正确。

因此不采用：

- 根据 UTF-16 长度连续发送 N 次 Backspace；
- 通过键盘监听重建用户输入历史；
- 针对所有应用无差别增加固定延迟。

------

## 3.5 NVDA

重点查阅：

- UIAHandler/**init**.py (refer/windows-input/nvda-master/source/UIAHandler/__init__.py)
- NVDAObjects/UIA/**init**.py (refer/windows-input/nvda-master/source/NVDAObjects/UIA/__init__.py)
- chromium.py (refer/windows-input/nvda-master/source/NVDAObjects/UIA/chromium.py)
- winConsoleUIA.py (refer/windows-input/nvda-master/source/NVDAObjects/UIA/winConsoleUIA.py)
- window/edit.py (refer/windows-input/nvda-master/source/NVDAObjects/window/edit.py)

对 SayIn 最有价值的结论包括：

1. 经典 EDIT、RichEdit 在一些场景中仍然适合使用原生 Win32 编辑控件接口。
2. Chromium 的 UIA 行为存在版本差异、空范围异常和不同无障碍后端差异。
3. 某些 RichEdit 受保护控件可能没有正确隐藏密码字符，必须在读取之前识别保护状态。
4. Edge、Word 部分内嵌对象需要通过 `GetChildren()` 检测。
5. Windows Terminal 的 UIA Provider 可能位于 XAML 子窗口中。
6. `TermControl` 和 `WPFTermControl` 可以辅助识别 Windows Terminal 及嵌入式终端。
7. Windows Terminal 的文档范围可能覆盖整个终端缓冲区。

第七点尤其重要。winConsoleUIA.py:454 (refer/windows-input/nvda-master/source/NVDAObjects/UIA/winConsoleUIA.py#L454) 对此有明确说明。

**绝对不能把终端的 `DocumentRange.GetText()` 当成当前正在编辑的命令。**

------

# 四、建议的新 Windows 原生架构

## 4.1 总体调用关系

```
This Mermaid diagram exceeds the terminal renderer's size limits.
flowchart TD
    A[Android 清空 / 提交工具] --> B[统一输入动作协议]
    B --> C[接收协调线程]
    C --> D{认证、活动设备、接收状态}

    D -->|允许| E[Windows 焦点探测]
    D -->|拒绝| X[返回原因]

    E --> F[UIA 聚焦元素]
    E --> G[Win32 前台与焦点]
    E --> H[终端宿主与控件识别]

    F --> I[统一目标能力]
    G --> I
    H --> I

    I --> J[受保护状态检查]
    J --> K[按需生成内容快照]
    K --> L[Android 确认弹窗]

    L --> M[确认执行]
    M --> N[目标与接收范围复核]
    N --> O[账本持久化 executing]
    O --> P[共享串行输入线程]

    P --> Q[定向清空]
    P --> R[验证选区后删除或经明确确认的按键降级]
    P --> S[单次 Enter 或明确终端按键]

    Q --> T[持久化结果]
    R --> T
    S --> T

    T --> U[主动推送回执]
```

该设计将所有应用统一映射为目标能力，策略只依赖目标已被证明具备的能力。

------

## 4.2 新模块划分

建议将 Windows 输入框相关实现集中到以下目录。

```
desktop/crates/receiver/src/
├── input_action.rs
├── windows_input.rs
├── windows/
│   ├── mod.rs
│   ├── focus.rs
│   ├── uia.rs
│   ├── snapshot.rs
│   ├── actions.rs
│   ├── terminal.rs
│   └── keyboard.rs
├── worker.rs
├── ledger.rs
├── protocol.rs
└── protocol_v3.rs
```

| 模块               | 单一职责                                       |
| ------------------ | ---------------------------------------------- |
| `input_action.rs`  | 动作、快照、策略、拒绝原因、执行结果的领域类型 |
| `windows_input.rs` | 现有普通文字、图片输入及共享前台保护           |
| `focus.rs`         | 窗口身份、焦点元素、控件归属和输入能力         |
| `uia.rs`           | COM 生命周期、UIA Provider、Pattern、范围封装  |
| `snapshot.rs`      | 有界内容读取、内嵌对象分析、截断、内容摘要     |
| `actions.rs`       | 清空与提交策略选择、执行及结果判断             |
| `terminal.rs`      | 终端宿主和终端输入表面的分类                   |
| `keyboard.rs`      | 按键序列、部分注入处理、释放本次按下的键       |

无需建立大型插件框架，也无需为微信、QQ、Telegram、Edge 等分别创建独立实现。

------

## 4.3 重新定义目标能力

建议采用以下概念模型。

```
enum InputSurface {
    NativeEdit,
    EditableText,
    RichText,
    Terminal,
    Unknown,
}

enum Protection {
    Normal,
    Password,
    ReadOnly,
    Unknown,
}

enum Composition {
    Inactive,
    Active,
    Unknown,
}

struct InputCapabilities {
    surface: InputSurface,
    protection: Protection,
    composition: Composition,

    value_pattern: bool,
    text_pattern: bool,
    selection_supported: bool,
    native_edit: bool,
}
```

这属于设计示意，实际实现可以直接根据持有的 Pattern 推导能力，避免存储重复布尔值。

核心变化是将下面几件事彻底分开：

| 能力   | 判断内容                       |
| ------ | ------------------------------ |
| 可定位 | 是否能绑定当前具体输入目标     |
| 可编辑 | 是否有明确可编辑证据           |
| 可预览 | 是否允许读取并安全回传         |
| 可清空 | 是否具备可靠的完整范围删除方式 |
| 可提交 | 是否允许向目标发送一次明确按键 |
| 可核验 | 是否能证明原范围发生了预期变化 |

同一个控件可以同时具备“允许提交、无法预览、不支持安全清空”这三种属性。

这在终端和自绘软件中非常常见。

------

# 五、聚焦输入框探测与内容回传

## 5.1 焦点探测流程

建议按以下顺序执行。

### 第一步：捕获前台身份

保留现有 Windows 保护：

- `GetForegroundWindow`
- PID 和进程创建时间
- 当前 Windows 会话
- 活动输入桌面
- 完整性等级
- 用户修饰键状态
- 排除 SayIn 自身窗口
- 暂停代次和活动设备

### 第二步：获取 UIA 焦点元素

优先使用：

```
IUIAutomation::GetFocusedElementBuildCache
```

一次请求必要属性，减少跨进程往返。

建议缓存：

- ControlType；
- ProcessId；
- HasKeyboardFocus；
- IsEnabled；
- IsKeyboardFocusable；
- IsOffscreen；
- IsPassword；
- NativeWindowHandle；
- ClassName；
- FrameworkId；
- 所需 Pattern 可用性。

**第一轮缓存禁止包含 Value 正文。**

对于没有原生 HWND 的元素，通过有限深度的父级关系验证其宿主。

遇到明确的焦点代理控件，可以解析到唯一对应的可编辑祖先，但需要证明该祖先只代表当前编辑区。禁止直接提升到网页 Document 根节点。

### 第三步：优先识别受保护控件和终端

先识别：

- 密码框；
- 只读框；
- 受保护字段；
- 终端视图；
- 非输入控件；
- 无法确认归属的元素。

完成这些检查后才能读取内容。

### 第四步：确定输入能力

满足下列任意一种可信条件，可以进入普通输入框能力评估：

- UIA Edit 和明确可写的 ValuePattern；
- UIA Edit 或受限的可编辑 Document，具有 TextPattern，范围只读属性明确为假；
- 可验证的原生 Win32 EDIT / RichEdit；
- 已确认是输入控件的自绘编辑器。

Win32 光标保留为辅助证据。

单独看到鼠标光标、闪烁光标或窗口名称，不能直接授权跨设备读取。

------

## 5.2 文本读取策略

建议根据控件特征选择读取顺序。

| 控件                     | 第一选择                               | 第二选择             |
| ------------------------ | -------------------------------------- | -------------------- |
| 标准单行 EDIT            | ValuePattern                           | 受限 Win32 文本读取  |
| 标准多行 EDIT            | TextPattern                            | ValuePattern / Win32 |
| RichEdit                 | TextPattern                            | ValuePattern         |
| Chromium 普通 input      | ValuePattern                           | TextPattern          |
| Chromium contenteditable | TextPattern                            | ValuePattern         |
| Electron 富文本          | TextPattern                            | ValuePattern         |
| Qt 编辑器                | 实际可用的 TextPattern 或 ValuePattern | 原生编辑控件能力     |
| 自绘控件                 | 已验证的 UIA Pattern                   | Unavailable          |
| 终端                     | 跳过通用正文读取                       | Unavailable          |

重点是读取**当前实际编辑范围**。

禁止使用这些方式获取正文：

- 自动 Ctrl+A、Ctrl+C；
- 偷换系统剪贴板；
- 读取整个窗口的所有 UIA 文本；
- 把窗口标题当作输入框内容；
- OCR 整个屏幕；
- 读取终端滚动历史；
- 将附近聊天消息递归拼接成正文。

------

## 5.3 与新 HTML 对齐的四态快照

建议直接采用你设计稿的四个主要状态。

```
enum FocusedInputSnapshot {
    Readable {
        text: String,
        truncated: bool,
        inline_object_count: u32,
        inline_object_hint: bool,
        inline_objects_complete: bool,
    },
    Empty,
    Password,
    Unavailable,
}
```

可读快照必须提供对象数量、线索和扫描完整性。仅在扫描完整且没有未证实线索时展示具体数量。受阻原因位于预检帧顶层，不增加第五种卡片。

| 快照状态      | 含义                                   | 手机展示           |
| ------------- | -------------------------------------- | ------------------ |
| `Readable`    | 检测到正文或内嵌对象                   | 正文预览、对象胶囊 |
| `Empty`       | 已读取到的编辑范围没有文字或可识别对象 | 未检测到文字内容   |
| `Password`    | 已识别为密码输入框                     | 锁图标、内容已隐藏 |
| `Unavailable` | 无法可靠获取正文、超时、终端等         | 普通输入框提示无法预览，终端省略预览卡 |

### 纯图片必须属于 Readable

例如：

```
{
  "kind": "readable",
  "text": "",
  "truncated": false,
  "inline_object_count": 2,
  "inline_object_hint": false,
  "inline_objects_complete": true
}
```

展示：

> 含 2 项内嵌图片或对象（无文字）

如果仅有占位符等弱证据，可显示“检测到内嵌对象”，避免承诺一定是图片。

### Empty 的语义必须改变

`Empty` 只说明当前读取能力没有检测到内容。

它不能代表：

- 没有上传附件；
- 没有图片；
- 整个编辑器已空；
- 不允许提交；
- 不允许执行清空。

因此建议彻底删除旧协议中的 `already_empty` 预检终态。

------

## 5.4 字符截断与正文保护

你设计稿中的 300 字上限合理，建议保留。

| 项目             | 建议值                                         |
| ---------------- | ---------------------------------------------- |
| 手机预览         | 最多 300 个 Unicode 标量，截断时避免拆分字素簇 |
| 本地完整内容校验 | 初始上限 65,536 个 UTF-16 单元                 |
| 内嵌对象分析     | 至多检查 32 个对象，超限标记为不完整           |
| WSS 出站         | 遵守现有 8,192 字节限制                        |
| 手机正文保存     | 仅当前弹窗内存                                 |
| 桌面正文保存     | 本次探测临时内存                               |
| 账本正文         | 不保存                                         |
| 历史正文         | 不保存                                         |

这里要区分展示文本和目标校验数据。

展示时可以移除对象占位符、处理换行及视觉控制字符。

目标校验必须根据未经展示处理的原始内容计算，包括：

- 原始换行；
- 空格；
- 对象占位符；
- 可验证的内嵌对象身份。

不能用截断后的前 300 字证明整份内容没有变化。

对于超出完整校验预算的大文档，可以提供截断预览；无法证明完整内容未变时，不允许将其标记为可安全直接清空。

------

## 5.5 密码框强制保护

这里建议比 HTML 模拟器更加严格。

微软 UIA 的 `IsPassword` 默认值为 `FALSE`。某些 Provider 没有实现属性，仅通过普通读取可能获得默认值。

建议使用：

```
GetCurrentPropertyValueEx(
    UIA_IsPasswordPropertyId,
    TRUE
)
```

区分明确的 `false` 和不支持该属性。

同时，对于已验证的 Win32 编辑控件，检查：

- `ES_PASSWORD`
- `EM_GETPASSWORDCHAR`
- 相关只读与保护属性

统一规则：

| 情况                         | 读取正文 | 回传正文   | 清空/提交        |
| ---------------------------- | -------- | ---------- | ---------------- |
| 明确普通编辑框               | 允许     | 按需允许   | 按能力决定       |
| UIA 明确为 true、ES_PASSWORD 或 EM_GETPASSWORDCHAR 命中 | 禁止 | 禁止 | 拒绝，任一命中即生效 |
| IsPassword 查询异常、超时或返回类型错误 | 禁止 | 禁止 | 拦截，提示重新检查 |
| IsPassword 返回 NotSupported | 根据编辑范围及 P2 实测判断 | 仅限已验证范围 | 继续评估可编辑性，不据此拒绝 |
| 终端命令区                   | 跳过     | 禁止       | 独立策略         |

密码框不返回密码长度、掩码数量、摘要、选区及任何正文派生信息。

P2 在真实现代控件上分别记录 `NotSupported`、明确 false 和调用异常，验证焦点、编辑范围与保护信号。未实现属性本身不触发密码拦截。异常与明确受保护的控件都不得退回光标路径。无法安全预览时返回 `Unavailable`，另行判断动作能力。

预览复用现有配对、认证会话、活动设备和接收闸门，不增加桌面开关或首次确认。仅手机前台主动请求时临时回传，关闭、失效或断连即丢弃，正文不落盘、不进日志或历史。

------

## 5.6 150ms 硬超时架构

你提供的 HTML 规定 UIA 预览采用 150ms 超时降级。

建议采用，但必须正确理解其实现边界。

```
                      ┌───────────────────────┐
WSS 控制连接 ────────→│ 有界 UIA 请求队列      │
                      └──────────┬────────────┘
                                 ↓
                      ┌───────────────────────┐
                      │ 常驻 MTA Worker        │
                      │ CUIAutomation8        │
                      │ IUIAutomation2        │
                      └──────────┬────────────┘
                                 ↓
                       等待最多 150ms
                          ↙           ↘
                     正常返回        超时降级
                       ↓                ↓
                   Snapshot        Unavailable
```

### 具体约束

- 使用单独的常驻 MTA 线程；
- COM 初始化与释放在同一线程；
- UIA 接口对象不随意跨线程传递；
- 同一时间只允许有界数量的探测；
- 预览请求等待上限为 150ms；
- 超时后立即返回降级状态；
- 迟到结果根据请求代次丢弃；
- 不为每个超时请求创建新的后台线程；
- 不允许慢速 UIA 调用阻塞 SQLite 协调线程；
- 不允许预览阻塞普通文字或图片执行。

需要特别强调：

**150ms 可以成为 SayIn 等待预览结果的硬上限，但无法保证第三方 COM Provider 恰好在 150ms 内停止执行。**

如果实测发现 Provider 可以永久卡死，建议将只读 UIA 探测隔离至同一可执行文件的子进程模式，并在失去响应时回收探测进程。

这个隔离方案只用于只读探测。涉及选区修改和删除的操作不能因为超时就自动重复。

初期先通过常驻 MTA、有界请求和超时测试验证是否有必要增加进程隔离。

------

# 六、新通用清空与提交策略

## 6.1 清空策略

建议按可靠程度选择一种执行方式。

### 策略 A：标准 Win32 编辑控件定向清空

适用于明确验证的标准 EDIT，以及通过验证的 RichEdit。

```
重新确认原控件
    ↓
核对可写、保护状态和内容
    ↓
EM_SETSEL(0, -1)
    ↓
EM_GETSEL 验证范围
    ↓
EM_REPLACESEL(TRUE, "")
    ↓
目标控件读回
```

采用有界 Win32 消息调用，严格限制到已识别控件及系统支持的跨进程消息参数。

优点：

- 操作直接定位原控件；
- 不依赖全局 Ctrl+A；
- 不需要切换焦点；
- `EM_REPLACESEL(TRUE, ...)` 提供可撤销操作语义；
- 避免 Backspace 在未选中时错误删除一个字符。

仍需用真实夹具验证撤销能力、长文本选区、跨进程消息和控件扩展行为。

### 策略 B：UIA 可验证完整选区清空

适用于非原生 EDIT 的现代可编辑区域。

```
重新定位原元素
    ↓
获取已限定的完整编辑范围
    ↓
DocumentRange.Select()
    ↓
GetSelection()
    ↓
CompareEndpoints 验证起止端点
    ↓
重新核对焦点、IME 和接收授权
    ↓
一次 Backspace
    ↓
有界读回
```

当 Provider 不支持主动选择、但支持验证选区时，可以尝试一次 Ctrl+A，再验证选区。

和现有实现相比：

- 优先利用控件自身选区能力；
- TextPattern 可以独立参与选区验证；
- 端点和内容结合验证；
- 避免仅比较字符串导致重复内容误判；
- 不再要求同时拥有 ValuePattern 才能验证选区。

对于 Chromium 可能存在的尾部虚拟换行或超出编辑区的 DocumentRange，必须先证明编辑范围归属，不能直接选中整张网页。

### 策略 C：只有 ValuePattern 的纯文本控件

如果控件明确为普通纯文本字段，且已验证 `SetValue("")` 不产生不可接受的行为，可以使用定向写入。

需要注意：

- 可能影响撤销栈；
- 可能绕过应用自身编辑事件；
- 某些前端框架可能恢复原值；
- 超时后写入仍可能生效。

因此不能自动在失败后改用第二种删除方式。

### 策略 D：可编辑但不提供选区校验

对已确认可编辑、已绑定原焦点、无保护或只读信号且无法走定向清空的自绘或 IM 控件，若缺少 TextPattern 选区能力，允许一次按键降级。此时清空能力受限，预检返回 `method=keyboard_clear`、`availability=confirm_required`。提示“无法核对全选，可能只删除部分内容”，用户明确确认后才继续。

执行前核对目标和可用的内容摘要。仅发送一次 Ctrl+A，复核焦点、闸门和组合态后发送一次 Backspace。完整注入只返回 `requested`，提示在电脑核对。部分注入或释放不明按实际副作用处理，禁止补发删除。

仅有光标不足以认定可编辑。已有选区校验明确发现部分选中、空选区、拦截全选或同一次校验报错时，停止在删除前，不得改走策略 D。已尝试写入的策略也不得级联重试。

------

## 6.2 清空结果分级

| 结果        | 必要条件                       | 手机反馈                 |
| ----------- | ------------------------------ | ------------------------ |
| `cleared`   | 已证实目标范围从有内容变为空   | 已清空输入框             |
| `requested` | 已发出清空操作，无法完整验证   | 已请求清空，请在电脑核对 |
| `rejected`  | 操作前无法满足必要条件         | 显示具体原因             |
| `uncertain` | 已可能发生副作用，最终结果不明 | 未能确认清空结果         |

如果仅验证文字被清空，无法验证外挂附件是否存在，可以显示：

> 已清空输入框中的文字，附件请在电脑上核对。

不将其扩大解释为全部附件已删除。

若原先检测不到文字，但存在可验证的内嵌对象，正常执行对象范围清空。

若文字和可识别对象均为空，也不提前拒绝预检。用户确认时，只在存在安全、有效的删除目标时执行。绝不对空选区盲发 Backspace。

------

## 6.3 提交策略

建议首版将通用提交统一定义为：

> 在用户确认的电脑输入区域按一次 Enter。

```
确认当前目标
    ↓
重新验证目标身份
    ↓
检查密码、只读、IME、接收范围
    ↓
必要时比较完整内容摘要
    ↓
SendInput
    ├── Enter Down
    └── Enter Up
    ↓
记录提交结果
```

适用范围包括普通网页表单、聊天输入区、Electron、Qt 等。

不再检查：

```
text.trim().is_empty()
```

也不要求存在正文。

因此可以支持：

- 纯图片提交；
- 纯附件提交；
- 空输入框触发表单动作；
- 富文本对象提交；
- 多行框中的 Enter 操作。

实际行为由应用定义。

| 目标设置                 | Enter 可能产生的结果 |
| ------------------------ | -------------------- |
| 聊天应用 Enter 发送      | 发送消息             |
| 聊天应用 Ctrl+Enter 发送 | 插入换行             |
| 网页表单                 | 提交表单             |
| 多行编辑器               | 插入换行             |
| 终端                     | 执行命令             |
| IME 候选状态             | 上屏候选             |

因此建议手机保留“提交电脑输入”的功能名称，弹窗明确说明当前动作。

成功反馈采用：

> 已在电脑上按下回车，请核对结果。

除非后续获得独立的应用级成功证据，否则不使用“消息已发送成功”。

------

## 6.4 SendInput 的统一处理

建议将当前普通粘贴、清空快捷键和提交动作中的按键构造与释放集中处理。

统一规则：

- 完整快捷键优先一次批量调用；
- 检查 `SendInput` 返回的实际插入数量；
- 部分插入时只补释放本次仍按下的键；
- 不释放用户自己按住的 Ctrl、Shift、Alt、Win；
- 不补发第二次关键按键；
- 不主动抢前台；
- 通过真实控件证据决定是否需要等待。

现有普通文字和图片输入的键盘语义保持原样。

------

# 七、图片和附件能力边界

这是本轮最需要明确产品能力的部分。

Windows 原生 API 面对的图片输入框，至少存在两种本质不同的结构。

## 7.1 第一类：内嵌富文本对象

```
RichTextEditor
├── 文本 A
├── Image Object
├── 文本 B
└── Image Object
```

对应应用可能包括：

- Windows RichEdit；
- 支持内嵌对象的 Qt 编辑器；
- 部分微信、QQ 聊天输入区；
- 部分 Electron 富文本；
- 部分网页 `contenteditable`。

### 获取

可以组合使用：

- `TextPattern.DocumentRange.GetText()`；
- Unicode 对象替换字符 `U+FFFC`；
- `IUIAutomationTextRange::GetChildren()`；
- UIA Image 控件类型；
- `RangeFromChild()` 等范围关联能力。

你的 HTML 中建议采用：

```
max(U+FFFC 数量, Image 子节点数量)
```

这个办法适合做初步估计，可以避免同一个对象重复计数。

建议进一步优先按范围、RuntimeId 去重，无法关联时才使用估算方式。

需要明确：

- `U+FFFC` 可能是图片、文件、表情、其他对象；
- 某些 Provider 完全不返回占位符；
- 同一图片可能有多个无障碍元素；
- 不保证可以获取原图字节；
- 不保证对象数量始终准确。

首版建议只回传对象存在性和可确认的数量线索，不传缩略图。

这与你的设计稿一致。

### 清空

如果图片确实属于当前编辑范围，且完整选区覆盖该对象，通常有机会通过删除整个选区完成清空。

执行后应同时检查：

- 文字是否为空；
- 可识别对象是否消失；
- 原目标是否仍有效。

### 提交

允许单次 Enter。

无论是纯图片、文字加图片还是纯附件，只要目标应用将该动作解释为提交，就可能成功处理。

------

## 7.2 第二类：外部兄弟容器附件

常见于 AI 对话网页、文件上传组件及部分桌面聊天软件。

```
Composer
├── AttachmentContainer
│   ├── ImagePreview 1
│   │   └── RemoveButton
│   └── ImagePreview 2
│       └── RemoveButton
│
├── TextEditor
│   └── ""
│
└── SendButton
```

当前键盘焦点位于 `TextEditor`。

UIA 可能返回：

```
{
  "kind": "empty"
}
```

但实际存在两张待提交图片。

### 获取

输入框自己的 TextPattern 和 ValuePattern 通常无法获取外部兄弟容器中的附件。

某些应用通过 UIA 树可以看到这些缩略图，但 Windows 没有统一的“这些图片属于当前待发送消息”关联协议。

盲目遍历父级和兄弟节点可能误识别：

- 聊天历史图片；
- 用户头像；
- 文档插图；
- 推荐内容；
- 其他上传区域。

因此通用方案无法可靠获取外挂附件数量。

### 清空

Ctrl+A、Backspace、`SetValue("")` 通常只影响内部文本编辑区。

它们无法通用删除兄弟容器中的图片。

也不建议自动寻找所有“×”并调用，因为可能关闭页面、删除无关对象或取消其他业务操作。

**这类外挂附件无法通过一套通用 Windows 原生 API 保证清空。**

如果未来需要可靠支持特定网页的附件删除，应评估应用公开接口、明确的浏览器扩展或经过验证的应用集成，独立于本轮通用输入框能力。

### 提交

这是最容易实现实际兼容性提升的地方。

即使 TextEditor 返回空字符串，仍允许用户提交一次 Enter。

如果应用在收到 Enter 时读取完整 Composer 状态，包括附件列表，就可能正常发送纯图片。

不需要 SayIn 读取到图片本身。

------

## 7.3 图片能力最终矩阵

| 能力             | 内嵌富文本对象         | 外部附件容器   |
| ---------------- | ---------------------- | -------------- |
| 检测对象存在     | 部分可靠               | 无法通用保证   |
| 检测对象数量     | 可获取或估算           | 无法通用保证   |
| 获取原图         | 通常不可行             | 通常不可行     |
| 清空文字         | 支持                   | 支持           |
| 清空图片         | 完整编辑范围支持时可行 | 无法通用保证   |
| 纯图片提交       | 支持尝试               | 支持尝试       |
| 验证图片已发送   | 需要应用级证据         | 需要应用级证据 |
| 空文字时允许操作 | 是                     | 是             |

这能从根源上解决现有逻辑对纯图片场景的不合理限制，同时避免虚假承诺。

------

# 八、终端软件专项重构

## 8.1 首先明确终端的底层事实

Windows Terminal 和 PowerShell 是两个不同层次。

```
Windows Terminal / ConHost / IDE Terminal
                ↓
             ConPTY 等
                ↓
PowerShell / CMD / Bash / SSH / Python / TUI
                ↓
       各自维护的交互输入状态
```

Windows Terminal 负责显示和输入事件转发。

正在编辑的命令可能由 PSReadLine、CMD 行编辑器、GNU Readline、远程 SSH 会话或全屏应用自行管理。

因此存在三个容易被误解的 API：

| API                          | 实际获得的内容                |
| ---------------------------- | ----------------------------- |
| `ReadConsoleInput`           | 尚未被消费的输入事件          |
| `ReadConsoleOutputCharacter` | 控制台屏幕缓冲区字符          |
| UIA TextPattern              | Provider 暴露的终端可访问文本 |

三者都无法通用、可靠地返回当前尚未提交的完整命令行。

------

## 8.2 终端内容预览

建议默认跳过终端正文回传。

```
{
  "kind": "unavailable",
  "reason": "terminal"
}
```

手机端的终端弹窗省略预览卡和「不再询问」行。提交时提醒用户先在电脑上核对命令，清空时显示所选按键及影响。两种操作都需当次确认。

不读取终端滚屏，也不通过最后一行、提示符正则表达式等方式猜测当前命令。

这可以避免将历史命令、控制台输出、敏感交互内容和其他窗格内容误传到手机。

------

## 8.3 终端识别采用三级证据

### 第一级：窗口宿主

借鉴 OpenWhispr，使用窗口类及可执行文件名识别可能的终端宿主。

### 第二级：实际聚焦控件

借鉴 NVDA，结合：

- `TermControl`
- `WPFTermControl`
- Console Text Area
- 终端专属输入表面
- 已验证的嵌入式终端控件结构

Windows Terminal 即使顶层窗口类匹配，也要排除搜索框、设置、对话框等普通控件。

### 第三级：操作能力

将结果划分为：

| 类型               | 说明                      |
| ------------------ | ------------------------- |
| 已验证终端输入表面 | 可以绑定具体终端控件      |
| 仅识别终端宿主     | 无法确认具体活动输入区域  |
| 普通编辑控件       | 例如 IDE 的编辑器和搜索框 |
| 未知               | 无法可靠区分              |

不得通过 `Code.exe`、`idea64.exe` 就把整个 IDE 当成终端。

------

## 8.4 终端清空的务实方案

### 为什么没有通用清空快捷键？

| 快捷键             | 存在的问题                               |
| ------------------ | ---------------------------------------- |
| Ctrl+A             | Bash 常表示移动到行首                    |
| Ctrl+U             | 可能仅删除光标之前的内容                 |
| Ctrl+C             | 可能中断正在运行的程序                   |
| Ctrl+L             | 常用于清屏，保留当前命令                 |
| Esc                | 可能清行，也可能退出模式、取消交互       |
| 连续 Backspace     | 无法得知完整命令长度、光标位置及字符语义 |
| Home + Shift + End | 对多行输入、Shell 模式及 TUI 不可靠      |

PowerShell PSReadLine 的 Windows 编辑模式中，默认 Escape 绑定 `RevertLine`。在 Emacs 编辑模式中对应的默认按键不同，而且用户可以重新绑定。

### 建议采用两级能力

#### 普通无脚本模式

对于能够绑定具体输入表面的终端，普通命令行默认一次 Esc。需要编辑当前行时，可在分段器选择「清除当前行」，本次改用 End → Ctrl+U。明确的 Codex 标识可以预选清行，隐藏标题时仍可手动选择。两种方式互斥，只有点「清空」才执行，不能自动依次尝试。

例如：

> **清空终端输入？**
>  Windows Terminal
>  将按一次 Esc，可能清除当前命令或退出当前操作。

确认按钮统一显示「清空」。弹窗说明展示本次操作将使用的按键。End → Ctrl+U 在 Codex 默认编辑状态下只覆盖当前逻辑行，位于空行时可能合并到上一行。

特点：

- 不要求用户运行外部脚本；
- 不使用 Ctrl+C；
- 不猜测 Shell 命令长度；
- 不连续尝试多个快捷键；
- 不声称命令已经清空；
- 必须由用户明确确认；
- 无法绑定具体输入表面时拒绝；
- 已识别密码提示、受保护交互或不支持的程序时拒绝。

这能改善部分 Windows Terminal + PowerShell 和 CMD 的日常体验，但对 Bash、SSH、Vim、交互程序不保证产生清空效果。

#### 精确命令缓冲区模式

如果未来需要可靠获得：

- 当前完整命令；
- 多行命令；
- 命令内容修订；
- 精确清空；
- 原生撤销；

仍然需要 Shell 编辑器自身的协作能力。

现有 PSReadLine 脚本已经证明这条技术路径可行，但手动启动、传统控制台限制、文件邮箱、租约和第二层票据使其不适合作为通用默认架构。

建议删除当前脚本实现。

未来若确实需要精确终端操作，单独设计由用户明确启用的集成，并由应用管理安装与生命周期。首版不依赖它。

------

## 8.5 终端提交

终端提交每次都要在弹窗中明确确认一次 Enter。Windows Terminal 和 IDE 必须定位终端输入表面，搜索框、设置和编辑器按普通控件单独评估。对不暴露细粒度 UIA 子控件的纯第三方终端，确认前台为该终端主窗口并排除可识别的对话框和非终端控件后，可绑定主窗口提交。此例外仅适用于 Enter，不扩大 Esc 清空或正文读取范围。

弹窗文案建议：

> **提交终端输入**　Windows Terminal
>
> 请先在电脑上核对当前命令。
>
> 按下回车可能立即执行命令。

确认按钮为「按下回车」。

必须明确以下约束：

- 终端始终要求本次明确确认，窗口级绑定时提示无法区分同窗标签或窗格；
- 不能继承普通聊天软件的免确认设置；
- 切换标签页或窗格，能够检测时拒绝；
- 只凭进程名、宿主窗口类或 UIA 查询异常不得进入第三方终端降级路径，执行前重核前台窗口、进程与创建时间及可见焦点证据；
- 发现 IME 活动组合时拒绝；
- 不尝试判断命令安全性；
- 不自动重试；
- 未知结果进入电脑本地核对。

即使完成这些保护，部分终端仍可能复用同一 UIA 元素，或在同一窗格运行不同程序。用户必须在电脑上核对当前状态。

------

## 8.6 终端支持矩阵

以下为建议设计目标，尚未进行本轮真实应用验证。

| 环境                          | 正文读取   | 无脚本清空               | 提交                     |
| ----------------------------- | ---------- | ------------------------ | ------------------------ |
| Windows Terminal + PowerShell | 默认不读取 | 明确确认一次 Esc         | 绑定窗格后 Enter         |
| 传统 PowerShell 控制台        | 默认不读取 | 明确确认一次 Esc         | 验证输入表面后 Enter     |
| CMD                           | 默认不读取 | Esc 可能清行             | Enter                    |
| Codex CLI 普通编辑状态        | 不读取     | End → Ctrl+U 清当前逻辑行 | 明确确认 Enter           |
| Windows Terminal + WSL        | 默认不读取 | 不承诺 Esc 清行          | 明确确认 Enter           |
| VS Code 内嵌终端              | 默认不读取 | 可靠识别后有限支持       | 可靠识别后 Enter         |
| Visual Studio 嵌入终端        | 默认不读取 | 依据 WPFTermControl 能力 | 绑定后 Enter             |
| JetBrains 终端                | 默认不读取 | 需实际控件验证           | 需实际控件验证           |
| WezTerm / Alacritty           | 默认不读取 | 仅绑定具体输入表面后 Esc | 纯终端无细粒度 UIA 时可确认主窗口后 Enter |
| PuTTY / SSH                   | 默认不读取 | 不承诺清行               | 按实际宿主判断，纯终端主窗口符合上节条件时可确认后 Enter |
| 其他 TUI / Vim               | 不读取     | 无通用清行保证           | 仅限明确确认的输入表面   |
| 已识别的密码提示              | 不读取     | 拒绝                     | 拒绝                     |

这套设计能取消手动脚本依赖，同时不会将终端历史或者猜测出的命令当成可信输入框内容。

------

# 九、Android 新确认弹窗设计

我已经阅读你提供的 HTML，建议以它作为本次 Android UI 的正式布局参考。

## 9.1 保留四模块结构

```
╭──────────────────────────────────╮
│               ━━━                │
│                                  │
│  清空输入框？       电脑 · 微信    │
│  清空后无法从 SayIn 找回          │
│                                  │
│  ╭────────────────────────────╮  │
│  │ 晚上 7 点老地方见，我把设计   │  │
│  │ 稿已经发群里了。             │  │
│  │                            │  │
│  │  ▧ 含 2 项内嵌图片或对象     │  │
│  ╰────────────────────────────╯  │
│                                  │
│  □  不再询问                     │
│                                  │
│  ╭────────────╮ ╭────────────╮  │
│  │    取消    │ │    清空    │  │
│  ╰────────────╯ ╰────────────╯  │
╰──────────────────────────────────╯
```

### 模块一：标题、目标胶囊、风险说明

- 左侧标题；
- 右侧胶囊仅展示应用图标和预检返回的应用名称，尚无预检应用名时隐藏；
- 应用名称和图标均取自本次预检，缺少有效图标时使用通用图标，不借用实时前台通知中的图标；
- 一行简短风险说明；
- 不展示技术票据和倒计时。

### 模块二：独立内容卡片

- 普通文本最多三行；
- 图文混排默认两行文字；
- 内嵌对象使用语义胶囊；
- 纯对象居中展示；
- 超长内容支持展开和收起；
- 展开后标记“仅预览前 300 字”；
- 不展示虚构的图片缩略图。

### 模块三：不再询问

- 清空和提交独立保存；
- 默认关闭；
- 首次勾选时展示说明；
- 用户确认后设置才生效；
- 取消弹窗不修改设置；
- 长按约 450ms 强制重新打开；
- 长按进入时恢复对应勾选状态；
- 提供无障碍用户可以访问的等价设置入口。

### 模块四：底部等宽双按钮

- 左侧取消；
- 右侧执行；
- 保持最小 48dp 操作高度；
- 窄屏、大字号和英文允许合理换行；
- 确认后避免重复点击。

------

## 9.2 配色沿用 SayIn 项目主题

已核对 SayInTheme.kt (android/app/src/main/java/seeyuer/sayin/designsystem/SayInTheme.kt)，当前项目使用：

```
NeutralMiuixTheme(
    brand = Color(0xFF1F75DB),
    dark = dark
)
```

本次不采用 HTML 内部独立定义的绯红色和蓝色值。

| 元素     | 配色建议                     |
| -------- | ---------------------------- |
| 弹窗背景 | 项目 Miuix 主题表面色        |
| 预览卡片 | Neutral 次级容器             |
| 标题     | `onSurface` 对应主题色       |
| 次级说明 | Neutral 次级文字             |
| 提交按钮 | 项目品牌色 `#1F75DB`         |
| 清空按钮 | 沿用项目已有破坏性动作语义色 |
| 取消按钮 | Neutral                      |
| 对象胶囊 | 项目品牌色低强调容器         |
| 深色模式 | 完全由现有主题系统提供       |

继续使用 `OverlayBottomSheet`、项目现有 Miuix 组件以及 IconKit Custom 功能图标。

设计稿的圆角比例建议保留：

- 弹窗约 28dp；
- 预览卡片约 16dp；
- 按钮约 14dp。

最终尺寸以项目现有组件和真机布局为准。

------

## 9.3 四态卡片与操作权限

你提供的 HTML 强调主按钮始终可点击。

这个原则对于图片和空文字场景非常重要，建议保留其交互意图，同时区分按钮可点击和 Windows 是否允许实际执行。

| 快照                          | 卡片                   | 主按钮行为                   |
| ----------------------------- | ---------------------- | ---------------------------- |
| 普通正文                      | 实线卡片               | 执行                         |
| 图文混排                      | 实线卡片＋对象胶囊     | 执行                         |
| 纯内嵌对象                    | 对象胶囊               | 按能力执行                   |
| Empty                         | 虚线低强调卡片         | 允许提交，清空按范围能力执行 |
| Password                      | 锁图标、隐藏内容       | 重新检查，不发送按键         |
| Unavailable，但普通目标可操作 | 虚线卡片               | 遵循本动作确认偏好           |
| Unavailable，无法确认目标     | 虚线卡片               | 重新检查                     |
| 终端                          | 虚线卡片及终端风险说明 | 明确显示实际按键             |
| 已断线、失焦、权限不足        | 原因提示               | 重新检查或恢复连接           |

这里建议对 HTML 原型做两处调整。

**第一，密码框和无权限目标不能因为主按钮保持可点击就获得执行许可。**

**第二，Toast 必须反映实际结果。**

原型中的“已发送某应用的输入框”，只有获得应用级证据时才能使用。普通 Enter 应显示“已按下回车”，未知清空结果应提示核对。

------

## 9.4 “不再询问”的执行模型

建议支持并按照以下规则实现。

```
短按工具
   ↓
读取本动作的确认偏好
   ├── 每次确认 → 请求快照 → 展示弹窗
   │
   └── 不再询问 → 仅请求目标检查
                         ↓
                  判断是否允许直接执行
                    ├── 可以 → 执行
                    └── 不可以 → 展示弹窗或原因
```

免确认场景不需要把正文传到手机，减少延迟和隐私暴露。

启用“不再询问”后，只有终端和目标受阻或异常时强制弹窗。策略 D 属于无法核对全选的受限清空，须当次明确确认。密码、只读、已知 IME 组合中、断连、目标失效等阻断只允许重新检查或恢复，不能点确认绕过。

两次独立点击之间前台应用发生变化时，按新焦点正常检查并沿用偏好。缺少 TextEditPattern 导致 IME 状态未知也不单独触发确认。一次动作内焦点、接收范围或可校验正文改变时，原动作失效，不得挪到新目标。

Chromium 的非空组字范围在中文上屏后仍可能存在。此时普通输入框提交和可核验全选的清空共用一次明确确认，用户可以核对候选词并继续。其他提供程序明确报告正在组字时仍阻止动作。判定依据与实测见 [119](119-input-ime-review.md)。

免确认时，用户主动点击后省略弹窗。电脑端仍校验配对会话、活动设备和接收闸门，并执行去重、目标复核及输入保护。预览无需另行授权。

------

# 十、双端协议破坏性重构

## 10.1 删除旧协议

直接移除：

```
input.clear.v1
input.submit.v1

input.clear.prepare
input.clear
input.clear.query
input.clear.result

input.submit.prepare
input.submit
input.submit.query
input.submit.result
```

替换为统一能力：

```
input.actions.v1
```

继续复用：

```
sayin.v3
/sayin/v3
/sayin/v3/images
TLS 1.3
```

本轮没有必要为了两个动作重建配对、证书、发现、图片上传等全部通信机制。

可以直接破坏旧动作契约，双方同步升级，不提供旧协议兼容层。

------

## 10.2 新协议结构

建议统一为：

| 帧类型            | 用途                         |
| ----------------- | ---------------------------- |
| `input.inspect`   | 一次性检查目标并请求预览     |
| `input.inspected` | 返回快照、动作能力和目标身份 |
| `input.execute`   | 对确认过的目标执行一次       |
| `input.result`    | 返回执行进度或持久结果       |
| `query`           | 使用现有查询机制恢复原动作   |

### A. 手机请求预览

```
{
  "v": 3,
  "t": "input.inspect",
  "session_id": "<session>",
  "ref": "<inspection_uuid>",
  "action": "clear",
  "preview": true
}
```

`action` 只有：

```
clear
submit
```

不开放任意键盘按键参数。

### B. 电脑返回内容快照

```
{
  "v": 3,
  "t": "input.inspected",
  "session_id": "<session>",
  "ref": "<inspection_uuid>",
  "id": "<action_uuid>",
  "action": "clear",
  "application": "微信",
  "icon_webp": "<base64_webp>",
  "surface": "rich_text",
  "method": "selection_delete",
  "availability": "ready",
  "snapshot": {
    "kind": "readable",
    "text": "今晚七点见",
    "truncated": false,
    "inline_object_count": 2,
    "inline_object_hint": false,
    "inline_objects_complete": true
  }
}
```

这里的 `id` 由电脑随机生成，既作为当前动作的短期执行身份，也作为后续持久回执的请求 ID。

`ref` 只负责关联本次只读检查。

无需再额外传 `ticket`。

### C. 外挂图片或空文字

```
{
  "v": 3,
  "t": "input.inspected",
  "session_id": "<session>",
  "ref": "<inspection_uuid>",
  "id": "<action_uuid>",
  "action": "submit",
  "application": "Microsoft Edge",
  "icon_webp": "<base64_webp>",
  "surface": "editable_text",
  "method": "enter",
  "availability": "ready",
  "snapshot": {
    "kind": "empty"
  }
}
```

注意此处即使 `snapshot.kind = empty`，依然存在可执行动作 ID。

### D. 密码框

```
{
  "v": 3,
  "t": "input.inspected",
  "session_id": "<session>",
  "ref": "<inspection_uuid>",
  "action": "submit",
  "availability": "blocked",
  "reason": "protected_field",
  "snapshot": {
    "kind": "password"
  }
}
```

不签发可执行动作 ID。

### E. 终端

```
{
  "v": 3,
  "t": "input.inspected",
  "session_id": "<session>",
  "ref": "<inspection_uuid>",
  "id": "<action_uuid>",
  "action": "submit",
  "application": "Windows Terminal",
  "surface": "terminal",
  "method": "enter",
  "availability": "confirm_required",
  "snapshot": {
    "kind": "unavailable"
  }
}
```

终端清空时，`action=clear`、`surface=terminal`、`availability=confirm_required`。`id` 对应 `method`，`alternate_id` 对应另一种终端清空方式，仅限 `terminal_escape` 和 `terminal_line` 之间切换。两者共享一次目标绑定和 60 秒有效期。消费其一后另一 ID 失效，提交、普通输入框及仅识别宿主窗口的目标不提供备选 ID。

仅当 `surface` 为 `editable_text` 或 `rich_text` 且方法为 `submit/enter` 或 `clear/selection_delete` 时，允许 `availability=confirm_ime_uncertain`。手机必须显示当次核对提示，禁止自动执行，也不更新免确认偏好。确认后仍只发送原动作 ID。

弹窗的 `icon_webp` 是可选展示字段，来自与 `application` 相同的可执行文件。沿用 48×48 WebP、原始图标数据至多 4,096 字节、整帧至多 8,192 字节的约束。无图标、超时或超出预算时可省略或为 null。无预览但需要强制确认时也尝试提供图标。图标不影响动作授权。

### F. 确认执行

```
{
  "v": 3,
  "t": "input.execute",
  "session_id": "<session>",
  "id": "<action_uuid>"
}
```

动作和执行方法从电脑已有的预检记录中读取。

手机不能在确认时把清空改为提交，也不能指定其他按键。

### G. 执行结果

```
{
  "v": 3,
  "t": "input.result",
  "session_id": "<session>",
  "id": "<action_uuid>",
  "action": "submit",
  "request_rev": "1",
  "status": "requested",
  "method": "enter"
}
```

清空读回成功：

```
{
  "v": 3,
  "t": "input.result",
  "session_id": "<session>",
  "id": "<action_uuid>",
  "action": "clear",
  "request_rev": "1",
  "status": "cleared",
  "method": "selection_delete"
}
```

预览正文仅允许出现在 `input.inspected`，绝不进入执行回执、查询结果或历史。

------

## 10.3 新状态机

### Android 状态机

```
┌────────────┐
│ ● initial  │
│            ├─────────────────┐
└────────────┘                 │
                               │
                               │
┌────────────┐                 │
│ Idle       │                 │
│            ├◄────────────────┘
│            ├──点击工具─────────┐
│            ├◄──────────────────╪───────┐
│            ├◄──────────────────╪───────╪───────────────┐
│            ├◄──────────────────╪───────╪───────────────╪─┐
└────────────┘                   │       │               │ │
                                 │       │               │ │
                                 │       │               │ │
┌────────────┐                   │       │               │ │
│ Inspecting │                   │       │               │ │
│            ├◄──────────────────┘       │               │ │
│            ├──获得快照───────────┐     │               │ │
│            ├──允许免确认─────────╪─┐   │               │ │
│            ├──目标不可操作───────╪─╪─┐ │               │ │
│            ├◄────────────────────╪─╪─╪─╪───┐           │ │
│            ├◄────────────────────╪─╪─╪─╪───╪─────────┐ │ │
└────────────┘                     │ │ │ │   │         │ │ │
                                   │ │ │ │   │         │ │ │
                                   │ │ │ │   │         │ │ │
┌────────────┐                     │ │ │ │   │         │ │ │
│ Confirming │                     │ │ │ │   │         │ │ │
│            ├◄────────────────────┘ │ │ │   │         │ │ │
│            ├──取消─────────────────╪─╪─┘   │         │ │ │
│            ├──用户确认─────────────╪─╪───┐ │         │ │ │
│            ├──重新检查─────────────╪─╪───╪─┘         │ │ │
└────────────┘                       │ │   │           │ │ │
                                     │ │   │           │ │ │
                                     │ │   │           │ │ │
┌────────────┐                       │ │   │           │ │ │
│ Executing  │                       │ │   │           │ │ │
│            ├◄──────────────────────┘ │   │           │ │ │
│            ├◄────────────────────────╪───┘           │ │ │
│            ├──收到确定结果───────────╪───────┐       │ │ │
│            ├──超时或断线─────────────╪───────╪─┐     │ │ │
└────────────┘                         │       │ │     │ │ │
                                       │       │ │     │ │ │
                                       │       │ │     │ │ │
┌────────────┐                         │       │ │     │ │ │
│ Blocked    │                         │       │ │     │ │ │
│            ├◄────────────────────────┘       │ │     │ │ │
│            ├──重新检查───────────────────────╪─╪─────┘ │ │
└────────────┘                                 │ │       │ │
                                               │ │       │ │
                                               │ │       │ │
┌────────────┐                                 │ │       │ │
│ Finished   │                                 │ │       │ │
│            ├◄────────────────────────────────┘ │       │ │
│            ├◄──────────────────────────────────╪─┐     │ │
│            ├───────────────────────────────────╪─╪─────┘ │
└────────────┘                                   │ │       │
                                                 │ │       │
                                                 │ │       │
┌────────────┐                                   │ │       │
│ Recovering │                                   │ │       │
│            ├◄──────────────────────────────────┘ │       │
│            ├──查询到原回执───────────────────────┘       │
│            ├──无法确认─────────────────────────────┐     │
└────────────┘                                       │     │
                                                     │     │
                                                     │     │
┌────────────┐                                       │     │
│ Unknown    │                                       │     │
│            ├◄──────────────────────────────────────┘     │
│            ├─────────────────────────────────────────────┘
└────────────┘
```

建议将当前 `ClearTargetPhase` 改成带数据的 Kotlin sealed interface。

```
Idle
Inspecting
Confirming
Executing
Recovering
Finished
Blocked
Unknown
```

`Readable / Empty / Password / Unavailable` 是快照内容，避免再和执行阶段混合。

### Windows 状态机

```
检查目标
    ↓
当前会话持有一个待确认动作
    ↓
确认时复核
    ↓
持久化 executing
    ↓
执行一次
    ↓
持久化结果
    ↓
主动通知手机
```

预检记录只保存在内存。

包含：

- 配对和会话；
- 动作 ID；
- 动作类型；
- 目标身份；
- 选定执行策略；
- 需要时的短期内容摘要；
- 输入闸门代次；
- 有效期限。

新预检只能替换同一有效授权范围内的旧动作。

服务端从预检完成并签发动作 ID 起，以单调时钟计时 **60 秒**。到期即失效，查询和重复点击不续期，手机不显示倒计时。执行前重新核对目标身份、可用的完整内容摘要、会话、活动设备和暂停代次。已发生的副作用不会因过期而重试。

如果用户阅读较长预览导致目标过期，允许重新检查，检查后目标或内容变化则重新展示，不自动对新目标执行原确认。

------

## 10.4 删除 Android 450ms 持续轮询

升级前的 SayInRepository 每约 450ms 主动查询一次动作回执。P8 已删除此轮询，执行 5 秒未收到终态才查询一次，重连另行恢复。

现有 Windows WSS 服务已经具备：

- 接收器变更通知；
- 跟踪未完成请求；
- 终态主动发送；
- 重连查询。

建议将输入动作纳入这一机制。

正常流程：

```
execute
    ↓
executing
    ↓
Windows 主动推送终态
```

异常流程：

```
断线或响应超时
    ↓
查询原 action_id
    ↓
恢复结果
```

禁止自动重新发送 `input.execute`。

这样可以直接删除当前大部分专用轮询和计时逻辑。

------

# 十一、账本重构建议

建议保留一个统一 SQLite 收据体系，不再额外创建独立动作数据库。

## 11.1 明确动作类型和执行方法

当前通过 `method` 判断：

```
clear_target
clear_target_unverified
submit_target
```

同时承担动作归属、执行方式及结果含义，容易产生错误。

建议拆成明确字段：

```
operation_kind
execution_method
execution_stage
result
reason
uncertain_scope
```

例如：

| operation_kind | execution_method | result    |
| -------------- | ---------------- | --------- |
| text           | unicode          | injected  |
| text           | clipboard_text   | injected  |
| image          | clipboard_image  | injected  |
| clear          | native_replace   | cleared   |
| clear          | selection_delete | requested |
| submit         | enter            | requested |
| clear          | terminal_escape  | requested |
| clear          | terminal_line    | requested |
| submit         | enter            | uncertain |

实际 SQLite 可以复用已有 `state`、`method` 等列，新增必要的类型字段即可，不要求重复存储相同信息。

### 执行生命周期

普通文字和图片仍可使用完整：

```
accepted → held → executing → terminal
```

输入框动作只需要：

```
executing → terminal
```

输入框动作：

- 不排队等待未来焦点；
- 不进入 held；
- 不支持 release；
- 不允许自动重试；
- 不产生用户正文历史；
- 不存储预览正文。

当前已有部分实现符合这一点，可以直接保留其正确机制。

## 11.2 未知结果处理

| 情况                                       | 处理                                 |
| ------------------------------------------ | ------------------------------------ |
| 清空后无法确认结果                         | 保存不可重放的未知终态，普通接收继续 |
| 清空执行导致按键释放不明或可能影响其他目标 | 进入必要的本地核对                   |
| 提交可能已经执行                           | `uncertain`，电脑本地核对            |
| 明确未执行                                 | `rejected`                           |
| 手机未收到结果                             | 查询原 ID                            |
| 查询不存在                                 | 显示结果无法确认，不自动重试         |

对不要求本地核对的清空未知结果，应定义独立的终结语义，避免它永久阻止配对替换。

本轮允许破坏性修改 schema，但仍需要保护现有配对、收据、去重身份、手机 Outbox 及用户历史。不得通过清空数据库或重新生成身份来实现协议升级。

------

# 十二、文件与历史包袱清理清单

## 12.1 Windows

| 当前文件或实现                  | 建议                                               |
| ------------------------------- | -------------------------------------------------- |
| `windows_field.rs`              | 删除，拆入 `focus.rs`、`uia.rs`、`snapshot.rs`     |
| `windows_clear.rs`              | 删除                                               |
| `windows_clear_edit.rs`         | 删除，重写为统一策略                               |
| `windows_clear_scintilla.rs`    | 删除逐字节实现，按真实回归结果决定控件能力保留范围 |
| `windows_submit.rs`             | 删除，通用提交合入 `actions.rs`                    |
| `Enable-SayInClearTarget.ps1`   | 删除                                               |
| `clear_target_shell_fixture.rs` | 完成旧基线后由新终端夹具替换                       |
| `windows_input.rs`              | 保留普通输入职责，提取共享键盘与焦点保护           |
| `worker.rs`                     | 删除双动作专用票据模型，统一执行任务               |
| `ledger.rs`                     | 类型化动作及执行证据，修复未知结果与替换配对关系   |
| `protocol.rs`                   | 移除旧按键和目标动作作为通用载荷的入口             |
| `protocol_v3.rs`                | 保留通用 unknown 等帧，动作 push/query 共用 server/input_actions.rs 的编码器 |
| `server/clear_target.rs`        | 删除，替换为 `server/input_actions.rs`             |
| `server.rs`                     | 统一能力、动作分发及终态跟踪                       |

## 12.2 Android

| 当前文件或实现           | 建议                                                         |
| ------------------------ | ------------------------------------------------------------ |
| `data/ClearTarget.kt`    | 删除，替换为 `InputActions.kt` 和 `InputCoordinator.kt` |
| `ui/ClearTargetSheet.kt` | 删除，替换为 `InputActionSheet.kt` |
| `SayInRepository.kt`     | 提取独立动作协议与状态处理逻辑                               |
| `SpeakPage.kt`           | 统一短按、长按、免确认和反馈                                 |
| `DraftTools.kt`          | 工具 ID 为 `input_clear` 和 `input_submit`，加密配置中的两个枚举名独立于动作协议 |
| `DraftSettings.kt`       | 同步工具名称与配置                                           |
| `clear_target_requests`  | 替换为结构化待查询动作记录                                   |
| `submit:<UUID>`          | 删除字符串前缀编码                                           |
| `clearTargetSupported`   | 合并为 `inputSupported` |
| `clearTargetBusy`        | 改为 `inputBusy` |
| `commitClear()`          | 合并为 `InputCoordinator.execute()` |
| `recoverTargetClear()`   | 合并为 `InputCoordinator.recover()` |
| `PollClear`              | 删除常规轮询                                                 |
| 双语 strings             | 重新整理为 `input_*` |

实际新增的手机端文件为 `data/InputActions.kt`、`data/InputCoordinator.kt`、`ui/InputActionSheet.kt`。预览卡片和弹窗在同一文件内，仓库保留现有收发入口。

不需要额外增加独立页面、复杂 ViewModel 层级或者第二套连接管理器。

持久配置中的两个枚举标签维持原值，以便继续读取现有整份配置。它们不参与网络协商或执行。

------

# 十三、升级前后完整测试验证计划

你要求升级前明确跑通基线、升级后补齐新功能和边界测试并全量回归，我建议将其作为本次重构的强制实施门槛。

## 13.1 基线核对结果

### 工作区状态

本次只读检查得到当前 Git HEAD：

```
0f8b81d
```

P0 当时工作区存在两份已删除的跟踪文件。用户在 P4 恢复了第二份，依赖检查已通过。第一份保留用户删除状态。

```
desktop/README.md
desktop/yue-source.json
```

其中 check_desktop_dependencies.py:78 (scripts/check_desktop_dependencies.py#L78) 会直接读取 `desktop/yue-source.json`。

两个删除均未暂存，Git 历史没有记录删除原因。`README.md` 是部分过时的开发说明。`yue-source.json` 是实际参与校验的来源记录，缺失导致原命令失败。用 HEAD 中的原始记录单独对照，依赖图与源码摘要均匹配。两份文件保持原状，未重新生成摘要。

### Android 全量测试数量

当前资料存在明显阶段差异。

| 来源                                | 测试记录                                |
| ----------------------------------- | --------------------------------------- |
| 项目早期 AGENTS 记录                | 153 项文字/UI，4 项图片                 |
| 105 交接文档                        | 历史 216 项发现，3 项失败，脚本预期 211 |
| 当前 `verify_android_transport.ps1` | **219 项文字/UI，7 项图片**             |
| 本轮设备实测 | 文字/UI 发现 236 项，223 通过、3 失败、10 跳过。图片独立执行，4 通过、1 失败、2 跳过 |

当前脚本还会单独统计跳过用例。

因此，不能直接沿用历史通过数量作为本次基线。必须按当前源码、测试选择器和实际执行结果记录。

------

## 13.2 阶段 A：升级前完整基线

以下为升级前后应复用的命令。实际参数、前台条件、重跑结果和未覆盖项见 [108 基线记录](108-desktop-input-actions-baseline.md)。

### Windows 常规回归

在 `desktop/` 下运行：

```
cargo test --workspace --all-targets --locked

cargo clippy --workspace --all-targets --locked -- -D warnings

cargo fmt -p sayin-desktop -p sayin-receiver -p sayin-pairing -p sayin-transport -- --check

cargo build --workspace --locked
```

### 当前动作账本专项

```
cargo test -p sayin-receiver --lib --locked unverified_clear_keeps_reception_open_and_recovers_without_review

cargo test -p sayin-receiver --lib --locked unverifiable_clear_result_stays_bound_to_its_clear_request

cargo test -p sayin-receiver --lib --locked submitted_action_is_bound_to_its_ticket_and_uncertainty_requires_local_review
```

### 原生 Win32 与 UIA 夹具

```
cargo run -p sayin-receiver --example clear_target_fixture --locked
```

记录：

- 原生 EDIT 读写；
- 同窗口切框；
- 密码与只读拒绝；
- SetValue 撤销丢失；
- UIA 超时后延迟生效；
- Enter 提交与换行差异。

### 现有前台专项

每个前台用例独立运行，使用合成输入和临时窗口。

```
cargo test -p sayin-transport --test network --locked generic_input_actions_use_the_focused_field -- --ignored

cargo test -p sayin-transport --test network --locked clear_target_uses_the_focused_edge_edit -- --ignored

cargo test -p sayin-transport --test network --locked clear_target_uses_the_focused_notepad3_document -- --ignored

cargo test -p sayin-transport --test network --locked clear_target_uses_authenticated_control_and_durable_receipts -- --ignored

cargo test -p sayin-transport --test network --locked astragram_preflight_uses_the_focused_composer -- --ignored
```

Edge 专项还需覆盖：

```
focus
edit
intercept
intercept_delete
password
read_only
post_delete_focus
```

Notepad3 专项还需覆盖：

```
focus
edit
read_only
empty
```

AstraGram 默认仅运行不会实际发送消息的预检。任何真实消息发送都需要针对该次测试单独授权。

------

### Android 与仓库检查

从仓库根目录执行：

```
python scripts/check_i18n.py

python scripts/check_desktop_dependencies.py

.\scripts\gradle.ps1 --version

.\scripts\gradle.ps1 :app:assembleDebug :app:testDebugUnitTest :app:lintDebug

.\scripts\verify_pairing_qr.ps1
```

核对项目指定的 Temurin JDK 25.0.5+8 和实际 Gradle Launcher / Daemon JVM。

### Android 双端完整回归

确认设备解锁，并使用实际设备序列号。

```
.\scripts\verify_android_transport.ps1 `
    -DeviceSerial $deviceSerial `
    -FullSuite
```

当前脚本的 FullSuite 包含独立身份的图片测试。

另外运行以下定向回归，独立记录关键链路的结果：

```
.\scripts\verify_android_transport.ps1 `
    -DeviceSerial $deviceSerial `
    -TransportOnly

.\scripts\verify_android_transport.ps1 `
    -DeviceSerial $deviceSerial `
    -MissingReceipt

.\scripts\verify_android_transport.ps1 `
    -DeviceSerial $deviceSerial `
    -TransportOnly -HotTargets

.\scripts\verify_android_transport.ps1 `
    -DeviceSerial $deviceSerial `
    -TransportOnly -PairReplacement

.\scripts\verify_android_transport.ps1 `
    -DeviceSerial $deviceSerial `
    -ImageBatch

.\scripts\verify_android_transport.ps1 `
    -DeviceSerial $deviceSerial `
    -Lan
```

真实 LAN 发现和回执专项需提前构建对应夹具。

在 `desktop/` 下：

```
cargo build --locked -p sayin-transport --example discovery_fixture

cargo build --release -p sayin-receiver --example native_input_fixture -p sayin-transport --example android_fixture --features sayin-transport/receipt-replay-fixture --locked
```

从仓库根目录，复用本轮已安装的隔离测试包：

```
.\scripts\verify_android_discovery.ps1 `
    -DeviceSerial $deviceSerial -SkipInstall

.\scripts\verify_android_discovery.ps1 `
    -DeviceSerial $deviceSerial -Lan -SkipInstall

.\scripts\verify_lan_receipts.ps1 `
    -DeviceSerial $deviceSerial -SkipInstall

.\scripts\verify_lan_ordering.ps1 `
    -DeviceSerial $deviceSerial -SkipInstall
```

条件具备时执行双手机互斥、切换和撤销专项。

实际日常 Debug 包按项目要求覆盖安装：

```
adb -s $deviceSerial install -r android/app/build/outputs/apk/debug/app-debug.apk
```

隔离测试使用 `seeyuer.sayin.imagetest`，不使用日常身份进行破坏性故障测试。

------

## 13.3 阶段 B：重构前新增缺陷复现测试

完整旧基线记录完成后，先补充能够在旧代码上复现问题的测试。

| 编号 | 场景                             | 当前预期问题           |
| ---- | -------------------------------- | ---------------------- |
| B01  | TextPattern-only 可编辑框        | 被拒绝或无法读取       |
| B02  | 无 Win32 光标的 Electron 编辑框  | 可能误判为非输入框     |
| B03  | 纯内嵌图片                       | 返回已空               |
| B04  | 外部附件＋空文字                 | 清空或部分提交被拒绝   |
| B05  | AstraGram 空白文字＋附件         | `SUBMIT_EMPTY`         |
| B06  | Ctrl+A 被拦截且没有选区 Provider | 可能误删单个字符       |
| B07  | 密码属性访问失败                 | 弱证据路径可能继续执行 |
| B08  | UIA 长时间阻塞                   | 超出预览等待预算       |
| B09  | 同窗终端切换活动窗格             | 旧目标仍可能执行       |
| B10  | 非活动设备发起预检               | 可能使有效动作失效     |
| B11  | 清空未知后替换配对               | 可能永久阻塞           |
| B12  | 普通 query 查询动作 UUID         | 回执类型不一致         |
| B13  | 动作执行线程 panic               | 可能影响共享输入线程   |

P2 在真实现代控件验证 IsPassword 未实现、受限选区降级及普通 IME 未知的行为。慢速、缺属性、缺 Pattern、异常和迟到响应使用单元测试 Mock，不增加自制 COM Provider。

[P2 实测与复跑记录](109-desktop-input-actions-p2.md) 已覆盖 B01 至 B13 的验证入口。测试记录旧版行为，缺陷尚未修复。B02 在本机 Electron 上有反例，现代控件的 `IsPassword=NotSupported` 仍缺真实样本。

------

## 13.4 阶段 C：新增 Windows 单元测试

### 聚焦与内容读取

- ValuePattern-only；
- TextPattern-only；
- 双 Pattern；
- Value 返回空，但 TextPattern 有对象；
- Edit 和 Document；
- 无 NativeWindowHandle 的控件；
- 跨进程宿主；
- 控件销毁重建；
- UIA RuntimeId 变化；
- 控件只读属性为 mixed / unsupported；
- 密码框禁止调用正文读取；
- 密码属性明确为真、为假、NotSupported、查询异常和 Win32 密码信号分别断言；
- 单调时钟下签发后 59.999 秒、60 秒及过期后确认，过期与目标失效零写入；
- 缺少选区能力时明确确认才发一次按键序列，校验失败时不发删除键；
- 输入法活动组合；
- 无 TextEditPattern；
- 读取失败和超时；
- 超时后迟到结果；
- Provider 崩溃后恢复。

### 内容边界

```
0 字符
1 字符
299 字符
300 字符
301 字符
65,536 UTF-16 单元
超出本地校验上限
```

同时覆盖：

- 中文；
- English；
- Emoji；
- ZWJ 组合表情；
- 中英文混排；
- 多行；
- 纯空格；
- `U+FFFC`；
- 多个内嵌对象；
- 图文混排；
- 附件数量超过检查上限；
- 仅修改第 301 字之后的内容。

最后一项必须证明截断预览不会削弱完整内容检查。

### 按键和执行

- Ctrl+A 全部成功；
- 仅部分按键插入；
- Enter Down 成功、Up 失败；
- Backspace 未被发送；
- 用户按住修饰键；
- 全选失败；
- 选区仅覆盖局部；
- 删除后失焦；
- 删除后延迟读回；
- 清空成功仍保持原生撤销；
- 不自动补发第二次操作。

------

## 13.5 阶段 D：新增真实 Windows 前台夹具

建议新建统一的 `input_action_fixture`，由被测程序之外的独立进程创建一次性窗口。

新夹具只覆盖以下原生场景。

| 控件                  | 验证目的             |
| --------------------- | -------------------- |
| 单行 EDIT             | 清空、撤销、提交     |
| 多行 EDIT             | Enter 产生一次换行   |
| RichEdit              | 多行、格式、内嵌对象 |
| 原生密码框            | 零正文读取           |
| 只读框                | 零写入               |
| 拦截 Ctrl+A 的字段    | 不误删               |
| 拦截 Backspace 的字段 | 不虚报成功           |
| 双编辑器窗口          | 同窗切换和内容修改   |

复用现有自绘用例。慢速与残缺 Provider 用 Mock，内嵌图片复用 RichEdit，外部附件和终端分别用独立测试页和真实应用验证。

夹具独立记录：

- 接收到的实际按键；
- 原文和结果；
- 图片对象数量；
- 提交事件次数；
- 原生撤销结果；
- 相邻输入框变化；
- 预检是否发生正文访问。

必须用目标进程的实际观察结果验证，不能只检查 SayIn 自己返回的回执。

------

## 13.6 阶段 E：Android 新 UI 与状态测试

按照你提供的 HTML 八个画板建立对应 Compose 测试。

| 场景         | 验收要求                  |
| ------------ | ------------------------- |
| 普通短文本   | 最多三行、正文正确        |
| 图文混排     | 两行、显示对象胶囊        |
| 纯内嵌对象   | 无文字仍有有效卡片        |
| 超长正文     | 展开、收起、300 字提示    |
| Empty        | 未检测到文字，允许提交    |
| Password     | 无正文、锁图标、保护行为  |
| Unavailable  | 正确显示降级和操作范围    |
| 直接执行反馈 | 不再询问、Toast、长按恢复 |

另外覆盖：

- 默认每次确认；
- 勾选后取消；
- 勾选后确认；
- 长按恢复确认；
- 长按取消；
- 清空与提交偏好相互独立；
- 普通动作免确认时不回传正文；
- 普通应用间切换或缺少 TextEditPattern 时免确认仍生效，同一请求中切框则拒绝；
- 受限清空须当次确认并反馈 requested，取消零写入；
- 终端仍要求明确确认；
- 断线、暂停、切换电脑；
- 点击确认后立即关闭弹窗；
- 重复点击；
- 超时后的迟到响应；
- 手机进程重启；
- 横竖屏切换；
- 暗色、亮色；
- 简体中文、English；
- 大字号和窄屏；
- 无障碍操作。

同时验证正文不会进入：

- SharedPreferences；
- DataStore；
- Room；
- 手机草稿；
- 撤销栈；
- 消息历史；
- 保存的界面实例状态；
- 日志及诊断信息。

------

## 13.7 阶段 F：真实应用兼容性矩阵

真实应用需要区分具体控件和版本。

| 应用                 | 重点场景                         |
| -------------------- | -------------------------------- |
| Windows 记事本       | 普通、多行、撤销                 |
| Notepad3             | Scintilla 文档、只读、撤销       |
| Edge                 | input、textarea、contenteditable |
| Chrome               | 网页表单、富文本、附件           |
| 微信                 | 文字、纯图片、图文混排           |
| QQ                   | 文字、图片、附件                 |
| Telegram / AstraGram | 不同 Enter 配置、纯图片          |
| Discord              | Electron、外部附件               |
| ChatGPT 类网页       | 外挂图片、空文字、提交           |
| VS Code              | 编辑器、搜索框、内嵌终端         |
| Windows Terminal     | PowerShell、CMD、WSL、多窗格     |
| 传统控制台           | PowerShell 7、CMD                |
| 第三方终端           | 本机实际可用的终端               |

真实聊天提交只在用户明确授权的独立测试会话内进行。

终端只使用可观察、无副作用的合成测试输入，避免对用户现有命令或正在运行的程序触发操作。

------

## 13.8 阶段 G：升级后的核心功能全量回归

在所有新增测试通过后，重新执行阶段 A 的全部基线，并执行新增测试。

需要重点保证：

- 普通短文字发送；
- Unicode 中英文和 Emoji；
- 长文本快速粘贴；
- 发送选中；
- 自动发送；
- 图片粘贴；
- 图片保存；
- 复制图片文件路径；
- 批量图片；
- 图片与文字顺序；
- 断线恢复；
- 地址发现；
- 主动暂停；
- 切换活动设备；
- 配对替换；
- 文字和图片 Outbox；
- 历史记录；
- 未知收据本地核对；
- 进程崩溃恢复；
- 旧回执乱序；
- 不重复输入。

当前已有的真实 Windows 前台测试应改写为新契约下的对应验收，保留相同或更严格的行为断言。

------

## 13.9 性能验证

建议记录以下指标的升级前后分布。

| 指标             | 建议验收目标         |
| ---------------- | -------------------- |
| UIA 预览等待     | 150ms 调用方上限     |
| 正常预览耗时     | 记录 p50、p95、p99   |
| 弹窗点击至显示   | 记录手机端真实耗时   |
| 确认至按键提交   | 记录双端耗时         |
| 清空至原控件读回 | 分控件统计           |
| UIA 超时后的恢复 | 后续请求可以正常处理 |
| 持续超时资源占用 | 线程数、句柄数有界   |
| 普通文字发送延迟 | 与重构前同条件对比   |
| 图片发送延迟     | 与重构前同条件对比   |
| 重复提交         | 目标执行次数最多一次 |
| 密码字段正文回传 | 必须为零             |

150ms 为预览设计预算。旧版仅取得普通发送接口至回执、桌面执行和切换目标的 100 次实测分布，见 [108 基线记录](108-desktop-input-actions-baseline.md)。点击计时夹具启动失败，不能用接口计时替代点击耗时。

------

# 十四、建议实施顺序

| 阶段 | 内容                    | 完成条件                                          |
| ---- | ----------------------- | ------------------------------------------------- |
| P0   | 环境与工作区核对        | 明确现有删除文件、依赖和可用设备                  |
| P1   | 旧版本完整基线          | 记录所有通过、失败、跳过及真实应用证据            |
| P2   | 缺陷复现与新夹具        | 确认现有根因和稳定复现方式                        |
| P3   | Windows 焦点与 UIA 重构 | 多 Pattern、密码保护、超时测试通过                |
| P4   | 快照和图片对象能力      | 四态快照及 300 字截断验证通过                     |
| P5   | 通用清空与提交          | 真实 Win32、Edge 等前台夹具通过                   |
| P6   | 终端支持                | Windows Terminal、PowerShell、CMD、嵌入式终端专项 |
| P7   | 协议与账本重构          | 单次执行、断线、重启、配对替换验证通过            |
| P8   | Android 状态与新弹窗    | HTML 八态、免确认、长按、双语测试通过             |
| P9   | 双端全量回归            | 文字、图片、连接恢复及真实前台行为通过            |
| P10  | 清理及交付              | 删除废弃代码，完成 Debug 覆盖安装和验证记录       |

P3 至 P8 可以按照测试驱动方式逐层替换，最终不保留两套生产实现或兼容分支。

------

# 十五、最终推荐方案

综合现有源码、项目历史实测和五个参考库，我建议本次按以下方向定稿。

### 直接确定的重构方向

- 删除 `clear_target` 命名体系。
- 删除 AstraGram 硬编码按钮分支。
- 删除手动 PSReadLine 文件邮箱集成。
- 删除旧版动作协议与独立轮询。
- 删除逐字节 Scintilla 摘要读取。
- 统一 UIA、Win32、SendInput 能力模型。
- 支持 TextPattern-only 编辑控件。
- 新增 300 字内容快照和 150ms 预览等待预算。
- 支持内嵌图片对象检测。
- 删除 `already_empty` 预检阻断。
- 允许纯图片、纯附件、空文字提交。
- 采用你提供的 Android 四模块新弹窗，沿用 SayIn 配色。
- 支持分动作“不再询问”和长按恢复确认。
- 保留必要的持久收据、目标复核及去重机制。

### 需要明确接受的能力取舍

| 决策                   | 我的推荐                                         |
| ---------------------- | ------------------------------------------------ |
| 密码框                 | 永不读取，拒绝实际远程清空和提交                 |
| 缺少选区能力           | 可编辑目标明确确认后允许 Ctrl+A 与 Backspace，返回 requested |
| 外挂图片删除           | 不承诺通用清空                                   |
| 普通提交               | 统一一次 Enter                                   |
| AstraGram 原生发送按钮 | 移除，接受提交语义随应用设置变化                 |
| 终端预览               | 默认不读取                                       |
| 无脚本终端清空         | 已验证终端输入表面上明确选择一次 Esc 或 End → Ctrl+U |
| 终端提交               | 每次明确确认一次 Enter，纯第三方终端按 8.5 节允许主窗口绑定 |
| 终端免确认             | 不允许                                           |
| UIA 依赖               | 暂不引入参考库，集中封装现有 Windows API         |
| Scintilla              | 验证通用替代能力后确定是否保留必要的原生控件支持 |

我认为该方案能够显著减少应用特判和重复状态，同时更准确地处理现代输入控件、纯图片、附件和终端。

**最重要的架构变化，是让内容预览成为辅助用户决策的独立能力，让实际操作依据目标控件具备的能力执行。** 这样才能同时改善兼容性、操作体验和执行正确性。

------

### 官方 API 核对资料

- [Microsoft · UI Automation 线程模型](https://learn.microsoft.com/en-us/windows/win32/winauto/uiauto-threading)
- [Microsoft · GetCurrentPropertyValueEx](https://learn.microsoft.com/en-us/windows/win32/api/uiautomationclient/nf-uiautomationclient-iuiautomationelement-getcurrentpropertyvalueex)
- [Microsoft · TextRange GetText](https://learn.microsoft.com/en-us/windows/win32/api/uiautomationclient/nf-uiautomationclient-iuiautomationtextrange-gettext)
- [Microsoft · TextRange GetChildren](https://learn.microsoft.com/en-us/windows/win32/api/uiautomationclient/nf-uiautomationclient-iuiautomationtextrange-getchildren)
- [Microsoft · SendInput](https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-sendinput)
- [Microsoft · EM_REPLACESEL](https://learn.microsoft.com/en-us/windows/win32/controls/em-replacesel)
- [Microsoft · Console Input Buffer](https://learn.microsoft.com/en-us/windows/console/console-input-buffer)
- [Microsoft · Windows Terminal Shell Integration](https://learn.microsoft.com/en-us/windows/terminal/tutorials/shell-integration)
- [Microsoft · PSReadLine Functions](https://learn.microsoft.com/en-us/powershell/module/psreadline/about/about_psreadline_functions)

**实际交付与验证范围**　参见 [P10 交付记录](117-desktop-input-actions-p10.md)。
