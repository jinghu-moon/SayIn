# SayIn 电脑输入操作升级前基线

2026-12-12 · Windows 11 x64 · `main` · `0f8b81d996478a8c7d4291802b50cc8d67f1bc06`

**P0 已完成。P1 已记录旧版结果，全量回归未通过。** 本轮按 [107 重构方案](107-desktop-input-actions-refactor.md) 第 13.2 节执行。没有改生产代码、测试源码、断言、构建配置或测试计数。新协议、预览和弹窗均未实施。回归时需同时保留本次失败和后续修复后的结果。

| 检查 | 结果 |
| --- | --- |
| Windows 工作区 | 214 通过、0 失败、6 个条件入口默认忽略。独立运行前台专项，详见下文 |
| Android 本地 | Debug 构建通过，JVM 334 通过、1 跳过。Lint 0 错误、393 警告、9 提示 |
| 手机文字与 UI | 236 项中 223 通过、3 失败、10 跳过。脚本预期 219 项 |
| 手机独立图片套件 | 回环与真实 LAN 分别为 4 通过、1 失败、2 跳过。重启恢复用例写错数据库 |
| 真实 LAN 输入 | 独立 EDIT 100 次原生文字输入，RichEdit 一图一文按序到达。旧回执未覆盖终态 |
| 仓库检查 | 双语资源通过。工作区依赖检查缺文件，使用 Git 原记录的对照检查通过 |
| 额外点击性能专项 | 测试环境初始化失败，实际输入 0 次。另测了发送接口耗时 |

## 1. P0 工作区与来源

用 `git status --short`、`git log --follow -- <路径>`、`git show HEAD:<路径>`、`git blame` 核对历史。两份跟踪文件在操作前均为工作区未暂存删除。Git 能说明文件用途，无法确定本地删除动机。保留原始删除状态和其他未跟踪目录。

| 文件 | 历史与用途 | 建议 |
| --- | --- | --- |
| `desktop/README.md` | `96a3aaf` 初建，介绍本地 Yue、运行方式、接收安全、构建与验证。部分示例仍用 VoiceLink、旧网络许可和旧 crate 名 | 后续按当前实现更新有效说明。缺失不影响本次编译 |
| `desktop/yue-source.json` | `96a3aaf` 初建，`23146bb`、`4b28edf` 更新。固定相邻 Yue 仓库提交、文件数和规范化摘要 | 建议从 HEAD 原样恢复这份已核验记录。不要用 `--record-source` 覆盖基准 |

原命令 `python scripts/check_desktop_dependencies.py` 在[第 78 行](../scripts/check_desktop_dependencies.py#L78)读取记录时报 `FileNotFoundError`。此前实际依赖图检查已通过。另将 `git show HEAD:desktop/yue-source.json` 原始字节保存到本轮证据目录，只在独立 Python 进程中把 `SOURCE_RECORD` 指向该副本并执行原 `check()`。Kit 0.8.0 和三个本地补丁生效，无并行后端，7010 个来源文件与提交 `8526863d5243db08cf4deace6cba27b21e502a7f` 一致。SHA-256 为 `b91cd6e79278b036460206fd301804f0de65c91998c9935a4d1eaad677abd14e`。工作区原命令仍失败。

- Rust 1.99.1，Gradle Wrapper 9.8.1，Launcher 为 Temurin 25.0.5+8，Daemon 选择条件为 Java 25 / Eclipse Temurin。本机 IconKit 依赖可用。
- 唯一真机为 Redmi K40，Android 13 / API 33。日常包 `seeyuer.sayin` 通过 `adb install -r` 覆盖安装成功，首次安装时间保留，设备 APK 与本次 Debug APK 的 SHA-256 一致。没有清除日常包数据。故障和通信测试均使用 `seeyuer.sayin.imagetest`。
- 全部命令入口见 [107 第 13.2 节](107-desktop-input-actions-refactor.md#132-阶段-a升级前完整基线)。本机原始命令、起止信息、退出码、日志及前台结果放在 Git 忽略目录 `docs/research/107-baseline-20261212-220737/`。仪器化原始输出另存于 `desktop/target/`。这些目录只用于本机核验，勿提交夹具身份、浏览器配置或数据库。

## 2. Windows 基线

在 `desktop/` 执行。常用的 `target/debug/sayin.exe` 正在运行，工作区测试与构建首次均因无法替换该文件退出 101，Windows 错误 5。未停止日常进程。在独立 PowerShell 进程设置 `$env:CARGO_TARGET_DIR = Join-Path $PWD 'target/107-baseline-220737'` 后，两个原命令成功。夹具命令仍使用默认目录。

| 命令 | 实测 |
| --- | --- |
| `cargo test --workspace --all-targets --locked` | 214 通过，6 忽略，隔离重跑 145.26 秒 |
| `cargo build --workspace --locked` | 隔离重跑通过，72.67 秒 |
| `cargo clippy --workspace --all-targets --locked -- -D warnings` | 通过 |
| `cargo fmt -p sayin-desktop -p sayin-receiver -p sayin-pairing -p sayin-transport -- --check` | 通过 |
| `cargo test -p sayin-receiver --lib --locked <用例名>` | 107 列出的 3 个账本专项各通过 1 次，已包含在工作区统计中 |
| `cargo run -p sayin-receiver --example clear_target_fixture --locked` | 原生 EDIT 和 UIA 夹具通过，复现下列旧限制 |

**原生观察**　同窗切框和原框改文均被拒绝，原框读回为空且相邻框保留，密码和只读在读值前拒绝。原生 EDIT 在 `SetValue` 后失去原撤销记录。另一次调用先返回 `0x80131505`，随后原写入仍然清空了输入框，测试没有二次调用。多行 Enter 插入换行，独立提交框发出自己的提交事件。原生 EDIT 缺少 `TextEditPattern`，IME 状态未知。

**前台专项**　工作区忽略的 6 个入口中，5 个是测试，另一个是通用窗口子进程。通用测试用 `cargo test -p sayin-transport --test network --locked generic_input_actions_use_the_focused_field -- --ignored`。其余用本轮生成的 `target/debug/deps/network-860bff31db560e9e.exe <完整用例名> --ignored --exact` 逐项运行并检查每次确实有 1 项通过。全名见 [network.rs](../desktop/crates/transport/tests/network.rs) 和 107 命令表。

| 场景 | 结果与核验范围 |
| --- | --- |
| 通用自绘与 EDIT | 真实 WSS 和按键通过。自绘清空、提交、重复确认不重放，切到按钮拒绝，单行可读回，多行只换行 |
| Edge 158.0.4370.61 | 独立配置与本地合成 input，8/8 通过。常规、切框、改文、拦截全选、拦截删除、密码、只读、删除后转焦。拦截删除保留原文并返回未知，未阻断接收 |
| Notepad3 6.24.1221.1 | 独立临时文档，5/5 通过。常规、改文、切窗、只读、空文档。逐字符校验原框和相邻文档，正常清空及模拟编辑后分别撤销并核对原文 |
| PowerShell 7 / PSReadLine 2.4.5 | 独立普通权限 conhost、隔离邮箱和旧集成脚本。未提交的 31 字符注释清空至 0，重复确认返回原回执，撤销恢复原文。未验证无脚本终端 |
| AstraGram 7.4.4.0 | 用户聚焦空测试框后仅做预检，返回 `already_empty` 且无票据。两个实发相关环境变量均未设置，无写入、无发送 |

Edge 首轮常规通过后因失焦中止，重跑见 `edge-221543/cases.log`。Notepad3 首轮改文驱动未产生预期内容，未发送同步信号，测试等待超时。改用定点删除首字符并核对再同步，完整重跑见 `notepad-221946/cases.log`。两次初始异常均保留。以上结果不覆盖网页富文本、真实聊天发送或新版协议。

## 3. Android 与双端验证

从仓库根目录执行 `python scripts/check_i18n.py`、`.\scripts\gradle.ps1 --version`、`.\scripts\gradle.ps1 :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` 和 `.\scripts\verify_pairing_qr.ps1`，均通过。英文与简体中文资源键和占位符一致。原生二维码 3 份独立邀请共 18 帧全部匹配。按 JVM XML 汇总 335 项，唯一跳过项 `PunctuationPipelineExport.export` 需要显式指定离线导出输入和输出。Lint 成功仍有既有警告。

已构建隔离应用和测试 APK、Debug 的 `android_fixture` 与 `discovery_fixture`、Release 的 `native_input_fixture` 和启用 `sayin-transport/receipt-replay-fixture` 的 `android_fixture`。先执行 `.\scripts\verify_android_transport.ps1 -DeviceSerial $deviceSerial -FullSuite`，后续通信命令复用本轮已安装的隔离包。下表前几行在同一脚本增加 `-SkipBuild -SkipInstall` 和所列参数，其余脚本传 `-DeviceSerial $deviceSerial -SkipInstall`。每次使用新的夹具身份。

| 入口 | 结果 |
| --- | --- |
| `-FullSuite` | 文字与 UI 失败，未自动进入图片阶段。手查 `calls.json` 为 2 次模拟输入、0 次原生输入 |
| `-TransportOnly` | 通过。配对、固定证书、文字 Outbox、重连，2 次模拟输入，无重放 |
| `-MissingReceipt`、`-TransportOnly -HotTargets`、`-TransportOnly -PairReplacement` | 分别通过。未知回执、目标切换、配对替换，每组 1 次模拟输入 |
| 无额外参数、`-Lan` | 独立图片套件两种网络分别发现 7 项，各 4 通过、1 失败、2 跳过。每组 1 次模拟输入，桌面账本为 `injected` |
| `-ImageBatch` | 通过。3 次模拟输入，验证批次顺序与无效图片停止 |
| `-ImageBatch -BatchInterruption Switch`、`-ImageBatch -BatchInterruption Revoke` | 分别通过。各保留首项 1 次模拟输入，未提交第二项 |
| `verify_android_discovery.ps1` | 回环恢复、`-Lan` 真实局域网恢复、`-Revoked` 回环撤销分别通过。各 1 次模拟输入，无重放，保留暂停 |
| `verify_lan_receipts.ps1` | 真实 LAN 的 `receipt-budget` 和 `paused-queue` 通过，覆盖回执大小边界、队列次序和 held 过期 |
| `verify_lan_ordering.ps1` | 首轮剪贴板非空，夹具在输入前停止。经用户同意清空一次 Windows 剪贴板后重跑，M14、M19 均通过 |

**真实 LAN 图文顺序**　一次性 RichEdit 先观察到 1 张图、0 次文字。图执行期间，后续文字在 31,042ms 的观察窗口内保持 `accepted`，没有提前启动队首执行期限。释放后图和文分别以 `clipboard_image` 和 `unicode` 完成，总计 2 次原生输入、0 次模拟输入。回放旧版本回执后，手机确认已处理查询，Room 和历史保持终态。仅覆盖本次原生夹具。

### 3.1 全量失败与计数差异

[脚本第 69 行](../scripts/verify_android_transport.ps1#L69) 固定预期 219 项，两个合并父提交分别为 221 和 211。按本次 AndroidJUnitRunner 实际返回的完整类名和方法名去重得到 **236** 项，均在当前源码匹配，差额 17。只统计含类名、方法名的用例终态，排除无用例名的 runner 状态。不存在用一个计数调整就能让本轮通过的依据。

[辅助面板测试](../android/app/src/androidTest/kotlin/seeyuer/sayin/ui/AssistPanelInstrumentedTest.kt) 的 3 项在隔离包上按方法名定向复跑，3 项均再次失败。ADB 进程返回 0，JUnit 明确报告 3 项失败，按失败记录。

| 用例及行号 | 观察 |
| --- | --- |
| `clipboardEmptyNoTextTooLongAndMultiItemStates`，409 | 空剪贴板时，`assist-clear` 节点未满足禁用语义断言 |
| `invalidClipboardTextIsRejectedWithReason`，437 | 非法文本提示存在，同一节点未满足禁用语义断言。仅此证据不能判断实际可点击 |
| `panelControlsMeet48DpAndHaveDescriptions`，790 | `assist-tab-clipboard` 实测 40dp，断言至少 48dp。外层 48dp，分段组件上下各内缩 4dp |

10 项跳过中，5 项依赖本地 ASR 模型或专用参数，1 项缺少可读外部模型，1 项需要显式提供润色中继凭据。另 3 项需要独立夹具，已用 `-HotTargets`、`-PairReplacement`、`-MissingReceipt` 另跑通过。独立图片套件的 2 项跳过对应批量与批量中断，均已单测。专项通过不回填原始全量数字。

### 3.2 图片恢复超时

回环和 LAN 均在 `pinnedDualWssImageAndCancellationAndRestartNeverReplay` 等待 15 秒后超时。两者用新身份复跑均复现。额外一轮回环仅核对本次隔离测试的两份数据库状态，观察结果保存在 `images-two-databases.log`。

1. [生产仓库第 112 行](../android/app/src/main/java/seeyuer/sayin/data/SayInRepository.kt#L112) 打开 `sayin-outbox.db`。该库实测有 1 条 `injected`、1 条 `cancelled / image_not_submitted` 和 1 份待发送草稿。
2. [测试第 508 行](../android/app/src/androidTest/kotlin/seeyuer/sayin/data/ImageInputInstrumentedTest.kt#L508) 在相同命名空间另开 `outbox.db` 写入模拟中断记录。这里持续只有 1 条 `uploading`，草稿为 0。
3. 第 519 行重新启动仓库后等待上述记录进入 `review`。新仓库读取的库中没有该 ID。这解释了超时。**首图输入和后续取消已有证据，重启进入核对、重试保护尚未验证通过。**

后续应统一隔离数据库、偏好名和图片目录的构造与清理。测试仍在多处引用 `outbox.db`、`paired_host` 和旧图片路径，应与实际的 `sayin-outbox.db`、`sayin_paired_host` 和 `imageStorageDirectory` 对齐。保留原来的恢复和不重放断言。

## 4. 真实 LAN 文字性能

复用上述通信脚本，追加 `-Lan -ControlPerformance -NativeText -ControlSamples 100`，使用三个测试电脑身份、一个独立 EDIT。预跑 5 次与正式 100 次分别通过。正式样本为含中文、Emoji 和字面量 `{ENTER}` 的合成文本。100 次均为 `injected`，原生观察次数 100，模拟次数 0。另完成 100 次目标切换，均核对会话变化。下表单位为毫秒，按排序后的第 50、95、99 项取值，不混入预跑。

| 测量区间 | p50 | p95 | p99 |
| --- | ---: | ---: | ---: |
| 手机调用发送到首个回执持久化 | 78.34 | 100.78 | 147.35 |
| 手机调用发送到终态持久化 | 160.96 | 200.03 | 245.01 |
| 桌面 accepted 到 executing | 6.99 | 10.14 | 16.68 |
| 桌面 executing 到终态 | 70.06 | 85.01 | 102.05 |
| 桌面执行扣除发键与夹具观察 | 5.74 | 7.99 | 11.37 |
| 切换目标到新会话 ready | 168.83 | 219.18 | 314.04 |

**点击专项仍失败。** 另加 `-ControlClick` 时，[测试第 100 行](../android/app/src/androidTest/kotlin/seeyuer/sayin/data/ControlPerformanceInstrumentedTest.kt#L100) 用隔离的 `ContextWrapper` 创建 `SpeakSession`，[ConfigurationAccess.kt 第 14 行](../android/app/src/main/java/seeyuer/sayin/config/ConfigurationAccess.kt#L14) 将其强转为 `SayInApplication`，在首次点击前发生 `ClassCastException`。上表从调用发送接口开始计时，不能据此认定点击性能达标，也不能推算 UIA 预览、清空或提交延迟。

## 5. 升级前需保留的差异与未测范围

1. 建议先以独立变更恢复缺失的来源记录，修正图片夹具和点击夹具，核对辅助面板语义、尺寸及全量选择器，再以原断言复跑。原始基线与修复后结果分别保存。
2. 升级后按 107 第 13 节重复本轮命令和前台条件，逐项比较目标控件内容、输入次数、拒绝原因、回执终态和性能分布。特别保留 UIA 超时后迟到写入、旧版空框阻断、撤销丢失的对照证据。
3. 本轮只有一台手机，未做双真机互斥和切换。多测试电脑身份不能替代双手机。未做真实聊天发送、付费在线服务验证、无脚本终端实测或新版预览与确认 UI 验收。
