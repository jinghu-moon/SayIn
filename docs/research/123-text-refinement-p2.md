# 123 · P2 文本整理公共流程

执行日期 2026-12-17 至 12-18。定向真机验收通过。P1 于 12 月 18 日经用户放行并单独推送。[实施计划](../123-android-text-refinement-implementation-plan.md) · [P0 基线](123-text-refinement-p0.md)

## 行为对照

| 路径 | P0 | P2 |
| --- | --- | --- |
| 手选文本校对 | 语音来源可使实际请求回到语音整理 | 发送用户选定模式生成的消息 |
| 应用写法 | 关闭后，窗口名称仍可能影响提示词 | 关闭时移除应用派生信息，手选场景优先于从目标应用猜测 |
| 输出实体与选区 | 校验使用还原后的值，回写可能采用原始实体 | 检查并写回同一个还原结果，保留原选区边缘及选区外文本 |
| 再次整理 | 返回相同文本会丢失此前的待确认标记 | 无变化、失败和取消均保留此前对比与待确认状态 |
| 服务结算 | 业务校验与用量在协议和会话之间流转 | Chat 和 Messages 共享请求准备与提交规则，云端后端负责调用及结算 |
| 请求迟到 | 选区移动可能不改变草稿版本 | 额外核对当前选区，迟到结果不覆盖草稿，已发生的云端用量仍登记 |

## 验证

按计划 7.2 节运行定向 JVM 过滤条件。共 101 项，0 失败、0 跳过。英文和简体中文键及占位符检查、`:app:lintDebug`、`:app:assembleDebug`、arm64 与 x86_64 隔离构建通过。原始日志位于 `build/refinement/p2-final-jvm.log`、`p2-final-arm.log`、`p2-final-emulator.log` 和 `p2-final-presentation.log`。云端请求使用协议模拟，未调用真实付费服务。

~~~powershell
adb -s $serial shell am instrument -w -r -e class 'seeyuer.sayin.ui.PolishUiInstrumentedTest,seeyuer.sayin.polish.PolishUsageStoreInstrumentedTest,seeyuer.sayin.ui.UnifiedSpeakInstrumentedTest' seeyuer.sayin.imagetest.test/androidx.test.runner.AndroidJUnitRunner
~~~

同一台 API 35 x86_64 模拟器上先后安装 P0 与 P2 隔离包运行上列 33 项，两次均通过 32 项。失败均为 `newlineAndParagraphToolsEditAndSelectTheDisplayedDraft`。组合运行时 IME 升起，页面高度从 1,420 px 降为 774 px，第二行工具裁剪后换行按钮的可见边界为零。保留原断言，当前模拟器结果记为已有失败。日志分别为 `build/refinement/p0/emulator-baseline-combined.instrumentation.log`、`build/refinement/p2-final-emulator.instrumentation.log` 和 `build/refinement/p2-emulator-combined-diagnostics.instrumentation.log`。

Redmi K40（Android 13、arm64）成功覆盖安装本轮应用与测试隔离包。使用上列命令完成 33 项定向回归，全部通过，耗时 83.166 秒。最终 arm64 构建日志为 `build/refinement/p2-final-arm-presentation.log`，设备结果为 `build/refinement/p2-final-k40.instrumentation.log`。设备使用含 P1 共享运行时的 P2 构建。
