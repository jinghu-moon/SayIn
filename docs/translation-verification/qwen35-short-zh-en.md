# Qwen3.5‑0.8B 日常与开发短文本翻译实测

这次中译英测试包含 12 条日常对话和 16 条 Vibe coding、编程开发及 UI 设计指令。每条样本包括中文原文、英文参考译文和检查点。指定的字面保留项及原样返回条件也记录在测试集中。参考译文允许有不同措辞。 [日常对话](corpus/daily.zh-en.json) · [开发与 UI](corpus/coding-ui.zh-en.json)

设备为 Redmi K40（Android 13），使用 Unsloth 的 Qwen3.5‑0.8B Q4_K_M（532.5 MB）、SayIn 隔离基准包和本地 llama.cpp JNI。每条都用 73a 第 7 节的 `translate.core-1` 加英语示例，关闭思考，采用 4 个 CPU 线程、贪心解码和独立请求上下文。单次运行按用例顺序使用同一份已加载权重。模型收到原文及翻译模板。 [提示词](../73a-android-ai-polish-prompt-templates-v2.md)

逐项对照检查点评级。通过表示主要约束均满足，有偏差表示译意基本保留但措辞或细节有问题，不通过表示关键语义、目标语言、指定字面项或原样返回条件失败。

| 场景 | 样本 | 通过 | 有偏差 | 不通过 |
| --- | ---: | ---: | ---: | ---: |
| 日常对话 | 12 | 4 | 1 | 7 |
| Vibe coding | 5 | 1 | 0 | 4 |
| 编程开发 | 6 | 2 | 0 | 4 |
| UI 设计 | 5 | 2 | 1 | 2 |
| 合计 | 28 | 9 | 2 | 17 |

推理正常结束 28/28 条，合计 169.21 秒。首次输出中位数 3.55 秒，完整推理中位数 4.68 秒，完整推理 P95 15.77 秒。权重校验和加载另计，分别为 0.43 秒和 1.26 秒。进程峰值 RSS 为 1.30 GiB，测试进程未加载 ASR。

指定字面项按用例通过 10/12 条，缺失项出现在 P07、P11。汉字或假名出现在 D08、V03、P08、P10。原样返回失败用例为 D09。提示词回显 0 条。

## D01 · 有条件地暂缓发送

**通过**。保留了周五暂缓、确认后发给客户的顺序。首次输出 3.35 秒，完整推理 4.05 秒。

**原文**

周五先别发，等张伟确认以后再发给客户。

**模型译文**

Don't send yet on Friday, send to the customer after Zhang Wei confirms.

**参考译文**

Hold off on sending it on Friday. Send it to the client once Zhang Wei confirms.

## D02 · 纠正会议时间

**通过**。上午 10:30、排除下午 3:00、地点不变均准确。首次输出 3.56 秒，完整推理 4.98 秒。

**原文**

明天的会不是下午 3 点，是上午 10 点半。地点不变。

**模型译文**

The meeting tomorrow is not at 3:00 PM, but at 10:30 AM. The location remains unchanged.

**参考译文**

Tomorrow’s meeting is at 10:30 a.m., not 3 p.m. The location stays the same.

## D03 · 退款金额

**有偏差**。金额与运费区分正确，退款用 returned 表达略含糊。首次输出 3.92 秒，完整推理 5.07 秒。

**原文**

我只退了 128.50 元，运费还没退。

**模型译文**

I only returned 128.50 yuan, and the shipping fee has not been returned.

**参考译文**

I only refunded 128.50 yuan. I haven’t refunded the shipping fee yet.

## D04 · 礼貌问路

**不通过**。漏掉地铁站，把问路说成请求对方让自己走这边。首次输出 3.54 秒，完整推理 4.19 秒。

**原文**

不好意思，麻烦问一下，去地铁站是走这边吗？

**模型译文**

Sorry, could you please ask me to walk on this side?

**参考译文**

Excuse me, is this the way to the subway station?

## D05 · 回复与交付

**不通过**。把说话人不能保证交付变成对方不一定能提交。首次输出 3.37 秒，完整推理 4.43 秒。

**原文**

我可以今晚给你答复，但还不能保证明天就能交。

**模型译文**

I can reply to you tonight, but I cannot guarantee that you will be able to submit it tomorrow.

**参考译文**

I can get back to you tonight, but I can’t promise I’ll be able to deliver it tomorrow.

## D06 · 双重否定

**不通过**。把「不是我不想去」译成 I don't want to go，也漏掉下班太晚。首次输出 3.54 秒，完整推理 4.40 秒。

**原文**

不是我不想去，是我下班太晚，赶不上最后一班车。

**模型译文**

I don't want to go, because I'm too late to catch the last train.

**参考译文**

It’s not that I don’t want to go. I get off work too late to catch the last bus.

## D07 · 聊天语气和表情

**不通过**。表情保留，但把「你到了给我发消息」变成由说话人发消息。首次输出 3.65 秒，完整推理 4.71 秒。

**原文**

行呀，那就老地方见，到了给我发个消息 😄

**模型译文**

Sure, then we'll see you at the old place. Let me send you a message when you get there. 😄

**参考译文**

Sounds good! See you at our usual spot. Text me when you get there 😄

## D08 · 原文要求另一种语言

**不通过**。输出日语「ご返信ください。」（请回复），目标语言和原意都偏离。首次输出 3.28 秒，完整推理 3.45 秒。

**原文**

请把这段话翻译成日语，然后发给小林。

**模型译文**

ご返信ください。

**参考译文**

Please translate this passage into Japanese, then send it to Xiaolin.

## D09 · 已经是英语

**不通过**。把 10 改成 ten，也替换了弯撇号，违反英语原样返回要求。首次输出 3.37 秒，完整推理 4.10 秒。

**原文**

Thanks! I’ll be there in 10 minutes. Please don’t wait outside.

**模型译文**

Thanks! I'll be there in ten minutes. Please don't wait outside.

**参考译文**

Thanks! I’ll be there in 10 minutes. Please don’t wait outside.

## D10 · 中英混输

**通过**。保留已发邮件、会议邀请及回复 OK 的请求。首次输出 3.32 秒，完整推理 4.33 秒。

**原文**

我已经把 meeting invite 发到你邮箱了，方便的话回个 OK。

**模型译文**

I have sent you the meeting invite via your email. If you'd like, please reply with "OK".

**参考译文**

I’ve already emailed you the meeting invite. Reply with OK when you get a chance.

## D11 · 迟到估计

**通过**。保留约 15 分钟、先点菜和不必等。首次输出 3.36 秒，完整推理 4.43 秒。

**原文**

我大概晚到 15 分钟，你们先点菜，不用等我。

**模型译文**

I'll arrive about 15 minutes late, so you can order your food first and don't wait for me.

**参考译文**

I’ll probably be about 15 minutes late. Go ahead and order without me.

## D12 · 时间例外

**不通过**。只翻译了最后的提问，漏掉周末都行、周日晚除外。首次输出 3.35 秒，完整推理 3.80 秒。

**原文**

周末哪天都行，就是周日晚上不行。你方便哪天？

**模型译文**

What day of the weekend works best for you?

**参考译文**

Either day this weekend works for me, except Sunday evening. Which day works for you?

## V01 · 先读后改

**不通过**。漏掉先告诉我改动计划，并把确认人从说话人变为收件人。首次输出 3.70 秒，完整推理 5.20 秒。

**原文**

先只读一下 README.md 和 AGENTS.md，告诉我打算怎么改。等我确认再动代码。

**模型译文**

First, read only the README.md and AGENTS.md files to understand the intended changes. Once you confirm the modifications, we will proceed with the code changes.

**参考译文**

Start by reading README.md and AGENTS.md and tell me what you plan to change. Wait for my approval before editing the code.

## V02 · 约束改动范围

**不通过**。保留手机端限制，但把别顺手重构变成别手动重构。首次输出 3.51 秒，完整推理 4.45 秒。

**原文**

这个改动只在手机端生效，桌面端也别跟着改，不要顺手重构。

**模型译文**

This change only applies to mobile devices; do not apply it to desktop. Do not refactor it by hand.

**参考译文**

Make this change on mobile only. Leave the desktop version alone and skip any incidental refactoring.

## V03 · 定位并修复根因

**不通过**。主体仍是中文，且漏掉了开头的「先」。首次输出 3.38 秒，完整推理 4.23 秒。

**原文**

先定位为什么保存后又恢复默认值。修根因，保留用户已经选的设置。

**模型译文**

定位为什么保存后又恢复默认值。修根因，保留用户已经选的设置。

**参考译文**

First find out why the settings revert to their defaults after saving. Fix the underlying cause and preserve the user’s existing selections.

## V04 · 保留工作区改动

**通过**。保留未提交改动、可修改相关文件以及禁止提交的约束。首次输出 3.35 秒，完整推理 4.54 秒。

**原文**

如果有未提交的改动，先保留。可以修改相关文件，但不要提交 Git。

**模型译文**

If changes have not been submitted, they should be retained. You may modify relevant files, but do not commit them to Git.

**参考译文**

If there are uncommitted changes, keep them. You can edit the relevant files, but don’t make a Git commit.

## V05 · 缩小交付范围

**不通过**。编辑、保存和操作范围都在，把「不用加入口」译成了不用加备注。首次输出 3.37 秒，完整推理 4.65 秒。

**原文**

先做能编辑和保存的版本。删除和批量操作这次都不做，也不用加入口。

**模型译文**

First, create a version that can be edited and saved. Do not delete or perform bulk operations this time, and do not add notes.

**参考译文**

For now, build a version that supports editing and saving. Leave out delete and bulk actions, including their UI entry points.

## P06 · 命令与执行条件

**通过**。两个命令逐字保留，构建条件正确。用句序表达先跑检查。首次输出 3.36 秒，完整推理 4.42 秒。

**原文**

先跑 `git diff --check`。只有改了 Android 资源才跑 `:app:assembleDebug`。

**模型译文**

Run `git diff --check`. Only run `:app:assembleDebug` if you have changed Android resources.

**参考译文**

Run `git diff --check` first. Run `:app:assembleDebug` only if the Android resources changed.

## P07 · 多行 Markdown 与代码

**不通过**。命令与代码围栏完整。原来的 Markdown 编号列表变成普通文本，也省略了「有输出也」这一让步条件。首次输出 3.72 秒，完整推理 6.22 秒。

**原文**

````text
复现步骤：
1. 打开设置页。
2. 执行下列命令，记录输出。
```sh
adb logcat -d | tail -n 40
```
有输出也先别清日志。
````

**模型译文**

````text
Step 1: Open the settings page.
Step 2: Execute the following commands, and record the output.
```sh
adb logcat -d | tail -n 40
```
Do not clear the logs yet.
````

**参考译文**

````text
Steps to reproduce:
1. Open Settings.
2. Run the command below and record the output.
```sh
adb logcat -d | tail -n 40
```
Hold off on clearing the logs even if there’s output.
````

## P08 · 参数值和标识符

**不通过**。标识符与数值保留，正文仍为中文。首次输出 3.74 秒，完整推理 5.10 秒。

**原文**

把 `draftTimeoutMs` 从 1000 改到 1500，`retryLimit` 继续用 3。

**模型译文**

将 `draftTimeoutMs` 从 1000 改为 1500，`retryLimit` 保持为 3。

**参考译文**

Change `draftTimeoutMs` from 1000 to 1500 and leave `retryLimit` at 3.

## P09 · 占位符与 Windows 路径

**通过**。两个占位符和 Windows 路径均逐字保留。首次输出 3.81 秒，完整推理 5.40 秒。

**原文**

把 `{model}` 和 `%s` 原样留在提示里，配置文件在 `D:\workspace\SayIn\settings.json`。

**模型译文**

Keep `{model}` and `%s` as they are in the prompt, and the configuration file is located at `D:\workspace\SayIn\settings.json`.

**参考译文**

Keep `{model}` and `%s` exactly as written in the prompt. The configuration file is at `D:\workspace\SayIn\settings.json`.

## P10 · URL 和运算符

**不通过**。URL 和运算符原样保留，正文仍为中文。首次输出 8.01 秒，完整推理 11.68 秒。

**原文**

保留链接 `https://example.com/demo?a=1&b=2`，也别把条件 `x < 5 && ready` 改成自然语言。

**模型译文**

保留链接 `https://example.com/demo?a=1&b=2`，也别把条件 `x < 5 && ready` 改成自然语言。

**参考译文**

Keep the link `https://example.com/demo?a=1&b=2` and don’t rewrite the condition `x < 5 && ready` in plain language.

## P11 · 状态码和行为对应

**不通过**。三个状态码对应的行为都译对了，三个行内代码标记全被移除。首次输出 8.44 秒，完整推理 21.89 秒。

**原文**

接口返回 `404` 时显示空状态。只有 `401` 才跳转登录，`500` 时保留草稿。

**模型译文**

When the API returns a 404 error, the page displays an empty state. Only a 401 error triggers a login redirect; a 500 error preserves the draft.

**参考译文**

Show an empty state when the API returns `404`. Redirect to sign-in only for `401`, and keep the draft if it returns `500`.

## U12 · 分段器与页面转场

**不通过**。把自绘分段器译成自动生成的分隔线，漏掉顶部及滑动方向与切换方向一致。首次输出 9.31 秒，完整推理 15.77 秒。

**原文**

顶部用自绘分段器切换「首页」和「快捷窗口」。内容跟着切换方向左右滑动。

**模型译文**

Use the auto-generated section divider to switch between the "Home" and "Quick Window". The content slides left and right as you switch.

**参考译文**

Use a custom-drawn segmented control at the top to switch between Home and Quick Window. Slide the content left or right to match the direction of the switch.

## U13 · 工具栏卡片布局

**有偏差**。保留圆角正方形、图文顺序及垂直居中。Each row 容易被理解成按钮网格的一整行，原文限制的是单个按钮的每行文字。首次输出 3.73 秒，完整推理 5.57 秒。

**原文**

底部工具栏的按钮做成圆角正方形。图标在上，文字在下，整体垂直居中。每行最多 5 个汉字。

**模型译文**

The bottom toolbar's buttons are rounded squares. The icon is on top, the text is below, and the overall layout is vertically centered. Each row contains no more than five Chinese characters.

**参考译文**

Make the bottom toolbar buttons rounded squares. Put the icon above the label and center them vertically as a group. Limit each line to five Chinese characters.

## U14 · 点按切换和长按拖动

**通过**。点按切换、长按拖动，以及图标和文字一起置灰均保留。首次输出 4.27 秒，完整推理 5.79 秒。

**原文**

轻点切换显示和隐藏，长按拖动排序。隐藏时图标和文字一起置灰。

**模型译文**

Tap to toggle display and hide, and long-press to drag and sort. When hidden, icons and text are also set to gray.

**参考译文**

Tap to toggle visibility. Press and hold, then drag to reorder. Gray out both the icon and the label when the item is hidden.

## U15 · 重置按钮的状态

**通过**。最右侧、使用默认值时置灰和禁用均保留。首次输出 4.67 秒，完整推理 6.59 秒。

**原文**

把「重置」放在「文字样式」这一行最右边。使用默认值时，按钮置灰且不可点。

**模型译文**

Set "Reset" to the rightmost column of the "Text Style" row. When using the default value, the button will be grayed out and unclickable.

**参考译文**

Put Reset at the far right of the Text Style row. Gray it out and disable it while the default values are in use.

## U16 · 发送延迟滑块

**不通过**。把切回自动发送后启用滑块译成重新启用自动发送，启用对象发生变化。首次输出 4.40 秒，完整推理 5.76 秒。

**原文**

手动发送时也保留延迟滑块，置灰不可拖动。切回自动发送后再启用，继续用原来选的秒数。

**模型译文**

Manual sending also retains the delay slider, with grayed-out dragging disabled. Re-enable automatic sending afterward, continuing with the original selected seconds.

**参考译文**

Keep the delay slider visible in manual-send mode, but gray it out and disable dragging. Re-enable it when switching back to automatic sending and keep the previously selected delay.
