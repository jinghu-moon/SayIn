# 阶段 2 配置备份验收

统一配置存储的覆盖安装基线见 [阶段 1 记录](98-android-configuration-storage.md)。本阶段使用 Redmi K40（API 33、arm64）和 Pixel 6 模拟器（API 35、x86_64）的隔离包。账号和口令均为合成测试数据。

| 项目 | 阶段 1 | 阶段 2 验证 |
| --- | --- | --- |
| 口令加密 | 设备 Keystore 加密单一配置 | JVM 和 Android 验证同一独立 V1 向量。覆盖 NFC/NFD、中文、非 BMP、大小写、空格、错误口令、篡改、截断、超限、非法 UTF-8、类型和字段校验 |
| 配置文件 | 设备内读取 | Miuix 页面完成导出、解锁、预览和提交。API 35 通过系统 DocumentsUI 实际创建并重新选择备份文件。横屏、深色、1.4 倍字号下重复系统 SAF 往返，另用隔离 FileProvider 复核取消、后缀差异和两种密钥选项 |
| 静态保护 | Android Keystore 认证加密 | 从真机导出的两份文件在 API 35 目标导入，目标仍用自己的 Keystore 标识。删去原配置密钥后出现阻断提示，显式重置后可恢复带密钥备份 |
| 合并边界 | 单快照与 UUID 账号 | 词库按组替换或保留，本机独有账号被移除，同 ID 同授权范围可保留本机密钥，同 ID 改区且文件省略密钥时清除旧密钥 |
| 并发 | 串行受理并发布写入 | 立即导出包含此前已受理且保存成功的写入。检测到排队写入失败须显式选择最后保存版本。占用配置门禁时拒绝提交，快照变更后重新预览 |
| 重建 | 应用语言由系统管理 | 真机导入后实际切换界面语言，结果页仍展示完成状态。API 35 读取预览时的 SavedState，验证有界且无口令、密钥、词库正文或文件 magic |
| 回归 | 316 项 JVM，196 项文本/UI、5 项图片通过 | 323 项 JVM，零失败或跳过。双语资源、Lint 和常规 Debug、ARM64 / x86_64 隔离包构建通过 |

首次设备回归发现 MIUI 的自动保存密码窗口拦截后续触摸，备份 Activity 禁用系统自动填充和内容捕获，允许用户从页面显式生成并复制口令。

## 跨设备与系统文件选择器

两份文件均由 Redmi K40 的产品导出页面生成。带密钥文件为 2941 字节，无密钥且带 `.bin` 后缀的文件为 2809 字节。文件逐字节复制到 API 35 隔离包的夹具目录。导入后重新从设备加密文件读回，设置、账号、常用语及密钥选项均匹配原预期。两端配置密钥标识不同。

| 文件 | SHA-256 |
| --- | --- |
| `with-keys.sayinconfig` | `dd848bbfc66a4b6206c86dcd56eef098ef9b8dda69a50cdc10275e5b647452e7` |
| `without-keys.sayinconfig.bin` | `5a5cb94b33d5f5a79b9fb77b80bcb665ad7b57c4c35b1940f5e73da7524553ea` |

```powershell
python scripts/check_i18n.py
./scripts/gradle.ps1 :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
./scripts/gradle.ps1 :app:assembleImageTest :app:assembleImageTestAndroidTest '-Psayin.instrumentationBuildType=imageTest'
./scripts/gradle.ps1 :app:assembleImageTest :app:assembleImageTestAndroidTest '-Psayin.instrumentationBuildType=imageTest' '-Psayin.emulatorTests=true'
./scripts/verify_android_transport.ps1 -DeviceSerial <真机序列号> -FullSuite -SkipBuild
```

跨设备用例以 `portableCrossDevice=export` 或 `import` 运行 `ConfigurationBackupInstrumentedTest#exportsKeysAndRestoresViaPreviewAcrossActivityRecreation`。最终构建重新导入两个源端归档文件并核对目标密钥标识。用 `system-picker` 在 API 35 上跑系统 SAF 往返，最终构建在默认方向及强制 RTL 下均通过。测试 APK 使用各自 ABI 的隔离构建。执行日志在 `android/app/build/config-backup-baseline/`，分别见 `stage2-emulator-final-cross-archived.log`、`stage2-emulator-final-picker.log` 和 `stage2-emulator-final-rtl.log`。

## 进程回收与模型状态

在 API 35 使用设置入口和实际文件选择器进入预览，退至后台后终止隔离包进程，再从最近任务打开。原进程 PID 7585 已退出，新进程 PID 7928 还原到导入页并要求重新选择文件。预览、文件名和口令未随实例状态恢复。语言重建和普通 Activity 重建的用例另外验证。

预览将已导入模型和 APK 随包提供的翻译模型纳入同一个可用集合。JVM 用例确认缺失模型的选择会保留，界面用例确认随包模型不会提示安装。最大组合测试同时使用 100 条接近单条上限的常用语与 40 个账号，其中 32 个账号的密钥达到 8192 字符。完整加密、读取、解密和校验在 Windows JVM 上耗时 0.55 秒。真机冷启动、拖动提交耗时与最大文件峰值内存尚缺同机对照数据。

## Redmi K40 完整回归

最终 APK 的文本/UI 套件 200 项通过、10 项条件跳过，图片套件 5 项通过、2 项条件跳过。桌面夹具分别收到 2 次和 1 次模拟执行，未发生重放。条件跳过沿用基线的外部模型、专项协议及付费凭据前置条件。

- 文本/UI 证据在 `desktop/target/image-android-fixture-6bde1fc7-67e8-49ed-aba9-41e1052d2873/`。
- 图片证据在 `desktop/target/image-android-fixture-efb4b3f2-571a-41b4-bca0-2467798e64b0/`。

云服务调用沿用受控 HTTP、WebSocket 和签名夹具。真实服务凭据与付费验证仍使用专项授权入口。设备日志和测试包归档在构建目录。

复跑时，草稿区顶部工具栏的连续点按测试出现一次失败。修改前在 API 35 上将四个点按操作放在同一次主线程调度内，随后通过仓库的导出读取入口检查提交结果，稳定复现了前几个显隐修改丢失。原因是界面以同一份旧列表计算了四个替换值。显隐和逐项排序现已在仓库处理该写入时基于当时的配置执行。拖拽提交也在同一点核对其起始列表。负向证据见 `android/app/build/config-backup-baseline/stage2-x86-draft-repro.log`。

## API 35 模拟器对照

四项配置备份用例覆盖文件提供方写入失败时保留导出表单，以及离开导入结果页后下次导出不会显示旧的缺密钥数量。首次运行有一项在语言重建后等待 Espresso 空闲时超时。同一 APK 重跑四项均通过，见 `android/app/build/config-backup-baseline/stage2-emulator-summary-retry.log`。最终 APK 跑通这四项与快速点按草稿顶栏用例，共五项，见 `android/app/build/config-backup-baseline/stage2-emulator-draft-fixed.log`。

完整 210 项文本/UI 套件在模拟器出现两项草稿布局断言失败。随后在同一 AVD 安装阶段 1 的归档包并单独运行这两个用例，两项均以相同断言失败。真机完整回归中这两项通过。

- `draftJustificationMeasuresCompressedPunctuationBeforeWrapping` 在两版均报告 5.204468 px 的行末空隙。
- `newlineAndParagraphToolsEditAndSelectTheDisplayedDraft` 在两版均报告换行按钮未显示。

完整模拟器日志见 `desktop/target/image-android-e591c255-b845-49c8-98de-a9ca101e8ece.log`。阶段 1 包的对照日志见 `android/app/build/config-backup-baseline/stage2-emulator-baseline-recheck.log`。
