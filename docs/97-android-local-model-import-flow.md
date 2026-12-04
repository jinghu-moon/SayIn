# 97 Android 本地模型导入流程重设计

## 1. 目标

设置中的「本地模型」是离线识别与本地翻译共用的模型仓库。旧页面把「模型占用」摘要和导入按钮放在同一张卡片里，模型按分类压在一个分组列表中，详情直接复用设置列表组件；用户只能看到「已导入 / 未导入」，看不到模型支持的语言、文件构成、来源差异，也不清楚导入时复制的对象、进度阶段和完成后的下一步。

本次按用户提供的五张参考图重做本地模型仓库与导入流程，目标是：

- 让「模型」成为导入的基本单位：先看模型资料，再选择文件夹，再确认导入方式和结果；
- 把复制/引用两条路径的代价和风险放在同一屏比较，复制默认选中；
- 进度、校验、完成、设为使用中形成可回退的连续反馈，不再用 Toast 收尾；
- 保持既有安全语义：复制前后都校验 SHA-256，引用原路径必须显式授予「所有文件访问」；
- 只使用 miuix 组件与现有主题角色，不引入新颜色或自绘按钮。

## 2. 流程

```
本地模型页
   └─ 点模型卡片（未导入 / 已导入 / 使用中）
        └─ 模型详情 sheet
             ├─ 下载来源（HF 原站 / HF 镜像 / ModelScope / GitHub）
             ├─ 模型文件（可展开，显示目录与文件）
             └─ 未导入：导入模型文件夹
                   └─ 系统文件夹选择器
                        └─ 扫描结果 sheet
                             ├─ 找到的模型（待导入）
                             ├─ 已安装 / 重复 / 文件不完整（只展示，不导入）
                             ├─ 导入方式：复制到应用私有目录（默认）/ 固定使用原路径
                             └─ 导入 N 个模型
                                   └─ 导入进度 sheet（复制文件 / 保存，或 校验文件 / 保存）
                                        └─ 导入成功 sheet（完成 / 设为使用中）
             └─ 已导入：设为使用中 / 删除本地模型
```

## 3. 页面设计

### 3.1 本地模型页

![本地模型页](ui-verification/97-local-models.png)

- 顶部保留系统返回与「本地模型」标题。
- 占用卡：`模型占用 · N 个`、总量（34sp Bold）、按语音识别/文本翻译分段的 8dp 进度条、两段图例；存在原路径引用时追加「N 个模型固定引用原路径，不占用应用私有空间」。
- 模型改为独立卡片，而不是分组列表：左侧 40dp 圆角图标（品牌色 10% 底 + 品牌色图标），中间名称与 `精度 · 大小`，右侧状态胶囊与 chevron。
- 状态胶囊：
  - `使用中`：品牌色 12% 底、品牌色文字；
  - `已导入`：底色 + 1dp 描边；
  - `未导入`：同底色 + 描边；
  - 加载中不显示。
- 不设「全局导入文件夹」按钮。导入始终从某个模型详情进入，选择器仍允许选择单个模型文件夹或其上一级文件夹，扫描结果按实际内容识别模型；这样不会出现「先选文件夹、再猜要导入哪个模型」的双入口。

### 3.2 模型详情 sheet

![模型详情](ui-verification/97-model-detail.png)

- 44dp 左右留白、24sp SemiBold 标题、右侧 40dp 圆形关闭按钮（miuix `IconButton`）。
- 信息胶囊：运行方式（如「停录后出字」，麦克风/翻译图标）、精度、大小，末尾为状态胶囊。
- 模型描述后是「下载来源」小标题和来源卡片：每行左侧品牌图标，中间是来源名称与 `模型文件列表` / `模型压缩包` / `GGUF 模型文件` 辅助说明，右侧品牌色外链图标；点击打开浏览器。多个来源之间用分隔线，不把来源压成一行胶囊，避免看起来像普通标签。
- 模型文件卡：文件图标、`模型文件`、数量胶囊、展开箭头；展开后按「顶层文件 → 目录 → 目录内文件」缩进显示，使用等宽字体、文件/文件夹图标。整棵树合并为一个无障碍节点，便于 TalkBack 连续朗读。
- 未导入时显示提示「选择单个模型文件夹，或存放多个模型的上一级文件夹」和全宽主按钮「导入模型文件夹」。
- 已导入时显示「设为使用中」（未选中时）和红色「删除本地模型」；已选中的模型只保留删除。

![模型文件树](ui-verification/97-model-files.png)

### 3.3 扫描结果 sheet

![扫描结果](ui-verification/97-scan.png)

- 标题为 `找到 N 个模型`，关闭按钮；未找到时标题回退为 `文件夹扫描结果`，并仅在没有任何相关条目时提示「未找到受支持的模型文件」。
- 待导入模型卡：图标、名称、`精度 · 大小`、右侧 miuix `Checkbox` 勾选（带打勾动画）；默认全选，点击卡片可取消/恢复某个模型。取消后主按钮的数量和大小同步更新；全部取消时主按钮禁用并提示「请至少选择一个模型」。
- 已安装、重复、文件不完整放在同一张只读卡片中，给出原因；文件不完整时追加缺失/不匹配文件名。
- 「存储方式」下为两行全宽单选（方案 A），选中项为品牌色 8% 底 + 1.5dp 品牌色描边 + 右侧勾选：
  - `复制到应用私有目录`（默认）：`最稳定` 徽标，右侧 `+选中总大小`，说明「独立副本，清理原目录不影响使用」；
  - `固定使用原路径`：右侧 `0 额外占用`，说明「直接引用，原文件夹需保持不动」；来源无法直接引用时整行禁用并说明原因。
- 引用未授予「所有文件访问」时，存储方式下方显示提示与「授予所有文件访问权限」文字按钮；授权前主按钮保持禁用。
- 主按钮文案随模式与选中数量变化：`导入 N 个模型 · 大小` / `引用 N 个模型 · 大小`。

> 截图 `97-scan.png`、`97-reference-permission.png` 是早期双卡并排版本；当前实现已改为上述全宽单选行，并在模型列表上支持逐项取消。

![引用需授权](ui-verification/97-reference-permission.png)

### 3.4 导入进度 sheet

![导入进度](ui-verification/97-progress.png)

- 顶部 24sp「正在导入」，模型卡显示名称与精度。
- 36sp Bold 百分比与右侧 `已复制 / 总量`；下方 8dp 线性进度条。
- 阶段指示：
  - 复制：`复制文件` → `保存`；
  - 引用：`校验文件` → `保存`。
  已完成阶段显示对勾，当前阶段为品牌色圆点，未开始为空心圆。第二个阶段用「保存」而不是参考图中的「校验」，因为哈希校验实际在复制/读取阶段完成，发布阶段只做原子落盘，避免把已完成的动作显示成正在进行。
- 扫描阶段使用不定进度条和「正在扫描模型文件夹…」，取消按钮为「取消」；导入阶段为「取消导入」，进入保存阶段后禁用。
- 删除模型沿用同一进度 sheet，只展示不确定进度条。

### 3.5 导入成功 sheet

![导入成功](ui-verification/97-success.png)

- 居中的 72dp 品牌色 10% 圆底 + 对勾，20sp SemiBold `已导入 <模型名>`，下方 `精度 · 大小 · 校验通过`；多个模型时为 `已导入 N 个模型`、`共 <总大小> · 校验通过`。
- 单个模型显示 `完成`（灰底）与 `设为使用中`（品牌色主按钮）；多个模型只显示全宽 `完成`，避免替用户决定使用哪一个。
- `完成` 与 `设为使用中` 都会消费成功状态；`设为使用中` 调用会话现有的识别/翻译模型选择，识别模型加载仍由原有异步准备流程负责。
- 由旧的 Toast「已导入 N 个模型」改为本 sheet，Toast 已删除。

### 3.6 删除确认

- 复制安装的模型沿用「删除 SayIn 内的 <模型名> 副本？」。
- 原路径引用的模型改为「停止引用原文件夹中的 <模型名>？原文件夹和文件不会被删除。」，避免误导用户以为会删除原文件。

## 4. 状态与实现

### 4.1 文件

- [LocalModelSettings.kt](../android/app/src/main/java/seeyuer/sayin/ui/settings/LocalModelSettings.kt)：仓库页、模型卡、详情 sheet、来源/文件树、状态胶囊、删除确认、文件夹选择器。
- [LocalModelImport.kt](../android/app/src/main/java/seeyuer/sayin/ui/settings/LocalModelImport.kt)：扫描结果、导入方式卡、进度/阶段、成功 sheet、错误 sheet、权限入口。
- [LocalModelManager.kt](../android/app/src/main/java/seeyuer/sayin/models/LocalModelManager.kt)：用 `ModelImportResult(models, mode)` 替代整数 `importedCount`；成功且无错误时发布结果，不再由 UI 推断。
- [TranslationControls.kt](../android/app/src/main/java/seeyuer/sayin/ui/TranslationControls.kt)：进度 sheet 改传 `SpeakSession`，以便成功 sheet 使用当前会话选择模型。

### 4.2 状态机

- 扫描：`scanning=true` → `scan` 有值或 `problems` 有值。
- 导入：`progress` 按模型和已复制字节更新；`publishing=true` 表示进入原子发布。
- 结束：`progress=null`；若 `problems` 为空且确有新模型安装，则 `importResult=ModelImportResult`，否则只展示错误 sheet。
- 成功 sheet 只由 `importResult` 驱动，`consumeImportResult()` 清空；成功和错误不会同时出现，避免“既成功又失败”的矛盾反馈。
- 「设为使用中」复用 `SpeakSession.selectRecognitionModel` / `selectTranslationModel`，不新增第二套选择状态。

### 4.3 组件

全部使用 miuix：`Card`（含 `onClick` / `PressFeedbackType.Sink`）、`Surface`（胶囊、来源按钮、方式卡）、`Button`、`TextButton`、`IconButton`、`HorizontalDivider`、`LinearProgressIndicator`、`OverlayBottomSheet`、`WindowDialog`。图标继续使用 `VoiceLinkIcon`/Tabler，来源 logo 复用现有 drawable；没有新增颜色角色，品牌色与中性色取自 `VoiceLinkTheme`。

### 4.4 退场动画

退场问题有两层：

1. **miuix 0.9.5-rc02 的退场阈值错误**：`BottomSheetContentLayout` 把 `findExitThresholdMillis()` 返回的毫秒数直接当作进度阈值，`animationProgress.value <= offScreenTarget` 立即成立，随后 `snapTo(0f)`，关闭在 20–30ms 内完成。所有 `OverlayBottomSheet` 都受影响；出现不受影响，因为入口走另一条路径。升级到 **0.9.5-rc04** 后，`offScreenTarget` 改为 0–1 的进度阈值，`findExitThresholdMillis` 只用于遮罩时长，退场恢复为 miuix 的 spring 滑动/淡出。
2. **调用方提前移除内容**：若 `show` 与 `if (data != null)` 由同一状态驱动，关闭时内容先塌成 0 高度，即使组件退场正常，滑出的也是空 sheet。对可空数据用 `rememberLastNonNull` 保留最后内容；对布尔门控（图片输入、辅助面板）直接去掉内容门控，因为 `OverlayBottomSheet` 只会在可见/退场期间组合 content。图片输入另将 `onCancelImage()` 延迟到 `onDismissFinished`，退场期间保持 `connectionOpen=true`。

```kotlin
val shownDetail = rememberLastNonNull(detail)
OverlayBottomSheet(show = detail != null) {
    shownDetail?.let { ... }
}
```

扫描、进度、成功、错误以及仓库详情五个 sheet 都采用这一处理；退场期间按钮会按实时状态禁用，避免在滑出过程中重复导入或重复选择。其他页面的内容门控也已按同样方式清理（图片输入、辅助面板、历史详情、分享冲突、语言选择、AI 润色价格/筛选/模型列表）。

### 4.5 文案

新增中英文资源：

- `local_model_files`、`local_model_scan_found`、`local_model_scanning_title`、`local_model_importing_title`、`local_model_progress_percent`；
- `local_model_step_copy`、`local_model_step_verify`、`local_model_step_save`、`local_model_cancel_import`；
- `local_model_imported_title`、`local_model_imported_total`、`local_model_verified`、`local_model_use`、`local_model_done`、`local_model_mode_copy_badge`；
- `local_model_delete_reference_summary`。

修改：复制说明去掉「最稳定」前缀（改为徽标），引用说明改为「不额外占用空间，原文件夹需保持不动」。`python scripts/check_i18n.py` 通过。

## 5. 验证

### 5.1 构建与静态检查

| 项目 | 命令 | 结果 |
| --- | --- | --- |
| Debug 构建 | `scripts/gradle.ps1 :app:assembleDebug` | 通过 |
| JVM 单元测试 | `scripts/gradle.ps1 :app:testDebugUnitTest` | 通过 |
| Lint | `scripts/gradle.ps1 :app:lintDebug` | 通过 |
| 国际化 | `python scripts/check_i18n.py` | `I18N checks passed: en, zh-Hans` |

### 5.2 仪器化 UI

在隔离包 `seeyuer.sayin.imagetest` 上执行：

| 用例 | 结果 |
| --- | --- |
| `MobileShellInstrumentedTest#settingsExposeModelManagementAndFloatingButtonOptions` | 通过（覆盖模型管理、文件展开、来源文案） |
| `MobileShellInstrumentedTest#translationSettingsSwitchOnlyAmongImportedModelsInline` | 通过 |
| `MobileShellInstrumentedTest` 全类 42 项 | 40 通过；2 项 `draftToolbarSettings*` 失败 |

以上为 miuix 0.9.5-rc02 阶段的结果。rc04 升级与全弹窗改动后，按用户要求未再运行测试套件，只做了一次最小复现：图片弹窗关闭的 `onDismissFinished` 耗时从 rc02 的 24ms（瞬变）变为 rc04 的 136ms（完整滑出），内容保持到滑出结束。最终版本尚未执行自动测试。

两项失败均在 `draftToolbarSettings*`，原因是测试查找 `settings-draft-toolbar-reset`，而该 testTag 在当前实现中不存在，与本地模型改动无关，属于工作区既有的草稿工具栏测试/实现不一致。未修改该无关问题。

### 5.3 真机手动链路

在 Redmi K40（Android 13，`dc39c31d`）上验证：

1. 复制导入 Qwen3-ASR 1.7B（2.40 GB）：扫描结果 → 复制默认 → 进度 30% → 成功 → `设为使用中`，模型卡变为 `使用中`，占用从 5.74 GB 增至 8.15 GB。
2. 原路径引用 Qwen3-ASR 1.7B：方式卡切换 → 未授权时提示与「授予所有文件访问权限」→ 系统设置授权返回后主按钮启用 → `校验文件` 进度 → 成功 → 页面显示 `模型占用 · 1 个 / 0 B` 和引用说明。
3. 文件树展开显示 `conv_frontend.onnx`、`decoder.int8.onnx`、`encoder.int8.onnx`、`tokenizer/` 及三个 tokenizer 文件。
4. 已导入详情显示 `设为使用中` 与 `删除本地模型`；使用中详情只显示删除；引用模型删除文案为「停止引用…」。
5. 截图见 `docs/ui-verification/97-*.png`。
6. rc04 最小复现：图片弹窗关闭的 `onDismissFinished` 从 rc02 的 24ms 变为 136ms，图片内容保持到滑出结束；未执行测试套件。

### 5.4 验证边界

- 未在 API 29/37 真机上重复本流程；本次仅在 Android 13 设备验证。
- 未验证「上一级文件夹包含多个模型」的真机多选导入；该分支由原有 `ModelScan` 逻辑支持，本次只重做展示与按钮文案。
- 未在真机触发复制中断、空间不足、哈希失败等错误路径；错误 sheet 沿用原有 `ModelOperationProblem` 展示。
- 参考图使用 iOS 风格尺寸与列表密度，本实现按 miuix/Android 的 20dp 页边距、16dp 卡片圆角和现有字体阶梯适配，不逐像素复刻。

### 5.5 测试事故记录

执行 `:app:connectedDebugAndroidTest` 单测过滤时，MIUI 以 `INSTALL_FAILED_USER_RESTRICTED` 拒绝安装 test APK；UTP 在清理阶段移除了日常包 `seeyuer.sayin`，导致本机日常包的配对、草稿、历史和已导入模型数据丢失。随后通过 root `pm install` 重新安装同一 Debug 包，并删除测试用原路径引用、撤销测试授予的「所有文件访问」、移除推送到 `/sdcard/Download` 的 Qwen3-ASR 0.6B 测试文件和 `/data/local/tmp` 临时 APK。代码与 UI 验证不受影响，但本机日常包需要重新配对；该事故不是产品行为，也不能用测试数据恢复配对或历史。后续在 MIUI 上运行仪器化测试应优先走 `scripts/verify_android_transport.ps1` 的隔离包安装路径，或显式使用 `-UseExistingRootInstall`，不要让 UTP 自行清理日常包。

## 6. 结论

导入流程从“一个摘要按钮 + 一个文件夹选择器 + Toast”变为“模型资料 → 扫描确认 → 方式选择 → 阶段进度 → 成功与设为使用中”的可解释链路；复制与引用、权限、校验和删除语义在界面上有明确对应，且继续复用原有的校验、原子发布和会话模型选择实现。
