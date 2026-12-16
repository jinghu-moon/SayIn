# SayIn 离线标点模型交接（L1 阶段，2026-12-13）

> **2026-12-16 更新**　接手训练请先读 [121 中文离线标点恢复训练交接（L1 至 V54）](121-offline-punctuation-training-handoff-v54.md)。日常包保留 L1，完整 V5 ELECTRA 为研究基线。本文保留早期实现、采集和历史回放记录。

**2026-12-15 V39 轻量底模对照完成，日常手机保留 L1。** 首批 3 万条去断句标点输入、五教师硬标签、五轮训练。沿用 V37 原始编码器加新分类头的设置，学习率 0.000012 三种子公开 INT8 句中 F1 为 PMP-H256 39.46%、ERNIE 3.0 Tiny Nano V2 38.54%、MiniRBT-H256 56.92%。追加学习率 0.0001 单种子同条件对照，依次为 49.56%、55.32%、63.38%，结构题 24、27、34 对，41 条可判口语严重误断 6、2、3 条。L1 为 60.10%、21 对、0 条。PMP 只迁移编码器，ERNIE 映射到共享词表。主实验首种子 K40 的 512 字 P95 为 PMP 129–131 毫秒、ERNIE 120–121 毫秒、L1 129–131 毫秒。包内标点估算分别 8.75、7.11、8.05 MiB。两候选跨设备最大分数差均低于 1。补充组未单独上机。共 9 次 GPU 训练，未使用剩余 7 万条。完整数据见本机 `Model-Training/prepared/l1/v39/REPORT.md`。

**2026-12-15 V38 建议将研究主力换为 12 层 ELECTRA，日常手机保留 L1。** 三套同训练历史的 V5 任务权重各用 3 万条无标点输入、五教师硬标签续训五轮，按开发集选轮，另测 8 层 ELECTRA。H256、12 层 ELECTRA、LERT、8 层 ELECTRA 三种子平均公开 INT8 句中 F1 依次为 67.08%、73.25%、73.67%、64.67%，结构题为 45.33、69.33、65.33、42.00 对。41 条可判旧口语的严重误断依次为 4/5/5、0/0/0、1/1/1、4/5/6。ELECTRA 续训前已达 73.84%，保留 V5 对照。K40 12 层 ELECTRA 的 512 字 P95 约 230 毫秒，跨设备最大分数差 1.692 超过 1.0 上限。LERT 约 234 毫秒。直接抽层后速度达标但质量低于 H256。完整证据见本机 `Model-Training/prepared/l1/v38/REPORT.md`。

**2026-12-15 V37 学习能力实验完成，日常手机保留 L1。** H256 在 1,000 条训练文本上完整复现 3,258 个五教师句中标点，240 条留出文本模仿 F1 为 67.32%。首批 30,000 条的 97,071 个教师句中正例全部对齐。以 L1 起步，5 轮选模、15 轮选模、固定第 15 轮三种设置，训练集类别模仿 F1 为 76.73%、79.26%、80.44%，6,880 条公开 INT8 句中 F1 为 66.225%、66.724%、66.541%，结构题平均答对 38.33、38.67、41.33 对。15 轮选模组相对原 5 轮提升 0.499 个百分点，配对 95% 区间 [+0.227, +0.778]，41 条可判口语的严重误断为 3 / 3 / 2，三次都切开“开玩笑”和“关太太”。同样从原始预训练权重加新分类头训练 5 轮，H256、H288、H312 公开 F1 为 56.92%、59.58%、54.32%。K40 上 H288 的 512 字 P95 为 150.68 / 151.09 毫秒。剩余 70,000 条未训练。完整结果与验证见本机 `Model-Training/prepared/l1/v37/REPORT.md`。

**2026-12-15 V36 同字异境配对训练完成，手机保留 L1。** 首批 30,000 条去标点输入，V34 R 设置下四组各三个种子，每轮 7,462–7,538 对。B 同批次对照、P 相对排序、T 成对跨阈值、U 逐位置跨阈值的公开 INT8 句中 F1 分别为 66.29%、66.40%、66.18%、66.27%，96 对结构题平均答对 36.67、38.00、40.67、38.33 对。T 减 B 多答对 4.00 对，配对 95% 区间 [+1.33, +7.33]，公开 F1 变化 −0.109 个百分点，区间 [−0.286, +0.069]。T 在 41 条旧口语样本中的严重误断为 3 / 2 / 3，仍切开“多么漂亮”和“关太太”。四候选首种子 K40 两轮 512 字 P95 为 128.00–131.09 ms。完整结果与回归证据见本机 `Model-Training/prepared/l1/v36/REPORT.md`。

**2026-12-15 V35 校准、词组保护与 H256 分类头对照完成，手机保留 L1。** 对 V34 R、H 和 V33 C 各三个种子的 INT8 输出做对照。R 组校准后公开句中 F1 从 66.30% 降至 65.31%，41 条可判旧口语样本中每次严重误断由 2 降至 0，平均漏断由 18.67 升至 26 条。只用字对保护的 F1 为 66.18%，仍有 2 条严重误断。补充实验在校准集匹配原断句总量，公开 F1 为 66.06%，每次 1 条严重误断。R 在 96 对题中平均 88 对的相对断句分数顺序正确，单一阈值事后最多同时答对 46–47 对。冻结 H256 后，线性与两层分类头在复核区可预测位置的二分类边界 F1 分别为 70.054% 和 70.056%。建议用同字不同语境的成对训练验证，避免继续仅调统一阈值。完整数据与限制见本机 `Model-Training/prepared/l1/v35/REPORT.md`。

**2026-12-15 V34 训练完成，日常手机保留 L1。** 五教师融合标签，首批 30,000 条无断句标点输入，H256 四组各三个种子。6,880 条公开回放 INT8 句中 F1 均值，纯硬标签 H 66.22%，有效票分布软标签 S 65.68%，保留 25% L1 约束的混合组 R 66.30%，移除约束的混合组 Z 65.80%。教师答对 85/96 对结构题，四组平均分别保留 38.33、39、35.33、36.67 对。R 在 V32 同题首种子得 59.77 分，V33 C 为 57.84 分。R 相对 C 公开 F1 仅 +0.004 个百分点，41 条可判旧口语样本的严重误断从每次 0 条增加到 2 条。后续保留 C、R 对照，优先复核切碎紧密结构的问题。四候选首种子 K40 两轮 512 字 P95 为 129.05–130.69 ms。逐组数据、读感和验证见本机 `Model-Training/prepared/l1/v34/REPORT.md`。

**2026-12-15 V33 四组蒸馏对照完成，日常手机保留 L1。** 从 L1 初始化 H256，首批 30,000 条去断句标点输入，四组各三个种子、五轮。10 万条标注已通过结构校验，额外 70,000 条只标注。6,880 条公开回放按唯一参考位置计 INT8 句中 F1，L1 为 60.10%，A Qwen4 为 66.68%，B FireRedPunc 为 64.98%，C 五教师等权为 66.29%，D 五教师按同类票数加权为 65.99%。主比较 D 减 C 为 −0.30 个百分点，按来源组配对重采样 95% 区间为 [−0.49, −0.09]。V32 同题首种子综合分 A / B / C / D 为 57.99 / 56.50 / 57.84 / 58.22。两批旧读感样本共 41 条可判，A 三个种子均误断“说，曹操曹操就到”，C、D 未出现严重误断，仍有漏断。K40 首种子四候选两轮 512 字热推理 P95 为 129.23–131.40 ms，文件均为 10,680,309 字节。建议保留 A 和 C 对照，优先复核教师分歧位置与紧密词组误断。计分、原始结果和限制见本机 `Model-Training/prepared/l1/v33/REPORT.md`。

**2026-12-15 V32 五教师评分完成，日常手机保留 L1。** 本地 10 万条标注已全部通过结构校验，仍只有首批 3 万条参与过训练。此次仅测试教师。480 条去标点输入，先固定公开句中 F1、应连应断、匿名读感和句末判断各 40、25、20、15 分。五教师投票 86.61，FireRedPunc 83.20，四教师投票 81.23，Horizon Base 77.98，Qwen4 77.17，CT-Punc Large 68.11，ERNIE P7 转换版 64.91，桌面回放 L1 INT8 53.58。五教师与 FireRedPunc 差值的配对 95% 区间为 [−0.59, +7.46]，仅 14 条口语可判断。五教师在 194 个指定间隙中有 157 个达到至少四票同意断连，仍漏掉 4 个边界。Qwen4 首轮 22 条正文不一致，约束重试后均通过。后续优先以同一首批 3 万条比较五教师、FireRedPunc 与 Qwen4 对学生的实际收益。详见本机 `Model-Training/prepared/l1/v32/REPORT.md`。

**2026-12-15 V31 训练与复核完成，日常手机保留 L1。** 本轮仍只训练首批 30,000 条无标点输入。A、C、E、F 各跑 3 个种子、10 轮。公开 6,880 条回放的浮点句中 F1 均值为 59.85%、59.92%、66.64%、65.21%。E 相对 V30 E 的变化为 −0.05 个百分点，按来源组配对重采样的 95% 区间为 [−0.30, +0.22]，延长训练和三域等权选模均未显示可靠增益。独立校准后 E、F 为 66.62%、66.01%。按唯一参考位置固定公开召回 66%，E、F 精确率分别为 67.32%、66.04%，但旧开发集复核分区中的等召回结果为 61.03%、61.21%。新增 36 条匿名评审中 27 条可判，INT8 L1、E、F 自然数为 3、8、11，严重误断为 0、0、2。原 49 条可判面板中 E INT8 仍有 4 条严重误断。K40 首种子 E 两轮 512 字 P95 为 131.83 / 131.76 ms。完整对照、同分和重复命中复算、读感局限及下一步见本机 `Model-Training/prepared/l1/v31/REPORT.md`。保留 V30 E 作实验基线。另 70,000 条仅标注，进度用 `& ./Model-Training/prepared/l1/v25/status100.ps1` 查看。

**2026-12-14 V30 完成六组、三个种子共 18 次 GPU 对照，日常手机保留 L1。** 使用首批 30,000 条无标点输入和原始 Qwen4 标注。保持 70% 教师和 30% 原标注，保留 L1 分布约束的 E 组公开浮点句中 F1 均值为 66.69%，去掉约束的 F 组为 65.12%，三个种子方向一致。纯教师 L1 续训组 B 的教师一致 F1 最高，公开 F1 为 64.40%。新盲评 64 条川渝语料中 49 条可判断，L1、E、F 的自然数分别为 14、19、18，严重误断为 4、4、6。E 组首种子 INT8 为 66.81%，未上机测时延。原始 MiniRBT 组均在第 5 轮达到本轮最高分，未测出其上限。保留 E 作为研究基线。记录见本机 `Model-Training/prepared/l1/v30/REPORT.md`，标注状态运行 `& ./Model-Training/prepared/l1/v25/status100.ps1` 查看。

**2026-12-14 V29 固定 V28 both 权重，日常手机保留 L1。** 只改变 ONNX 量化方式，未新增训练数据。逐行量化嵌入、线性层保留浮点激活、分类头浮点的组合在 6,880 条无标点公开回放中，和 FP32 输出不同的条数从 357 降到 184，句中 F1 从 66.58% 到 66.59%，90 条读感评审严重误断仍为 4 条。文件 10.67 MB，K40 两轮 512 字 P95 为 177.72 / 180.48 ms。FP32 也误断“最大，光圈”。后续优先研究训练语料中的紧密结构边界。资料、筛查与验证见本机 `Model-Training/prepared/l1/v29/REPORT.md`，标注进度用 `& ./Model-Training/prepared/l1/v25/status100.ps1` 查看。

**2026-12-14 V28 完成难例训练和量化感知训练，日常手机保留 L1。** 仅用 V27 同序首批 30,000 条，另 70,000 条只标注。公开 6,880 条无标点回放，V27 paired、V28 难例、量化感知、合用四组的 INT8 句中 F1 为 66.41%、66.41%、66.39%、66.58%，量化前后输出不同的条数为 251、295、277、357。合用组在 90 条公开评审中自然 64 条、严重误断 4 条，L1 为 62 和 1。K40 三组候选两轮 512 字 P95 为 128.69–131.78 ms。暂未证实量化稳定性改善。下一步固定权重，分别评估嵌入表与线性层。论文、同类项目及各组实测见本机 `Model-Training/prepared/l1/v28/REPORT.md`。运行 `& ./Model-Training/prepared/l1/v25/status100.ps1` 查看标注进度。

**2026-12-14 V27 先配对再分批，日常 Android 保留 L1。** 同一批 30,000 条无标点输入、原始 Qwen4 教师标注，另 70,000 条仍只标注。两组 MiniRBT-H256 在相同顺序下训练，排序对照覆盖 5,061 种相邻字。公开 6,880 条去标点回放中，只改分批与另加排序的 INT8 句中 F1 分别为 66.41% 和 66.32%，V25 为 66.33%。排序组在训练对照中多答对 25 对，但两组留出对照均为 27/96。90 条有效公开评审中，两组 INT8 严重误断为 5 和 4 条，FP32 均为 5 条。量化会改变个别姓名的断法。K40 两轮隔离探针的 512 字 P95 约 129–130 ms，两组各有 370/376 条转换样本与电脑输出一致。下一步优先研究应断和应连位置的绝对分数，以及量化稳定性。详见本机 `Model-Training/prepared/l1/v27/REPORT.md`。后续标注进度用仓库根目录的 `& ./Model-Training/prepared/l1/v25/status100.ps1` 查看。

**2026-12-14 V26 完成三组 H256 GPU 训练，日常 Android 保留 L1。** 复用 V25 首批 30,000 条，分别测试过滤部分教师标点、过滤并加入上下文排序、只加排序。额外 70,000 条仍只标注。公开无标点回放 6,880 条，句中 F1 从 V25 的 66.33% 到三组的 66.47%、66.48%、66.44%。90 条有效公开读感样本中，三组仍有与 V25 相同的 5 处严重误断，L1 为 1 处。96 组留出对照的排序正确数均为 88。先随机分批再配对仅覆盖 1,341 种相邻字组合。仅用训练集模拟先配对再分批，同样 5,061 对可覆盖 5,061 种组合。下一轮可用相同的新批次顺序对比有无排序约束，实际读感收益尚待验证。详见本机 `Model-Training/prepared/l1/v26/REPORT.md`。V26 未上机测延迟。

**2026-12-14 V25 首批 3 万条训练及两轮校准已完成，Android 保留 L1。** 首批包含 9,998 条已验证的旧标注和 20,002 条新增标注。原标注组和蒸馏组均只用这 30,000 条。无标点公开回放 6,880 条，L1、V25 蒸馏和两轮校准的句中 F1 依次为 60.10%、66.33%、66.33%、65.98%。90 条有效公开读感样本中，严重误断依次为 1、5、4、5 条。两轮校准均未充分解决专名和时间短语误断，保留原 V25 作为实验基线。详见本机 `Model-Training/prepared/l1/v25/reading/REPORT.md` 及 `Model-Training/prepared/l1/v25/calibration/REPORT.md`。额外 70,000 条分 7 片，仅作标注。运行进度在仓库根目录执行 `& ./Model-Training/prepared/l1/v25/status100.ps1` 查看。

**2026-12-14 用户已明确训练要求。** 从 V24 起，学生默认接收去掉 ASR 自带断句标点的正文，参考与教师标点只作监督。训练和验证不再默认回填模拟 ASR 标点。主评测先去标点，再整段重打，保留原 ASR 作为对照，单独计算正确标点损失。保护数字、版本、网址、代码与命令内部的符号。不得把后文 L1 的只补缺实现套用到新训练。日常 Android L1 仍按旧方式运行，V24 仅完成本机实验。复核入口为 `Model-Training/prepared/l1/v24/REPORT.md`。

本文是离线标点模型的完整交接，覆盖：接手时的状态、问题背景、当前训练方案、做过的探索与结论、测试及其本地路径、取得的提升、盲测数据现状和后续方向。

- 实验的逐步记录和原始数字见 [99 训练计划第三版](99-offline-punctuation-training-plan.md)，主要是第 12–13 节。本文与第 99 号文档冲突时，以第 99 号文档的实测记录为准。
- 生产链路见 [94 Android 定稿文本管线](94-android-final-text-pipeline.md)。
- 本文上一版写于 CT 仍在线上的时期，记录了字符 CNN 与 UER Tiny 的详细实验表，原文可在 git `9a8d463` 中查看。

## 0. 一句话现状

线上 Android 已用自研 **L1**（MiniRBT-H256，从 FireRedPunc 蒸馏，动态 INT8，10.7 MB）替换了 CT-Transformer（75.5 MB）：

- 真人口述集上句末正确率从 0.743 提升到 0.900；
- 加载时间从 690 ms 降到 188 ms，128 字输入的 P50 从 36.5 ms 降到 15.3 ms。

**2026-12-13 v10 改为 Qwen4 整段标注。** 电脑端教师只接收去掉标点的正文，自行断句并输出完整文本。407/448 条首轮通过逐字校验，另 41 条用仅约束原字和合法标点的方式重试后全部合格。抽取其中 256 条训练，另 192 条只评测。六组 H288 分类头均已在 GPU 训练并导出 INT8。学生读取无标点输入时，纯教师组相比同条件原标注组，在去标点 FLEURS 上的句中 F1 从 56.48% 升到 66.41%，Common Voice 从 55.10% 升到 67.37%。但按手机只补缺的方式回放 FLEURS，纯教师组补对 293 处、误加 530 处，现有 L1 补对 154 处、误加 230 处。保留 L1，优先研究减少误加。详见 [99 第 13.21 节](99-offline-punctuation-training-plan.md#1321-v10-用-qwen4-给整段无标点文本加标点2026-12-13) 和本机 `Model-Training/prepared/l1/v10/REPORT.md`。下条记录只适用于上一轮指定位置的分类任务。

**2026-12-13 Qwen4 已作为电脑端教师完成首轮蒸馏小试。** 已核对 Unsloth 两个分片的 SHA-256。在 96 个按类别平衡的公开 ASR 开发位置上，Qwen4 教师答对 59 个，v9 joint 学生 INT8 答对 48 个。用 256 个训练位置冻结编码器、仅调整分类头后，纯金标答对 55 个，加入 30% 教师软标签答对 54 个。FLEURS 上教师组较纯金标组少改坏 119 处，同时少纠正 39 处，仍比原 v9 joint 改坏更多。暂不全量覆盖金标，不替换 L1。详见 [99 第 13.20 节](99-offline-punctuation-training-plan.md) 和本机 `Model-Training/prepared/l1/v9/qwen/REPORT.md`。Qwen4 只在电脑训练阶段使用。

**2026-12-13 完成 v9 补标与纠错联合训练，保留日常 L1。** 从 v7 续训三组 H288。联合模型在 0.90 分数下，对 FLEURS 已有标点改对 23 处、改坏 40 处。仅删逗号时 FLEURS 和 CV 共删对 21 处，整条正确数未增加，连续发言开发集误删 1 处。两种带纠错标签的模型各扫描 3,029 组补标偏置和删除阈值，均未同时满足四集净增和两组公开 ASR 平均 F1 条件。K40 仅测现有只补缺路径，联合模型 512 字 P95 为 165.15 / 162.65 ms。下一步优先改善错标模拟、区分删除与换标点。详见 [99 第 13.19 节](99-offline-punctuation-training-plan.md) 及本机 `Model-Training/prepared/l1/v9/REPORT.md`。

**2026-12-13 v8 验证了去标点再恢复，日常包继续保留 L1。** 从 v7 H288 分别以 0%、10%、100% 的无标点样本概率续训一轮。连同现有 L1 和 v7 共五个模型，在各自冻结偏置下，直接读取部分标点、仅补缺的句中净增在四个开发集都高于先隐藏再回填及全部重打。100% 组在 FLEURS 全部重打时，纠正已有错误标点 662 处，丢失或改坏正确标点 1,903 处。只重判句中句号在公开 ASR 回放上有局部收益，连续发言模拟明显退化。后续建议在训练输入里模拟错加句号，分别统计纠错与误删，保留纯补缺作为基线。10% 组 K40 两轮 512 字 P95 为 153.53 / 164.29 ms。仅单次续训，无新盲测。详见 [99 第 13.18 节](99-offline-punctuation-training-plan.md) 和本机 `Model-Training/prepared/l1/v8/REPORT.md`。

**2026-12-13 完成 v7 LERT-Small → H288，日常包保留 L1。** 与直接蒸馏的 H288 相比，3,000 条会议模拟文本整条多对 48 条，句中净增从 +411 升至 +509，句末少对 11 条。K40 128 字 P95 约 18 ms，512 字约 154 ms，符合建议的 180 ms 上限。原口述 82 条句中净增 −3，FLEURS / CV 为 −93 / +33，仍低于现有 L1 的 −76 / +70。另试 233 组句中偏置无可行项。后续重点验证如何在连续口语中保留补标收益，同时减少单句误断和逗号漏补。单种子研究详见 [99 第 13.17 节](99-offline-punctuation-training-plan.md) 与本机 `Model-Training/prepared/l1/v7/REPORT.md`。

**2026-12-13 完成 v6 对照，保留现有 L1。** RBT4-H312 和中间层蒸馏 H256 在会议集的句末、句中净增都未超过 v5 H256 助教组。H288 的前馈层剪枝将 512 字 P95 从约 154 ms 降到约 140 ms，但没有通过开发集收尾约束。建议短句优先，128 字标点 P95 ≤ 30 ms，256 字 ≤ 100 ms，512 字优选 150 ms、可接受上限 180 ms，P99 目标 ≤ 250 ms。仅为评估建议，未修改日常包超时或既有发布标准。K40 的分窗实测和复现命令见 [99 第 13.16 节](99-offline-punctuation-training-plan.md)，本机报告见 `Model-Training/prepared/l1/v6/REPORT.md`。

**2026-12-13 完成 v5 四教师、四学生全量比较，继续保留 L1。** 四个学生均完成种子 42 的三轮训练、INT8 导出、14 组回放及 Redmi K40 两轮计时。MiniRBT-H256 在 512 字 P95 上为 131.73 / 131.65 ms，未满足开发集句末约束。H288 两轮均超过 150 ms。ELECTRA 和 LERT 的四集平均句末正确率都超过 94.5%，但长输入 P95 超过 230 ms，且 ARM 与 x86 的 INT8 最大分数差超过 1.0。详细对照见 [99 第 13.15 节](99-offline-punctuation-training-plan.md)。

- 本机 `Model-Training/prepared/l1/v5/REPORT.md` 为报告，`summary.json` 与 `paired.json` 为汇总和分组区间。候选分别在 `v5/export/{h256,h288,electra,lert}/`。以各自 `eval/<名称>/frozen.json` 为最终摘要，早期导出日志中的摘要尚未更新解码偏置。
- **LERT 助教对照已完成。** 复用上述 LERT 作为训练助教，部署图只含 H256。候选位于 `v5/export/ta256/`。相对直接蒸馏 H256，满足开发集要求的工作点从 0/221 增至 12/221。APK 标点估算 7.895 MiB，K40 两轮 512 字 P95 为 132.03 / 130.04 ms。会议模拟句中净增从 +403 到 +471，旧口述从 −3 到 −7。FLEURS 和 CV 的句中净增仍低于现有 L1。后续优先在开发集上定位漏补和误加，再决定是否进入三种子验收。
- 教师权重统一在 `Model-Training/teacher/`。FireRedPunc 原始权重、Horizon Base、CT-Punc Large 和 ERNIE P7 各一票，Q8W 提供共享分词器。P7 的权重许可与原生数值等价性待核验。本次训练、回放均在本地，未更换 Android 资产。
- 会议模拟及首批 82 条都已查看，只用于回归，后续不得按它们挑选偏置、训练样本、种子或上线模型。

**2026-12-13 完成 v4 纯文本续训，保留线上 L1。** 本轮从上一轮 v3 权重出发，复用本地语料，加入 CC0 会议逐字稿。同一批 3,000 条未参与选择的连续发言模拟文本中，线上 L1 和 v4 INT8 句末正确率分别为 89.07%、89.90%，句中净增分别为 +182、+322。首批 82 条只作回归，句末线上 / v3 / v4 分别答对 73 / 74 / 75 条，句中净增为 −7 / −3 / −7，仍未通过门禁。见 [99 第 13.14 节](99-offline-punctuation-training-plan.md)。

- v4 候选在 `Model-Training/prepared/l1/v4/export/turns-s42/`，同级实验目录 `v4/` 的 `candidate.json` 记录冻结点，`report/` 有独立文本和旧回归的配对统计。新增语料来源和许可见 [原始数据卡](https://huggingface.co/datasets/audreyt/sayit-archive-tw) 和本机 `Model-Training/dataset/sayit-tw/README.md`。
- 上一轮 v3 在 `prepared/l1/v3/export/trust-s42/`。旧版 `prepared/l1/v3/report/comparison.html` 比较线上和 v3，含私人明文，不能提交或外发。
- 训练可以完全基于文本开展，无需用户提供录音。测试用会议逐字稿模拟部分漏标，未模拟错词且无句末 KEEP。当前测试集已查看，可保留作后续回归。不得用这 82 条历史记录选择模型或偏置。

## 1. 接手时的状态

| 项目 | 接手时 |
| --- | --- |
| 线上模型 | CT-Transformer INT8 + `PunctuationGuard`，75,519,198 B，sherpa-onnx CPU 双线程，350 ms 上限，失败时原样返回 |
| 线上缺陷（当时未知） | `PunctuationRestorer` 只要有一处插入不合法就整条退回原文，句末标点也随之丢失。后来测得 fleurs 17%、真人口述 23% 的句子完全没有加标点（第 99 号文档第 12.4 节） |
| 自研候选 | 字符级膨胀 CNN（0.26–0.57 M 参数）、UER Chinese RoBERTa Tiny（3.17 M 参数）。都没有超过 CT |
| 评测 | 只有无标点输入的 243 条常规集和 72 条低频集，加 melo24、earlier8 两个小合成集。**没有任何真人 X-ASR 定稿数据** |
| 训练语料 | KdConv、LibriSpeech-PC、AISHELL-4（CC BY-SA）、WenetSpeech-Chuan（方言），以及少量手写口述样本 |
| 训练脚本 | `Model-Training/` 根目录下 6 个零散脚本，外加 `evaluation/score_punctuation.py` |

接手时在 243 条常规集上的代表结果（整条命中 / 逗号补对·预测·参考 / KEEP 误加）：

| 方法 | 整条命中 | 逗号 | KEEP 误加 |
| --- | ---: | ---: | ---: |
| CT + Guard（线上） | 113/243 | 67 / 116 / 112 | 38/44 |
| FireRedPunc Q8W | 160/243 | 94 / 130 / 112 | 42/44 |
| 字符 CNN，WSC 20k | 71/243 | 36 / 107 / 112 | 20/44 |
| UER Tiny 第三轮（场景组） | 67/243 | 9 / 18 / 112 | 2/44 |

结论是 CNN 和 UER 不是靠调参就能追上的方向：它们要么漏加（UER 逗号召回 8%），要么误加，而且评测口径本身就和产品不符。

## 2. 背景：标点模块真正面对的任务

### 2.1 位置与约束

- 链路：麦克风 → Silero VAD → X-ASR（流式 zipformer 转写模型）→ `FinalTextPolish`（热词、LocalItn 数字规范化、格式清理、用户热词）→ **标点** → 草稿。
- 标点模块只在合法的原文间隙插入 `，`、`。`、`？`，不改写原文和已有标点，保护区（路径、版本号、命令、URL 等）内不插。
- 输入上限 512 个 UTF-16 代码单元，等待上限 350 ms，超时或出错原样返回。
- 入口：[SpeechRecognition.kt](../android/app/src/main/java/seeyuer/sayin/asr/SpeechRecognition.kt) 的 `punctuate()`。只有本地识别经过它，云端识别不经过。

### 2.2 推导出问题定义的基本事实

1. **X-ASR 自带标点，句中已经做得不错。**
   - 真人口述上逗号精度 0.93、召回 0.84，句中 `。` 补对 17/21，句中 `？` 补对 9/10。
   - 朗读语料 fleurs、cv 上逗号精度 0.81–0.84。
2. **X-ASR 几乎从不收尾。** 原样输出的句末正确率在 fleurs 上只有 0.008，cv 上 0.012，真人口述 0.200。
3. **因此主问题是句末三分类**：KEEP、`。` 还是 `？`。句中只做补缺，并且以不破坏 X-ASR 已有标点为先。旧评测集（无标点输入）测的是“从零打标点”，和产品任务不符，只保留作回归。
4. **教师 FireRed 的弱点在 KEEP。**
   - 它的末尾 logit 差中位数约 11.9，在 melo24 上区分 KEEP 的 AUC 只有 0.31，靠调偏置救不回来。
   - 所以 KEEP 必须用规则硬标签监督，不能蒸馏。
5. **词表一致。** FireRedPunc 与 HFL 小模型（MiniRBT 等）的 `vocab.txt` 逐字节相同，可以直接做 token 级蒸馏，不需要对齐映射。
6. **许可约束。**
   - TED2020、IWSLT 为 NC-ND，Emilia 本体为 NC，AISHELL-4 为 SA，都不用；WenetSpeech-Chuan 是方言，也不用。
   - 只用 Apache-2.0、CC0 和规则生成的数据。

## 3. 当前训练方案（L1）

| 环节 | 方案 | 依据或数值 |
| --- | --- | --- |
| 学生 | `hfl/minirbt-h256`（6 层，隐藏维 256，约 10.4 M 参数）+ `Linear(256,4)` | 本地位于 `prepared/minirbt-h256/` |
| 教师 | FireRedPunc q8w ONNX，5 类映射为 4 类（`！` 并入 `。`，log-sum-exp） | 本地位于 `teacher/fireredpunc-q8w/` |
| 标签 | 在间隙上做四分类：KEEP、`，`、`。`、`？`。保护区与非法间隙不计损失 | `alignment.py` |
| 语料 v2 | 166,950 行，见下文 | `prepared/l1/v2/corpus.jsonl` |
| 输入模拟 | 按实测 X-ASR 行为动态插入已有标点：逗号保留 0.8，句中 `。` 保留 0.7（另有 0.15 转为逗号），`？` 保留 0.8，句末保留 0.1，误加逗号系数 0.3。插入位置及其相邻间隙不计损失 | `l1.py` 中的 `SimParams` |
| 损失 | `(1-α)·CE + α·T²·KL`，α = 0.7，T = 2，类别权重为 1。KEEP 硬标签、截断句末、短语、命令和模板行不做 KL | |
| 训练 | 3 个 epoch，batch 64，学习率 1e-4，bf16，RTX 4070 Ti SUPER 上约 3.3 分钟（7,671 步）。教师缓存在 CPU 上算，5 进程，155,122 行约 1,050 s | `prepared/l1/runs/v2-s42/train.log` |
| 解码 | 句中、句末各一组偏置，按 `argmax(logits − bias)` 解码。工作点为 `[b_in ，。？ \| b_end ，。？] = [−0.5, 1, 0 \| 0, −1, −2]`，写入 ONNX metadata | 第 99 号文档第 13.3 节 |
| 长输入 | 模型窗口 256 token。超出时用重叠窗口：窗宽 254 个内容 token，步长不超过半窗；每个 token 取自它最居中的窗口，句末只取最后一窗 | 第 99 号文档第 13.6 节 |
| 导出 | ONNX opset 17，输入只有 `input_ids`。动态 INT8（MatMul+Gather，per-channel），10,680,309 B | `prepared/l1/export/` |
| Android | Kotlin 移植 WordPiece、合法间隙和窗口。通过 dlopen 复用 sherpa-onnx AAR 自带的 ORT 1.28.2，只新增约 10 KB JNI | 见下文 |

**语料 v2 组成**（`prepared/l1/v2/corpus.stats.json`）：

- 来源与许可：KdConv 对话 99,774 行（Apache-2.0）；CV27 已验证句子文本 66,187 行（CC0，只用文本）；规则生成命令 989 行。
- 类型：完整句 138,990，其中含 2 万条 ≤14 字的完整短句；截断 16,132；短语 10,839；命令 989。
- 句末分布：`。` 101,193，`？` 37,797，KEEP 27,960。
- 原 v2 对命令豁免了近重复检查，复查发现 28 条与回归集重叠。生成逻辑已修正，新语料位于 `prepared/l1/v2-dedup/`，原 v2 权重与教师缓存保留作基线。
- 划分：训练 163,687，验证 3,263。

**Android 侧文件：**

- 代码：[PunctuationRestorer.kt](../android/app/src/main/java/seeyuer/sayin/asr/PunctuationRestorer.kt)、`PunctuationTokenizer.kt`、`PunctuationGaps.kt`、`android/app/src/main/cpp/punctuation_onnx.cpp`。
- 资产：`android/app/src/main/assets/punctuation/`，清单 `android/punctuation-artifacts.json`。线上模型的 SHA-256 为 `98c6dd57…`，与 `prepared/l1/export/punc-l1.int8.onnx` 相同。
- `PunctuationRestorer` 会校验 metadata 中的标签、输入上限、词表 SHA-256、偏置和 `max_tokens`，任一不符就不可用并原样返回。

## 4. 探索记录与结论

| 探索 | 结果 | 结论 |
| --- | --- | --- |
| **L0 规则**：末尾补 `。`，以吗/么结尾补 `？` | fleurs、cv 句末高于 CT，但 core243 低 7–17 pt，问号召回 0.40（CT 为 0.98） | 否决，不能替代 CT |
| **只给 FireRed 调句末偏置** | oracle 偏置 10.3 时 core243 从 0.827 升到 0.868，但 synth131 从 0.939 掉到 0.817，rare72 从 0.958 掉到 0.847 | 否决。KEEP 只能靠硬标签 |
| **FireRed 作为教师** | 朗读语料上句末与逗号 F1 都显著高于 CT | 采用 |
| **20% 快筛**（q20）对比全量 | 全量更好（core243 句末 0.749 对 0.807） | 采用全量 |
| **语料 v1 → v2，加 2 万条短句** | v1 中 ≤8 字的无标点样本 66% 是 KEEP，模型学成“短即 KEEP”。加入后 synth131 0.786→0.847，cv 0.946→0.964 | 采用（v2） |
| **校准目标修正** | 旧目标不约束句中 `。`/`？` 偏置，被推到 −3。改为“句末正确率 + 句中 micro-F1”后，fleurs tp−fp 从 3420 升到 3652 | 采用 |
| **训练时混入 15% 无标点输入**（bare15） | core243 逗号只从 18 升到 25；cv、history 精度下降，synth131、rare72 句末下降 | 否决，代码已删 |
| **INT8 方式** | per-tensor 让句末 `？` 召回掉 2–7 pt；只把分类头留 FP32 也无济于事；per-channel 与 FP32 只差 core243 上的 1 条 | 采用 per-channel |
| **窗口宽度** | 把窗宽强制压到 32 或 64，句末与 `？` 召回不变，逗号 TP 只差 3–22 | 窗宽 254，损失可视为 0 |
| **3 个种子**（42 / 2026 / 3407） | cv 逗号 F1 为 0.777 / 0.781 / 0.778；只有 core243 的 `？` 召回波动较大（0.60–0.85） | 达到稳定性门槛 |
| **Android 等价性** | 376 条 golden 中真机 374 条与 Python 一致；差异来自 ARM 与 x86 上动态 INT8 的取整，结构性错误的量级要大得多 | logit 差门限设为 1.0 |
| **无语气词问句、数字结尾短句的定向模板** | 根因在语料：正反问以 `。` 结尾 2122 句、`？` 814 句；“是否” 129 比 17；数字结尾短行 69% 为 KEEP。FireRed 在嵌入对照句上只有 81% 正确，所以模板行不用教师 | **只准备了数据，未训练**（第 99 号文档第 13.9 节） |

接手前的方向（字符 CNN、UER Tiny、FireRed 软标签蒸馏到 CNN、混入 AISHELL/WSC）都没有采用，原因见第 1 节；详细表格见 git `9a8d463`。

## 5. 测试与评测（本地路径）

`prepared/`、`dataset/` 已被 `Model-Training/.gitignore` 排除，只存在本机。`punc_v2/` 的代码和测试已经纳入 git。

### 5.1 评测集（`Model-Training/prepared/gate0/data/`）

| 集合 | 条数 | 来源 | 输入 | 用途 |
| --- | ---: | --- | --- | --- |
| `history` | 70 | 用户在手机上重读电脑历史，经真机采集，人工改标点 | 真机标点阶段输入 | **真人开发集**（结果已看过） |
| `fleurs` | 4,600 | FLEURS cmn_hans_cn，CC BY 4.0，X-ASR 回放 | 回放 + Kotlin polish | 朗读开发集 |
| `cv` | 2,280 | Common Voice 27.0 dev/test，CC0，X-ASR 回放 | 同上 | 朗读开发集，只在本地使用 |
| `synth131` | 131 | TTS 合成语音回放 | 同上 | 回归 |
| `melo24` | 24 | MeloTTS 回放 | 同上 | 回归，含 KEEP |
| `core243` / `rare72` | 243 / 72 | `evaluation/sayin-dialogue-punctuation.jsonl` | 无标点 | 回归，测“从零打标点” |

- `datasets.json` 和 `../manifest.json` 记录逐集 SHA-256 与泄漏审计。加入首批 `blind` 82 条后共 8 个集合、7,502 条，组泄漏和文本近重复均为 0。`blind` 的用途限制见第 7–9 节。
- 基线预测在 `prepared/gate0/pred/`：raw、rule、ct、firered 及其句末偏置扫描。CT 的逐条输出就存在这里，可直接对比。
- 报告在 `prepared/gate0/reports/`。

### 5.2 L1 产物（`Model-Training/prepared/l1/`）

| 路径 | 内容 |
| --- | --- |
| `v2/corpus.jsonl`、`v2/teacher.npz` | 生产基线的历史语料与缓存。旧缓存缺少语料 SHA-256，新训练不能直接复用。根目录同名文件是更早的 v1 |
| `v3/corpus.jsonl`、`v3/teacher.npz` | 新实验语料 161,340 行，验证 3,286 行。去除跨划分父源、近重复和重复完整子句，教师绑定语料摘要 |
| `v3/boundary.jsonl`、`v3/eval/`、`v3/report/` | 1,645 条多句压力测试、分模型预测、汇总结果与配对报告。含私人记录的文件只能保留在本机 |
| `runs/{q20-s42, full-s42, v2-s42, v2-s2026, v2-s3407, v2bare15-s42}/` | `config.json`、`model.pt`、`train.log`。**线上模型来自 `v2-s42`** |
| `report/<集合>.<变体>.json` | `q20` 快筛；`full42` v1 偏置 0；`full42c` v1 校准；`m` 修正校准目标；`v2b0` v2 偏置 0；`v2c` v2 校准；`op` 工作点；`seeds` 三种子；`b15` 无标点输入消融；`int8` FP32 对 INT8；`win` 窗宽 |
| `calib-*.log`、`calib2-*.log` | 旧、新校准目标的坐标搜索日志 |
| `pred/` | 各集合的预测与 logits |
| `export/` | `punc-l1.fp32.onnx`、`punc-l1.int8.onnx`、`goldens.jsonl` |
| `probe/{question,number}.jsonl` 及 `.score.l1.json` | 定向探针各 300 条，含 L1 基线分数 |

### 5.3 测试套件

| 套件 | 内容 | 命令或位置 | 最近结果 |
| --- | --- | --- | --- |
| `punc_v2` pytest | 对齐、解码、语料隔离、标点模拟、KL 掩码、模板、探针、盲测隔离、重采样、校准、教师绑定、会议划分与续训 | `cd Model-Training/punc_v2; python -m pytest -q tests` | **136 项通过**（2026-12-13） |
| JVM | `PunctuationL1Test` 校验分词、掩码、句末、解码和窗口，`PunctuationInputCaptureTest` 校验开关与配对 | `scripts/gradle.ps1 :app:testDebugUnitTest` | 343 项通过，1 项导出桥跳过，见第 99 号文档第 13.10 节 |
| Kotlin 桥 | `PunctuationPipelineExport.kt`：用生产 Kotlin 跑 polish，供 `gate0.py build` 使用 | 设置 `SAYIN_PUNC_EXPORT_IN/OUT` 才运行 | 按需 |
| 真机等价性 | `PunctuationModelInstrumentedTest`，golden 在 `android/app/src/androidTest/assets/punctuation-l1-goldens.jsonl`（376 行，只含项目自有数据） | 隔离 imageTest 包 | 374/376 一致，其余 2 条差异在门限内 |
| 真机性能 | `PunctuationBenchmarkInstrumentedTest` | K40 `dc39c31d` | 见第 6 节 |
| 资产 | `python scripts/check_punctuation_assets.py` | 仓库根目录 | 替换时通过 |

## 6. 提升（CT + Guard → L1）

**质量**（工作点、seed 42、95% 置信区间，详见第 99 号文档第 13.4 节）：

| 集合 | 句末正确 CT → L1 | 其他 |
| --- | --- | --- |
| history（真人） | 0.743 → **0.900**，Δ [+0.043, +0.271] | 逗号误加 15 → 10 |
| fleurs | 0.825 → **0.988**，Δ [+0.147, +0.180] | 逗号 F1 Δ [+0.015, +0.028] |
| cv | 0.954 → **0.970**，Δ [+0.008, +0.026] | 逗号 F1 Δ [+0.068, +0.096]，误加 585 → 320 |
| melo24 | 0.667 → 0.792 | KEEP 误加 1.00 → 0.67 |
| core243 | 0.774 → 0.790（不显著） | KEEP 误加 Δ [−0.31, −0.08]；`？` 召回 0.98 → 0.69（退化） |
| synth131 | 0.985 → 0.924（**退化**），Δ [−0.131, −0.007] | 只有合成语音，错例多为 ASR 错字和数字短句 |

- 安全：L1 的原文改写、保护区误插和外来标点均为 0；CT 在 fleurs、cv 上有 121 和 53 处外来标点（`、`）。
- 生产链路不再整条退回。

**体积与性能**（K40，双线程）：

| 项目 | CT | L1 |
| --- | ---: | ---: |
| 加载 | 689.8 ms | 187.7 ms |
| native heap 增长 | 122.2 MB | 20.5 MB |
| 32 / 128 / 512 字 P50 | 11.65 / 36.52 / 137.58 ms | 4.39 / 15.34 / 127.13 ms |
| 512 字 P95 | 140.77 ms | 129.50 ms |
| 资产原始字节 | 75,532,853 B | 10,801,990 B |

**定向探针基线**（当前 L1 对 FireRed，第 99 号文档第 13.9 节）：

- 问句探针：句末 0.59 对 0.94；直接问句 0.33，附加问 0.07。
- 数字探针：0.85 对 1.00；以数字结尾的问句 `？` 召回 0.27。

教师在这两类句子上基本都对，问题出在学生的语料分布。

## 7. 盲测数据现状（2026-12-13）

### 7.1 采集机制

- 新 Debug 包将本地非空定稿的 `{at, id, engine, raw, polished}` 追加到应用沙箱 `no_backup/punc-capture.jsonl`。`engine` 来自实际解码器，`polished` 是标点模块输入。
- 只有 `no_backup/punc-capture.enabled` 存在时才写；Release 包不创建它，云端识别不经过它。
- 文件是**明文**。导出后只能放在 `Model-Training/prepared/` 下，不得提交。

### 7.2 已导出到电脑的数据（`Model-Training/prepared/history/`）

| 文件 | 行数 | SHA-256 | 说明 |
| --- | ---: | --- | --- |
| `phone-capture.jsonl` | 70 | — | 12-07 21:19–21:47 重读电脑历史，已做成开发集 `history` |
| `phone-punc-capture-2026-12-10.jsonl` | 153 | `bcc2bd6e…` | 12-10 00:05 的完整导出，前 70 行就是上面的重读 |
| `phone-blind-candidates-2026-12-10.jsonl` | 83 | `6da054da…` | 完整导出去掉 70 行重读，即**盲测候选** |

本次核对结果：

- 两个哈希与导出时的记录一致；候选文件等于完整导出减去 70 行重读。
- 采集时间：12-07 有 2 条，12-08 有 64 条，12-09 有 17 条，最后一条在 12-09 20:01。
- 83 条都非空、互不重复，共 2,833 字，长度中位数 28 字（4–107）。56 条的 `raw` 与 `polished` 不同，即热词或 ITN 有改动。
- 输入的句末状态：60 条没有句末标点，20 条已以 `？` 结尾，2 条以 `。` 结尾，1 条以 `，` 结尾。
- 与 7 个 gate0 集合比较：**最后一条**（12-09 20:01）与 `hist-32` 的 trigram Jaccard 为 0.62，是一次重读，必须排除，所以**可用盲测为 82 条**。其余与各集合的近重复均为 0。
- 仅看 `polished` 起草的 `blind-20261210.draft.jsonl` 和核对页 `blind-20261210.review.html` 在同一目录。用户已全部确认，定稿 `blind.jsonl` 为 46 条句号、31 条问号、5 条留空，SHA-256 前缀 `80a8f0cf`。本地逐条报告 `prepared/gate0/blind-20261210/report.html` 含私人明文。
- 新导出 `phone-sent-2026-12-13.jsonl` 包含 12-10 至 12-13 的 46 条发送文本，SHA-256 前缀为 `7e1c91d9`。不含图片，不作标点前输入。

### 7.3 手机端采集文件丢失

- 2026-12-13 检查时，手机上的 `punc-capture.jsonl` 和开关文件 `punc-capture.enabled` **都不在了**。
- 时间范围：删除发生在 12-10 00:05 的导出之后、`no_backup` 目录最后一次修改（12-11 23:12）之前或当时。
- 原因：当前源码中没有任何会删除这两个文件的路径。`RetiredConfiguration` 只删除列出的旧配置文件；会执行 `pm clear` 的验证脚本只作用于 `seeyuer.sayin.imagetest`；应用也没有被卸载（首次安装时间仍是 12-03）。**原因未查明。**
- 影响：12-09 20:01 之后、删除之前如果有新的口述，这部分数据已经丢失，无法恢复。
- 处理：2026-12-13 10:40 已重新创建开关，采集恢复。今后每次导出后都要核对行数与哈希，并确认开关仍在：`adb -s dc39c31d shell run-as seeyuer.sayin ls -l no_backup/`。

### 7.4 采集配对与边界

- 旧批次没有引擎标识，不能确认全部来自 X-ASR。12 月 13 日重新开启后，截至本轮手机导出时没有新的标点前输入。
- 新版用随机采集 ID 关联 `no_backup/punc-sent.jsonl` 中的 `{at, id, sent}`。只关联空草稿开始的单次本地口述，允许局部修改，整稿收到匹配的 `injected` 回执后写协议规范化的发送文本。此时间为手机处理回执的时间。重录、清空、恢复、辅助插入、润色改写、选区和译文等情形放弃配对，进程重启不回填。
- 两个文件均受同一 Debug 开关控制，均为私人明文。导出时分别校验行数与 SHA-256。盲标时只读 `polished`，不得查看 `sent` 或拿发送结果当参考答案。

## 8. 未满足的门禁与已知问题

1. **首批真人盲测未达到第 99 号文档第 8.4 节的句中门槛。**
   - 82 条仅分布在 7 个推定会话，最大组占 51 条。L1 句末比 CT 多判对 15 条，留空误加 2/5，CT 为 5/5。句中净增量比原始输入少 7 处，比 CT 少 6 处。三个 FP32 种子均未达句中门槛。
   - 保留 CT + Guard 门禁。已从 `03f8e84^` 恢复旧模型与原 Kotlin Guard，隔离在 `prepared/ct-replay/`，7 个已有集合共 7,420 条逐条复现存档。
2. **已知退化：**
   - synth131 句末 0.985 → 0.924；
   - core243 的 `？` 召回 0.98 → 0.69，主要是无语气词问句；
   - core243、rare72 句中逗号召回低。这是设计取舍：生产输入总带 X-ASR 标点（第 99 号文档第 13.5 节）。
3. **开发集里 KEEP 和问句仍然很少。** 校准只用独立开发集，盲测只验收。
4. **旧脚本还没删。**
   - 根目录的 `train_punctuation.py`、`train_punctuation_corpora.py`、`distill_punctuation.py`、`adapt_punctuation_to_dictation.py`、`compare_punctuation_initialization.py`、`export_punctuation.py`、`prepare_librispeech_pc.py`，以及 `evaluation/score_punctuation.py`，属于已放弃的 CNN/UER 路线。
   - 第 99 号文档第 4 节已决定删除，但它们仍在 git 中。
   - `evaluation/sayin-dialogue-punctuation.jsonl` 和 MeloTTS 标注仍被 `gate0.py` 使用，必须保留。

## 9. 后续方向（按优先级）

1. **优先补充真实断句样本。** 已在独立验证文本中区分句界检出和分类正确，见 [99 第 13.12 节](99-offline-punctuation-training-plan.md)。后续真人开发集需要覆盖实际缺失的句号、问号，并保留应当留空的位置。
   1. 首批 82 条已冻结并查看过结果。保留原文件名和 ID 用于诊断和可复现性，不参加训练、偏置校准或下轮正式验收。
   2. 新增盲测按实际引擎和会话分组。只看 `polished` 标注，保留 ASR 错字和空格，核对前不看 `sent` 或模型输出。
   3. 新批次独立编号、冻结并完整审计，保留本批摘要。当前 `gate0.py build --sets blind` 的默认输入和 `ct-replay` 的输出文件名已由首批占用，下一批需使用独立路径。
   4. 每批运行原始输入、规则、CT + Guard、FireRed 和 L1，再以 CT、原始输入分别做配对比较。报告条件指标时列出有效重采样次数。
   5. 正式验收需另留至少 300 条未查看结果的独立口述。
2. **持续采集。** 按第 7.4 节分别归档输入与已发送文本，核实实际引擎分布和可配对数量。
3. **已试问句、数字与不完整句补充。** 见第 99 号文档第 13.14 节。v4 最终候选未加模板。下一轮可重点检验同一发言中保留逗号召回的能力，进一步区分漏检与分类错误。
   - `l1.py corpus --questions N --numbers N`。问句模板饱和较快（抽 6,000 条约 4,277 句不重复），单类建议 ≤ 6,000。
   - 语料变化后重跑 `teacher`。`train` 同时校验教师缓存的语料 SHA-256 和行 ID，防止行号与长度不变但文字已变化时错配。
   - 训练三个种子，在探针集和 gate0 全集上与当前 L1 做配对比较；不能让 history、fleurs、cv 退化。
4. **校准偏置。** 用独立开发集的 KEEP 和问句重新确定 `b_end`，冻结工作点后做新盲测。
5. **语义判停（不需要新模型）。**
   - 现在点按模式只靠 VAD 静音 2.5 s 判停。
   - L1 的句末概率可以作为“话说完了吗”的信号：句子完整时缩短等待，以“然后”“因为”等结尾时延长。
   - 需要先采集判停时间点和用户是否接着说的数据来验证收益。
6. **本地识别热词偏置。**
   - sherpa-onnx 的转写模型（transducer）支持热词偏置，但要把解码方式从贪心改为 `modified_beam_search`。
   - X-ASR 正属于这类模型。可以把用户热词直接用于识别，而不是事后替换；代价是解码变慢，需要在真机上实测延迟。
7. **X-ASR 个人声学微调**，放到最后：需要几小时带准确文字的录音，还要防止遗忘通用能力。只有在第 2 条的数据证明错字主要来自口音、而且热词解决不了时才做。
8. **清理第 8 节第 4 条的旧脚本**，同时更新 `Model-Training/evaluation/README.md`。

不建议自己训练的环节：

- 数字规范化：规则可预测、可审查，出错直接补规则。
- VAD 本身：问题在判停策略，不在人声检测。
- 翻译、语种识别、唤醒词：没有证据表明当前有问题。

## 10. 复跑与环境

- 本机环境：Python 3.12.8、PyTorch 2.5.1+cu124、Transformers 4.49.0、RTX 4070 Ti SUPER。
- 本机 pytest 安装在 `prepared/punc-test-deps/`，从 `punc_v2/` 执行前将该目录加入 `PYTHONPATH`。下面示例为 Git Bash。
- **FireRed 需要 ORT 1.32**：系统里的 onnxruntime 1.20.1 跑不了它的 MatMulNBits 算子，要把 `prepared/fireredpunc-deps` 加到 `PYTHONPATH`。L1 的 ONNX 用系统 ORT 即可。

在 `Model-Training/punc_v2/` 目录下执行：

```bash
export PYTHONUTF8=1
PYTHONPATH="$(cygpath -w ../prepared/punc-test-deps)" python -m pytest -q tests  # 136 项

# 评测集（回放需要 X-ASR 模型与 Kotlin 桥）
python gate0.py build --out-dir ../prepared/gate0/data --sets history --jobs 4
python gate0.py freeze --split history=../prepared/gate0/data/history.jsonl ... --out ../prepared/gate0/manifest.json

# 在新目录生成语料与教师缓存，不覆盖生产基线。不同批次的教师推理可能存在微小浮点差异。
work=../prepared/l1/reproduce-v3
python l1.py corpus --out "$work/corpus.jsonl"
python l1.py boundary --corpus "$work/corpus.jsonl" --out "$work/boundary.jsonl"
PYTHONPATH="$(cygpath -w ../prepared/fireredpunc-deps)" python l1.py teacher --corpus "$work/corpus.jsonl" --out "$work/teacher.npz"
python l1.py train --corpus "$work/corpus.jsonl" --teacher "$work/teacher.npz" --out "$work/control-s42" --seed 42
python l1.py train --corpus "$work/corpus.jsonl" --teacher "$work/teacher.npz" --out "$work/trust-s42" --seed 42 --missing-boundary 0.5 --skip-conflicts boundaries
python l1.py train --corpus "$work/corpus.jsonl" --teacher "$work/teacher.npz" --out "$work/internal-s42" --seed 42 --missing-boundary 0.5 --skip-conflicts internal

# v3 固定句末偏置。对三个目录分别运行，结果 best.bias 供预测与导出使用。
for name in control-s42 trust-s42 internal-s42; do
  python l1.py calibrate-mid --run "$work/$name" --corpus "$work/corpus.jsonl" --out "$work/calibration-$name.json"
done

# 回放本次固定候选。另两个种子沿用同一偏置，不按回归结果挑选。
for seed in 2026 3407; do
  python l1.py train --corpus "$work/corpus.jsonl" --teacher "$work/teacher.npz" --out "$work/trust-s$seed" --seed "$seed" --missing-boundary 0.5 --skip-conflicts boundaries
done
name=trust-s42
bias=(0 1 0.5 0 -1 -2)
python l1.py predict --run "$work/$name" --data ../prepared/gate0/data/{history,fleurs,cv}.jsonl "$work/boundary.jsonl" --out-dir "$work/pred" --name "$name" --save-logits --bias "${bias[@]}"
# 本轮只执行 calibrate-mid。通用六参数 calibrate 会改变句末偏置，未用于本候选。
python gate0.py score --data ../prepared/gate0/data/history.jsonl --pred "v3=$work/pred/history.$name.jsonl" --pred l1=../prepared/l1/pred/history.onnx-int8.jsonl --baseline l1 --out "$work/history.$name.json"

# 候选独立导出、离线 golden、探针。只有通过门禁后才替换 Android 资产。
python l1.py export --run "$work/$name" --out-dir "$work/export/$name" --bias "${bias[@]}"
python l1.py goldens --onnx "$work/export/$name/punc-l1.int8.onnx" --data ../prepared/gate0/data/{core243,rare72,melo24}.jsonl --out "$work/export/$name/goldens.jsonl"
python l1.py probe
```

**v4 纯文本续训**　从 `Model-Training/punc_v2/` 执行以下 PowerShell 命令。本机已下载语料并在 `prepared/punc-opencc-deps` 独立准备 OpenCC 1.1.9。语料版本及 SHA-256 固定于 `l1_turns.py`。下列命令使用已保存的 v3 权重和教师缓存，输出到新目录，偏置为本次冻结值。

```powershell
$env:PYTHONUTF8 = "1"
$env:PYTHONPATH = (Resolve-Path ../prepared/punc-opencc-deps).Path
$base = "../prepared/l1/v3"
$work = "../prepared/l1/reproduce-v4"
python l1_turns.py --turns ../dataset/sayit-tw/data/turns.jsonl --corpus "$base/corpus.jsonl" --out "$work/data"
foreach ($seed in 42, 2026, 3407) {
    python l1.py train --init-run "$base/trust-s$seed" --corpus "$base/corpus.jsonl" --teacher "$base/teacher.npz" --out "$work/turns-s$seed" --fraction 0.404924962354638 --epochs 1 --lr 2e-5 --seed $seed --workers 4 --missing-boundary 0.5 --skip-conflicts boundaries --supplement "$work/data/turns.json"
    if ($LASTEXITCODE) { throw "training failed" }
}
python l1.py export --run "$work/turns-s42" --out-dir "$work/export" --bias 0 1 0.5 0 0.25 0.5
python l1.py predict --onnx "$work/export/punc-l1.int8.onnx" --data "$work/data/turn-test.jsonl" --out-dir "$work/pred" --name v4
python l1.py predict --onnx ../prepared/l1/export/punc-l1.int8.onnx --data "$work/data/turn-test.jsonl" --out-dir "$work/pred" --name l1
python gate0.py score --data "$work/data/turn-test.jsonl" --pred "l1=$work/pred/turn-test.l1.jsonl" --pred "v4=$work/pred/turn-test.v4.jsonl" --baseline l1 --samples 2000 --seed 2026 --out "$work/report.json"
```

其中 `--fraction` 取 64,000 / 158,054 并稍留浮点余量，先抽 64,000 条旧训练行，再在其中替换 24,000 条。等步数对照去掉 `--supplement`，其他实验改用 `hesitate.json`、`target.json` 或 `balanced.json`，分别写入不同输出目录。校准扫描和原始明细在本机 `prepared/l1/v4/end.py`、`end-grid.json`，选择规则详见 99 第 13.14 节。已读结果的测试集不能再用于声称新一轮盲测。

更换线上模型后，必须同步 `android/punctuation-artifacts.json` 与资产，然后在仓库根目录执行：

1. `python scripts/check_punctuation_assets.py`；
2. `scripts/gradle.ps1 :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`；
3. 在隔离包上跑真机等价性和性能两个用例；
4. `scripts/verify_android_transport.ps1 -FullSuite`；
5. 用 `adb -s <设备> install -r` 覆盖安装日常包。

## 11. 数据与隐私规则（必须保持）

- 电脑历史导出、手机采集、`history` 集和盲测集都是**私人明文**，只能放在 `Model-Training/prepared/` 下，绝不提交。
- 电脑历史只能从接收数据库的**快照副本**读取（`punc_v2/export_history.py`），不得直接打开正在使用的数据库。
- 提交到仓库的 golden 只能用项目自有数据：core243、rare72、melo24 和手写边界例。不得包含历史记录或 CV。
- Common Voice 只在本地评测：不转存，不识别说话人。训练只用 CV 的 CC0 句子文本。
- 盲测集永不进入训练或偏置校准。看过结果的集合只能降级为开发集；新增语料必须与所有评测集和探针集去重。
- 不按已经看过的回归集错例构造模板（第 99 号文档第 13.5 节）。定向模板的填充词全部由项目自拟。
- 关闭采集：`adb shell run-as seeyuer.sayin rm no_backup/punc-capture.enabled`。
