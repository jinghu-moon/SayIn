import argparse
import json
import random
from collections import Counter
from pathlib import Path

import torch
from torch import nn
from torch.nn import functional as F
from transformers import BertConfig, BertModel, BertTokenizerFast

from distill_punctuation import add_fragments, collect, kdconv_rows, key, libri_rows, reconstruct
from train_punctuation import MARKS, ROOT, SEED, eligible, read_rows, score, technical_examples, write_json


BATCH_SIZE = 128
IGNORE = -100


def load_data():
    rng = random.Random(SEED)
    kdconv = ROOT / "dataset/kdconv"
    libri = ROOT / "prepared/librispeech-pc"
    dialogue = read_rows(ROOT / "evaluation/sayin-dialogue-punctuation.jsonl").values()
    melo = read_rows(ROOT / "evaluation/x-asr-synthetic-annotations.jsonl").values()
    earlier = json.loads(
        (ROOT / "prepared/wsc-balanced/x-asr-synthetic-audio-check.json").read_text(encoding="utf-8")
    )
    tests = {
        "core": [row for row in dialogue if not row["id"].startswith("rare-")],
        "rare": [row for row in dialogue if row["id"].startswith("rare-")],
        "melo24": list(melo),
        "earlier8": earlier["samples"],
    }
    seen = {key(row["text"]) for rows in tests.values() for row in rows}
    dev_zh = collect(kdconv_rows(kdconv, "dev"), seen, 800, rng)
    dev_en = collect(libri_rows(libri / "dev.jsonl"), seen, 200, rng)
    dev_frag = add_fragments(dev_zh, seen, 200, rng)
    zh = collect(kdconv_rows(kdconv, "train"), seen, 24000, rng)
    en = collect(libri_rows(libri / "train.jsonl"), seen, 4000, rng)
    tech = collect(technical_examples(), seen, 1000, rng)
    cuts = add_fragments(zh, seen, len(zh) // 4, rng)
    counts = {name: len(rows) for name, rows in dict(
        chinese=zh, english=en, technical=tech, fragments=cuts,
        dev_chinese=dev_zh, dev_english=dev_en, dev_fragments=dev_frag,
    ).items()}
    if counts != dict(chinese=24000, english=4000, technical=80, fragments=6000,
                      dev_chinese=800, dev_english=200, dev_fragments=200):
        raise ValueError(f"Unexpected corpus counts: {counts}")
    dev = [
        {"id": str(i), "text": text, "expected": reconstruct(text, marks)}
        for i, (text, marks) in enumerate(dev_zh + dev_en + dev_frag)
    ]
    return zh + en + tech + cuts, dev, tests, counts


def encode(tokenizer, texts):
    batch = tokenizer(texts, return_offsets_mapping=True)
    encoded = []
    for text, ids, offsets in zip(texts, batch.input_ids, batch.offset_mapping, strict=True):
        allowed = eligible(text, balanced=True)
        if len(ids) > tokenizer.model_max_length:
            raise ValueError(f"Input has {len(ids)} tokens")
        gaps = [
            end if end > start and allowed[end - 1]
            and (i + 1 == len(offsets) or offsets[i + 1][0] != end
                 or not inside_ascii_word(text, end))
            else 0
            for i, (start, end) in enumerate(offsets)
        ]
        encoded.append((ids, gaps))
    return encoded


def inside_ascii_word(text, gap):
    return gap < len(text) and all(char.isascii() and char.isalnum() for char in text[gap - 1:gap + 1])


def make_batch(rows, pad):
    length = max(len(ids) for ids, _ in rows)
    inputs = [ids + [pad] * (length - len(ids)) for ids, _ in rows]
    labels = [values + [IGNORE] * (length - len(values)) for _, values in rows]
    return torch.tensor(inputs, device="cuda"), torch.tensor(labels, device="cuda")


class PunctuationBert(nn.Module):
    def __init__(self, encoder):
        super().__init__()
        self.encoder = encoder
        self.classifier = nn.Linear(encoder.config.hidden_size, len(MARKS))

    def forward(self, ids, mask):
        return self.classifier(self.encoder(input_ids=ids, attention_mask=mask).last_hidden_state)


@torch.inference_mode()
def evaluate(model, rows, encoded, pad, path=None):
    predictions = {}
    model.eval()
    for start in range(0, len(rows), BATCH_SIZE):
        chunk = encoded[start:start + BATCH_SIZE]
        ids, _ = make_batch(chunk, pad)
        labels = model(ids, ids.ne(pad)).argmax(-1).tolist()
        for row, (_, gaps), values in zip(rows[start:start + BATCH_SIZE], chunk, labels, strict=True):
            marks = [(gap, MARKS[label]) for gap, label in zip(gaps, values) if gap and label]
            predictions[row["id"]] = reconstruct(row["text"], marks)
    result = score(rows, predictions)
    totals = Counter()
    for mark in MARKS[1:]:
        totals.update({k: v for k, v in result["by_mark"].get(mark, {}).items()
                       if k in ("correct", "predicted", "reference")})
    result["core_mark_f1"] = 2 * totals["correct"] / max(1, totals["predicted"] + totals["reference"])
    if path:
        with path.open("w", encoding="utf-8") as stream:
            for sample_id, output in predictions.items():
                stream.write(json.dumps({"id": sample_id, "output": output}, ensure_ascii=False) + "\n")
    return result


def train(name, model_dir, train_rows, dev_rows, dev_encoded, pad, epochs, output):
    config = BertConfig.from_pretrained(model_dir, local_files_only=True)
    torch.manual_seed(SEED)
    if name == "pretrained":
        encoder, loading = BertModel.from_pretrained(
            model_dir, config=config, local_files_only=True, add_pooling_layer=False, output_loading_info=True,
        )
        if loading["missing_keys"] or loading["mismatched_keys"]:
            raise ValueError(f"Incomplete pretrained encoder: {loading}")
    else:
        encoder = BertModel(config, add_pooling_layer=False)
    torch.manual_seed(SEED)
    model = PunctuationBert(encoder).cuda()
    optimizer = torch.optim.AdamW(model.parameters(), lr=0.0003)
    weights = torch.tensor([1.0, 1.0, 1.0, 2.0], device="cuda")
    rng = random.Random(SEED)
    order = list(range(len(train_rows)))
    best = (-1, -1)
    history = []
    for epoch in range(1, epochs + 1):
        model.train()
        rng.shuffle(order)
        loss_sum = torch.zeros((), device="cuda")
        for start in range(0, len(order), BATCH_SIZE):
            ids, labels = make_batch([train_rows[i] for i in order[start:start + BATCH_SIZE]], pad)
            optimizer.zero_grad(set_to_none=True)
            loss = F.cross_entropy(model(ids, ids.ne(pad)).transpose(1, 2), labels, weight=weights)
            loss.backward()
            torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
            optimizer.step()
            loss_sum += loss.detach()
        if not torch.isfinite(loss_sum).item():
            raise ValueError(f"Nonfinite training loss in {name} epoch {epoch}")
        metrics = evaluate(model, dev_rows, dev_encoded, pad)
        ranking = (metrics["core_mark_f1"], metrics["exact_matches"])
        batches = (len(order) + BATCH_SIZE - 1) // BATCH_SIZE
        history.append({"epoch": epoch, "loss": loss_sum.item() / batches, "dev": metrics})
        print(f"{name} epoch {epoch}: dev F1={ranking[0]:.4f}, exact={ranking[1]}/{len(dev_rows)}", flush=True)
        if ranking > best:
            best = ranking
            torch.save({"weights": model.state_dict(), "epoch": epoch}, output)
    checkpoint = torch.load(output, weights_only=True)
    model.load_state_dict(checkpoint["weights"])
    return model, checkpoint["epoch"], history


def main():
    parser = argparse.ArgumentParser(description="Compare random and pretrained punctuation BERT initialization")
    parser.add_argument("--encoder", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--epochs", type=int, default=6)
    args = parser.parse_args()
    if args.epochs < 1:
        parser.error("Epoch count must be positive")
    torch.set_float32_matmul_precision("high")
    tokenizer = BertTokenizerFast.from_pretrained(args.encoder, local_files_only=True)
    train_rows, dev, tests, counts = load_data()
    training = []
    dropped = Counter()
    for (_, marks), (ids, gaps) in zip(
        train_rows, encode(tokenizer, [text for text, _ in train_rows]), strict=True,
    ):
        by_gap = dict(marks)
        missing = set(by_gap) - set(gaps)
        dropped.update(by_gap[gap] for gap in missing)
        labels = [MARKS.index(by_gap.get(gap, "")) if gap else IGNORE for gap in gaps]
        if any(label != IGNORE for label in labels):
            training.append((ids, labels))
    dev_encoded = encode(tokenizer, [row["text"] for row in dev])
    test_encoded = {name: encode(tokenizer, [row["text"] for row in rows]) for name, rows in tests.items()}
    args.output.mkdir(parents=True, exist_ok=False)
    print(f"CUDA {torch.cuda.get_device_name()}, {len(training)} training rows, unaligned labels {dict(dropped)}", flush=True)
    results = {}
    for name in ("random", "pretrained"):
        model, epoch, history = train(
            name, args.encoder, training, dev, dev_encoded, tokenizer.pad_token_id,
            args.epochs, args.output / f"{name}.pt",
        )
        test_scores = {}
        for dataset, rows in tests.items():
            result = evaluate(
                model, rows, test_encoded[dataset], tokenizer.pad_token_id,
                args.output / f"{name}-{dataset}.jsonl",
            )
            print(f"{name} {dataset}: {result['exact_matches']}/{result['samples']}, "
                  f"F1={result['core_mark_f1']:.4f}", flush=True)
            test_scores[dataset] = result
        results[name] = {"selected_epoch": epoch, "history": history, "tests": test_scores}
        write_json(args.output / "report.json", {
            "encoder": args.encoder.name, "seed": SEED, "examples": counts, "encoded_training": len(training),
            "unaligned_training_labels": dict(dropped),
            "parameters": sum(p.numel() for p in model.parameters()), "runs": results,
        })


if __name__ == "__main__":
    main()
