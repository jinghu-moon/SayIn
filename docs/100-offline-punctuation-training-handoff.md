# SayIn 离线标点模型训练交接

本文记录当前 Android 实现、训练模型、数据划分、已完成的实验及复跑方法。后续实验设计和部署条件见 [离线标点恢复训练计划](99-offline-punctuation-training-plan.md)。

## 1. 这项工作解决什么问题

SayIn 的本地 X-ASR 把录音转成文字，随后执行本地文本规范化。标点模块读取规范化后的定稿，根据上下文补逗号、句号或问号，再交给草稿。识别结果已有标点时，模型可以在其他合法位置补缺。路径、版本号、命令和代码内部受保护。输入较短、话没说完或只是搜索短语时，原样输出是正确结果。

训练对象是**离线文本标点插入模型**。输入是文本，输出是各位置的标点类别。训练工作聚焦本地识别后的口语断句与移动端体积。ASR 解码、数字转换、空格格式化、英文大小写和润色由各自模块负责。线上入口位于 [SpeechRecognition.kt](../android/app/src/main/java/seeyuer/sayin/asr/SpeechRecognition.kt)，与完整定稿流程见 [Android 文本定稿管线](94-android-final-text-pipeline.md)。

训练数据只需提供模块实际收到的文字，以及哪些位置应补标点。录音用于生成这种 X-ASR 定稿，或用于端侧回放。已有授权的定稿文本可直接标注。剥除标点的干净文本适合构造有监督样本，独立验收应覆盖识别后仍带有的重复、错字、残句和已有标点。

| 角色 | 模型与位置 | 当前状态 |
| --- | --- | --- |
| 本地 ASR | X-ASR | 负责音频识别。用于回放以及提取标点阶段的实际输入。 |
| Android 标点基线 | CT-Transformer INT8 + `PunctuationGuard` | 交接时的产品实现，2026-12-08 已由 L1 替换并删除，见 [99](99-offline-punctuation-training-plan.md) 第 13.7 节。单模型 75,519,198 字节，约 72.0 MiB。Sherpa ONNX CPU 双线程，输入上限 512 个 UTF-16 代码单元，定稿等待上限 350 ms，无法产出结果时保留输入。 |
| 早期自研候选 | 字符级膨胀 CNN | 试验小体积的标点插入，约 0.26–0.57 M 参数。已有两款 INT8 导出。 |
| 近期自研候选 | UER Chinese RoBERTa Tiny + 线性分类头 | 约 3.17 M 参数。已有训练权重与实验报告，尚无 UER 端侧部署验收。 |
| 外部对照和教师 | FireRedPunc Q8W | 现成模型，用于离线对比和早期软标签蒸馏。Q8W 文件约 155.2 MiB。 |

实现与权重入口见 [PunctuationRestorer.kt](../android/app/src/main/java/seeyuer/sayin/asr/PunctuationRestorer.kt)、CT 模型（已删除）、[FireRedPunc 评测](../Model-Training/prepared/fireredpunc-q8w/sayin-report.json)。

## 2. 为什么用 UER Tiny 做后续实验

- **产品目标有两项。** 降低标点模块对安装包的占用，同时补好中文口述中的句中停顿，控制残句及技术文本误加。现有 CT 是质量与端侧链路的主要基线。
- **四分类足以表达首版动作。** KEEP、`，`、`。`、`？` 在原文字符间隙上预测。现有文字、标点、大小写、空格与换行由原文重建，训练和推理使用合法位置掩码，保护英文词内部和结构化片段。
- **UER Tiny 提供小型双向语境编码。** `uer/chinese_roberta_L-2_H-128` 有 2 层、隐藏维度 128、2 个注意力头、21,128 词表项；训练模型含 3,167,492 个参数。使用已有中文预训练权重、WordPiece tokenizer 和线性分类头，能把近期实验集中在语料、标签和阈值。PyTorch 检查点约 12.1 MiB，端侧体积需加上词表与运行时重新实测。
- **现有结果支持把它用于诊断。** v2 同构对照中，预训练组在常规集补对 20 个逗号，随机组补对 17 个。预训练组整条命中 55/243，随机组 59/243，且预训练组误加更多。因此，选用 UER Tiny 是基于体积、双向编码和现有实现的实验决策。生产替换仍取决于质量与设备数据。

近期训练从已有标点任务权重 `prepared/roberta-init-v2/pretrained.pt` 初始化。它先加载 UER 发布权重，再用 KdConv、LibriSpeech-PC 等语料做过标点监督训练。诊断原始编码器初始化时，才直接使用 `prepared/uer-roberta-2-128/`。见 [模型配置](../Model-Training/prepared/uer-roberta-2-128/config.json)、[初始化对照](../Model-Training/compare_punctuation_initialization.py)、[v2 指标](../Model-Training/prepared/roberta-init-v2/report.json)。

## 3. 训练集、验证集和测试集在哪里

以下路径均相对于仓库根目录。原始语料存于 [dataset/](../Model-Training/dataset/)，本机检查点、派生文件及报告存于 [prepared/](../Model-Training/prepared/)，场景样本和评分脚本存于 [evaluation/](../Model-Training/evaluation/)。

### 3.1 训练来源与标签

| 来源 | 本机位置 | 实际用途 |
| --- | --- | --- |
| KdConv | `Model-Training/dataset/kdconv/{film,music,travel}/{train,dev,test}.json` | 知识对话。通用训练取带目标标点的原文，删除目标标点构造输入。初始化和正式 FireRed 蒸馏实验使用 24,000 条中文训练样本、800 条中文开发样本。 |
| LibriSpeech-PC | `Model-Training/dataset/manifests.tar.gz`，派生文件 `Model-Training/prepared/librispeech-pc/{train,dev,test}.jsonl` | 英文有声书标点。派生集 256,124 / 5,258 / 5,273 条，制备脚本检查说话人划分。初始化和正式蒸馏取训练 4,000、开发 200。英文源标点映射到任务的三类标签。 |
| 工程文本与截断样本 | `Model-Training/train_punctuation.py` 的 `technical_examples()`，以及 `Model-Training/distill_punctuation.py` 的截断逻辑 | 初始化及正式蒸馏加入 80 条技术文本、6,000 条训练截断文本和 200 条开发截断文本。WSC CNN 各轮还包含其自身的技术例句与派生片段。 |
| WSC 单列元数据 | `Model-Training/dataset/wsc_metadata.jsonl` | 4,938,701 条，仅带转写文本，无 `text_punc` 字段。为早期 CNN 提供采样候选，由 CT 产出硬标签。 |
| WSC 配对转写 | `Model-Training/dataset/WenetSpeech-Chuan.zip`，解压到 `Model-Training/dataset/WenetSpeech-Chuan/data*/audio_labels/*.jsonl` | 近期实验读取 `text` 与 `text_punc`，当前筛选为 `single_spk`、转写置信度 ≥0.8，过滤任何非目标标点变动、原文增删及无法对齐样本。输入中已有标点按原样保留。与 AISHELL 混合的实际训练批次取 2,000 条 WSC 配对。 |
| AISHELL-4 | `Model-Training/dataset/aishell-4/train_*/TextGrid/*.TextGrid` | 本机有 130 份训练转写。解析会议文本、去掉转写专用标签，从参考移除 `，。？` 构造输入。近期实际训练批次取 4,000 条。另从训练发布分区内按会议来源划出 800 条开发样本。 |
| SayIn 少量人工编写样本 | `Model-Training/adapt_punctuation_to_dictation.py` 的 `TRAIN_GROUPS`，以及 `Model-Training/evaluation/dictation-training-pairs.json` | 旧微调使用 36 条基础训练样本，以及 72 条成对样本或 72 个等量重复样本。近期三轮沿用 36 条基础样本。 |
| SayIn 新合成场景对 | `Model-Training/evaluation/scenario-comma-pairs.jsonl` | 360 条，18 个句式族。每组构造逗号正例与不添加逗号的对照。第三轮用 240 条训练、80 条开发、40 条挑战。 |

资料许可按发布来源记录。AISHELL-4 为 CC BY-SA 4.0，WSC-Train 页面标注 Apache-2.0，LibriSpeech-PC 的清单发布包标注 CC BY 4.0。后续对外发布时应保留实际使用版本的许可和归因记录。见 [AISHELL-4](https://www.openslr.org/111/)、[WSC-Train](https://huggingface.co/datasets/ASLP-lab/WSC-Train)、[英文制备摘要](../Model-Training/prepared/librispeech-pc/summary.json)、[场景对](../Model-Training/evaluation/scenario-comma-pairs.jsonl)。

### 3.2 验证与测试用途

| 划分 | 条数 | 路径或生成方式 |
| --- | ---: | --- |
| 通用初始化和 FireRed 蒸馏开发集 | 1,200 | KdConv dev 800 + LibriSpeech-PC dev 200 + 中文截断 200，由脚本重建。 |
| 早期 WSC 伪标签开发集 | 500 或 2,000 | 根据原录音标识划分，训练与开发按同一分组函数处理。每轮数量由 `prepared/wsc-*/data-summary.json` 记录。 |
| 旧场景开发 / 测试 | 16 / 24 | `adapt_punctuation_to_dictation.py` 的 `DEV_GROUPS` / `TEST_GROUPS`。其中 24 条也在近期报告中称为 `dictation24`，已用于历史回归。 |
| AISHELL 会议开发集 | 800 | `train_punctuation_corpora.py` 生成。第一、二轮用于选检查点和逗号阈值，第三轮作为诊断项 `meeting-dev`。 |
| 新场景开发 / 挑战 | 80 / 40 | `scenario-comma-pairs.jsonl` 的 `dev` / `challenge`。每个句式族只属于一个划分。80 条用于第三轮选模，40 条用于冻结后评测。 |
| 常规与低频回归 | 243 + 72 | `evaluation/sayin-dialogue-punctuation.jsonl`。通过 `rare-` ID 前缀区分。低频集含四分类范围外的目标标点，主要用来定位局限和保护问题。 |
| MeloTTS → X-ASR 回放 | 24 | 提示在 `evaluation/x-asr-synthetic-prompts.jsonl`，标注在 `evaluation/x-asr-synthetic-annotations.jsonl`，音频和 Android 报告在 `prepared/x-asr-melo-24/`。参考插入逗号数为零，用于察看链路及误加。 |
| 早期合成回放 | 8 | `prepared/wsc-balanced/x-asr-synthetic-audio-check.json` 的 `samples`，报告中常见名称 `earlier8`。历史报告的参考口径存在差别，对比时使用同轮报告。 |
| 独立目标域 X-ASR 验收 | 待补 | 入口是 `evaluation/record-x-asr.md`。优先用有授权的定稿文本，亦可用公开授权音频回放。采集提示与合成回放均已存在，独立真人定稿测试集尚未交付。 |

近期实验输出中的 `manifest.json` 提供每组训练和当前开发集的样本 ID、来源组以及文本 SHA-256。它用于核对划分，原始训练样本和标签由脚本重新生成。`alignment-rejected.json` 记录无法映射的样本及边界。既有模型输出是 `<实验组>-<评测集>.jsonl`，真实参考在评测原文件或对应生成脚本。见 [评分与数据格式](../Model-Training/evaluation/README.md)、[X-ASR 回放和标注](../Model-Training/evaluation/record-x-asr.md)、[第三轮清单](../Model-Training/prepared/corpus-scenario-v1/manifest.json)。

## 4. 训练方法与对应成果

各表的常规集为同一份 243 条文本。逗号精确率以预测逗号数为分母，召回率以对应参考逗号数为分母。常规集有 112 个参考逗号和 44 条应原样保留的样本。原样误加统计任何标点。整条命中接受任一参考。评分器为标点位置统计挑选与输出最接近的完整参考，使用固定首选参考复算时需重新报告评分口径。

### 4.1 外部基线与字符 CNN

| 方法 | 常规集整条命中 | 逗号补对 / 预测 / 参考 | 原样误加 |
| --- | ---: | ---: | ---: |
| 直接返回输入 | 44/243 | 0 / 0 / 112 | 0/44 |
| CT 原始预测 | 80/243 | 56 / 103 / 112 | 32/44 |
| CT + Android Guard | 113/243 | 67 / 116 / 112 | 38/44 |
| FireRedPunc Q8W | 160/243 | 94 / 130 / 112 | 42/44 |
| CNN WSC 伪标注试验 | 47/243 | 35 / 139 / 112 | 34/44 |
| CNN 加入保守输出和截断对照 | 67/243 | 21 / 64 / 112 | 21/44 |
| CNN 改为 CT 原始标签 | 65/243 | 20 / 69 / 112 | 19/44 |
| CNN 扩至 20k WSC 原始训练段 | 71/243 | 36 / 107 / 112 | 20/44 |

CNN 在字符嵌入之后用四层膨胀一维卷积学习上下文。早期 `wsc-pilot` 用 CT 渲染输出做硬标注，5,000 原始训练段经增强成为 7,117 条训练输入；balanced 增加残句并调整 KEEP 训练，达到 10,091 条。20k 版本用 39,755 条派生输入、2,000 条开发输入。较多 WSC 样本提升了 CNN 的常规集召回，但仍落后于当前 CT。20k 模型 INT8 加词表合计 1,803,922 字节，balanced 为 1,508,863 字节。这两项是本机导出工件的大小，手机 CPU、APK 和实时延迟另行测量。

见 [CNN 实现](../Model-Training/train_punctuation.py)、[CT 基线](../Model-Training/prepared/ct-guarded-baseline/report.json)、[20k 报告](../Model-Training/prepared/wsc-v3-20k/report.json)、[20k 导出](../Model-Training/prepared/wsc-v3-20k-onnx/report.json)。

### 4.2 FireRed 软标签蒸馏与 UER 初始化

| 方法 | 整条命中 | 逗号补对 / 预测 / 参考 | 原样误加 |
| --- | ---: | ---: | ---: |
| 字符 CNN，仅源语料硬标签 | 58/243 | 9 / 46 / 112 | 14/44 |
| 同一字符 CNN，加 FireRedPunc 软标签 | 53/243 | 10 / 38 / 112 | 25/44 |
| UER Tiny 同构随机初始化，v2 | 59/243 | 17 / 74 / 112 | 26/44 |
| UER Tiny 中文预训练初始化，v2 | 55/243 | 20 / 69 / 112 | 33/44 |
| UER + 36 条基础口述适配 | 86/243 | 25 / 67 / 112 | 16/44 |
| UER + 等量重复对照，合计 108 条 | 88/243 | 24 / 57 / 112 | 18/44 |
| UER + 72 条成对样本，合计 108 条 | 92/243 | 25 / 69 / 112 | 15/44 |

- **蒸馏。** 底座是 476,068 参数的 CNN。两组共享硬标签，蒸馏组对 3,000 个采样输入的可对齐间隙加软标签损失，温度为 2，损失为加权交叉熵外加 `0.25 × T² × KL`。常规集只多补对一个逗号，误加增加 11 条，整条命中少 5 条。当前证据支持将 FireRed 用于离线对照。
- **UER 初始化。** 同架构对比随机和中文预训练。通用监督共有 34,080 条训练输入、1,200 条开发输入，最多 6 个 epoch，AdamW 学习率 3e-4，batch 128，按核心标点 micro-F1 和整条命中选模。v1 记录 11,532 个未对齐标签，v2 修正后剩 42 个，包含 41 个逗号和 1 个句号。后续实验从 v2 权重开始，近期数据制备另行记录丢弃行。
- **小样本适配。** 旧口述集上，重复组在 24 条场景测试中整条命中 15 条，成对组 10 条。常规集的改善和这一小组结果方向不同，已查看的场景集继续用于回归。

见 [蒸馏实现](../Model-Training/distill_punctuation.py)、[蒸馏报告](../Model-Training/prepared/firered-supervision-v1/report.json)、[UER 初始化报告](../Model-Training/prepared/roberta-init-v2/report.json)、[口述适配入口](../Model-Training/adapt_punctuation_to_dictation.py)、[重复组](../Model-Training/prepared/roberta-dictation-repeat/report.json)、[成对组](../Model-Training/prepared/roberta-dictation-pairs/report.json)。

### 4.3 近期三轮受控实验

近期共用 PyTorch 2.5.1+cu124、RTX 4070 Ti SUPER、种子 2026、batch 32、3 个 epoch。每组 8,036 条，每 epoch 252 步，总共 756 次更新。从同一 UER 标点任务检查点出发，用 AdamW，编码器学习率 2e-5，分类头 5e-4，梯度裁剪 1.0。核心损失为交叉熵。报告按阈值记录开发集分数。实现先对各类取 argmax，再对被预测为逗号的位置检查相对 KEEP 的 logit 差。即便阈值设为 0，KEEP 或其他标点胜出的边界也不会变成逗号。

| 轮次与变量 | 组别 | 整条命中 | 逗号补对 / 预测 / 参考 | 原样误加 |
| --- | --- | ---: | ---: | ---: |
| 第一轮，替换部分语料 | 8,000 旧语料 + 36 SayIn | 61/243 | 18 / 54 / 112 | 26/44 |
| 第一轮 | 4,000 旧语料 + 4,000 AISHELL + 36 SayIn | 63/243 | 4 / 7 / 112 | 10/44 |
| 第一轮 | 2,000 旧语料 + 4,000 AISHELL + 2,000 WSC + 36 SayIn | 65/243 | 3 / 4 / 112 | 3/44 |
| 第二轮，固定第三组语料 | 逗号损失权重 1×、2×、4× | 各 65/243 | 各 3 / 4 / 112 | 各 3/44 |
| 第二轮 | 逗号损失权重 8× | 65/243 | 3 / 4 / 112 | 1/44 |
| 第三轮，场景开发集选模 | 对照沿用第一轮第三组语料 | 66/243 | 9 / 18 / 112 | 3/44 |
| 第三轮 | 用 240 条新场景训练样本替换 240 条旧语料 | 67/243 | 9 / 18 / 112 | 2/44 |

第一轮加入新语料后误加下降，且常规集的逗号预测量从 54 个降到 4 个，召回仅剩 2.7%。第二轮提高逗号权重。在会议开发集，8× 最终选中检查点在零阈值下补对 376/568，预测 1,540 个，精确率 24.4%。按当前阈值筛选则没有达到 65% 的会议精确率目标，两项数字描述了不同阈值下的行为。

第三轮将选模集切换到 80 条场景开发样本。两组在该开发集上所有 epoch 均未预测逗号，选中第 1 个 epoch、零阈值的回退点。两组在独立句式挑战中均命中 20/40 条，命中的都是应原样保留的样本，20 个参考逗号全部漏加。常规集 9/112 相比之前 3/112 同时改变了选模数据和阈值，不能归因于新增场景数据。第三轮内部对照是 9/112 对 9/112，场景组少误加 1 条，整条多命中 1 条。会议诊断项由 98/568 降为 90/568，误加由 107/457 降为 92/457。近期单种子实验的作用是诊断，结果尚不足以证明收益稳定。

见 [近期训练入口](../Model-Training/train_punctuation_corpora.py)、[语料对照](../Model-Training/prepared/corpus-compare-v1/report.json)、[损失权重对照](../Model-Training/prepared/corpus-comma-weights-v1/report.json)、[场景对照](../Model-Training/prepared/corpus-scenario-v1/report.json)。

## 5. 如何复跑和定位产物

从仓库根目录执行 PowerShell。本机复核环境为 Python 3.12.8、PyTorch 2.5.1+cu124 和 Transformers 4.57.6。先确认有以下输入，再选一个新的输出目录运行命令。

- 第 3 节列出的 KdConv、LibriSpeech-PC 派生文件、AISHELL-4 TextGrid 和 WSC 解压目录。使用第三轮复跑命令时，还需场景对文件。
- `Model-Training/prepared/uer-roberta-2-128/` 的模型配置和 tokenizer 文件，以及 `Model-Training/prepared/roberta-init-v2/pretrained.pt`。从头重跑初始化对照时还需要 UER 目录里的原始发布权重。
- 旧回放输入取自 `Model-Training/prepared/wsc-balanced/x-asr-synthetic-audio-check.json`。MeloTTS 回放参考取自 `Model-Training/evaluation/` 中的标注。

```powershell
$env:PYTHONUTF8 = '1'
$env:PYTHONPATH = (Resolve-Path Model-Training/prepared/bert-deps).Path
python -c "import torch, transformers; print(torch.__version__, transformers.__version__); print(torch.cuda.get_device_name())"

python Model-Training/train_punctuation_corpora.py --output Model-Training/prepared/repro-corpus-compare
python Model-Training/train_punctuation_corpora.py --comma-weights 1 2 4 8 --output Model-Training/prepared/repro-comma-weights
python Model-Training/train_punctuation_corpora.py --scenario-pairs Model-Training/evaluation/scenario-comma-pairs.jsonl --output Model-Training/prepared/repro-scenario

```
评分 CLI 需要同一数据文件的全部预测 ID。近期训练按 `core`、`rare` 分开写预测，直接重算时可先使用以下命令拼成完整预测，再调用 CLI。

```powershell
$repro = 'Model-Training/prepared/repro-scenario'
Get-Content -Encoding utf8 "$repro/scenario-core.jsonl", "$repro/scenario-rare.jsonl" |
    Set-Content -Encoding utf8 "$repro/scenario-combined.jsonl"
python Model-Training/evaluation/score_punctuation.py --predictions "$repro/scenario-combined.jsonl"
```

- `report.json` 记录训练环境、初始权重摘要、每个 epoch 的开发指标、已选阈值及各评测集结果。`*.pt` 包含模型参数、选定 epoch 和阈值。第三轮产物是 `prepared/corpus-scenario-v1/control.pt` 与 `scenario.pt`。
- 重建英文派生集使用 `python Model-Training/prepare_librispeech_pc.py`。重建 UER 初始化对照使用 `python Model-Training/compare_punctuation_initialization.py --encoder Model-Training/prepared/uer-roberta-2-128 --output Model-Training/prepared/repro-initialization`。该命令还会读取早期 8 条回放报告。
- 工作区的 `dataset/` 和 `prepared/` 由训练目录的 `.gitignore` 排除。交接给另一台机器时要另交原始语料版本、模型和 tokenizer、旧回放参考及至少三轮实验报告和清单。本机近期初始权重 SHA-256 为 `75da250cb17cc670eca08ebe01666fe9941f8ec04041cda2281c6f15de3f0ba1`。
- `export_punctuation.py` 目前对应早期字符 CNN 的输入与词表。UER 需要自己的 tokenizer、模型导出和终端一致性验证。

交接复核使用现有第三轮预测文件调用评分 CLI。对照组和场景组在常规集、低频集及 40 条场景挑战上的完整评分均与 `report.json` 一致。另核对新场景 18 个句式族均没有跨划分。这次核验复用了训练产物。

## 6. 当前交接结论与下一项工作

当前可交付的是数据、离线实验入口和检查点。**交接时 Android 仍使用 CT-Transformer；现已替换为 L1，见 [99](99-offline-punctuation-training-plan.md) 第 13.7 节。** 常规集上 CT + Guard 有 59.8% 的逗号召回、57.8% 的精确率，但 44 条 KEEP 样本误加 38 条。第三轮 UER 场景组的对应值为 8.0%、50.0% 和 2 条。两个模型代表不同的漏加和误加下的表现，尚无目标域盲测支持替换。

先取得在 SayIn 标点模块实际入口处的 X-ASR 定稿。按会话或来源划分并冻结三组数据。优先标注句中语义确实中断、标点已有部分保留、重复和自我修正、技术短语及未结束段落。开发集应有足够的逗号和 KEEP 支持数，再比较同源模型的边界召回、误加与整条命中。模型的逗号 argmax 为零时，应检查正确边界的逗号 logit 排名以及被判为 KEEP 或其他类别的比例。确认改善后用三种子验证，在独立定稿盲测、技术保护及 arm64 设备验证通过后决定部署。
