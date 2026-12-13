# P6 无脚本终端操作

复用 [P5](112-desktop-input-actions-p5.md) 的普通控件基线。本机证据目录为 `docs/research/113-p6-20261213-0111`。删除 PSReadLine 文件邮箱、手工脚本、专用夹具及 1.75 秒等待。终端不调用正文或滚屏读取。识别到密码或活动组合、焦点证据变化时阻止操作。

| 环境 | 实测证据与处置 |
|---|---|
| Windows Terminal | `TermControl` 的 UIA RuntimeId 随两窗格切换变化。切换前后各自可达两种按键出口，旧目标两种键均未发出。独立无命令解释的记录器实际收到 Esc 和 Enter 各一次 |
| PowerShell 7 和 CMD 传统控制台 | Win32 窗口进程是客户端，活动和焦点句柄可能同时为零。复核前台、会话和权限，在同一控制台根窗口下验证实际 conhost Provider 的 PID、创建时间、聚焦 Document 和 RuntimeId。两客户端元数据与模拟出口通过，另用独立 conhost 记录器核对实际双键各一次 |
| VS Code | 独立用户目录与临时开发扩展创建空终端，焦点为 xterm-helper-textarea，上两层为 xterm-helpers 和 xterm-screen。两键模拟出口通过，切到搜索框回到普通 Empty 编辑器。未向 IDE 注入按键 |
| WezTerm | 无子控件，核对进程、类名、无所属窗口、UIA 根焦点，模拟 Enter 可达，拒绝 Esc。不保证区分同窗标签 |

使用 `cargo test -p sayin-receiver --lib --locked <名称> -- --ignored --nocapture` 独占前台逐项验证 `terminal_pane_switch_invalidates_both_keys`、`terminal_keys_reach_disposable_recorders_once`、`terminal_surface_metadata`（仅限自建空白窗口，环境变量 SAYIN_TEST_SURFACE 对应 fine、coarse、edit）。后者使用临时 VS Code 配置、无配置 WezTerm 与非交互式控制台。接收器 87 项通过，5 条件忽略。首次 conhost 继承测试管道时未生成独立窗口，记录器拒绝注入。修正夹具后实测通过。

终端必须当次确认，只报告请求了按键。无法识别所有 Shell、TUI 和无密码属性的隐藏提示，不能证明清行或命令确已执行。未实测 WSL、JetBrains、Visual Studio、PuTTY、Alacritty，不能由宿主名推断这些场景已通过。
