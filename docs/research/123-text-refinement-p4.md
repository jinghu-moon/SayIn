# 123 · P4 离线执行

2026-12-18 · [实施计划](../123-android-text-refinement-implementation-plan.md) · [P1 模型质量结果](123-text-refinement-p1.md)

P3 的本地选择现可经公共草稿入口执行。独立翻译和离线整理共用一个串行 GGUF 所有者。取消撤销回写授权，原生任务退出后才释放或删除权重。一次结果的回写核对当前草稿、选区、设置及验证过的权重文件身份。仅开放已经在 K40 跑通真实链路的 Qwen3.5-0.8B，保留质量提示，无推荐标识。其他七款仍保留在专项台账。

## 真机专项

Redmi K40 安装 arm64 隔离包、引用真实权重。`am instrument` 通过 `-e refinementNetwork online` 和 `offline` 分别运行 `LocalRefinementInstrumentedTest`。断网测试期间关闭 Wi-Fi，手机移动数据原已关闭，验证后恢复 Wi-Fi。联网用同一个 HTTP 夹具作阳性对照。离线路径的 HTTP 计数和云端用量增量均为 0，切换云端后两者均为 1。

| 真机合成样例 | 运行结果 |
| --- | --- |
| 语音整理 | 输出变化，保留选区外文字，可一步撤销；合成识别定稿驱动自动整理 |
| 文本校对 | 完整返回原句，样例错字未修正 |
| 结构化列表 | 完整返回原句，样例未结构化 |
| 正式化改写 | 完整返回原句 |
| 精简改写 | 完整返回原句 |
| 自定义改写 | 完整返回原句 |
| AI 翻译 | 输出变化，保留选区外文字，可一步撤销 |

超预算、用户取消、离开界面、正在生成时更改模型 ID 和外部文件移走均保留原草稿。文件恢复后可重新选择并使用。真实模型引用删除及源文件保留见 P3；定稿驱动用可控识别夹具，麦克风与真实电脑落字另由 P6 验收。先前把校对样例必须改对作为链路冒烟门槛时记录到 `NoChange`，随后使用实际能改写的语音样例核对回写与撤销，保留原校对样例及其质量失败。

## 回归

81 项 Android 定向 JVM 测试及 3 项共享 GGUF JVM 测试通过。英文与简体中文资源检查、`:app:lintDebug`、`:app:assembleDebug`、arm64 隔离应用及测试 APK 构建通过。K40 的云端整理、独立翻译会话与说话页套件报告 42 项，41 项执行通过，1 项模型存储测试按常规参数跳过。日志位于 `build/refinement/p4-debug.log`、`p4-arm.log`、`p4-k40-regression.instrumentation.log`、`p4-k40-online-r3.instrumentation.log` 及 `p4-k40-offline-r3.instrumentation.log`。
