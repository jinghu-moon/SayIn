import argparse
import hashlib
import json
import random
import re
import sys
from collections import Counter
from pathlib import Path

import torch
from torch import nn
from torch.nn import functional as F


ROOT = Path(__file__).resolve().parent
TEACHER = ROOT.parent / "android/app/src/main/assets/punctuation/model.int8.onnx"
sys.path.insert(0, str(ROOT / "evaluation"))
from score_punctuation import PROTECTED, insertions, read_rows, score


MARKS = ("", "，", "。", "？")
SOURCE_TEXT = re.compile(r"[\u3400-\u9fff]{12,112}")
SEED = 2026
OPENERS = "“‘（《【"
PUNCTUATION = "，。？！、：；…—“”‘’（）《》【】,.?!;:"


def digest(value):
    return int.from_bytes(hashlib.blake2b(value.encode(), digest_size=8).digest(), "big")


def teacher_model():
    import sherpa_onnx

    model = sherpa_onnx.OfflinePunctuationModelConfig(ct_transformer=str(TEACHER), num_threads=2)
    return sherpa_onnx.OfflinePunctuation(sherpa_onnx.OfflinePunctuationConfig(model=model))


def raw_teacher_labels():
    import numpy as np
    import onnxruntime as ort

    options = ort.SessionOptions()
    options.intra_op_num_threads = 2
    options.inter_op_num_threads = 1
    session = ort.InferenceSession(TEACHER, sess_options=options, providers=["CPUExecutionProvider"])
    metadata = session.get_modelmeta().custom_metadata_map
    if metadata["model_type"] != "ct_transformer":
        raise ValueError("Expected a CT-Transformer teacher")
    vocabulary = {word: index for index, word in enumerate(metadata["tokens"].split("|"))}
    unknown = vocabulary[metadata["unk_symbol"]]
    classes = metadata["punctuations"].split("|")

    def predict_labels(text):
        # WSC is filtered to Han characters, each of which maps to one teacher token.
        ids = np.asarray([[vocabulary.get(char, unknown) for char in text]], dtype=np.int32)
        lengths = np.asarray([len(text)], dtype=np.int32)
        logits = session.run(["logits"], {"inputs": ids, "text_lengths": lengths})[0]
        if logits.shape != (1, len(text), len(classes)):
            raise ValueError(f"Unexpected teacher output shape: {logits.shape}")
        marks = (classes[index] for index in logits[0].argmax(-1))
        return [(gap, mark) for gap, mark in enumerate(marks, 1) if mark in MARKS[1:]]

    return predict_labels


def with_marks(text, labels, keep=()):
    insert_at = {gap: mark for gap, mark in labels if gap in keep}
    return "".join(char + insert_at.get(i, "") for i, char in enumerate(text, 1))


def add_examples(text, labels, rng):
    yield text, labels
    if labels and rng.random() < 0.45:
        kept = {gap for gap, _ in labels if rng.random() < 0.55}
        if kept:
            partial = with_marks(text, labels, kept)
            remaining = [
                (gap + sum(index < gap for index in kept), mark)
                for gap, mark in labels if gap not in kept
            ]
            yield partial, remaining


def technical_examples():
    for tool in ("Room", "OkHttp", "Gradle", "Compose", "Sherpa", "ONNX Runtime", "WebSocket", "DataStore"):
        references = [
            f"我先更新 {tool}，等构建结束再检查日志。",
            f"这台设备上 {tool} 的日志目录在哪？",
            f"先打开 {tool} 的配置，再核对这次提交的改动。",
            f"升级后如果 {tool} 报错，先把错误原文记下来。",
            f"这个模块目前依赖 {tool}，新版是不是也支持？",
            f"我刚测过 {tool}。冷启动比之前快一些。",
            f"检查 {tool} 的缓存目录",
            f"{tool} 的依赖版本",
            f"刚才说到 {tool} 那部分",
            f"要是 {tool} 这一步还没跑完",
        ]
        for reference in references:
            original = re.sub("[，。？]", "", reference)
            yield original, insertions(original, reference)


def augment_fragments(examples, excluded, rng):
    fragments = []
    seen = {text for text, _ in examples} | excluded
    for text, labels in examples:
        if rng.random() >= 0.60:
            continue
        previous_gap = 0
        for gap, _ in labels:
            length = gap - previous_gap
            if length >= 6:
                stop = rng.randrange(previous_gap + 3, gap)
                fragment = text[previous_gap:stop]
                if SOURCE_TEXT.fullmatch(text) and fragment not in seen:
                    fragments.append((fragment, []))
                    seen.add(fragment)
                break
            previous_gap = gap
    return fragments


def prepare(wsc, limit, excluded, balanced=False, label_mode="rendered", sample_stride=211):
    teacher = teacher_model()
    raw_labels = raw_teacher_labels() if label_mode == "raw" else None
    rng = random.Random(SEED)
    splits = {"train": [], "dev": []}
    seen = set(excluded)
    totals = Counter()
    with wsc.open(encoding="utf-8-sig") as source:
        for line in source:
            row = json.loads(line)
            original = row["text"]
            if original in seen or not SOURCE_TEXT.fullmatch(original) or digest(row["utt"]) % sample_stride:
                continue
            # The prefix groups segments from the same source recording.
            recording = row["utt"].rsplit("_", 2)[0]
            split = "dev" if digest(recording) % 10 == 0 else "train"
            if totals[split] >= (limit if split == "train" else max(1, limit // 10)):
                continue
            predicted = teacher.add_punctuation(original).replace("、", "")
            rendered = insertions(original, predicted)
            if rendered is None or any(gap == 0 or mark not in MARKS for gap, mark in rendered):
                totals["unaligned"] += 1
                continue
            marks = rendered if raw_labels is None else raw_labels(original)
            if marks != rendered:
                totals["raw_changed_examples"] += 1
                if dict(marks).get(len(original)) != dict(rendered).get(len(original)):
                    totals["raw_changed_endings"] += 1
            seen.add(original)
            splits[split].extend(add_examples(original, marks, rng) if split == "train" else [(original, marks)])
            totals[split] += 1
            if split == "train" and totals[split] % 1000 == 0:
                print(f"WSC: {totals['train']} train, {totals['dev']} dev", flush=True)
            if totals["train"] >= limit and totals["dev"] >= max(1, limit // 10):
                break

    if totals["train"] < limit or totals["dev"] < max(1, limit // 10):
        raise ValueError(f"Insufficient eligible WSC examples: {dict(totals)}")
    synthetic = 0
    for original, marks in technical_examples():
        if original not in seen:
            splits["train"].extend(add_examples(original, marks, rng))
            synthetic += 1
    if balanced:
        fragments = augment_fragments(splits["train"], excluded, rng)
        splits["train"].extend(fragments)
        totals["augmented_fragments"] = len(fragments)
        # Use complete references so gap offsets always follow the input spelling.
        references = (
            "周五下午的同步会议",
            "先等一下，我这边还有个窗口没关。",
            "你打算现在关闭进程，还是等任务结束？",
            "要是下一次启动的时候",
            "如果看到 TimeoutError，先留一份日志。",
            "这个连接是从哪里发起的？",
            "后台进程现在退出了吗？",
            "可以把截图和日志一起发吗？",
            "你刚才说要选哪一项？",
            "下次准备从哪个目录读取？",
            "你说的是手动恢复还是自动恢复？",
            "工作目录的绝对路径",
            "能否把模式改成只读？",
            "有没有查到具体是哪一步？",
            "需要把这个参数改回去吗？",
            "现在方便把原文发过来吗？",
            "选哪个都可以。",
            "这次先不用改接口。",
            "我不知道这个位置放什么。",
            "窗口底部的提示文字",
            "先说到这里，剩下的下午再聊。",
            "比如我在输入新地址的时候",
            "选中当前的 Git 分支",
            "错误原因已经记下来了。",
            "切换 DNS 以后，再确认连接能不能恢复。",
            "可以把 CSS 改成固定宽度吗？",
            "清掉 npm 缓存以后，再试一次构建。",
            "这台机器的 SSH 端口是多少？",
            "HTTP 请求超时的日志",
            "等这轮 Git 操作完成之后",
        )
        for reference in references:
            original = re.sub("[，。？]", "", reference)
            if original not in seen:
                splits["train"].extend(add_examples(original, insertions(original, reference), rng))
                synthetic += 1
    return splits, teacher, {**totals, "technical_originals": synthetic}


def token(char, vocab):
    if char.isascii() and char.isdigit():
        return 2
    if char.isascii() and char.isalpha():
        return 3 if char.isupper() else 4
    return vocab.get(char, 1)


def eligible(text, balanced=False):
    blocked = {
        gap for match in PROTECTED.finditer(text) for gap in range(match.start() + 1, match.end())
    }
    return [
        gap not in blocked
        and not char.isspace()
        and char not in OPENERS
        and (not balanced or char not in PUNCTUATION)
        and (gap == len(text) or text[gap] not in PUNCTUATION)
        for gap, char in enumerate(text, 1)
    ]


def encode(examples, vocab, balanced=False):
    encoded = []
    for text, marks in examples:
        by_gap = dict(marks)
        targets = [
            MARKS.index(by_gap.get(i, "")) if allowed else -100
            for i, allowed in enumerate(eligible(text, balanced), 1)
        ]
        encoded.append(([token(char, vocab) for char in text], targets))
    return encoded


class Tagger(nn.Module):
    def __init__(self, vocabulary_size):
        super().__init__()
        self.embedding = nn.Embedding(vocabulary_size, 96, padding_idx=0)
        self.layers = nn.ModuleList(nn.Conv1d(96, 96, 5, padding=2 * d, dilation=d) for d in (1, 2, 4, 8))
        self.output = nn.Linear(96, len(MARKS))

    def forward(self, tokens):
        mask = tokens.ne(0).unsqueeze(1)
        hidden = self.embedding(tokens).transpose(1, 2)
        for layer in self.layers:
            hidden = (hidden + F.gelu(layer(hidden))) * mask
        return self.output(hidden.transpose(1, 2))


def batches(rows, device, batch_size=128):
    for start in range(0, len(rows), batch_size):
        batch = rows[start:start + batch_size]
        length = max(len(ids) for ids, _ in batch)
        inputs = [ids + [0] * (length - len(ids)) for ids, _ in batch]
        targets = [labels + [-100] * (length - len(labels)) for _, labels in batch]
        yield torch.tensor(inputs, device=device), torch.tensor(targets, device=device)


@torch.inference_mode()
def dev_f1(model, rows, device):
    counts = torch.zeros(3, dtype=torch.int64, device=device)
    model.eval()
    for inputs, labels in batches(rows, device):
        predicted = model(inputs).argmax(-1)
        valid = labels != -100
        counts[0] += ((predicted == labels) & (labels > 0)).sum()
        counts[1] += ((predicted > 0) & valid).sum()
        counts[2] += (labels > 0).sum()
    correct, predicted, reference = counts.tolist()
    return 2 * correct / max(1, predicted + reference)


def train(splits, epochs, output, balanced=False):
    torch.manual_seed(SEED)
    torch.set_float32_matmul_precision("high")
    device = torch.device("cuda:0")
    print(f"Training with PyTorch {torch.__version__} on {torch.cuda.get_device_name(device)}", flush=True)
    frequency = Counter(char for text, _ in splits["train"] for char in text)
    vocab = {char: i for i, (char, _) in enumerate(frequency.most_common(), 5)}
    datasets = {split: encode(examples, vocab, balanced) for split, examples in splits.items()}
    model = Tagger(len(vocab) + 5).to(device)
    optimizer = torch.optim.AdamW(model.parameters(), lr=0.001)
    weights = torch.tensor([1.0 if balanced else 0.40, 1.0, 1.0, 2.0], device=device)
    rng = random.Random(SEED)
    history = []
    best = -1
    checkpoint = output / "checkpoint.pt"
    for epoch in range(1, epochs + 1):
        model.train()
        rng.shuffle(datasets["train"])
        loss_total = torch.zeros((), device=device)
        steps = 0
        for inputs, labels in batches(datasets["train"], device):
            optimizer.zero_grad(set_to_none=True)
            loss = F.cross_entropy(model(inputs).transpose(1, 2), labels, weight=weights)
            loss.backward()
            torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
            optimizer.step()
            loss_total += loss.detach()
            steps += 1
        loss = (loss_total / steps).item()
        if not torch.isfinite(loss_total).item():
            raise RuntimeError("Training loss is not finite")
        f1 = dev_f1(model, datasets["dev"], device)
        history.append({"epoch": epoch, "loss": loss, "pseudo_label_dev_f1": f1})
        print(f"Epoch {epoch}/{epochs} loss={loss:.4f} WSC dev F1={f1:.4f}", flush=True)
        if f1 > best:
            best = f1
            torch.save(
                {"weights": model.state_dict(), "vocab": vocab, "epoch": epoch, "balanced": balanced},
                checkpoint,
            )
    model.load_state_dict(torch.load(checkpoint, weights_only=True)["weights"])
    return model.eval(), vocab, history


@torch.inference_mode()
def predict(model, vocab, text, balanced=False):
    if not text.strip():
        return text
    tokens = torch.tensor([[token(char, vocab) for char in text]], device="cuda")
    labels = model(tokens).argmax(-1)[0].tolist()
    return "".join(
        char + (MARKS[label] if allowed else "")
        for char, label, allowed in zip(text, labels, eligible(text, balanced), strict=True)
    )


def write_json(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def evaluate(model, vocab, teacher, rows, output, balanced=False):
    predictions = {
        "unchanged": {},
        "period": {},
        "ct_transformer": {},
        "student": {},
    }
    for row in rows:
        key, original = row["id"], row["text"]
        predictions["unchanged"][key] = original
        predictions["period"][key] = original if original.endswith(tuple("。？！.!?…")) else original + "。"
        predictions["ct_transformer"][key] = teacher.add_punctuation(original)
        predictions["student"][key] = predict(model, vocab, original, balanced)
    reports = {}
    for name, outputs in predictions.items():
        reports[name] = {
            "core": score([row for row in rows if not row["id"].startswith("rare-")], outputs),
            "rare": score([row for row in rows if row["id"].startswith("rare-")], outputs),
        }
        with (output / f"{name}.jsonl").open("w", encoding="utf-8") as dest:
            for key, text in outputs.items():
                dest.write(json.dumps({"id": key, "output": text}, ensure_ascii=False) + "\n")
    return reports


def main():
    parser = argparse.ArgumentParser(description="Train a small Chinese punctuation tagger on WSC pseudo-labels")
    parser.add_argument("--wsc", type=Path, default=ROOT / "dataset/wsc_metadata.jsonl")
    parser.add_argument("--output", type=Path, default=ROOT / "prepared/wsc-pilot")
    parser.add_argument("--samples", type=int, default=5000)
    parser.add_argument("--epochs", type=int, default=6)
    parser.add_argument("--teacher-labels", choices=("rendered", "raw"), default="rendered")
    parser.add_argument("--sample-stride", type=int, default=211, help="Keep WSC utterances whose hash is divisible by this number")
    parser.add_argument("--balanced", action="store_true", help="Include unfinished fragments and weight unchanged gaps equally")
    args = parser.parse_args()
    if args.samples < 10 or args.epochs < 1 or args.sample_stride < 1:
        parser.error("At least ten train samples, one epoch, and a positive sample stride are required")
    rows = list(read_rows(ROOT / "evaluation/sayin-dialogue-punctuation.jsonl").values())
    holdouts = list(read_rows(ROOT / "evaluation/x-asr-synthetic-annotations.jsonl").values())
    earlier_replay = ROOT / "prepared/wsc-balanced/x-asr-synthetic-audio-check.json"
    if earlier_replay.is_file():
        holdouts.extend(json.loads(earlier_replay.read_text(encoding="utf-8"))["samples"])
    args.output.mkdir(parents=True, exist_ok=False)
    excluded = {row["text"] for row in rows + holdouts}
    splits, teacher, sources = prepare(
        args.wsc, args.samples, excluded, args.balanced, args.teacher_labels, args.sample_stride,
    )
    labels = {
        split: dict(Counter(mark for _, marks in examples for _, mark in marks))
        for split, examples in splits.items()
    }
    with TEACHER.open("rb") as teacher_file:
        model_digest = hashlib.file_digest(teacher_file, "sha256").hexdigest()
    write_json(args.output / "data-summary.json", {
        "sources": sources,
        "examples": {split: len(examples) for split, examples in splits.items()},
        "labels": labels,
        "teacher": TEACHER.name,
        "teacher_sha256": model_digest,
        "teacher_label_mode": args.teacher_labels,
        "sample_stride": args.sample_stride,
    })
    model, vocab, history = train(splits, args.epochs, args.output, args.balanced)
    reports = evaluate(model, vocab, teacher, rows, args.output, args.balanced)
    write_json(args.output / "report.json", {
        "epochs": history,
        "parameters": sum(parameter.numel() for parameter in model.parameters()),
        "reports": reports,
    })
    for name, report in reports.items():
        core = report["core"]
        print(f"{name}: core exact={core['exact_matches']}/{core['samples']}, invalid={core['invalid_outputs']}", flush=True)


if __name__ == "__main__":
    main()
