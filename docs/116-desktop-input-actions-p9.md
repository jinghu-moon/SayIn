# P9 双端回归与升级前后对照

2026-12-13 · Windows 11 x64 · Android 13 Redmi K40 · [P1 旧版实测](108-desktop-input-actions-baseline.md) · [P8 手机专项](115-desktop-input-actions-p8.md)

## 自动化与前台验证

| 范围 | 升级前 | 升级后 |
| --- | --- | --- |
| Rust 工作区 | 214 通过，6 条件入口 | 245 通过，0 失败，13 个默认忽略的前台入口。另运行 12 个入口，包含由父用例拉起的窗口子进程。AstraGram 无本轮专用前台测试会话 |
| Android JVM | 334 通过，1 跳过 | 340 通过，1 个离线标点导出测试仍需显式输入输出参数。Lint 0 错误、392 警告、9 提示 |
| 文字与界面 | 236 项，223 通过、3 失败、10 跳过 | 242 项，232 通过、0 失败、10 跳过。模拟输入恰好 2 次 |
| 独立图片套件 | 回环、LAN 各 4 通过、1 失败、2 跳过 | 回环、LAN 各 5 通过、0 失败、2 跳过。模拟输入恰好 1 次 |
| Windows EDIT | SetValue 超时后仍可能生效，清空丢撤销 | 对照程序再次观察到迟到写入。产品改为控件原生替换，撤销还原。密码无正文读取，切框及改文拒绝 |
| Edge 158、Electron、Chrome 157 | 旧版部分可编辑 Document 缺少 Value 或 caret 被拒 | 独立配置，本地合成页每端 14 组预览和 8 组执行通过。含单图 Enter、双图删除、混排、外部附件与拦截。外部附件不触发额外删除。残留合成换行只报 requested |
| Edge、Notepad3 独立 WSS | 8 组、5 组通过 | 同一组分别通过，新契约下拦截 Ctrl+A 仍可使用已核实的控件选区。吞删除只尝试 1 次。Notepad3 读回、撤销、空框及切换另核对 |
| 终端 | WT 无清空，传统控制台需要脚本 | WT 同窗格正例、换窗格失效。WT 与 conhost 临时记录器各实际收到 1 次 Esc 和 1 次 Enter。PowerShell、CMD、WezTerm、VS Code 终端和搜索框单测元数据与模拟出口，见 [P6](113-desktop-input-actions-p6.md) |
| 设备到 PC | 无预览和新版弹窗 | Android 隔离包分别通过回环、真实 LAN 触控预览、提交和清空，Windows 校验目标内容、事件次数和无历史。见 [P8](115-desktop-input-actions-p8.md) |

**失败修复。** 辅助面板在无有效内容时补齐禁用语义，分段选项自身至少 48dp 并给组件内边距留出高度。原有三条失败断言及相邻用例共 4 项定向通过。图片恢复测试改用生产路径构造的隔离数据库、配对偏好与图片目录，保留重启核对和不重放断言。点击性能测试改用真实隔离应用创建 SpeakSession，仅传输存储使用独立命名空间。脚本旧常规预期 219，基线实际 236，加上新增的 6 个界面与协调器用例，最终逐项核对 242。双端动作专用测试需要真实桌面测试框，独立启动。

**执行记录。** 第一轮全量为 241 项，231 通过、10 跳过。加入过期重检与英文布局后执行最终全量。常规套件按条件跳过的未知回执、切换目标、配对替换 3 项用独立身份另跑。另有 5 项需专用 ASR 模型或参数、1 项需外部模型目录、1 项需在线润色凭据。图片跳过的批量和中断另跑。专项通过不回填原始计数。独立 QR 扫描首次第二份邀请出现 ZXing ChecksumException。未改二维码实现或断言，以 5 份独立邀请重测，30 帧全部成功。首次异常未能复现，不能认定已修复。

## 复跑入口

Windows 从 desktop 执行，工作区目标目录为 `$env:CARGO_TARGET_DIR = Join-Path $PWD 'target/107-baseline-220737'`。默认 Debug 目录的日常进程持续运行。完整工程检查见 [P10](117-desktop-input-actions-p10.md)。

- `cargo test -p sayin-receiver --lib --locked <名称> -- --ignored --nocapture`，顺序运行 `p3_modern_fields`、`p5_browser_actions` 和 [P6](113-desktop-input-actions-p6.md) 三个入口。现代控件默认启动独立 Edge，也分别设置 `SAYIN_P2_ELECTRON` 或 `SAYIN_TEST_CHROMIUM` 到测试程序。每次只运行一个前台夹具。
- `cargo test -p sayin-transport --test network --locked <名称> -- --ignored --nocapture`，顺序运行 `p2_input_action_fixture`、`p4_preview_fixture`、`generic_input_actions_use_the_focused_field` 和 [手机触控专项](115-desktop-input-actions-p8.md)。Edge、Notepad3 使用 `--no-run` 生成的测试程序，指定各自的 `input_action_uses_the_focused_*` 完整名称与 `--ignored --exact`。使用独立合成文档、指定 HWND 与同步信号。
- `cargo run -p sayin-receiver --example uia_behavior_probe --locked` 只在自己的子窗口复现 SetValue 失败模式。另在默认 Release 目录执行 `native_input_fixture.exe`，分别用无参数、`--long-unicode`、`--fast-paste`、`--image`、`--copy-path`。5 项通过，真实 EDIT 保留前缀，未追加 Enter。RichEdit 收到单图。路径模式核对原始保存字节与剪贴板完整路径。每组验证重复提交没有再次输入。
- 手机使用 `seeyuer.sayin.imagetest`，由已授权 Root 安装本轮测试包。根目录 `.\scripts\verify_android_transport.ps1 -DeviceSerial $deviceSerial -SkipBuild -SkipInstall -UseExistingRootInstall` 加下表参数。每组新身份、新端口和新账本。发现、回执、图文顺序脚本单独传 `-DeviceSerial $deviceSerial -SkipInstall`。Release 性能脚本使用默认 target。

| 组合或脚本 | 结果与观察 |
| --- | --- |
| `-FullSuite` | 常规与图片使用两个独立电脑身份，详见上表 |
| `-TransportOnly` | 固定证书、配对、Outbox、重连，2 次模拟输入 |
| `-MissingReceipt`、`-TransportOnly -HotTargets`、`-TransportOnly -PairReplacement` | 未知收据、切换目标、替换配对各 1 次模拟输入，无重放 |
| `-Lan` | 独立图片 5 通过、2 跳过，1 次模拟输入，重启进入核对 |
| `-ImageBatch`、另加 `-BatchInterruption Switch` 或 `Revoke` | 分别 3、1、1 次模拟输入。两种中断均未提交第二项 |
| `verify_android_discovery.ps1` 默认、`-Lan`、`-Revoked` | 回环恢复、真实 LAN 地址恢复、撤销各 1 次模拟输入，无重放，暂停状态保留 |
| `verify_lan_receipts.ps1` | 真实 LAN 回执预算和暂停队列两组通过 |
| `-Lan -ImageBatch -NativeBatch`、另加 `-BatchPathReceipt` | 实测 RichEdit 观察到 3 次粘贴，次序正确。路径模式 13 次原生处理，保存 1 份中断导出和 10 份完整批次，十条路径按选择顺序复制，未修改目标正文 |
| `-Lan -ControlPerformance -NativeText -ControlSamples 5 -LongTextMethod clipboard_text` | 长文快速粘贴 5 次，目标逐项匹配，重复执行 0 |
| `verify_image_performance.ps1 -SkipBuild -SkipInstall -Repeats 1` 分别加 `-Native` 和 `-PauseProbe` | 真实局域网 5 张图在 RichEdit 产生内嵌对象，3 个超限来源按预期拒绝。另一次暂停、恢复和防重放验证为零输入 |
| `verify_lan_ordering.ps1` | M14、M19 通过。图片执行期间正文 31,045 ms 保持 accepted，执行期限未提前启动。释放后仅 1 张图、1 次文字、0 次模拟输入。旧回执回放后查询完成，手机 Room 和历史保留终态 |

**图文顺序首轮失败与修正。** 两次连接前中止，临时账本均为零配对、零收据。系统日志显示 am instrument 重启了测试进程，此前脚本预热的 Activity 已被移除，MIUI 拒绝了后台 Activity 启动。首轮退出时仍有仪器化任务，三个后续脚本因设备占用直接拒绝，清理后逐个重跑通过。将启动步骤移入隔离包的 `IsolatedActivityRule`，在 Compose 规则前运行。没有修改系统权限。补丁后只重装本轮测试 APK，重新验证弹窗 6 项、回环及真实 LAN 的触控联调、顺序和旧回执专项。未将定向重跑计入全量总数。

**数据处理。** 原生测试前检查 Windows 剪贴板，只遇到文本及关联的 HTML、来源、语言等 7 种格式。仅在内存中保护已有数据，结束时恢复并逐字节核对 7/7 种格式。原生图片夹具在启动和执行前检查空剪贴板或夹具所有权，结束时只清理本夹具拥有的测试内容。没有保存剪贴板正文或修改用户文件。断线、取消、暂停等测试均使用隔离身份。

## 性能对照

`-Lan -ControlPerformance -NativeText -ControlSamples 100` 用三个独立测试电脑身份和一个真实前台 EDIT。另加 `-ControlClick` 单独跑 5 次预跑及 100 次正式点击。两组正式测试均逐次核对 100 个确切文本和 100 次切换，没有重放。表内为同机分开运行，单位为毫秒。每格按 p50 / p95 / p99 列出，5 次预跑不计入。

| 区间 | P1 发送接口 | P9 发送接口 | P9 点击回调 |
| --- | ---: | ---: | ---: |
| 到首个回执持久化 | 78.34 / 100.78 / 147.35 | 36.21 / 75.65 / 115.66 | 43.78 / 121.61 / 138.17 |
| 到终态持久化 | 160.96 / 200.03 / 245.01 | 108.64 / 161.87 / 221.05 | 117.83 / 161.67 / 199.56 |
| accepted 到 executing | 6.99 / 10.14 / 16.68 | 6.04 / 9.98 / 19.94 | 7.89 / 10.98 / 14.89 |
| executing 到终态 | 70.06 / 85.01 / 102.05 | 61.27 / 75.94 / 85.00 | 61.97 / 73.03 / 80.98 |
| 扣除发键与夹具观察的桌面执行 | 5.74 / 7.99 / 11.37 | 5.69 / 7.75 / 13.73 | 5.68 / 8.79 / 13.51 |
| 切换目标到 ready | 168.83 / 219.18 / 314.04 | 169.52 / 274.00 / 396.05 | 132.11 / 208.77 / 402.98 |

点击正式组的首回执、切换、进入执行和执行完成四个 p95 均通过脚本既定阈值，超时数均为 0。发送接口组中切换 p95 和 p99 高于旧基线，点击组中切换 p99 也较高。测试未控制局域网抖动，单轮观察不能推断因果。旧点击测试在首个样本前失败，没有可比的旧点击分布。

原生同一 EDIT 连续 100 次预览，从接收器发起检查到获得结果，最终 p50 / p95 / p99 / 最大值为 14.49 / 15.73 / 16.76 / 21.26 ms。150ms 为调用方等待预算，独立超时、迟到回复和恢复测试通过，参见 [P3](110-desktop-input-actions-p3.md)。不将这组数当成手机弹窗显示耗时。

原生图片的 5 个有效样本分别约 371KB、509KB、824KB、1.21MB、2.04MB。发送到手机观察终态为 764.56、643.37、864.23、960.74、1,268.83 ms。每种尺寸仅 1 个样本，准备时间另计。升级前没有同口径图片耗时分布。

## 未覆盖与证据

系统记事本入口已配置为启动 Notepad3，未改系统关联。标准 EDIT、RichEdit、合成附件页无法代替微信、QQ、AstraGram、Discord、真实 AI 对话或特定自绘控件的实测。未用真实聊天发消息，未向日常终端发键。单台真机未覆盖双手机现场切换，未调用付费服务。测试没有证明所有 IME、终端和第三方 UIA Provider 行为一致。

本机证据在 `docs/research/116-p9-20261213-0140` 和 `docs/research/117-p10-20261213-0151`。检查命令见各同名 JSON。重点日志为 `full-final`、`app-final`、`input-phone*-final`、`text100`、`click100`、`ordering-final`、`restore*`、`batch-*-2`、`long-paste-2`、`image-native`、`image-pause`、`preview-clean` 和 `clean-tests`。日志中指向的隔离目录含夹具身份，不入库。首次手机全量占用 android_fixture.exe 时曾有一次重新链接失败，待进程退出后重建通过，未强停日常程序。
