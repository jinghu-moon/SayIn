# 清空和提交弹窗的应用图标

2026-12-13 · [同一个 Edge 输入框的提交弹窗](ui-verification/120-edge-submit.png) · [清空弹窗](ui-verification/120-edge-clear.png)

## 原因与修复

原先两个弹窗共用界面，预检只给应用名称，图标来自每 500 ms 更新的前台通知。通知可能还没到、过期或属于另一个应用。同名应用也可能共用错误图标。隐藏实时通知后，手机到 Edge 的提交测试能读到应用名和预览，但真实图标断言失败。

首次将图标随预检返回后，Edge 测试仍未取得图标。实际提取结果表明，48×48 原始 RGBA 编码为 WebP 后，Edge 为 4,850 字节，Chrome 为 4,234 字节，两者均超过 4,096 字节上限。原先这类图标会被整个舍弃。

现在两个动作均在一次预检中确定目标可执行文件，图标只用剩余预检时间读取。应用名称与图标一起显示，不读取手机缓存的前台通知。无预览且允许直接执行时略过图标，强制确认仍可带图标。图标缺失、超时、无效或整帧超限时只降级图标，保留原有授权与可用性检查。

图标编码器优先保留原始像素。仅在超限时，用原始 RGB 依次尝试每通道 7、6、5 位精度，透明度与尺寸不变，单通道误差不超过 4。Edge 实测 3,946 字节，Chrome 3,798 字节。资源管理器原图 3,496 字节，解码像素保持完全一致。前台提示与执行历史共用该编码器。预检图标不写入待执行计划或回执。

## 定向验证

- 在 `desktop` 运行 `cargo test -p sayin-receiver --lib --locked application_icon` 和 `cargo test -p sayin-transport --lib --locked icon`，覆盖透明度、误差上限、无法压缩的图片、帧上限、预览和动作 ID 保留。
- Android 的 `InputActionsTest` 和 `InputActionInstrumentedTest` 覆盖无效图标、无实时通知、前台切换、同名应用、预览和强制确认。
- 设置 `SAYIN_TEST_DEVICE`、`SAYIN_CAPTURE_INPUT_SHEET=1`、`SAYIN_VERIFY_PHYSICAL_LAN=1`，运行 `cargo test -p sayin-transport --test network --locked android_to_foreground_ime -- --ignored --nocapture`。手机通过真实局域网连接隔离 Edge 合成页，测试向弹窗传入空的实时前台状态。两次核对 48×48 图标与实际显示节点，截图均显示 Microsoft Edge 图标和名称。Chrome 经回环复验通过。截图中的随机字符串用于确认目标，未向真实会话发送内容。
