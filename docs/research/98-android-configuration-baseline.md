# 98 Android 配置重构基线

基线源码为 `8c0d949c9ecc7dc9b7a426bf04b17b8e9f53c65f`，构建时工作区干净。设备为 Redmi K40（M2012K11AC、Android 13/API 33）。设备回归使用独立应用包 `seeyuer.sayin.imagetest`。

## 配置来源与新归属

| 旧存储与字段 | 现有入口与默认值 | 新归属 |
| --- | --- | --- |
| `appearance` 的 `mode` | `Appearance`，默认跟随系统 | 主设置 |
| `presentation` 的 `keep_awake` | `VoiceLinkScreens`，默认关闭 | 主设置 |
| `presentation` 的 `draft_tools`、`quick_draft_tools`、`draft_tool_side`、`quick_draft_tool_side`、各 `DraftToolSurface.id` 的 `_draft_header_items` | `DraftTools`，保留首页与快捷窗口各自的默认顺序和显隐，短工具栏默认靠起始侧 | 主设置 |
| `presentation` 的首页与 `quick_` 前缀 `draft_text_scale`、`draft_line_spacing`、`draft_text_alignment`、`draft_paragraph_spacing`、`draft_mixed_script_spacing`，各 `DraftToolSurface.id` 的 `_draft_line_break` | `DraftTextAppearance`，默认字号比例 1.0、行距 1.6、左对齐、段距 0、中西文间距开启、默认断行 | 主设置 |
| `presentation` 的 `input_source`、`voice_source`、`recognition_model`、`continuous_dictation`、`local_silence_millis` | `SpeakSession`，默认云识别、使用已安装模型选择规则、连续听写关闭、本地静音 2,500 ms | 主设置。模型路径和安装状态由本地模型域管理 |
| `presentation` 的 `auto_send`、`auto_send_seconds`、`app_send_policies` | `SpeakSession`，默认手动、3 秒、无应用规则 | 主设置 |
| `presentation` 的 `translation_model`、`translation_direction`、`cloud_translation`、`cloud_translation_provider`；`cloud_translation_` 加各服务方向与账号键 | `SpeakSession`，默认本地、默认方向由 `TranslationDirection.Default` 决定、云服务初选 Qwen | 主设置和账号引用 |
| `cloud-asr.bin` | `CloudSettings` 和 `CloudConfigurationStore`，默认选豆包，账号和热词均为空，腾讯两个引擎共用一个凭据 | 统一账号池、识别账号绑定和词库 |
| `azure-translation.bin`、`google-translation.bin` | `TranslationApiSettings`，默认无凭据，Azure 区域可空 | 统一账号池和各服务绑定 |
| `polish-config.bin` | `PolishManager` 和 `PolishConfigStore`，默认无配置。每份配置保存账号、模型、Chat 或 Messages 协议与 API 版本等请求参数，最多 32 份 | 统一账号池与业务选项，保留 Qwen-MT 和 TokenHub 的可共享绑定 |
| `polish` 的 `target_language`、`app_rules`、`app_rules_map`、`custom_rewrite`、`hotwords`、`streaming_preview`、`auto`、`auto_fingerprint` | `PolishManager`，默认英语、应用规则开关开启、规则和文本为空、流式预览与自动润色关闭；运行时指纹绑定当前配置 | 主设置、词库与运行时派生指纹。指纹不导出 |
| `phrases.bin` | `PhraseLibrary`，默认空，保留顺序、去重和现有校验 | 词库 |
| `presentation` 的 `quick_ball_size`、`quick_ball_alpha`、`quick_ball_double`、`quick_ball_bg`、`quick_ball_fg`、`quick_ball_peek`、`quick_ball_icon`、`quick_ball_keep_icon`、`quick_ball_hidden_apps` | `QuickEntryService`，默认尺寸 56、透明度 0.5、双击打开快捷窗口、两色与其余数值沿用服务常量、隐藏应用列表为空 | 主设置。运行服务与系统授权独立 |
| `presentation` 的 `quick_ball`、`quick_ball_hidden_apps_sort`、`quick_ball_hidden_apps_sort_direction`、`assist_tab`、`draft_settings_hint_seen` | 悬浮球启用、设备侧排序、辅助面板记忆、首次提示标记 | 设备侧状态，便携文件排除。共享偏好清理保留这些键 |
| Android 应用 Locale | `AppLanguages`，默认跟随系统 | 由系统 API 管理，备份时投影 |
| `paired_host`、`clear_target_requests`、Room、`speaking.bin`、图片、模型、用量、`polish_catalog` | 配对、发送与历史、草稿、缓存及设备文件 | 继续由各业务域管理，排除出退役清单 |

默认文本、验证上限和服务地址以原调用方的常量与测试为准。旧加密文件和精确密钥别名见设计第 7.1 节。测试临时后缀由夹具单独持有。

## 旧 APK 归档与验证入口

测试 APK 保存在本机 `android/app/build/config-backup-baseline/8c0d949/`，可从上述源码及项目固定工具链重建。SHA-256 如下。

| 文件 | SHA-256 |
| --- | --- |
| `app-debug.apk` | `7f7db8fbee902b0b138b1914ebb588e8e7f940b50ebf8a4816634b6ceb9f3526` |
| `app-imageTest.apk` | `ee1f9ac2ac2fafbcfd9ba6089716e238026b49c46e4c87e4c66ecf7ec7be0482` |
| `app-imageTest-androidTest.apk` | `6a33bc835ed0680fb2ee0a583fda3dfc600a8b8575caeef9bad0b98162822799` |

~~~powershell
python scripts/check_i18n.py
./scripts/gradle.ps1 :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
./scripts/verify_android_transport.ps1 -DeviceSerial <设备序列号> -FullSuite
~~~

- 双语资源检查通过。
- JVM 测试报告包含 313 项，失败、错误与跳过均为 0。原有服务测试使用模拟响应校验请求路由、头和翻译参数，真实计费服务调用需要独立验收。
- Lint、普通 Debug APK 和隔离测试 APK 构建通过。AGP 仍提示 compile SDK 37.2 高于该版本测试过的 37.1。

## 覆盖安装用基线包

阶段 0 修复了常用语取消排序时的滚动位置恢复、草稿工具栏拖动预览及旧显隐回写，以及存储管理页提示的线程问题。验收用 APK 保存在 `android/app/build/config-backup-baseline/stage0/`，对应阶段 0 提交。

| 文件 | SHA-256 |
| --- | --- |
| `app-debug.apk` | `dfbab9875ef54c3e2ebe7c235ce6a1bb63fcbd64ddc20e079817860be9511c3b` |
| `app-imageTest.apk` | `229473da8318a36a8238322fcd5547c820e95dbcd691addb168bfb47c614fa33` |
| `app-imageTest-androidTest.apk` | `3aff86ec84fb1dbd876d4334fb89a81ec8fef313d9a8e27bd5cb5458cb6bcd9c` |

`ConfigurationBaselineInstrumentedTest` 用旧产品入口写入非默认外观、快捷窗口字号、发送策略、常用语及云服务测试凭据，并逐一核对五个加密文件和专用密钥。干净夹具的加密配置共 1,083 字节，ASR 设置首次读取约 24.8 ms，一次常用语保存约 27.2 ms。两项耗时均为单次观测。

- `-FullSuite -SkipBuild` 实测文本和界面套件 194 项通过、10 项因前置条件跳过，两个模拟输入动作且无重放。夹具 `image-android-fixture-3f99c6b5-0b80-4d8f-b76a-50fea33e979c`。
- 独立图片套件 5 项通过、2 项因前置条件跳过，一个模拟输入动作且无重放。夹具 `image-android-fixture-d458929f-fee3-43a0-8ec4-0dbdbae1a620`。跳过项包括缺少外部模型或服务测试凭据及协议专项用例。
- `-TransportOnly -KeepUpgradeFixture -SkipBuild -SkipInstall` 执行配对、回执和重连测试，1 项通过、0 项跳过。保留电脑端夹具 `image-android-fixture-5ec9d9a4-54c2-429f-a8cd-d42858b36edc`。同一手机隔离包随后运行 `ConfigurationBaselineInstrumentedTest`，1 项通过、0 项跳过，作为下一阶段覆盖安装的起点。

100 条各含 4,000 个码点的常用语样本，以非转义 Unicode JSON 编码为 1,604,426 字节。阶段 2 用实际编解码器验证包含账号与词库的最大合法组合能在 4 MiB 内往返。
