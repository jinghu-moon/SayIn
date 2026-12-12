import argparse
import hashlib
import json
import random
import re
import unicodedata
from collections import Counter
from pathlib import Path

import torch
from torch.nn import functional as F
from transformers import BertConfig, BertModel, BertTokenizerFast

from adapt_punctuation_to_dictation import TEST_GROUPS, TRAIN_GROUPS, examples
from compare_punctuation_initialization import PunctuationBert, load_data, make_batch
from distill_punctuation import key, reconstruct
from train_punctuation import MARKS, PROTECTED, ROOT, digest, eligible, insertions, read_rows, score, write_json


GRID = re.compile(r'^\s*text = "((?:[^"]|"")*)"', re.MULTILINE)
ANNOTATION = re.compile(r"<[^<>]{1,12}>|&")
CORE_MARKS = re.compile("[，。？]")
CHINESE = re.compile(r"[\u3400-\u9fff]")
MARGINS = (0.0, 0.5, 1.0, 1.5, 2.0, 3.0)


def aishell_pairs():
    paths = sorted((ROOT / "dataset/aishell-4").glob("train_*/TextGrid/*.TextGrid"))
    if not paths:
        raise ValueError("AISHELL-4 training TextGrid files are missing")
    for path in paths:
        raw = path.read_bytes()
        encoding = "utf-16" if raw.startswith((b"\xff\xfe", b"\xfe\xff")) else "utf-8-sig"
        for index, match in enumerate(GRID.finditer(raw.decode(encoding))):
            reference = ANNOTATION.sub("", match[1].replace('""', '"')).strip()
            original = CORE_MARKS.sub("", reference)
            yield path.stem[:-3], f"aishell-{path.stem}-{index}", original, reference


def wsc_pairs(seed):
    paths = sorted((ROOT / "dataset/WenetSpeech-Chuan").glob("data*/audio_labels/*.jsonl"))
    if not paths:
        raise ValueError("WenetSpeech-Chuan audio_labels files are missing")
    rng = random.Random(seed)
    rng.shuffle(paths)
    for path in paths[:60000]:
        with path.open(encoding="utf-8-sig") as source:
            for index, line in enumerate(source):
                row = json.loads(line)
                original = row.get("text")
                reference = row.get("text_punc")
                if row.get("spk_num") != "single_spk" or float(row.get("confidence") or 0) < 0.8:
                    continue
                if isinstance(original, str) and isinstance(reference, str):
                    yield path.stem, f"wsc-{path.parent.parent.name}-{path.stem}-{index}", original, reference


def candidates(tokenizer, texts):
    encoded = tokenizer(texts, return_offsets_mapping=True)
    for text, ids, offsets in zip(texts, encoded.input_ids, encoded.offset_mapping, strict=True):
        allowed = eligible(text, balanced=True)
        # Only the last subword of an alphanumeric run can own a gap inside Latin text.
        gaps = [
            end if end > start and allowed[end - 1]
            and (end == len(text) or not unicodedata.category(text[end]).startswith("M"))
            and not (end < len(text) and text[end - 1:end + 1].isascii()
                     and text[end - 1:end + 1].isalnum())
            else 0
            for start, end in offsets
        ]
        yield ids, gaps


def prepare(tokenizer, rows, audit, rejected, training=True):
    output = []
    for start in range(0, len(rows), 512):
        chunk = rows[start:start + 512]
        for row, (ids, gaps) in zip(chunk, candidates(tokenizer, [r["text"] for r in chunk]), strict=True):
            marks = dict(row["marks"])
            duplicates = {gap for gap, count in Counter(gaps).items() if gap and count > 1}
            gaps = [gap if gap not in duplicates else 0 for gap in gaps]
            missing = set(marks) - set(gaps)
            if missing and training:
                audit["unmapped_rows"] += 1
                rejected.append({"id": row["id"], "gap_marks": [(gap, marks[gap]) for gap in sorted(missing)]})
                continue
            labels = [MARKS.index(marks.get(gap, "")) if training and gap else -100 for gap in gaps]
            if training and not any(gaps):
                audit["no_candidates"] += 1
                continue
            output.append((row, ids, gaps, labels))
    return output


def make_row(sample_id, original, reference, group):
    marks = insertions(original, reference)
    if marks is None or any(mark not in MARKS for _, mark in marks):
        return None
    if len(dict(marks)) != len(marks):
        return None
    protected = [match.span() for match in PROTECTED.finditer(original)]
    if any(lo < gap < hi for gap, _ in marks for lo, hi in protected):
        return None
    return {"id": sample_id, "text": original, "expected": reference, "marks": marks, "group": group}


def collect_corpus(pairs, reserved, seed, audit):
    training = []
    validation = []
    seen = set(reserved)
    for group, sample_id, original, reference in pairs:
        normalized = key(original)
        if not 6 <= len(original) <= 180 or not CHINESE.search(original):
            audit["length_or_language"] += 1
            continue
        if normalized in seen:
            audit["duplicate"] += 1
            continue
        row = make_row(sample_id, original, reference, group)
        if row is None:
            audit["invalid_pair"] += 1
            continue
        seen.add(normalized)
        target = validation if digest(group) % 5 == 0 else training
        target.append(row)
    rng = random.Random(seed)
    rng.shuffle(training)
    rng.shuffle(validation)
    return training, validation


@torch.inference_mode()
def predict(model, encoded, pad):
    model.eval()
    outputs = []
    for start in range(0, len(encoded), 64):
        chunk = encoded[start:start + 64]
        ids, _ = make_batch([(ids, labels) for _, ids, _, labels in chunk], pad)
        logits = model(ids, ids.ne(pad))
        value, label = logits.max(dim=-1)
        margins = (value - logits[..., 0]).tolist()
        for (row, _, gaps, _), values, classes in zip(chunk, margins, label.tolist(), strict=True):
            marks = [(gap, MARKS[cls], margin) for gap, cls, margin in zip(gaps, classes, values) if gap and cls]
            outputs.append((row, marks))
    return outputs


def evaluate(outputs, threshold, file=None):
    predictions = {
        row["id"]: reconstruct(row["text"], [(gap, mark) for gap, mark, margin in marks
                                             if mark != "，" or margin >= threshold])
        for row, marks in outputs
    }
    if file:
        with file.open("w", encoding="utf-8") as stream:
            for sample_id, output in predictions.items():
                stream.write(json.dumps({"id": sample_id, "output": output}, ensure_ascii=False) + "\n")
    return score([row for row, _ in outputs], predictions)


def choose(outputs):
    options = [(margin, evaluate(outputs, margin)) for margin in MARGINS]
    feasible = [
        (margin, report) for margin, report in options
        if (report["by_mark"].get("，", {}).get("precision") or 0) >= 0.65
    ]
    if feasible:
        margin, report = max(feasible, key=lambda item: (
            item[1]["by_mark"]["，"]["correct"],
            -item[1]["false_insertions_on_unchanged"], item[1]["exact_matches"],
        ))
        rank = (1, report["by_mark"]["，"]["correct"],
                -report["false_insertions_on_unchanged"], report["exact_matches"])
    else:
        margin, report = max(options, key=lambda item: (
            item[1]["by_mark"].get("，", {}).get("precision") or 0,
            item[1]["by_mark"].get("，", {}).get("correct", 0), item[1]["exact_matches"],
        ))
        rank = (0, report["by_mark"].get("，", {}).get("precision") or 0,
                report["by_mark"].get("，", {}).get("correct", 0), report["exact_matches"])
    return rank, margin, report


def train(name, training, validation, model_dir, args, pad, tests, comma_weight=1.0):
    torch.manual_seed(args.seed)
    encoder = BertModel(BertConfig.from_pretrained(model_dir, local_files_only=True), add_pooling_layer=False)
    model = PunctuationBert(encoder).cuda()
    model.load_state_dict(torch.load(args.checkpoint, weights_only=True)["weights"])
    optimizer = torch.optim.AdamW([
        {"params": model.encoder.parameters(), "lr": 2e-5},
        {"params": model.classifier.parameters(), "lr": 5e-4},
    ])
    class_weights = torch.tensor([1.0, comma_weight, 1.0, 1.0], device="cuda")
    rng = random.Random(args.seed)
    batches = list(range(len(training)))
    best = None
    history = []
    checkpoint = args.output / f"{name}.pt"
    for epoch in range(1, args.epochs + 1):
        rng.shuffle(batches)
        model.train()
        total = torch.zeros((), device="cuda")
        for start in range(0, len(training), args.batch):
            selected = [training[i] for i in batches[start:start + args.batch]]
            ids, labels = make_batch([(ids, labels) for _, ids, _, labels in selected], pad)
            optimizer.zero_grad(set_to_none=True)
            loss = F.cross_entropy(model(ids, ids.ne(pad)).transpose(1, 2), labels, weight=class_weights)
            loss.backward()
            torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
            optimizer.step()
            total += loss.detach()
        loss_mean = total.item() / ((len(training) + args.batch - 1) // args.batch)
        if not torch.isfinite(total).item():
            raise ValueError(f"{name}: non-finite loss")
        rank, threshold, report = choose(predict(model, validation, pad))
        history.append({"epoch": epoch, "margin": threshold, "loss": loss_mean, "validation": report})
        print(f"{name} epoch {epoch}: loss={loss_mean:.4f}, comma={report['by_mark'].get('，')}, "
              f"KEEP changes={report['false_insertions_on_unchanged']}/{report['unchanged_samples']}", flush=True)
        if best is None or rank > best:
            best = rank
            torch.save({"weights": model.state_dict(), "epoch": epoch, "margin": threshold}, checkpoint)

    selected = torch.load(checkpoint, weights_only=True)
    model.load_state_dict(selected["weights"])
    development = predict(model, validation, pad)
    operating_points = [{"margin": margin, "validation": evaluate(development, margin)} for margin in MARGINS]
    metrics = {
        dataset: evaluate(predict(model, rows, pad), selected["margin"], args.output / f"{name}-{dataset}.jsonl")
        for dataset, rows in tests.items()
    }
    return {"epoch": selected["epoch"], "margin": selected["margin"], "comma_weight": comma_weight,
            "history": history, "operating_points": operating_points, "tests": metrics}


def main():
    parser = argparse.ArgumentParser(description="Compare AISHELL-4 and WSC punctuation supervision")
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--checkpoint", default=ROOT / "prepared/roberta-init-v2/pretrained.pt", type=Path)
    parser.add_argument("--seed", default=2026, type=int)
    parser.add_argument("--epochs", default=3, type=int)
    parser.add_argument("--batch", default=32, type=int)
    parser.add_argument("--comma-weights", type=float, nargs="+",
                        help="Compare comma loss weights on the same AISHELL-4 and WSC mixture")
    parser.add_argument("--scenario-pairs", type=Path,
                        help="Compare the corpus mixture with equal-sized SayIn scenario replacement")
    args = parser.parse_args()
    if args.epochs < 1 or args.batch < 1:
        parser.error("Epoch and batch counts must be positive")
    if args.comma_weights and any(not 0 < weight < float("inf") for weight in args.comma_weights):
        parser.error("Comma weights must be positive and finite")
    if args.comma_weights and args.scenario_pairs:
        parser.error("Choose either comma weights or scenario pairs")
    if not torch.cuda.is_available():
        raise RuntimeError("CUDA is required")
    torch.set_float32_matmul_precision("high")
    print("CUDA", torch.cuda.get_device_name(), "torch", torch.__version__, flush=True)
    model_dir = ROOT / "prepared/uer-roberta-2-128"
    tokenizer = BertTokenizerFast.from_pretrained(model_dir, local_files_only=True)
    old, _, tests, _ = load_data()
    tests["dictation24"] = examples(TEST_GROUPS)
    reserved = {key(row["text"]) for rows in tests.values() for row in rows}
    target = []
    for row in examples(TRAIN_GROUPS):
        if key(row["text"]) not in reserved:
            target.append(make_row(row["id"], row["text"], row["expected"], "sayin"))
    reserved.update(key(row["text"]) for row in target)
    scenario = {}
    family_splits = {}
    if args.scenario_pairs:
        scenario = {name: [] for name in ("train", "dev", "challenge")}
        for row in read_rows(args.scenario_pairs).values():
            split, family = row["split"], row["family"]
            normalized = key(row["text"])
            if family_splits.setdefault(family, split) != split or normalized in reserved:
                raise ValueError(f"Overlapping scenario sample or family: {row['id']}")
            example = make_row(row["id"], row["text"], row["expected"], family)
            if example is None:
                raise ValueError(f"Invalid scenario sample: {row['id']}")
            reserved.add(normalized)
            scenario[split].append(example)
        if not all(scenario.values()):
            raise ValueError("Scenario training, development, and challenge partitions are required")
        tests["scenario-challenge"] = scenario["challenge"]
    rng = random.Random(args.seed)
    rng.shuffle(old)
    old = [
        make_row(f"old-{i}", text, reconstruct(text, marks), "legacy")
        for i, (text, marks) in enumerate(old[:10000]) if key(text) not in reserved
    ]
    old = [row for row in old if row is not None]
    reserved.update(key(row["text"]) for row in old)
    audits = {name: Counter() for name in ("aishell", "wsc", "old", "target")}
    rejected = []
    aishell, dev = collect_corpus(aishell_pairs(), reserved, args.seed, audits["aishell"])
    reserved.update(key(row["text"]) for row in aishell + dev)
    wsc, _ = collect_corpus(wsc_pairs(args.seed), reserved, args.seed, audits["wsc"])
    for row in dev:
        if digest(row["group"]) % 5 != 0:
            raise ValueError("A development meeting overlaps with training")
    validation = prepare(tokenizer, dev[:800], Counter(), [], training=False)
    if not target or not validation:
        raise ValueError("Missing target or development data")
    for name, rows in tests.items():
        for row in rows:
            row["marks"] = insertions(row["text"], row["expected"])
        tests[name] = prepare(tokenizer, rows, Counter(), [], training=False)
    target = prepare(tokenizer, target, audits["target"], rejected)
    if audits["target"] or not target:
        raise ValueError(f"Target labels failed the alignment audit: {audits['target']}")
    old = prepare(tokenizer, old, audits["old"], rejected)
    aishell = prepare(tokenizer, aishell[:5500], audits["aishell"], rejected)
    wsc = prepare(tokenizer, wsc[:3400], audits["wsc"], rejected)
    if len(old) < 8000 or len(aishell) < 4000 or len(wsc) < 2000:
        raise ValueError(f"Insufficient aligned rows: old={len(old)}, AISHELL={len(aishell)}, WSC={len(wsc)}")
    runs = {
        "old": old[:8000] + target,
        "aishell": old[:4000] + aishell[:4000] + target,
        "aishell-wsc": old[:2000] + aishell[:4000] + wsc[:2000] + target,
    }
    weights = dict.fromkeys(runs, 1.0)
    if args.comma_weights:
        mixture = runs["aishell-wsc"]
        weights = {f"comma-{weight}": weight for weight in args.comma_weights}
        runs = dict.fromkeys(weights, mixture)
    if scenario:
        audits["scenario"] = Counter()
        rows = prepare(tokenizer, scenario["train"], audits["scenario"], rejected)
        if audits["scenario"] or len(rows) > 2000:
            raise ValueError(f"Invalid scenario training batch: {audits['scenario']}")
        tests["meeting-dev"] = validation
        validation = prepare(tokenizer, scenario["dev"], Counter(), [], training=False)
        runs = {
            "control": runs["aishell-wsc"],
            "scenario": old[:2000 - len(rows)] + aishell[:4000] + wsc[:2000] + target + rows,
        }
        weights = dict.fromkeys(runs, 1.0)
    args.output.mkdir(parents=True, exist_ok=False)
    manifest = {
        name: [{"id": row["id"], "group": row.get("group"),
                "sha256": hashlib.sha256(row["text"].encode()).hexdigest()}
               for row, _, _, _ in rows]
        for name, rows in {**runs, "development": validation}.items()
    }
    write_json(args.output / "manifest.json", manifest)
    write_json(args.output / "alignment-rejected.json", rejected)
    print("Training sizes", {name: len(rows) for name, rows in runs.items()}, "development", len(validation),
          "audits", {name: dict(audit) for name, audit in audits.items()}, flush=True)
    report = {"seed": args.seed, "epochs": args.epochs, "batch": args.batch,
              "torch": torch.__version__, "checkpoint": str(args.checkpoint),
              "checkpoint_sha256": hashlib.sha256(args.checkpoint.read_bytes()).hexdigest(),
              "training_sizes": {name: len(rows) for name, rows in runs.items()},
              "audits": audits, "runs": {}}
    for name, rows in runs.items():
        report["runs"][name] = train(name, rows, validation, model_dir, args, tokenizer.pad_token_id, tests,
                                     weights[name])
        write_json(args.output / "report.json", report)


if __name__ == "__main__":
    main()
