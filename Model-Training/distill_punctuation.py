import argparse
import hashlib
import json
import random
import re
from collections import Counter
from itertools import islice
from math import isfinite
from pathlib import Path

import numpy as np
import torch
from torch.nn import functional as F

from train_punctuation import (
    MARKS, ROOT, SEED, Tagger, batches, eligible, encode, insertions, predict,
    read_rows, score, technical_examples, write_json,
)


ENGLISH_MARKS = {",": "，", ".": "。", "?": "？"}
KEY_MARKS = re.compile("[，。？]")
HAN_MARK = re.compile(r"[\u3400-\u9fff]")
IGNORE = -100
TEMPERATURE = 2.0


def key(text):
    return "".join(char for char in text.casefold() if char.isalnum())


def kdconv_rows(folder, split):
    for path in sorted(folder.glob(f"*/{split}.json")):
        conversations = json.loads(path.read_text(encoding="utf-8"))
        for conversation in conversations:
            for turn in conversation["messages"]:
                reference = turn["message"].strip()
                text = KEY_MARKS.sub("", reference)
                marks = insertions(text, reference)
                if marks and HAN_MARK.search(text):
                    yield text, marks


def libri_rows(path):
    with path.open(encoding="utf-8") as source:
        for line in source:
            row = json.loads(line)
            # LibriSpeech-PC stores a character index; the taggers use a gap offset.
            marks = [(m["after"] + 1, ENGLISH_MARKS[m["mark"]]) for m in row["labels"] if m["mark"] in ENGLISH_MARKS]
            if marks:
                yield row["text"], marks


def collect(rows, seen, limit, rng):
    rows = list(rows)
    rng.shuffle(rows)
    result = []
    for text, marks in rows:
        normalized = key(text)
        if not 4 <= len(normalized) or len(text) > 200 or normalized in seen:
            continue
        allowed = eligible(text, balanced=True)
        if len({gap for gap, _ in marks}) != len(marks):
            continue
        if not all(0 < gap <= len(text) and allowed[gap - 1] for gap, _ in marks):
            continue
        elif not marks and not any(allowed):
            continue
        seen.add(normalized)
        result.append((text, marks))
        if len(result) >= limit:
            break
    return result


def fragments(rows, seen, count, rng):
    for text, marks in rng.sample(rows, len(rows)):
        if not HAN_MARK.search(text) or len(text) < 10:
            continue
        end = rng.randint(5, len(text) - 3)
        if end in dict(marks) or re.match(r"[A-Za-z0-9]", text[end - 1:end + 1]):
            continue
        yield text[:end], [(gap, mark) for gap, mark in marks if gap < end]


def add_fragments(rows, seen, limit, rng):
    candidates = fragments(rows, seen, limit, rng)
    return collect(islice(candidates, limit * 3), seen, limit, rng)


def teacher_targets(folder, texts, batch_size):
    import onnxruntime as ort
    from tokenizers import Tokenizer

    path = folder / "punc.q8w.onnx"
    with path.open("rb") as source:
        digest = hashlib.file_digest(source, "sha256").hexdigest()
    if digest != "5b7cfdd8a8b7228c56b4d2123b4b09a4af34d70cd43f613d1fcccb35bd2ece8f":
        raise ValueError(f"Unexpected FireRedPunc graph digest {digest}")
    tokenizer = Tokenizer.from_file(str(folder / "tokenizer.json"))
    cls, pad = (tokenizer.token_to_id(name) for name in ("[CLS]", "[PAD]"))
    options = ort.SessionOptions()
    options.intra_op_num_threads = 4
    options.inter_op_num_threads = 1
    session = ort.InferenceSession(path, sess_options=options, providers=["CPUExecutionProvider"])
    encodings = sorted(zip(texts, tokenizer.encode_batch(texts, add_special_tokens=False)), key=lambda pair: len(pair[1].ids))
    result = {}
    for start in range(0, len(encodings), batch_size):
        batch = encodings[start:start + batch_size]
        length = 1 + max(len(e.ids) for _, e in batch)
        ids = np.full((len(batch), length), pad, dtype=np.int64)
        mask = np.zeros_like(ids)
        for i, (_, e) in enumerate(batch):
            ids[i, :len(e.ids) + 1] = [cls, *e.ids]
            mask[i, :len(e.ids) + 1] = 1
        logits = session.run(["logits"], {"input_ids": ids, "attention_mask": mask})[0]
        if logits.shape != (len(batch), length - 1, 5) or not np.isfinite(logits).all():
            raise ValueError(f"Unexpected FireRedPunc logits {logits.shape}")
        for i, (text, e) in enumerate(batch):
            allowed = eligible(text, balanced=True)
            soft = {}
            for pos, (_, gap) in enumerate(e.offsets):
                if not gap or not allowed[gap - 1] or (pos + 1 < len(e.tokens) and e.tokens[pos + 1].startswith("##")):
                    continue
                values = logits[i, pos] / TEMPERATURE
                probability = np.exp(values - values.max())
                probability /= probability.sum()
                # The student has four labels. Keep uncertainty from an unsupported exclamation.
                probability[0] += probability[4]
                soft[gap - 1] = probability[:4].tolist()
            result[text] = soft
        if (start // batch_size + 1) % 25 == 0 or start + batch_size >= len(encodings):
            print(f"Teacher scores {min(start + batch_size, len(encodings))}/{len(encodings)}", flush=True)
    return result


def train_model(name, train_rows, dev_rows, vocab, soft_targets, output, epochs):
    torch.manual_seed(SEED)
    rng = random.Random(SEED)
    device = torch.device("cuda")
    model = Tagger(len(vocab) + 5).to(device)
    optimizer = torch.optim.AdamW(model.parameters(), lr=0.001)
    weights = torch.tensor([1.0, 1.0, 1.0, 2.0], device=device)
    encoded = encode(train_rows, vocab, balanced=True)
    order = list(range(len(encoded)))
    best = (-1, -1)
    history = []
    for epoch in range(1, epochs + 1):
        model.train()
        rng.shuffle(order)
        loss_total = torch.zeros((), device=device)
        for batch_start, (ids, labels) in enumerate(batches([encoded[i] for i in order], device)):
            optimizer.zero_grad(set_to_none=True)
            logits = model(ids)
            loss = F.cross_entropy(logits.transpose(1, 2), labels, weight=weights)
            soft = [
                (row, gap, probability)
                for row, index in enumerate(order[batch_start * 128:(batch_start + 1) * 128])
                for gap, probability in soft_targets.get(train_rows[index][0], {}).items()
            ]
            if soft:
                row_indices, gaps, probabilities = zip(*soft)
                student = logits[row_indices, gaps] / TEMPERATURE
                targets = torch.tensor(probabilities, device=device)
                loss = loss + 0.25 * TEMPERATURE ** 2 * F.kl_div(
                    F.log_softmax(student, dim=-1), targets, reduction="batchmean",
                )
            loss.backward()
            torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
            optimizer.step()
            loss_total += loss.detach()
        loss_value = (loss_total / (batch_start + 1)).item()
        if not isfinite(loss_value):
            raise ValueError(f"Nonfinite loss in {name} epoch {epoch}")
        metrics = evaluate(model.eval(), vocab, dev_rows)
        ranking = (metrics["core_mark_f1"], metrics["exact_matches"])
        history.append({"epoch": epoch, "loss": loss_value, "dev": metrics})
        print(f"{name} epoch {epoch}: loss={loss_value:.4f} dev F1={ranking[0]:.4f} exact={ranking[1]}/{len(dev_rows)}", flush=True)
        if ranking > best:
            best = ranking
            torch.save({"weights": model.state_dict(), "vocab": vocab, "epoch": epoch, "balanced": True}, output)
    checkpoint = torch.load(output, weights_only=True)
    model.load_state_dict(checkpoint["weights"])
    return model.eval(), checkpoint["epoch"], history


def reconstruct(text, marks):
    by_gap = dict(marks)
    return "".join(char + by_gap.get(gap, "") for gap, char in enumerate(text, 1))


def evaluate(model, vocab, rows, path=None):
    predictions = {row["id"]: predict(model, vocab, row["text"], balanced=True) for row in rows}
    result = score(rows, predictions)
    totals = Counter()
    for mark in MARKS[1:]:
        totals.update({k: v for k, v in result["by_mark"].get(mark, {}).items() if k in ("correct", "predicted", "reference")})
    result["core_mark_f1"] = 2 * totals["correct"] / max(1, totals["predicted"] + totals["reference"])
    if path is not None:
        with path.open("w", encoding="utf-8") as stream:
            for sample_id, text in predictions.items():
                stream.write(json.dumps({"id": sample_id, "output": text}, ensure_ascii=False) + "\n")
    return result


def main():
    parser = argparse.ArgumentParser(description="Compare source punctuation supervision with FireRedPunc distillation")
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--teacher", type=Path, default=ROOT / "prepared/fireredpunc-q8w")
    parser.add_argument("--epochs", type=int, default=6)
    parser.add_argument("--teacher-samples", type=int, default=3000)
    parser.add_argument("--chinese-samples", type=int, default=24000)
    parser.add_argument("--english-samples", type=int, default=4000)
    args = parser.parse_args()
    if min(args.epochs, args.teacher_samples, args.chinese_samples, args.english_samples) < 1:
        parser.error("Sample counts and epochs must be positive")

    rng = random.Random(SEED)
    kdconv = ROOT / "dataset/kdconv"
    libri = ROOT / "prepared/librispeech-pc"
    dialogue = read_rows(ROOT / "evaluation/sayin-dialogue-punctuation.jsonl")
    melo = read_rows(ROOT / "evaluation/x-asr-synthetic-annotations.jsonl")
    earlier = json.loads((ROOT / "prepared/wsc-balanced/x-asr-synthetic-audio-check.json").read_text(encoding="utf-8"))
    holdouts = {
        "core": [row for sample_id, row in dialogue.items() if not sample_id.startswith("rare-")],
        "rare": [row for sample_id, row in dialogue.items() if sample_id.startswith("rare-")],
        "melo24": list(melo.values()),
        "earlier8": earlier["samples"],
    }
    seen = {key(row["text"]) for rows in holdouts.values() for row in rows}
    dev_zh = collect(kdconv_rows(kdconv, "dev"), seen, 800, rng)
    dev_en = collect(libri_rows(libri / "dev.jsonl"), seen, 200, rng)
    dev_frag = add_fragments(dev_zh, seen, 200, rng)
    dev = [{"id": str(i), "text": text, "expected": reconstruct(text, marks)} for i, (text, marks) in enumerate(dev_zh + dev_en + dev_frag)]
    zh = collect(kdconv_rows(kdconv, "train"), seen, args.chinese_samples, rng)
    en = collect(libri_rows(libri / "train.jsonl"), seen, args.english_samples, rng)
    tech = collect(technical_examples(), seen, 1000, rng)
    cuts = add_fragments(zh, seen, len(zh) // 4, rng)
    train = zh + en + tech + cuts
    if len(zh) != args.chinese_samples or len(en) != args.english_samples or not dev:
        raise ValueError(f"Insufficient gold data: Chinese {len(zh)}, English {len(en)}, dev {len(dev)}")
    frequency = Counter(char for text, _ in train for char in text if not char.isascii() or not char.isalnum())
    vocab = {char: index for index, (char, _) in enumerate(frequency.most_common(), 5)}
    args.output.mkdir(parents=True, exist_ok=False)
    sampled = rng.sample(zh + en + [row for row in tech if row[1]], min(args.teacher_samples, len(zh) + len(en)))
    torch.set_float32_matmul_precision("high")
    print(f"Training on {torch.cuda.get_device_name()} with {len(train)} examples and {len(dev)} dev examples", flush=True)
    results = {}
    for name in ("gold", "distilled"):
        soft_targets = teacher_targets(args.teacher, [text for text, _ in sampled], 24) if name == "distilled" else {}
        model, epoch, history = train_model(name, train, dev, vocab, soft_targets, args.output / f"{name}.pt", args.epochs)
        results[name] = {"selected_epoch": epoch, "history": history, "tests": {
            dataset: evaluate(model, vocab, rows, args.output / f"{name}-{dataset}.jsonl")
            for dataset, rows in holdouts.items()
        }}
        for dataset, metrics in results[name]["tests"].items():
            print(f"{name} {dataset}: {metrics['exact_matches']}/{metrics['samples']}, F1={metrics['core_mark_f1']:.4f}", flush=True)
        write_json(args.output / "report.json", {
            "examples": {"chinese": len(zh), "english": len(en), "technical": len(tech), "fragments": len(cuts),
                         "dev_chinese": len(dev_zh), "dev_english": len(dev_en), "dev_fragments": len(dev_frag),
                         "teacher": len(sampled)},
            "seed": SEED, "parameters": sum(parameter.numel() for parameter in model.parameters()), "runs": results,
        })


if __name__ == "__main__":
    main()
