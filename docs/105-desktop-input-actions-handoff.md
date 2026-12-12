# 105 清空电脑输入框与提交电脑输入交接

更新于 2026-12-12。本文记录当前 Android 和 Windows 实现、已有验证、已知缺陷及接手顺序。两项动作随当前焦点选择策略，支持范围取决于 Windows 能取得的控件信息。文中的「提交电脑输入」是手机界面上用于发送电脑输入框现有内容的操作。 [96 清空设计与实测](96-android-clear-target-input-design.md) · [104 输入框操作设计与实测](104-android-desktop-input-actions-design.md#13-实施与验证记录)

## 1. 功能与使用

| 功能 | 对电脑做什么 | 适用目标 | 完成时能确认什么 |
| --- | --- | --- | --- |
| 清空电脑输入框 | 删除当前焦点输入框里已有的内容 | 通过 UI Automation（UIA）或 Win32 光标识别的输入框、Scintilla 编辑区、显式启用集成的传统控制台 PowerShell 7 | `cleared` 表示原控件读回为空。无法读回的输入框收到 `clear_requested_unverified`，需在电脑核对实际内容 |
| 提交电脑输入 | 对焦点输入框已有内容触发一次应用提交操作 | 已识别的 AstraGram 聊天编辑区使用原生发送按钮。通过探测的其他文本框及识别到的终端窗口使用一次 Enter | `submit_requested_unverified` 表示按钮调用返回成功或按键已提交给 Windows，执行后的目标复核通过。消息是否发出、命令是否执行由目标应用决定 |
| 普通发送 | 将手机草稿的文字写到电脑当前光标 | 沿用普通输入链路 | 回执说明系统已接收输入事件 |

1. 启动支持对应能力的 Windows SayIn，连接已配对的手机并保持接收开启。在 Android 进入 **设置 → 草稿区 → 首页 → 底部工具栏**，显示「清空电脑输入框」或「提交电脑输入」。两项默认隐藏。首页使用 IconKit Custom 的 `desktop-input-clear` 和 `desktop-input-enter`。
2. 在电脑上聚焦目标输入框。提交前完成输入法候选上屏，并核对要提交的内容。Enter 的含义由应用决定：聊天和单行表单通常是发送/提交，多行编辑器是换行，终端是执行命令。
3. 在手机说话页点相应工具，等待确认面板显示目标应用和可执行状态。核对后点「清空」或「确认提交」。切换目标、编辑原内容或票据过期时，重新打开工具发起预检。
4. 手机草稿及其撤销栈与这两项电脑动作独立。清空后的恢复由目标应用自己的撤销功能决定。提交结果为未知时，先在电脑确认，再决定后续操作。

PowerShell 需在 PowerShell 7 运行 `pwsh -NoProfile -File .\scripts\Enable-SayInClearTarget.ps1 -Launch`（从仓库根目录执行），打开普通权限的传统控制台。也可在符合条件的控制台中省略 `-Launch` 启用当前会话。要求 PSReadLine 2.4.5 或更新版本，控制台仅附着单个 PowerShell 进程，关窗后集成结束。此入口处理尚未执行的命令缓冲区。 [脚本](../scripts/Enable-SayInClearTarget.ps1)

## 2. 按端接手

| 层 | 文件 | 负责的工作 |
| --- | --- | --- |
| Android 工具栏与设置 | [DraftTools.kt](../android/app/src/main/java/seeyuer/sayin/ui/DraftTools.kt)、[DraftSettings.kt](../android/app/src/main/java/seeyuer/sayin/ui/settings/DraftSettings.kt) | `clear_target`、`submit_target` 两个设置 ID，默认隐藏、排序和图标 |
| Android 入口与面板 | [SpeakPage.kt](../android/app/src/main/java/seeyuer/sayin/ui/SpeakPage.kt)、[ClearTargetSheet.kt](../android/app/src/main/java/seeyuer/sayin/ui/ClearTargetSheet.kt) | 生成请求 UUID，显示本次预检应用，控制确认、过期、取消与反馈 |
| Android 状态与连接 | [ClearTarget.kt](../android/app/src/main/java/seeyuer/sayin/data/ClearTarget.kt)、[SayInRepository.kt](../android/app/src/main/java/seeyuer/sayin/data/SayInRepository.kt) | `DesktopInputAction` 区分两项动作。读取能力、发送帧、处理回执、恢复待查询请求 |
| Windows WSS 接入 | [server.rs](../desktop/crates/transport/src/server.rs)、[server/clear_target.rs](../desktop/crates/transport/src/server/clear_target.rs) | 广播能力，认证后按帧分发、映射状态与原因。文件名保留 `clear_target`，同时处理提交 |
| Windows 接收核心 | [protocol.rs](../desktop/crates/receiver/src/protocol.rs)、[worker.rs](../desktop/crates/receiver/src/worker.rs)、[ledger.rs](../desktop/crates/receiver/src/ledger.rs) | `TargetAction` / `Operation`、票据、串行执行位、持久回执、去重、崩溃恢复和本地核对 |
| Windows 焦点输入框探测 | [windows_field.rs](../desktop/crates/receiver/src/windows_field.rs) | 两项动作共用：判定焦点是否为文本输入框，绑定原生焦点与 UIA 元素身份，可读时读内容摘要，查询输入法组合态 |
| Windows 清空策略 | [windows_clear.rs](../desktop/crates/receiver/src/windows_clear.rs)、[windows_clear_edit.rs](../desktop/crates/receiver/src/windows_clear_edit.rs)、[windows_clear_scintilla.rs](../desktop/crates/receiver/src/windows_clear_scintilla.rs) | 根据实际焦点分派到 PSReadLine、Scintilla 或通用文本输入框 |
| Windows 提交策略 | [windows_submit.rs](../desktop/crates/receiver/src/windows_submit.rs)、[windows_input.rs](../desktop/crates/receiver/src/windows_input.rs) | AstraGram 原生发送按钮，其他输入框和终端的单次 Enter，执行前后复核，以及共享 Win32 前台和焦点校验 |
| Android 文案 | [英文资源](../android/app/src/main/res/values/strings.xml)、[简体中文资源](../android/app/src/main/res/values-b+zh+Hans/strings.xml) | 区分清空已证实、清空已发送待核对、提交已触发、目标变化、输入法组合中与未知结果 |

## 3. 一次动作怎样执行

```mermaid
sequenceDiagram
    participant A as Android
    participant N as Windows WSS
    participant L as 接收协调线程与账本
    participant T as Windows 目标控件
    A->>N: prepare 携带 ref
    N->>L: 核对当前接收范围和活动设备
    L->>T: 预检控件与内容
    L-->>A: ready、应用名、短期票据
    Note over A: 用户确认并先落盘待查询 ID
    A->>N: 确认帧携带同一 ref 和 ticket
    N->>L: 校验票据并持久化 executing
    N-->>A: 回执 executing
    L->>T: 输入线程复核并执行一次
    L->>L: 收到执行结果后持久化终态
    loop 等待终态时查询
        A->>N: query 携带原 ref
        N->>L: 按配对身份查询
        N-->>A: 当前持久回执
    end
```

- **预检**。桌面确认当前 WSS 会话已授权、设备处于活动状态、接收已启用且无待核对阻断，记录 `state_rev` 和暂停代次。专用探测线程完成控件探测后，协调线程再次核对这些状态，再把目标快照与随机票据写入接收器唯一的内存槽。票据绑定会话、动作、请求 UUID、控制修订和暂停代次。桌面票据从探测完成起有效 15 秒。新的预检清理当前票据，探测完成后重新签发。面板以预检响应里的应用名为准。
- **确认**。手机校验 `ReceptionScope`、面板状态与到期时间，先把待查询请求写入私有 `clear_target_requests`，再发出确认帧。存储键为 `hostId/pairId`，值为清空的 UUID 或提交的 `submit:<UUID>`。票据留在内存，正文留在电脑控件内。关闭确认前的面板会丢弃手机本次确认。确认已经发出时，关面板不能撤销电脑端操作。
- **执行**。桌面先核对是否已有相同请求的回执，再匹配并消费有效票据。已有输入工作或待处理队列会阻止动作开始。文字、图片、清空与提交共用输入执行位。SQLite 账本先持久化 `executing`，输入线程随后核对连接、暂停代次、期限及目标，最后执行一次。实际按键或原生调用完成后，协调线程持久化终态再供查询。两项动作无正文载荷，独立于文字 Outbox 和用户消息历史。
- **去重与恢复**。账本按配对和请求 UUID 查找动作回执。清空与提交使用各自的 HMAC 域保存票据指纹。清空成功类回执的 method 为 `clear_target`（读回证实）或 `clear_target_unverified`（按键已提交、无法读回），二者都归属清空动作。原动作、原 UUID 和匹配票据的重复确认只得到已有回执，动作或票据冲突会拒绝。电脑重启后，未确定的执行收据进入 `uncertain`。手机预检等候 5 秒，执行阶段每约 450 ms 查询一次，5 秒未拿到确定结果时显示未知。重连或进程重启后从原配对查询同一动作和 UUID。

源代码入口为 `prepareDesktopInput`、`commitTargetClear`、`recoverTargetClear`、`prepare_target_action`、`commit_target_action` 及账本的 `begin_target_action`。 [Android 仓库](../android/app/src/main/java/seeyuer/sayin/data/SayInRepository.kt) · [接收线程](../desktop/crates/receiver/src/worker.rs) · [账本](../desktop/crates/receiver/src/ledger.rs)

## 4. 协议与回执

消息沿用认证后的固定证书 WSS，`v` 为 3，帧携带当前 `session_id`。下表字段为线上名称，`ref` 是客户端生成的请求 UUID。查询时使用当前会话 ID 和原 `ref`。

| 阶段 | 清空 | 提交 | 动作字段 |
| --- | --- | --- | --- |
| 能力声明 | `input.clear.v1` | `input.submit.v1` | 服务端在 `welcome` 中声明。具体目标能力由预检确认 |
| 预检 | `input.clear.prepare` | `input.submit.prepare` | `ref` |
| 确认 | `input.clear` | `input.submit` | 原 `ref`、`ticket` |
| 查询 | `input.clear.query` | `input.submit.query` | 原 `ref` |
| 响应 | `input.clear.result` | `input.submit.result` | `ref`、`status`，按状态附带其他字段 |

| 线上状态 | 手机行为与接手时的判断 |
| --- | --- |
| `ready` | 收到 `application`、`ttl_ms`、`ticket`，允许用户确认。手机使用单调时钟显示有效期，实际过期由电脑裁定 |
| `already_empty` | 预检发现已空，无票据。AstraGram 的空白文本也按空处理 |
| `executing` | 已记录执行，等待查询终态 |
| `cleared` | 原目标已读回为空。手机短暂显示结果后收起面板 |
| `clear_requested_unverified` | 「已发送清空操作，此输入框无法读回内容，请在电脑上核对」。发送 Backspace 前复核了焦点，Windows 接收了按键事件。实际清空结果未知 |
| `submit_requested_unverified` | 「已触发发送，请在电脑上核对结果」。原生按钮调用返回成功或 Windows 接收了 Enter，执行后目标复核通过。应用级结果需独立观察 |
| `rejected` | 查看 `reason`。可能是目标或票据变化、接收关闭、执行位占用、受保护控件、焦点不是输入框（`CLEAR_NO_INPUT`/`SUBMIT_NO_INPUT`）、输入法正在组合（`*_IME_COMPOSING`），或其他拒绝原因 |
| `uncertain` | 结果不明。清空反馈后收起面板，原清空回执保留，文字和图片可继续接收。提交的未知执行进入电脑本地核对，禁止自动重试 |
| `not_found` | 该配对下查不到对应回执，手机显示未知并结束本条待查记录。以电脑实际结果为准 |

手机端显示的 `Unknown` 还可能来自查询超时或连接中断，此时可能仍有待查记录。桌面账本的 `uncertain` 表示执行侧无法判定结果。清空的通用输入框策略可能先改变选区再因核对失败拒绝删除，`rejected` 不能统一解释为目标界面完全无变化。旧 `key_enter` 已从能力声明移除，账本拒绝通用 `submit` 中的按键与目标动作请求。 [协议分发](../desktop/crates/transport/src/server/clear_target.rs) · [Android 回执处理](../android/app/src/main/java/seeyuer/sayin/data/SayInRepository.kt)

## 5. Windows 目标策略

### 焦点输入框判定

两项动作共用 [windows_field.rs](../desktop/crates/receiver/src/windows_field.rs) 判定「当前焦点是不是文本输入框」，只读不写：

1. 前台窗口与 Win32 焦点 HWND 通过既有的会话、桌面、完整性与修饰键检查。
2. UIA 焦点元素须已启用、具键盘焦点、不在屏外，并归属该窗口。密码框直接拒绝；`Edit` 类型且 Value 只读的拒绝为只读。归属不一致或 UIA 不可用时不信任 UIA，只作缺失处理。
3. 有可写 `ValuePattern`，或焦点控件持有 Win32 光标（`GUITHREADINFO.hwndCaret` 属于焦点 HWND 或其子窗口），才进入通用文本框路径。两者均缺失时返回 `*_NO_INPUT`。浏览器首次查询可能才建立无障碍树，遇到 `NoInput` 时按 40 ms 间隔重试，重试窗口为 600 ms。
4. 身份为原生焦点 HWND、UIA 进程与 RuntimeId、是否可读。光标只作为输入证据，不进身份，因为选中文本时光标可能隐藏。可写 Value 是唯一的内容读取来源，读取上限 65,536 个 UTF-16 单元，摘要用每张票据独立的随机密钥。
5. 有 `TextEditPattern` 且报告活动组合时拒绝为 `*_IME_COMPOSING`。没有该模式的提供器无法判定组合态，由确认面板提示用户先上屏。

### 清空电脑输入框

| 策略 | 预检和执行 | 失败边界 |
| --- | --- | --- |
| 可读回且可核对选区的文本框 | 预检读值，空值回报 `already_empty`。执行时核对原身份和摘要，发 `Ctrl+A`。有 `TextPattern` 时比对选区全文。约 200 ms 仍未证实则调用该控件的 `DocumentRange.Select()` 一次，约 700 ms 仍未证实时停止在删除之前。复核焦点后发 Backspace，原元素读回为空才回报 `cleared` | 密码和已识别的只读控件在读值前拒绝。未证实全选时回报 `clear_selection_failed`。删除键已发出时，在约 600 ms 的读回窗口内无法证实为空就回报未知 |
| 可读回但无选区提供器的文本框 | 绑定原值摘要。先发 `Ctrl+A`，复核焦点后发 Backspace，再通过原元素读回 | 缺少 `TextPattern` 时跳过选区核对。应用拦截或重定义全选时，可能只删部分内容，并回报未知 |
| 无法读回的文本输入框 | 由 Win32 光标提供焦点输入证据。执行时复核原生焦点和可用的 UIA 元素，依次发 `Ctrl+A` 和 Backspace，回报 `clear_requested_unverified` | 同一输入框改字无法发现。Ctrl+A 若未全选，Backspace 可能只删一个字符。结果须在电脑上核对 |
| Scintilla | 通过原焦点 HWND、进程创建时间和文档身份锁定编辑区。用带超时的标量消息读回并检查原文摘要、可写与可撤销状态，通过 `SCI_DELETERANGE` 清掉原文范围。按原句柄和文档身份读回 | Notepad3 已实测。跨进程读回有 64 KiB 上限和时限，消息超时或读回不明确时保留未知结果 |
| PSReadLine | 传统控制台显式启用脚本，Windows 接收器与编辑线程通过 `%LOCALAPPDATA%\SayIn\ClearTarget` 本机交换。用锁、租约和编辑器票据约束窗口、期限与缓冲区内容。满足条件后由 PSReadLine `Replace` 并读回 | Windows Terminal、管理员 Shell 及未启用集成的控制台拒绝。目录用于本机协作，命令正文留在对应编辑器 |

终端的命令行属于其中运行的程序，没有通用的清空按键：`Esc` 在部分 TUI 中表示中断，`Ctrl+C` 会中止命令，`Ctrl+A` 在 bash 是行首。因此 Windows Terminal 与未启用集成的传统控制台继续拒绝清空，而不是猜按键。IDE 内嵌终端的焦点通常是辅助文本框，可能被判为可读的空输入框而回报已空，同属这一边界，尚未实测。

可读回输入框和 Scintilla 删除后的读回都绑定原目标。删除之后的焦点转移本身不会令原控件的有效空值被判成未知。跨进程检查与按键分发之间依然有时序窗口。UIA 只用于读值、读选区、读回和请求选区，不写入内容。 [96 真实应用验证和恢复交互](96-android-clear-target-input-design.md#10-edge-网页输入框与-notepad3-验证)

### 提交电脑输入

1. **AstraGram 原生按钮**。前台为 `AstraGram.exe` 且焦点在已识别的聊天编辑区时，`messageInput` 须可读、可写、非保护且含非空白文字，同一编辑区有唯一可见、启用的 `sendButton` 并提供 `InvokePattern`。预检绑定窗口、焦点 HWND、编辑控件、编辑区与按钮的运行时身份及内容摘要，执行前整条关系复核后调用一次按钮。焦点在 AstraGram 其他输入框（如搜索框）时按下面的 Enter 策略处理。
2. **文本输入框的 Enter**。其他前台应用按上节判定焦点输入框。通用策略允许空框，可读时绑定内容摘要。执行前复核原生焦点、UIA 元素、内容摘要和输入法组合态，通过后发一次 Enter。
3. **终端的 Enter**。前台窗口类为传统控制台 `ConsoleWindowClass` 或 Windows Terminal `CASCADIA_HOSTING_WINDOW_CLASS` 时，命令行内容不可读，只绑定前台窗口身份，复核后发一次 Enter，相当于执行当前命令行。同一窗口内切换标签或窗格无法区分。
4. 执行前复核失败回报 `rejected`，例如 `submit_target_changed` 或 `submit_ime_composing`。Enter 释放未确认、操作后目标复核失败，或原生按钮调用返回错误时，回报 `uncertain` 并进入电脑本地核对。Windows 接收 Enter 或原生调用返回成功，且执行后复核通过时，回报 `submit_requested_unverified`。

Enter 的语义由目标应用决定，可能是发送、提交表单、换行、输入法上屏，或执行终端命令。当前确认面板用同一段文案说明 Enter 和原生按钮两种可能，结果统一显示「已触发发送，请在电脑上核对结果」。终端回显或聊天送达需要查看电脑端。 [Windows 提交实现](../desktop/crates/receiver/src/windows_submit.rs) · [手机文案](../android/app/src/main/res/values-b+zh+Hans/strings.xml) · [104 AstraGram 实测](104-android-desktop-input-actions-design.md#astragram-原生提交)

## 6. 排查顺序

| 现象 | 先检查 |
| --- | --- |
| 手机找不到工具 | 两个工具是否已在底部工具栏启用。确认电脑正在运行包含相应 capability 的版本 |
| 面板有工具，确认按钮不可用 | 检查配对、活动设备、接收暂停与输入占用。核对焦点是否在文本框内，屏幕是否锁定。`*_NO_INPUT` 表示焦点不在输入框（无可写 Value 也无光标），`*_IME_COMPOSING` 表示输入法尚未上屏 |
| 手机显示清空已发送待核对 | 该输入框没有可读内容提供器。Windows 已接收按键，实际输入框是否清空要在电脑上查看 |
| 提示目标变化或票据失效 | 重新聚焦原目标后重新预检。检查同窗口切框、同框改字、换设备、断线、暂停或 15 秒过期 |
| Edge 清空失败 | 确认是普通文本字段。区分 `clear_selection_failed`（Ctrl+A 与控件自身全选都未能证实全选，未发送删除键）与 `clear_readback_not_empty`（已尝试删除，无法证实为空） |
| PowerShell 不支持 | 确认使用传统控制台、普通权限、PSReadLine 版本和当前会话集成。检查是否有其他进程附着或正在运行命令 |
| 手机显示提交已触发 | 在目标应用查看结果。若无新消息，检查该应用是否设为 Ctrl+Enter 发送，或 Enter 在该输入框是否代表换行 |
| 手机显示未知 | 在电脑核对原目标。若桌面进入待核对，按对应回执完成本地复核。保留原请求记录，避免把新 UUID 当作补发手段 |

排查时记录应用版本、现象、帧类型、状态与原因，报告中只保留必要的请求关联信息。输入框正文、长度、选区、聊天对象、网页标题、URL、控件标识和临时内容摘要留在电脑，手机只收到应用展示名及动作需要的协议字段。 [协议接入](../desktop/crates/transport/src/server/clear_target.rs) · [Android 私有存储](../android/app/src/main/java/seeyuer/sayin/data/SayInRepository.kt)

## 7. 验证记录与复跑

### 已有证据

| 范围 | 已观察结果 |
| --- | --- |
| 手机清空 → Notepad3 | K40 经真实局域网点击清空。原文 45 字节读回为 0，编辑器撤销后逐字节恢复 |
| Edge 清空兼容性 | 独立测试页验证同窗切框、改字、拦截全选、密码和只读。另用 K40 验证拦截 Backspace 后原文保留，手机得到未知结果，桌面继续接收 |
| PowerShell 清空 | 普通权限传统控制台、PSReadLine 2.4.5，多行缓冲区从 36 UTF-16 单元清到空，原生撤销恢复 |
| AstraGram 直接调用 | 用户授权一次原生按钮调用，原输入框变空，用户确认「收藏消息」出现一条 |
| AstraGram 新版链路 | 另一次授权使用 Windows WSS 测试客户端，错请求 ID、错动作被拒绝，有效票据只执行一次。查询得到 `submit_requested_unverified`，原输入框读回为空。Android 日常界面发起真实提交仍待验证 |
| 通用输入框夹具（2026-12-08） | `generic_input_actions_use_the_focused_field` 经固定证书 WSS、真实接收线程和 `SendInput`，对一次性前台窗口连续运行 3 次均通过：仅有光标、无可读 UIA 的自绘输入框清空得到 `clear_requested_unverified` 且内容变空；同票据重复确认只返回原回执、不再发键；Enter 提交令其记录一次 `submit:send me`；预检后切到按钮则拒绝为 `clear_target_changed` 且原文保留；按钮焦点的清空和提交预检分别拒绝为 `CLEAR_NO_INPUT`、`SUBMIT_NO_INPUT`；不认 Ctrl+A 的经典单行 EDIT 经控件自身全选后读回为空得到 `cleared`，再次预检为 `already_empty`；预检后改字的单行 EDIT 提交被拒为 `submit_target_changed`；多行 EDIT 收到 Enter 后插入换行，回执仍只为 `submit_requested_unverified`。首次运行暴露的经典 EDIT 全选缺口促成了控件自身全选回退 |
| Windows 常规检查 | 工作区测试 213 项通过（含新增的未证实清空回执归属测试），6 项前台专项按条件运行。Clippy、限定包格式检查、工作区构建、依赖与 i18n 检查通过 |
| Android 构建与回归 | 2026-12-08 通用化后，Debug 构建、Lint 和 i18n 检查通过，JVM 325 项通过、1 项跳过，日常 Debug 包覆盖安装到 Redmi K40。隔离包文字重连 1 项通过，图片 5 项通过、2 项跳过，均使用 loopback 和假输入。历史全量运行发现 216 项，其中 203 项通过、10 项跳过、3 项辅助面板用例失败，与改动前基线相同。当时脚本预期 210 项并返回失败。当前脚本预期 211 项，需先核对现有选例再解释计数差异 |
| 2026-12-12 首页图标 | 接入 IconKit Custom 后，日常 Debug 构建和覆盖安装成功。界面显示效果与两项实际输入动作本轮待验收 |
| 待验收 | 手机日常界面发起提交或通用清空正例、Edge 全选回退变更后的拦截用例、真实目标的 Enter 含义和输入法组合态。微信、QQ、Electron 富文本、Word、真实终端等仍需分控件、分动作验证 |

本次更新仅对照代码和历史记录整理文档。Android 的 `DraftToolsTest` 覆盖默认隐藏、排序和设置归一化。Windows 的账本测试覆盖原票据去重、跨动作冲突及两种未知结果的不同处理。Windows 前台夹具覆盖真实按键和传输，手机传输套件覆盖隔离的文字与图片链路。 [96 清空验证](96-android-clear-target-input-design.md#9-已接入的-powershell-清空) · [104 实施与验证记录](104-android-desktop-input-actions-design.md#13-实施与验证记录) · [Android 工具设置测试](../android/app/src/test/kotlin/seeyuer/sayin/ui/DraftToolsTest.kt) · [隔离包脚本](../scripts/verify_android_transport.ps1)

### 本地命令

在 `desktop/` 下运行常规回归和账本单项测试。

```powershell
cargo test --workspace --all-targets --locked
cargo clippy --workspace --all-targets --locked -- -D warnings
cargo fmt -p sayin-desktop -p sayin-receiver -p sayin-pairing -p sayin-transport -- --check
cargo build --workspace --locked
cargo test -p sayin-receiver --lib --locked unverified_clear_keeps_reception_open_and_recovers_without_review
cargo test -p sayin-receiver --lib --locked unverifiable_clear_result_stays_bound_to_its_clear_request
cargo test -p sayin-receiver --lib --locked submitted_action_is_bound_to_its_ticket_and_uncertainty_requires_local_review
cargo run -p sayin-receiver --example clear_target_fixture --locked
```

下面是前台专项。每次只运行目标对应的一行。第一行自带一次性夹具窗口，会向它发送真实的 Ctrl+A、Backspace 和 Enter，运行约 10 秒期间不要操作键盘鼠标；Windows 拒绝夹具抢前台时需点一下该窗口。其余清空用例会操作 Windows 当前焦点，使用独立测试页、临时文档或合成 PowerShell 命令。AstraGram 默认用例要求聚焦空聊天输入框，验证预检返回已空。

```powershell
cargo test -p sayin-transport --test network --locked generic_input_actions_use_the_focused_field -- --ignored
cargo test -p sayin-transport --test network --locked clear_target_uses_the_focused_edge_edit -- --ignored
cargo test -p sayin-transport --test network --locked clear_target_uses_the_focused_notepad3_document -- --ignored
cargo test -p sayin-transport --test network --locked clear_target_uses_authenticated_control_and_durable_receipts -- --ignored
cargo test -p sayin-transport --test network --locked astragram_preflight_uses_the_focused_composer -- --ignored
```

AstraGram 非空预检需 `SAYIN_TEST_ASTRAGRAM_NONEMPTY`。仅在取得本次明确授权、独立核对测试会话和测试草稿后，才同时设置 `SAYIN_TEST_ASTRAGRAM_SEND_ONCE` 做一次真实发送，结束后移除这两个环境变量。Edge 与 Notepad3 的切框、改字等变体通过 `SAYIN_CLEAR_FIXTURE_ACTION` 选择，需按用例要求准备前台和同步夹具。 [窗口专项源码](../desktop/crates/transport/tests/network.rs)

在仓库根目录检查双端资源与依赖、构建手机 Debug 包，并跑 Android 定向回归。将 `$deviceSerial` 设为 `adb devices` 中的目标设备序列号。验证日常界面时用 `adb install -r` 覆盖安装 `seeyuer.sayin`。传输脚本使用独立的 `seeyuer.sayin.imagetest`，复用本轮已安装的隔离包时才加 `-SkipBuild -SkipInstall`。

Android 构建用项目脚本指定的 Temurin JDK 25。首页工具图标需要本地 Maven 中的 `iconkit-custom:0.1.0-SNAPSHOT` 及其 Core 依赖，仓库路径见 Gradle 设置。换机器前确认两个仓库均已建立。 [Gradle 仓库配置](../android/settings.gradle.kts)

```powershell
python scripts/check_i18n.py
python scripts/check_desktop_dependencies.py
.\scripts\gradle.ps1 :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
adb -s $deviceSerial install -r android/app/build/outputs/apk/debug/app-debug.apk
.\scripts\verify_android_transport.ps1 -DeviceSerial $deviceSerial -TransportOnly
.\scripts\verify_android_transport.ps1 -DeviceSerial $deviceSerial
```

隔离包回归验证文字与图片传输及重连。手机端提交验收还需使用日常 Debug 包、运行新版接收器，并由用户在 AstraGram 测试会话里明确确认一次。核对手机状态、同一会话新增消息条数和原输入框内容。对断线、拒绝与变化场景，优先用隔离夹具确认执行次数和回执行为。

### 下一轮验收的判定标准

| 场景 | 可观察结果 |
| --- | --- |
| 手机确认清空可读框 | 临时文档或测试字段读回为空，同窗口相邻字段与手机草稿均保持原值，原请求查询返回 `cleared` |
| 手机确认提交 | 用测试会话或临时表单核对一次预期动作。系统回执为 `submit_requested_unverified`，应用结果单独记录。多行框应观察到一次换行 |
| 预检后切框、改字、超时或改变活动设备 | 沙盒输入框原值保持，拒绝信息与变化匹配。同框改字断言限可读策略。控制台窗格切换另列为缺口 |
| 确认后断线、重复确认或重启 | 同动作同票据查询原回执，夹具执行计数最多增加一次。台账结果未知时，提交进入电脑本地核对，清空保留独立未知回执 |
| IME、只读和密码 | 使用合成输入检查 IME 提供器能否报告真实候选状态。对被识别的只读、密码和非输入区域，确认预检拒绝且没有按键或正文回传 |

## 8. 已知缺陷与限制

| 问题 | 影响及现有处理 | 依据 |
| --- | --- | --- |
| 清空可能只删一部分 | 无法核对全选时仍会按 Backspace。缺少选区提供器但有可读值时，删除后才验证是否为空。连内容也无法读回时，只给出「清空操作已发送」 | 源码可确认分支。经典 EDIT 全选失败已触发可核对选区路径的回退修复 |
| Windows 全局按键有前台竞态 | 最后一次复核和输入分发之间，用户或应用仍可能切换焦点。Enter 后焦点变化也可能是提交引起的正常跳转，接收器仍记为未知 | 当前实现核对执行前后状态。原生按钮调用和全局按键均可能产生待核对结果 |
| 终端缺少会话与缓冲区绑定 | 同窗口换窗格、换标签或改命令后，提交仍可能向当前窗格发 Enter。运行中的程序也可能收到 Enter。Windows Terminal 清空保持拒绝 | 终端提交仅保存窗口快照。真实第三方终端操作尚未验收 |
| AstraGram 控件识别受版本和会话切换影响 | UIA 标识变动时可能走通用 Enter。若应用复用同一编辑器且保持同样文字，现有快照无法独立区分聊天对象 | 原生路径绑定编辑器、编辑区、按钮和文本摘要，未绑定聊天对象 |
| 控件探测有盲区 | 无可写 Value 且无 Win32 光标的编辑器会被拒绝。无可用 UIA 的光标路径缺少密码、只读和输入法组合态的同等级证据。缺少 `TextEditPattern` 或提供器查询失败时，组合态无法确认 | 通用探测依赖 UIA 提供器与 Win32 光标。确认面板提示用户先完成输入法上屏 |
| 提交反馈无法区分实际策略 | 安卓对按钮调用和 Enter 显示相同的「已触发发送」，在换行、终端和 Ctrl+Enter 场景容易让人误以为已发送 | 当前结果帧和面板文案共用一个提交状态 |
| 手机显示的票据期限可能偏长 | Windows 从探测完成开始计算 15 秒。响应固定附带 `ttl_ms=15000`，手机从收到响应开始计时。传输或调度延迟时，确认仍可能被桌面判为过期 | 桌面实际期限始终优先，过期操作返回拒绝 |
| 真实应用和仪器化覆盖不足 | 可复跑 Windows 夹具，手机日常提交、弱证据字段清空和新版 Edge 回退仍需验收。历史 Android 全量没有通过，失败项和计数需要按当前脚本重新核对 | 已保存的实测与静态比对，见第 7 节 |

实现依据见 [Windows 字段探测](../desktop/crates/receiver/src/windows_field.rs)、[通用清空](../desktop/crates/receiver/src/windows_clear_edit.rs)、[提交策略](../desktop/crates/receiver/src/windows_submit.rs)、[票据调度](../desktop/crates/receiver/src/worker.rs) 和 [WSS 状态映射](../desktop/crates/transport/src/server/clear_target.rs)。

## 9. 后续发展

1. **先补齐独立验收。** 给手机确认面板增加定向覆盖，使用隔离设备身份和可计数的前台测试控件。覆盖预检取消、过期、断线后只查原请求以及提交未知触发本地核对。补做 K40 到 AstraGram 测试会话、Edge 全选回退和多行表单的真实测试，分别记录应用版本、动作策略、原控件结果和执行次数。
2. **收紧清空的弱证据路径。** 在通用清空中明确区分可读值与可验证全选。优先给已验证控件补可定向的原生删除和读回。对仍无法确认完整选区的控件，评估停止在删除前，或将弱证据作为单独、明确的产品决策。验收需证明拦截全选时原文完整保留。
3. **让确认文案与执行策略一致。** 预检可增加不含正文的动作类型，分别显示「按一次 Enter」「调用应用发送按钮」「执行当前终端输入」。回执继续区分系统已受理和应用已确认。由电脑按签发时刻发出实际剩余有效期，回归高延迟场景。
4. **按目标应用补强绑定。** 聊天策略优先绑定可验证的编辑区、会话和原生提交结果。终端优先验证显式启用的 Shell 集成，在编辑器自己的上下文绑定活动窗格、会话和缓冲区修订。验收覆盖改字、切会话、切窗格、正在运行的程序及 IME。
5. **有明确需求后再做组合操作。** 「发送手机文字并提交」需要独立的显式操作，绑定可验证的空框，在同一目标读回并核对本次文字后才提交。替换、追加和撤销须能核对原控件、文本及变更范围。涉及提交结果未知时继续保留原请求和电脑本地核对。 [104 后续动作设计](104-android-desktop-input-actions-design.md#7-各动作设计)

### 扩展策略时的接入约束

1. 先确认要提升的是清空还是提交，记录应用版本、控件树、焦点身份、改字检测、原生动作和能读回的证据。一个控件在清空路径验收通过，只能作为另一个动作的调研入口。
2. 清空优先找可定向到原文档或原缓冲区且能读回的动作。提交优先找可验证语义的原生按钮或应用接口。只有符合通用策略准入条件的目标才可以回落到通用路径。
3. 策略分支放在 Windows 目标探测与执行层，继续用现有双端确认、动作票据、共享执行位和持久回执。扩展前验证空与非空、只读、目标和内容变化、票据换动作、超时、断线、暂停及重复请求。断线测试应覆盖原请求只查询、不重放。
4. 真实目标验收记录应用版本、使用环境、预期动作和结果证据。应用仅返回请求受理时，保留「已触发，请核对」的反馈。添加应用级确认前，先取得能与本次请求和目标绑定的应用结果信号。 [104 能力边界与后续方案](104-android-desktop-input-actions-design.md#11-验收计划)
