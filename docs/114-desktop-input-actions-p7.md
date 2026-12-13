# P7 输入动作协议与账本

基线见 [P6](113-desktop-input-actions-p6.md)。本机证据在 `docs/research/114-p7-20261213-0120`。输入动作能力仅公布 `input.actions.v1`。普通 submit 直接校验 v3，无内部改写。协议按 [107 第十节](107-desktop-input-actions-refactor.md) 实施。

P10 补充了 schema 7 升级对照。旧版提交可能来自应用按钮，清空与提交的历史方法统一标为 unknown，保留动作、确认结果、顺序和版本。配对替换只允许无核对范围的清空未知终态转移。普通 submit 反序列化直接拒绝 key 和内部 input 两类载荷，返回 INVALID_REQUEST。

- `input.inspect` 带关联 ref、action、preview。返回 `input.inspected`，仅 preview 为真时带瞬时 snapshot。受阻无 id，降级清空和终端为 confirm_required。第三方窗口级表面名为 terminal_window。
- `input.execute` 除 v、t、session_id 外只接受电脑签发的 id。签发后单调时钟 60 秒到期，同会话较新检查替换旧动作。执行前过期或失效只返回 rejected 与 reason，无持久 request_rev。不能改动作或注入键值。
- `input.result` 复用执行 ID，开始为 executing 和版本 0，终态为 cleared、requested、rejected 或 uncertain，执行后版本 1。需要本地核对时附 review_required。推送与 query 共用同一编码，未找到为普通 unknown。预览不进入收据或历史。
- 账本 schema 8 将 action_kind 与 method 独立，非动作该列为 NULL，confirmed 仅对核实清空为真。旧配对、历史、去重键和收据不删除。仅数据库升级事务解读历史动作标记，无法还原的旧清空方法记 unknown。无旧帧兼容分支。单纯读回不明无核对闸门，可以转移只读查询权。按键释放、目标风险、执行中重启与提交不明都保留本地核对。

接收器所有目标、传输所有目标、工作区 Clippy 通过。真实 WSS 验证 B10 非活动设备隔离、B12 通用 query、重复确认只收到一次 Enter、重连原回执完全相同（会话号除外）、未执行旧确认失效。B11 重启后配对替换及读回不明收据转移通过。另通过 59,999 / 60,000 / 60,001 ms 边界、原生跨进程与预览夹具、Edge 8 组和 Notepad3 5 组。旧脚本预检用例由 P6 实际键记录器和新 WSS 断线去重测试替代。测试补充了非法动作篡改帧后触发原速率上限，按 10 帧每秒等待令牌恢复后通过，生产限制不变。
