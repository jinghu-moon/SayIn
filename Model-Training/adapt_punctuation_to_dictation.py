import argparse
import json
import random
from pathlib import Path

import torch
from torch.nn import functional as F
from transformers import BertConfig, BertModel, BertTokenizerFast

from compare_punctuation_initialization import PunctuationBert, encode, evaluate, make_batch
from distill_punctuation import key
from train_punctuation import MARKS, ROOT, SEED, insertions, write_json
from score_punctuation import read_rows, score


# A vertical bar marks a punctuation character to remove from the input.
TRAIN_GROUPS = {
    "software": (
        "录屏保存完以后|，先看一下声音有没有对齐|。",
        "认证请求已经发出去了|，现在可以看服务端日志|。",
        "这个按钮目前是灰的|，重新登录以后才会亮|。",
        "我刚换了一个测试账号|，你先别清除应用数据|。",
        "暗色主题已经生效了|，有两处弹窗还没改|。",
        "提交先保留|，把失败的测试单独重跑一遍|。",
        "你是想清掉旧缓存|，还是连设置一起删|？",
        "你知道 Compose 的版本是在哪个文件里锁定的吗|？",
        "刚才看到的状态码具体是多少|？",
        "已下载的离线词典",
        "如果这次授权以后还是",
        "临时构建的产物目录",
    ),
    "errands": (
        "我把取件码发给你|，到了以后找最里面的柜子|。",
        "你先结账|，我回去拿一下落在车里的伞|。",
        "地址我核对过了|，门牌号还要问一下房东|。",
        "外面下得太大了|，我在楼下等雨小一点|。",
        "午休结束有个快递要签收|，到时候帮我听一下门铃|。",
        "票买好了|，我我把座位号也发给你|。",
        "你回来的时候能带一个插座吗|？",
        "物业说的维修时间是哪一天|？",
        "明天还能改预约的时间吗|？",
        "靠窗的那几张椅子",
        "等师傅把钥匙交给我以后",
        "今天要拿走的那一箱",
    ),
    "projects": (
        "先让编辑过一遍稿子|，我们下午再定封面|。",
        "场地那边刚回复|，周五最早能提前半小时进场|。",
        "我问过财务了|，这个月的报销可以一起交|。",
        "照片挑完以后|，各留一份原图和压缩版|。",
        "初稿先发到群里|，大家有意见明早再统一改|。",
        "预算还差一项|，把场租补上就能发给负责人|。",
        "你方便确认一下这个表格是谁维护的吗|？",
        "贵宾通道是对外开放的|，还是只有工作人员能走|？",
        "原始素材还在共享盘那个目录里吗|？",
        "活动现场的接线清单",
        "要是摄影师那天临时",
        "报销单里缺的两张发票",
    ),
}

DEV_GROUPS = {
    "audio": (
        "音量我已经调小了|，播到下一段你再听听背景有没有杂音|。",
        "开头的呼吸声留着|，最后三秒的空白剪掉|。",
        "先把左右声道对调|，我听完再决定要不要恢复|。",
        "这段音效是 WAV 还是 MP3|？",
        "刚录的背景音可以再放一遍吗|？",
        "如果混音的时候人声突然",
        "第二轨的人声干声",
        "播完这一句以后先",
    ),
    "kitchen": (
        "水烧开了|，你把切好的面条放下去|。",
        "我先关小火|，等锅里的浮沫散一点再盛|。",
        "菜就放在这里|，等下我自己端出去|。",
        "这个锅盖要从哪一边打开|？",
        "还有半袋面粉能做几个饼|？",
        "如果加了酱油以后还是",
        "冰箱门上那瓶冷泡茶",
        "准备往锅里放那个",
    ),
}

TEST_GROUPS = {
    "garden": (
        "叶子边上已经干了|，你把花盆挪到阴凉一点的地方|。",
        "雨停了我再浇水|，先把排水口旁边的土扫开|。",
        "我找了找没有看到种子|，你帮我问一下店里还有没有|。",
        "最早能在哪天换到大盆里|？",
        "靠墙放会不会挡住下面的通风口|？",
        "浇到盆底开始往外滴的时候",
        "窗外那个带裂缝的花盆",
        "要是土里那一层还没有",
    ),
    "workshop": (
        "这块样板刚拿出来有点潮|，我想等它干透再量|。",
        "先量内侧的宽度，外框尺寸我已经记了|。",
        "备用钻头还有一盒|，拿走记得补到清单里|。",
        "这个孔做成 8 mm 够不够|？",
        "旧扳手放在哪层抽屉了|？",
        "装到一半才发现右边少了个",
        "螺纹已经磨掉的那几颗",
        "上次裁坏的那一块板子",
    ),
    "night-shift": (
        "换班前先把未签收的那单标出来|，夜班的人来了再交给他|。",
        "扫码机还连着备用 Wi-Fi|，你等登记完再切回去|。",
        "表格已经核对过了，红色那一行还得跟仓库确认|。",
        "货车今晚还会走北侧的门吗|？",
        "这一批的入库单是几点打出来的|？",
        "要是今天值班的人临时",
        "库门旁边那张交接表",
        "刚对到第四箱的条码那里",
    ),
}

REMOVED = "，。？"
BATCH_SIZE = 16


def examples(groups):
    rows = []
    for group, cases in groups.items():
        for index, case in enumerate(cases, 1):
            reference = case.replace("|", "")
            text = case
            for mark in REMOVED:
                text = text.replace("|" + mark, "")
            marks = insertions(text, reference)
            if "|" in text or marks is None:
                raise ValueError(f"Invalid sample {group}-{index}")
            rows.append({"id": f"{group}-{index}", "text": text, "expected": reference})
    score(rows, {row["id"]: row["text"] for row in rows})
    return rows


def measure(model, rows, encoded, pad):
    result = evaluate(model, rows, encoded, pad)
    if result["invalid_outputs"] or result["protected_insertions"]:
        raise ValueError("Prediction violated the insertion-only contract")
    return result


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--pairs", type=Path)
    parser.add_argument("--repeat-control", action="store_true")
    args = parser.parse_args()
    if args.repeat_control and args.pairs is None:
        parser.error("--repeat-control requires --pairs")
    torch.manual_seed(SEED)
    rng = random.Random(SEED)
    base = ROOT / "prepared/uer-roberta-2-128"
    baseline = ROOT / "prepared/roberta-init-v2/pretrained.pt"
    tokenizer = BertTokenizerFast.from_pretrained(base, local_files_only=True)
    model = PunctuationBert(BertModel(
        BertConfig.from_pretrained(base, local_files_only=True), add_pooling_layer=False,
    )).cuda()
    model.load_state_dict(torch.load(baseline, weights_only=True)["weights"])

    train, dev, test = (examples(groups) for groups in (TRAIN_GROUPS, DEV_GROUPS, TEST_GROUPS))
    pairs = examples(json.loads(args.pairs.read_text(encoding="utf-8"))) if args.pairs else []
    regression = list(read_rows(ROOT / "evaluation/sayin-dialogue-punctuation.jsonl").values())
    melo = list(read_rows(ROOT / "evaluation/x-asr-synthetic-annotations.jsonl").values())
    datasets = {
        "dev": dev, "new_test": test, "melo24": melo,
        "core": [row for row in regression if not row["id"].startswith("rare-")],
        "rare": [row for row in regression if row["id"].startswith("rare-")],
    }
    seen = set()
    for rows in (train, *datasets.values()):
        keys = {key(row["text"]) for row in rows}
        # The previous regression suites can share samples with each other.
        if (rows is train or rows is dev or rows is test) and keys & seen:
            raise ValueError("Overlapping normalized samples")
        seen.update(keys)
    new_rows = train + pairs + dev + test
    new_keys = {key(row["text"]) for row in new_rows}
    if len(new_keys) != len(new_rows) or new_keys & {key(row["text"]) for row in regression + melo}:
        raise ValueError("New samples overlap each other or the legacy benchmarks")
    if args.repeat_control:
        train += [train[i % len(train)] for i in range(len(pairs))]
    else:
        train += pairs

    encoded = {name: encode(tokenizer, [row["text"] for row in rows]) for name, rows in datasets.items()}
    train_tokens = encode(tokenizer, [row["text"] for row in train])
    training = []
    for row, (ids, gaps) in zip(train, train_tokens, strict=True):
        marks = dict(insertions(row["text"], row["expected"]))
        if not set(marks).issubset(gaps):
            raise ValueError(f"Unaligned label in {row['id']}")
        training.append((ids, [MARKS.index(marks.get(gap, "")) if gap else -100 for gap in gaps]))

    pad = tokenizer.pad_token_id
    before = {name: measure(model, rows, encoded[name], pad) for name, rows in datasets.items()}
    weights = torch.tensor([1.0, 2.0, 1.0, 2.0], device="cuda")
    optimizer = torch.optim.AdamW(model.parameters(), lr=0.0001)
    args.output.mkdir(parents=True, exist_ok=False)
    best = (-1, -1.0)
    history = []
    checkpoint = args.output / "adapted.pt"
    for epoch in range(1, 13):
        model.train()
        rng.shuffle(training)
        for start in range(0, len(training), BATCH_SIZE):
            ids, labels = make_batch(training[start:start + BATCH_SIZE], pad)
            optimizer.zero_grad(set_to_none=True)
            loss = F.cross_entropy(model(ids, ids.ne(pad)).transpose(1, 2), labels, weight=weights)
            if not torch.isfinite(loss).item():
                raise ValueError("Nonfinite adaptation loss")
            loss.backward()
            torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
            optimizer.step()
        result = measure(model, dev, encoded["dev"], pad)
        ranking = (result["exact_matches"], result["core_mark_f1"])
        history.append({"epoch": epoch, "dev": result})
        if ranking > best:
            best = ranking
            torch.save({"weights": model.state_dict(), "epoch": epoch}, checkpoint)
    selected = torch.load(checkpoint, weights_only=True)
    model.load_state_dict(selected["weights"])
    after = {name: measure(model, rows, encoded[name], pad) for name, rows in datasets.items()}
    write_json(args.output / "report.json", {
        "selected_epoch": selected["epoch"], "train": len(train), "before": before, "after": after, "history": history,
        "paired_rows": len(pairs), "repeat_control": args.repeat_control,
    })
    for name in datasets:
        print(name, before[name]["exact_matches"], "->", after[name]["exact_matches"], "/", after[name]["samples"])


if __name__ == "__main__":
    main()
