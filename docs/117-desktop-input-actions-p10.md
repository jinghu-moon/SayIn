# P10 输入动作交付

2026-12-13 · [方案与索引](107-desktop-input-actions-refactor.md) · [升级前](108-desktop-input-actions-baseline.md) · [手机交互](115-desktop-input-actions-p8.md) · [双端实测与性能对照](116-desktop-input-actions-p9.md)

## 交付状态

| 对象 | 结果 |
| --- | --- |
| Windows | 新版可执行文件位于 `desktop/target/107-baseline-220737/debug/sayin.exe`，SHA-256 为 `b99ad15ccfc7ab54ef24cb6410e2b6f1ec13a61a07c8e68259b8247c90692e6f`。旧版 `desktop/target/debug/sayin.exe` 在本轮开始前已运行，未强制退出、覆盖或更换正在使用的账本 |
| Android | 日常包 `seeyuer.sayin` 覆盖安装成功。首次安装时间仍为 2026-12-03 20:14:25，更新时间 2026-12-13 02:08:07。设备 base.apk 和本地 Debug APK 的 SHA-256 均为 `bb6145ec24fd30b74de4d9a9bcc1b7a94eebdcf26912516516a9df82a96b0bad` |
| 联调 | 使用隔离手机包、独立电脑身份、一次性前台窗口，回环和真实 LAN 验证。未清除或重新配对日常包，未进入日常会话验证私人数据 |

日常使用时先通过托盘退出旧版，再运行上述新版 Windows 程序。新动作依赖电脑端公布 `input.actions.v1`。首次打开已有账本时升级到 schema 8，保留配对、收据、历史和去重身份。旧版程序不应再用于打开升级后的账本。升级行为已经在测试库验证。

## 实施与清理

- Windows 保留现有 `windows` crate，将焦点、COM/UIA、限时读取、摘要、控件消息、键盘、终端和动作策略分离到 `receiver/src/windows/`。预览单后台线程、单个等待槽，过期丢弃。超时不能终止卡住的第三方 Provider，繁忙时降级，未增加无界线程。
- 一次预检仅持有目标证据和可用的内容摘要。60 秒后需重新检查。收据在 SQLite 提交执行标记后才发键，推送和查询原 ID 共用编码。确认丢失、崩溃、结果未知不会重发。按键释放不明等风险仍须电脑本地核对。
- 删除旧 Windows clear、submit、field、AstraGram 按钮、PSReadLine 脚本与邮箱、专属帧、旧票据、普通 submit 的 Key 类型和 Android 定时轮询。普通 submit 无法反序列化按键或内部输入动作，真实 WSS 验证其在生成收据前遭拒。
- 保留独立的 `uia_behavior_probe` 作为 SetValue 负面对照。Notepad3 实测不暴露可读文本 Pattern，因此保留 Scintilla 的四个标量查询和标准 Win32 读写。旧名称仅用于读取历史账本、两个已安装配置标签和反例测试。既有 README 删除状态、模型目录与原有工具标签修改未回退。Yue 来源记录已恢复并核验。
- 附件只处理输入范围内可定位的对象。应用可能截留按键或合成换行，不能证实清空时不报告 cleared。无选区校验的快捷键降级只在本次明确确认后执行，有误删部分文字的可能。终端不读取命令，明确确认后仅发一次键。仅识别到第三方终端主窗口时只允许 Enter。窗口切换和全局按键之间仍有不可完全消除的竞态。

## 验证命令

在 `desktop` 中使用项目 Rust 工具链和独立输出目录。桌面全量在旧按键类型删除后再次运行，245 通过、0 失败、13 个条件入口。条件项逐项结果和 QR 首轮异常见 P9。

```powershell
$env:CARGO_TARGET_DIR = Join-Path $PWD 'target/107-baseline-220737'
cargo test --workspace --all-targets --locked
cargo clippy --workspace --all-targets --locked -- -D warnings
cargo fmt -p sayin-desktop -p sayin-receiver -p sayin-pairing -p sayin-transport -- --check
cargo build --workspace --locked
```

以下在根目录执行。工作区、格式、依赖来源和国际化均通过。真机隔离与性能命令详见 P8、P9。最后一次改动测试 Activity 启动规则后重新运行受影响用例和 Lint。

```powershell
python scripts/check_desktop_dependencies.py
python scripts/check_i18n.py
.\scripts\verify_pairing_qr.ps1 -Iterations 5
.\scripts\gradle.ps1 :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
.\scripts\gradle.ps1 :app:assembleDebug
adb -s $deviceSerial install -r android/app/build/outputs/apk/debug/app-debug.apk
git diff --check
```

本机工程和安装证据在 `docs/research/117-p10-20261213-0151/`。重点记录为 `clean-*`、`native-clean`、`generic-clean`、`preview-clean`、`lint-test-rule`、`daily-before`、`daily` 和 `daily-after`。未对远程仓库提交或推送。
