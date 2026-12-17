# Android 文本整理 P0 基线

执行日期 2026-12-17。实施方案见 [123 · Android 文本整理实施计划](../123-android-text-refinement-implementation-plan.md)。

## 起点与环境

- 基线提交 `ac75a63d151c1e133919cc3d63e8dee35bd51f60`，本地及远端均为 `main`。开始时 Android、测试脚本和文档无未提交差异。工作区另有 6 个已跟踪的标点训练文件和若干未跟踪训练文件。
- 构建机 Windows 11 x64。Gradle 9.8.1，实际 Launcher JVM 为 Temurin 25.0.5+8 LTS，Daemon 约束为 Java 25 Temurin。项目使用 AGP 9.4.1、Kotlin 2.5.0、KSP 2.3.15。
- 测试设备 Redmi K40 `M2012K11AC`，Android 13，arm64。设备回归使用 `seeyuer.sayin.imagetest` 和测试运行器。模拟收件端使用独立标识、独立数据目录及 adb reverse。
- 旧 APK 和 SHA-256 清单存于本地 `build/refinement/p0/apks/`，用于 P6 同签名覆盖安装。模型、APK 和原始设备日志均留在本地。

## 旧行为和复现

| 项目 | P0 观察 | P2 对照 |
| --- | --- | --- |
| 模式 | 语音来源手选文本校对时，Chat 请求仍使用语音整理系统消息 | 保留用户选中的模式 |
| 应用写法 | 关闭时设置传出空场景，`VS Code` 仍令实际请求加入应用提示 | 关闭后移除应用派生要求 |
| 实体 | 合成回复 `&amp;&amp;` 按 `&&` 校验，客户端成功结果仍提供带转义的正文 | 只采用通过校验的实际值 |
| 同值完成 | 首次局部整理保留选区外内容并进入待确认，第二次返回相同正文时旧实现清除了该标记 | 保留原结果及待确认，一次撤销还原首次编辑 |

模式、应用提示和实体由 `PolishClientTest` 对实际模拟请求及结果复现。同值完成由隔离包中的 `PolishUiInstrumentedTest` 使用合成正文、本地 HTTP 响应拦截器和真实 `SpeakSession` 复现。同一用例检查撤销、重做和两条结算记录。P2 应将这些复现断言改成表中的目标行为。

原始隔离 APK 的 `PunctuationModelInstrumentedTest` 在 `edge-1` 对照失败。基线提交已让短文本走 ELECTRA，原测试仍把全部生产输出与 L1 的设备解码对照。本阶段补用 [122 的独立参考](../122-punctuation-int8-runtime-variance-and-electra-length-contract.md) 覆盖实际分支。ELECTRA 参考图与 APK 权重 SHA-256 均为 `d9c0f874da2ad42058799b87cfa228bfca7d78fd0b21d24f60ed0e3ac50905e1`，参考数据使用电脑端 ONNX Runtime 1.28.0 生成。保留 376 条 L1 参考和原有 1.0 logit 误差阈值，并加入 400 条 128 码点以内的 ELECTRA 参考，其中 30 条来自长度梯度。

## 运行记录

本地证据路径均相对于仓库根目录。原始设备日志包含合成文本，仅记录在构建目录中。

| 命令 | 结果 | 证据 |
| --- | --- | --- |
| `python scripts/check_i18n.py` | 英文、简体中文键及占位符匹配 | 命令退出码 0 |
| `./scripts/gradle.ps1 :app:testDebugUnitTest :translation:testDebugUnitTest :app:lintDebug :app:assembleDebug` | App 353 通过、1 跳过；翻译 1 通过。Lint、构建成功 | `gradle-verified.log`、`junit-app/`、`junit-translation/`、`lint-results-debug.sarif` |
| `./scripts/gradle.ps1 '-Psayin.instrumentationBuildType=imageTest' :app:assembleImageTest :app:assembleImageTestAndroidTest` | 隔离应用与测试 APK 构建成功 | `characterization-device-build.log` |
| `./scripts/verify_android_transport.ps1 -DeviceSerial $serial -FullSuite`，原始 APK | 252 项，241 通过、10 跳过、1 失败。文字夹具执行 2 次模拟输入及 0 次原生输入。常规套件失败后脚本未启动独立图片套件 | `transport-original.instrumentation.log`、`transport-original.calls.json` |
| `adb -s $serial shell am instrument -w -r -e refinementBaseline true -e class <PolishUiInstrumentedTest,PunctuationModelInstrumentedTest,PolishUsageStoreInstrumentedTest,ReferenceModelStorageInstrumentedTest> seeyuer.sayin.imagetest.test/androidx.test.runner.AndroidJUnitRunner` | 11 项，10 通过、1 跳过。模拟整理、设置、撤销重做和结算均通过。L1 最大误差 0.3863，ELECTRA 最大误差 0.8374，两者低于 1.0 | `characterization-device.log`、`ui/` |
| `./scripts/verify_android_transport.ps1 -DeviceSerial $serial -FullSuite -SkipBuild -SkipInstall`，复用已验证安装的隔离包 | 常规 243 通过、10 跳过、2 次模拟输入。独立图片 5 通过、2 跳过、1 次模拟输入。两组均为 0 失败、0 原生输入 | `transport-verified.log`、`transport-text-ui.json`、`transport-images.json` |
| `./scripts/verify_android_translation_product.ps1 -DeviceSerial $serial -ModelsDirectory ./assets/translation-model -BuildType debug -IncludeSessionRegression -SkipBuild` | 15 项通过。真实 JNI 使用已核验的本地 Hy-MT3 Q4，X-ASR 权重与翻译同进程驻留 | `translation.instrumentation.log`、`before-translation.json` |
| `python scripts/verify_android_local_asr.py --serial $serial --model r2t2 --report ./build/refinement/p0/before-r2t2.json` | 命令退出 0，8/8 流程通过、7/8 参考文字符合。基线 `Q-E08` 的最终正文缺少规范的第二、第三项标记，保留此差异用于 P6 | `before-r2t2.json`、`before-r2t2.instrumentation.log` |
| `adb -s $serial shell am instrument -w -r -e r2t2CancelProbe true -e class 'seeyuer.sayin.asr.LocalAsrReplayInstrumentedTest#cancelsR2t2WhileFinishingWithoutPublishing' seeyuer.sayin.imagetest.test/androidx.test.runner.AndroidJUnitRunner` | 收尾阶段取消，36 ms 后回到 Idle，未发布定稿。与重新采集用量截图的会话用例合跑，两项通过 | `final-probes.instrumentation.log` |

JVM 跳过项为需要外部输入、输出的 `PunctuationPipelineExport`。真机常规套件的 10 项跳过来自外部模型、指定通信夹具和付费润色参数。独立图片套件的 2 项跳过为批量发送与中断夹具。真实付费润色仍需测试账号，P0 云端协议对照使用合成模拟回复。

翻译实测单次验证导入用时 4,926 ms。报告中的首段为 723 ms，总推理为 1,443 ms，进程峰值常驻内存为 4,423,100 KiB（`VmHWM`）。该样本用于 P6 同条件对照。

R2T2 复用 `local-asr-catalog.json` 中 `r2t2` 的 Q4 权重和 Q8 投影，两份文件均在传输前后核对 SHA-256。语料清单 SHA-256 是 `1b6ed6593dba828f14151a085db317c7025e8ac1d4e147aa4b3b57511c0c2e28`。本轮加载为 22,111 ms，六条常规有声样例的停录后定稿耗时为 19,280–21,092 ms。长例 `Q-E08` 首次预览为 25,227 ms，停录后定稿为 73,815 ms。无声例按 NoSpeech 结束。USB 连接，设备在阶段检查时温度为 23–27 °C。

界面证据为 [云端设置](../ui-verification/123-p0-cloud-settings.png)、[缺少账号的整理面板](../ui-verification/123-p0-missing-account-sheet.png)、[模拟调用统计](../ui-verification/123-p0-cloud-usage.png)。自动整理条件由 `PolishAutoTest` 固定。复制导入由翻译专项及本地模型管理用例覆盖，外部真实路径探针因预设目录不存在而跳过。
