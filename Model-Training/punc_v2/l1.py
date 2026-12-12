"""L1 for punc_v2: one MiniRBT-H256 gap model distilled from FireRedPunc on simulated X-ASR input.

The student sees what SayIn's punctuation stage receives: X-ASR text that already carries most mid-sentence
commas and rarely a sentence-final mark. Gold labels come from punctuated text; teacher logits come from
FireRedPunc on the same text with every target mark removed. KEEP endings (truncated clauses, noun phrases,
commands, paths) are rule labels only; the teacher is never distilled onto them.

Subcommands:
  corpus   CV validated sentences (CC0) + KdConv dialogue turns (Apache-2.0) + rule KEEP samples
           (+ opt-in targeted templates, targeted.py), near-duplicates of every gate0 and probe set removed
  probe    held-out targeted probe sets: questions without a particle, short sentences ending in a number
  teacher  cache FireRedPunc 4-class gap logits on each sample's bare text
  train    GPU training with (1-α)·CE + α·T²·KL on dynamically simulated X-ASR input
  predict  gap logits on a gate0 dataset -> gate0 prediction rows (six-bias decode), PyTorch or exported ONNX
  export   ONNX FP32 + dynamic INT8; decode bias and input limits in the model metadata
  goldens  tokenizer / mask / logits / output rows the Android implementation must reproduce exactly

Corpus row: {id, group, split, source, license, kind, text}; kind is full | trunc | phrase | command | template.
Template rows (targeted.py) are punctuated like full rows but learn from gold only: FireRed ends 17% of their
embedded questions with ？, the very decision the templates exist to teach (docs/99 §13.9).
"""

from __future__ import annotations

import argparse
import csv
import json
import math
import random
import re
import sys
import time
from collections import Counter
from dataclasses import asdict, dataclass
from pathlib import Path
from typing import Any, Iterable, Sequence

import numpy as np

from alignment import (
    COMMA,
    KEEP,
    NUM_CLASSES,
    PERIOD,
    QUESTION,
    apply_gap_labels,
    build_kl_mask,
    compute_legal_gap_mask,
    find_terminal_gap,
    map_offsets_to_gaps,
    strip_target_punctuation,
    utf16_length,
)
from decoder import DualBiasConfig, decode_gap_logits
from gate0 import FIRERED, MAX_INPUT_UTF16, TRAINING, char_ngrams, firered_gap_logits, read_jsonl, write_jsonl
from targeted import probe_rows, targeted_samples

CV_SENTENCES = TRAINING / "prepared/cv-gate0/meta/validated_sentences.tsv"  # CC0, local only
KDCONV = TRAINING / "dataset/kdconv"  # Apache-2.0
GATE0_DATA = TRAINING / "prepared/gate0/data"
STUDENT = TRAINING / "prepared/minirbt-h256"
OUT = TRAINING / "prepared/l1"

GOLD_MAP = {"，": COMMA, "。": PERIOD, "？": QUESTION}  # gold text is normalized to these three marks
IGNORE = -100
MAX_CHARS = 200
MAX_TOKENS = 256

# ---------------------------------------------------------------------------
# Gold text normalization
# ---------------------------------------------------------------------------

CJK = r"\u3400-\u9fff\uf900-\ufaff"
DROP = str.maketrans("", "", "“”‘’「」『』《》〈〉（）()【】[]\"'")
_FULLWIDTH_ALNUM = {c: c - 0xFEE0 for c in range(0xFF10, 0xFF5B) if chr(c - 0xFEE0).isalnum()}
_MARK_RUN = re.compile(r"[，。？、]{2,}")


def _collapse(run: str) -> str:
    return "？" if "？" in run else "。" if "。" in run else "，" if "，" in run else "、"


def normalize_gold(text: str) -> str:
    """Map corpus text to the X-ASR mark inventory: ，。？ as targets, 、 kept, everything else dropped."""
    t = text.translate(_FULLWIDTH_ALNUM).translate(DROP)
    t = re.sub(r"…+|\.{3,}", lambda m: "…", t)
    t = re.sub(r"…$", "。", t.strip())
    t = t.replace("…", "，")
    t = re.sub(r"(?<=\d)[：:](?=\d)", ":", t)  # clock times stay 8:30
    t = t.replace("！", "。").replace("；", "，").replace("：", "，")
    t = re.sub(rf"(?<=[{CJK}])[,;:](?=\s*\S)", "，", t)
    t = re.sub(rf"(?<=[{CJK}])\s*[?]", "？", t)
    t = re.sub(rf"(?<=[{CJK}])\s*!", "。", t)
    t = re.sub(rf"(?<=[{CJK}])[.．](?=[{CJK}])", "·", t)  # transliterated names: 吉莉安.弗琳
    t = re.sub(rf"(?<=[{CJK}])\.\s*$", "。", t)
    t = re.sub(rf"(?<=[{CJK}，。？、])\s+|\s+(?=[{CJK}，。？、])", "", t)
    t = re.sub(r"\s+", " ", t).strip()
    t = _MARK_RUN.sub(lambda m: _collapse(m.group()), t)
    return t.lstrip("，。？、 ")


def gold_pair(text: str, kind: str) -> tuple[str, list[int]]:
    """(bare text, gold gap labels). Phrase/command samples keep their text and are KEEP everywhere."""
    if kind in ("phrase", "command"):
        return text, [KEEP] * len(text)
    return strip_target_punctuation(text, punct_map=GOLD_MAP)


# ---------------------------------------------------------------------------
# Corpus
# ---------------------------------------------------------------------------

def usable(text: str, *, need_end: bool) -> bool:
    if not (2 <= len(text) <= MAX_CHARS) or utf16_length(text) > MAX_INPUT_UTF16:
        return False
    if need_end and text[-1] not in "。？":
        return False
    return any("\u3400" <= ch <= "\u9fff" for ch in text)


def cv_rows() -> tuple[list[dict[str, Any]], list[dict[str, Any]]]:
    """Validated CV prompt sentences: (punctuated sentences, unpunctuated titles/fragments)."""
    full, phrases = [], []
    with CV_SENTENCES.open(encoding="utf-8", newline="") as f:
        for r in csv.DictReader(f, delimiter="\t", quoting=csv.QUOTE_NONE):
            text = normalize_gold(r["sentence"])
            row = {"group": "cv:" + r["sentence_id"][:16], "source": "cv27-sentences:" + r["source"][:40],
                   "license": "CC0-1.0", "text": text}
            if usable(text, need_end=True):
                full.append(row)
            elif usable(text, need_end=False) and not any(ch in GOLD_MAP for ch in text) and len(text) <= 24:
                phrases.append(row | {"kind": "phrase"})
    return full, phrases


def kdconv_dialogues() -> Iterable[tuple[str, list[str]]]:
    for domain in ("film", "music", "travel"):
        for split in ("train", "dev", "test"):
            for k, conv in enumerate(json.loads((KDCONV / domain / f"{split}.json").read_text(encoding="utf-8"))):
                yield f"kd:{domain}:{split}:{k}", [normalize_gold(m["message"]) for m in conv["messages"]]


def kdconv_phrases(rng: random.Random, limit: int) -> list[dict[str, Any]]:
    seen, rows = set(), []
    for domain in ("film", "music", "travel"):
        kb = json.loads((KDCONV / domain / f"kb_{domain}.json").read_text(encoding="utf-8"))
        for entity, triples in kb.items():
            for _, attr, value in triples:
                if attr == "Information":
                    continue
                text = normalize_gold(str(value))
                if (4 <= len(text) <= 20 and text not in seen and not any(ch in GOLD_MAP or ch == "、" for ch in text)
                        and usable(text, need_end=False)):
                    seen.add(text)
                    rows.append({"group": f"kdkb:{domain}:{entity}", "source": f"kdconv-kb:{domain}",
                                 "license": "Apache-2.0", "text": text, "kind": "phrase"})
    return rng.sample(rows, min(limit, len(rows)))  # KB values are mostly dates/places; keep them a minority


def chunk(items: Sequence[Any], rng: random.Random, lo: int, hi: int) -> Iterable[list[Any]]:
    i = 0
    while i < len(items):
        n = rng.randint(lo, hi)
        yield list(items[i:i + n])
        i += n


def full_samples(rng: random.Random, passes: int) -> list[dict[str, Any]]:
    cv_full, _ = cv_rows()
    rows = []
    for _ in range(passes):
        pool = list(cv_full)
        rng.shuffle(pool)
        for part in chunk(pool, rng, 1, 3):
            text = "".join(r["text"] for r in part)
            if usable(text, need_end=True):
                rows.append({"group": part[0]["group"], "source": "cv27-sentences", "license": "CC0-1.0",
                             "kind": "full", "text": text})
        for group, turns in kdconv_dialogues():
            run: list[str] = []
            for turn in [*turns, ""]:
                if usable(turn, need_end=True):
                    run.append(turn)
                    continue
                for part in chunk(run, rng, 1, 3):
                    text = "".join(part)
                    if usable(text, need_end=True):
                        rows.append({"group": group, "source": "kdconv", "license": "Apache-2.0",
                                     "kind": "full", "text": text})
                run = []
    return rows


def short_samples(rng: random.Random, n: int, max_chars: int = 14) -> list[dict[str, Any]]:
    """Single short sentences: without them every short unpunctuated input in the corpus is a phrase or a
    truncation, and the student learns "short means KEEP" (synth131 short dictations lost their period)."""
    cv_full, _ = cv_rows()
    sources = [(r["group"], "cv27-sentences", "CC0-1.0", r["text"]) for r in cv_full]
    sources += [(group, "kdconv", "Apache-2.0", turn) for group, turns in kdconv_dialogues() for turn in turns]
    seen, rows = set(), []
    for group, source, license_, text in sources:
        for sentence in re.findall(r"[^。？]+[。？]", text):
            sentence = sentence.lstrip("，")
            if (len(sentence) - sentence.count("，") - 1 <= max_chars and sentence not in seen
                    and usable(sentence, need_end=True)):
                seen.add(sentence)
                rows.append({"group": group, "source": source, "license": license_, "kind": "full",
                             "text": sentence})
    return rng.sample(rows, min(n, len(rows)))


def truncate(text: str, rng: random.Random) -> str | None:
    """Cut a punctuated sample inside a clause, at least 2 characters away from any gold mark."""
    bare, gold = gold_pair(text, "full")
    marks = [g for g, lab in enumerate(gold) if lab != KEEP]
    cuts = [g for g in range(3, len(bare) - 1)
            if not bare[g].isspace() and not bare[g + 1].isspace() and bare[g] not in "、"
            and all(abs(g - m) >= 2 for m in marks)]
    if not cuts:
        return None
    g = rng.choice(cuts)
    # Keep the punctuated prefix up to bare[g]: walk the gold text to the (g+1)-th bare character.
    seen = 0
    for j, ch in enumerate(text):
        if ch in GOLD_MAP:
            continue
        seen += 1
        if seen == g + 1:
            return text[:j + 1]
    return None


COMMAND_PARTS = {
    "tool": ["git status", "git diff --stat", "git log --oneline -5", "git push origin main", "adb devices",
             "adb logcat -s SayIn:V", "adb shell pm list packages", "./gradlew :app:assembleDebug",
             "npm run build", "pnpm install", "cargo test --workspace", "python -m pytest -q", "pip install torch",
             "docker compose up -d", "kubectl get pods", "ls -la", "cd ..", "code .", "ffmpeg -i input.wav"],
    "path": ["src/main/kotlin", "android/app/build.gradle.kts", "C:\\Users\\Public\\Downloads", "/usr/local/bin",
             "docs/README.md", "scripts/gradle.ps1", "D:\\Projects\\SayIn", "~/.config/nvim/init.lua",
             "app/src/test", "build/outputs/apk/debug"],
    "file": ["notepad3.exe", "config.json", "model.int8.onnx", "AGENTS.md", "index.html", "main.rs", "vocab.txt",
             "app-debug.apk", "settings.gradle.kts", "requirements.txt"],
    "term": ["Redmi K40", "Android 15", "Windows 11", "Python 3.12", "Kotlin 2.5", "JDK 25", "RTX 4070", "INT8",
             "ONNX Runtime", "X-ASR", "MiniRBT", "TLS 1.3", "WebSocket", "API 31", "GPU", "CPU", "APK", "CER",
             "Claude Code", "VS Code", "GitHub", "Gradle"],
    "noun": ["测试结果", "定稿延迟", "接收日志", "配置文件", "下载链接", "安装包体积", "连接状态", "版本号",
             "模型量化", "推理速度", "构建脚本", "设置页面", "快捷菜单", "同步记录", "错误提示", "首页布局"],
}


def command_samples(rng: random.Random, n: int) -> list[dict[str, Any]]:
    p = COMMAND_PARTS
    makers = [
        lambda: rng.choice(p["tool"]),
        lambda: rng.choice(p["path"]),
        lambda: rng.choice(p["file"]),
        lambda: f"{rng.choice(p['term'])} {rng.choice(p['noun'])}",
        lambda: f"{rng.choice(p['term'])} 的{rng.choice(p['noun'])}",
        lambda: f"{rng.choice(p['noun'])} {rng.choice(p['file'])}",
        lambda: f"打开 {rng.choice(p['path'])}",
        lambda: f"运行 {rng.choice(p['tool'])}",
        lambda: f"v{rng.randint(0, 9)}.{rng.randint(0, 20)}.{rng.randint(0, 30)}",
    ]
    rows = []
    for k in range(n):
        text = rng.choice(makers)()
        rows.append({"group": f"cmd:{k}", "source": "template", "license": "generated", "kind": "command",
                     "text": text})
    return rows


class DedupIndex:
    """Char-trigram Jaccard against every gate0 input and reference (same measure as ``gate0 freeze``)."""

    def __init__(self, texts: Iterable[str], ngram: int = 3, threshold: float = 0.5) -> None:
        self.ngram, self.threshold = ngram, threshold
        self.sizes: list[int] = []
        self.index: dict[str, list[int]] = {}
        for text in texts:
            grams = char_ngrams(text, ngram)
            for g in grams:
                self.index.setdefault(g, []).append(len(self.sizes))
            self.sizes.append(len(grams))

    def hits(self, text: str) -> bool:
        grams = char_ngrams(text, self.ngram)
        shared = Counter(k for g in grams for k in self.index.get(g, ()))
        return any(c / (len(grams) + self.sizes[k] - c) >= self.threshold for k, c in shared.items())


PROBES = ("question", "number")
PROBE_ROWS = 300


def gate0_texts() -> list[str]:
    """Every evaluation text the corpus must stay away from: gate0 sets and the targeted probe sets."""
    rows = [r for path in sorted(GATE0_DATA.glob("*.jsonl")) for r in read_jsonl(path)]
    rows += [r for what in PROBES for r in probe_rows(what, PROBE_ROWS)]
    return [t for r in rows for t in (r["input"], *[x for x in r["references"] if x])]


def cmd_corpus(args: argparse.Namespace) -> int:
    rng = random.Random(args.seed)
    full = full_samples(rng, args.passes)
    trunc = [r | {"kind": "trunc", "text": t} for r in rng.sample(full, int(len(full) * args.trunc_ratio))
             if (t := truncate(r["text"], rng))]
    _, cv_phrases = cv_rows()
    phrases = cv_phrases + kdconv_phrases(rng, args.kb_phrases)
    commands = command_samples(rng, args.commands)
    rows = full + trunc + phrases + commands + short_samples(random.Random(args.seed + 2), args.short)
    rows += targeted_samples(random.Random(args.seed + 3), "question", args.questions)
    rows += targeted_samples(random.Random(args.seed + 4), "number", args.numbers)

    dedup = DedupIndex(gate0_texts())
    kept, dropped = [], Counter()
    seen: set[str] = set()
    for r in rows:
        if (r["kind"], r["text"]) in seen:
            dropped["exact_dup:" + r["kind"]] += 1
            continue
        seen.add((r["kind"], r["text"]))
        if r["kind"] != "command" and dedup.hits(r["text"]):
            dropped["gate0_near_dup:" + r["kind"]] += 1
            continue
        kept.append(r)

    groups = sorted({r["group"] for r in kept})
    val_groups = set(random.Random(args.seed + 1).sample(groups, max(1, int(len(groups) * args.val_ratio))))
    rng.shuffle(kept)
    for k, r in enumerate(kept):
        r["id"] = f"l1-{k:07d}"
        r["split"] = "val" if r["group"] in val_groups else "train"
    args.out.parent.mkdir(parents=True, exist_ok=True)
    write_jsonl(args.out, ({k: r[k] for k in ("id", "group", "split", "source", "license", "kind", "text")}
                           for r in kept))
    stats = {
        "rows": len(kept), "kinds": Counter(r["kind"] for r in kept), "splits": Counter(r["split"] for r in kept),
        "licenses": Counter(r["license"] for r in kept), "dropped": dropped,
        "targeted": Counter(r["source"] for r in kept if r["kind"] == "template"),
        "end_marks": Counter(r["text"][-1] if r["text"][-1] in GOLD_MAP else "KEEP" for r in kept),
        "mean_chars": round(sum(len(r["text"]) for r in kept) / len(kept), 1),
    }
    args.out.with_suffix(".stats.json").write_text(json.dumps(stats, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(stats, ensure_ascii=False))
    return 0


def cmd_probe(args: argparse.Namespace) -> int:
    args.out_dir.mkdir(parents=True, exist_ok=True)
    for what in PROBES:
        rows = probe_rows(what, PROBE_ROWS)
        write_jsonl(args.out_dir / f"{what}.jsonl", rows)
        print(what, len(rows), dict(Counter(r["group"] for r in rows)))
    return 0


# ---------------------------------------------------------------------------
# Teacher cache
# ---------------------------------------------------------------------------

def _teacher_chunk(texts: list[str]) -> list[np.ndarray]:
    return [np.asarray(g, dtype=np.float16).reshape(-1, NUM_CLASSES) for g in firered_gap_logits(texts, batch_size=64)]


def cmd_teacher(args: argparse.Namespace) -> int:
    """FireRed logits on the bare text of full/trunc rows; other kinds get no teacher (KL fully masked)."""
    from multiprocessing import Pool

    rows = read_jsonl(args.corpus)
    need = [i for i, r in enumerate(rows) if r["kind"] in ("full", "trunc")]
    bares = [gold_pair(rows[i]["text"], rows[i]["kind"])[0] for i in need]
    chunks = [bares[k:k + args.chunk] for k in range(0, len(bares), args.chunk)]
    offsets = np.full(len(rows) + 1, -1, dtype=np.int64)
    parts: list[np.ndarray] = []
    total, start = 0, time.time()
    with Pool(args.jobs) as pool:
        done = 0
        for logits in pool.imap(_teacher_chunk, chunks):
            for g in logits:
                parts.append(g)
            done += len(logits)
            print(f"teacher {done}/{len(bares)} {time.time() - start:.0f}s", flush=True)
    flat_offsets = []
    for g in parts:
        flat_offsets.append(total)
        total += g.shape[0]
    for i, off in zip(need, flat_offsets):
        offsets[i] = off
    lengths = np.full(len(rows), 0, dtype=np.int64)
    for i, g in zip(need, parts):
        lengths[i] = g.shape[0]
    np.savez(args.out, logits=np.concatenate(parts), offsets=offsets[:-1], lengths=lengths,
             ids=np.asarray([r["id"] for r in rows]))
    print(f"{args.out}: {len(need)} rows, {total} gaps")
    return 0


# ---------------------------------------------------------------------------
# X-ASR input simulation and example construction
# ---------------------------------------------------------------------------

@dataclass(frozen=True)
class SimParams:
    """Measured X-ASR behavior on gate0 dev sets (§12.4–12.5): comma P≈0.81–0.93 / R≈0.65–0.84,
    mid-sentence 。/？ mostly present on real speech, sentence end almost never closed."""

    keep_comma: float = 0.80
    keep_period: float = 0.70
    period_as_comma: float = 0.15
    keep_question: float = 0.80
    keep_end: float = 0.10
    false_comma: float = 0.30  # comma P≈0.83 on simulated input; scales the teacher's comma probability at gold-KEEP gaps


def _softmax(x: np.ndarray) -> np.ndarray:
    z = np.exp(x - x.max(axis=-1, keepdims=True))
    return z / z.sum(axis=-1, keepdims=True)


def simulate_xasr(bare: str, gold: Sequence[int], teacher: np.ndarray | None, rng: random.Random,
                  p: SimParams) -> tuple[str, list[int]]:
    """Insert the marks X-ASR would already have produced. Returns (text, src) with src[j] the bare index of
    text[j], or -1 for an inserted mark. Removing the inserted marks gives back ``bare`` exactly."""
    legal = compute_legal_gap_mask(bare)
    terminal = find_terminal_gap(bare)
    comma_p = _softmax(teacher.astype(np.float32))[:, COMMA] if teacher is not None else None
    out: list[str] = []
    src: list[int] = []
    for g, ch in enumerate(bare):
        out.append(ch)
        src.append(g)
        if not legal[g]:
            continue
        lab, mark = gold[g], None
        r = rng.random()
        if g == terminal:
            if lab != KEEP and r < p.keep_end:
                mark = "，。？"[lab - 1]
        elif lab == COMMA:
            mark = "，" if r < p.keep_comma else None
        elif lab == PERIOD:
            mark = "。" if r < p.keep_period else "，" if r < p.keep_period + p.period_as_comma else None
        elif lab == QUESTION:
            mark = "？" if r < p.keep_question else None
        elif comma_p is not None and teacher is not None and teacher[g, COMMA] > -1e3:
            mark = "，" if r < p.false_comma * float(comma_p[g]) else None
        if mark:
            out.append(mark)
            src.append(-1)
    return "".join(out), src


@dataclass
class Example:
    text: str
    gap_labels: list[int]  # per text char, IGNORE where illegal
    gap_kl: list[bool]  # per text char
    gap_teacher: np.ndarray  # (len(text), 4) float32, rows without teacher are zeros


def make_example(bare: str, gold: Sequence[int], teacher: np.ndarray | None, kind: str, rng: random.Random | None,
                 p: SimParams) -> Example:
    if kind in ("phrase", "command") or rng is None:
        text, src = bare, list(range(len(bare)))
    else:
        text, src = simulate_xasr(bare, gold, teacher, rng, p)
    legal = compute_legal_gap_mask(text)
    terminal = find_terminal_gap(text)
    kl = build_kl_mask(legal, terminal, is_truncated_end=kind == "trunc", is_keep_only=kind in ("phrase", "command"))
    labels, rows = [IGNORE] * len(text), np.zeros((len(text), NUM_CLASSES), dtype=np.float32)
    for j, s in enumerate(src):
        if s < 0 or not legal[j]:
            kl[j] = False
            continue
        labels[j] = int(gold[s])
        if teacher is not None and teacher[s, COMMA] > -1e3:
            rows[j] = teacher[s]
        else:
            kl[j] = False
    return Example(text, labels, kl, rows)


class Encoder:
    """FireRed/MiniRBT WordPiece (identical vocab); [CLS] text [SEP], predictions read at token ends."""

    def __init__(self, tokenizer_json: Path = FIRERED / "tokenizer.json") -> None:
        from tokenizers import Tokenizer

        self.tok = Tokenizer.from_file(str(tokenizer_json))
        self.cls, self.sep, self.pad = (self.tok.token_to_id(t) for t in ("[CLS]", "[SEP]", "[PAD]"))

    def encode(self, text: str) -> tuple[list[int], list[int]]:
        """(ids with specials, token->gap with -1 for specials/non-final pieces)."""
        enc = self.tok.encode(text, add_special_tokens=False)
        gaps = map_offsets_to_gaps(enc.offsets, len(text))
        return [self.cls, *enc.ids, self.sep], [-1, *gaps, -1]


def tokenize_example(ex: Example, encoder: Encoder) -> dict[str, Any] | None:
    ids, gaps = encoder.encode(ex.text)
    if len(ids) > MAX_TOKENS:
        return None
    labels = [ex.gap_labels[g] if g >= 0 else IGNORE for g in gaps]
    kl = [bool(g >= 0 and ex.gap_kl[g]) for g in gaps]
    teacher = np.stack([ex.gap_teacher[g] if g >= 0 else np.zeros(NUM_CLASSES, np.float32) for g in gaps])
    return {"ids": ids, "labels": labels, "kl": kl, "teacher": teacher}


# ---------------------------------------------------------------------------
# Model, training
# ---------------------------------------------------------------------------

def build_model(path: Path = STUDENT):
    import torch
    from transformers import BertModel

    class GapModel(torch.nn.Module):
        def __init__(self) -> None:
            super().__init__()
            self.encoder = BertModel.from_pretrained(str(path), add_pooling_layer=False)
            self.head = torch.nn.Linear(self.encoder.config.hidden_size, NUM_CLASSES)

        def forward(self, input_ids, attention_mask):
            return self.head(self.encoder(input_ids=input_ids, attention_mask=attention_mask).last_hidden_state)

    return GapModel()


class CorpusData:
    def __init__(self, corpus: Path, teacher: Path, split: str, fraction: float, seed: int) -> None:
        rows = read_jsonl(corpus)
        cache = np.load(teacher)
        if list(cache["ids"]) != [r["id"] for r in rows]:
            raise ValueError("teacher cache does not match corpus")
        logits, offsets, lengths = cache["logits"], cache["offsets"], cache["lengths"]
        keep = [i for i, r in enumerate(rows) if r["split"] == split]
        if fraction < 1.0:
            keep = sorted(random.Random(seed).sample(keep, int(len(keep) * fraction)))
        self.items = []
        for i in keep:
            r = rows[i]
            bare, gold = gold_pair(r["text"], r["kind"])
            t = logits[offsets[i]:offsets[i] + lengths[i]] if offsets[i] >= 0 else None
            if t is not None and t.shape[0] != len(bare):
                raise ValueError(f"{r['id']}: teacher length {t.shape[0]} != bare length {len(bare)}")
            self.items.append((bare, gold, t, r["kind"]))


class TorchDataset:
    def __init__(self, data: CorpusData, sim: SimParams, seed: int, simulate: bool) -> None:
        self.items, self.sim, self.seed, self.simulate = data.items, sim, seed, simulate
        self.epoch = 0
        self.encoder: Encoder | None = None

    def __len__(self) -> int:
        return len(self.items)

    def __getitem__(self, i: int) -> dict[str, Any] | None:
        if self.encoder is None:
            self.encoder = Encoder()
        bare, gold, teacher, kind = self.items[i]
        rng = random.Random((self.seed * 1_000_003 + self.epoch) * 10_000_019 + i)
        if not self.simulate:
            rng = random.Random(self.seed * 7919 + i)  # fixed simulation for validation
        return tokenize_example(make_example(bare, gold, teacher, kind, rng, self.sim), self.encoder)


def collate(batch: list[dict[str, Any] | None], pad: int = 0):
    import torch

    batch = [b for b in batch if b is not None]
    n = max(len(b["ids"]) for b in batch)
    ids = torch.full((len(batch), n), pad, dtype=torch.long)
    mask = torch.zeros((len(batch), n), dtype=torch.long)
    labels = torch.full((len(batch), n), IGNORE, dtype=torch.long)
    kl = torch.zeros((len(batch), n), dtype=torch.bool)
    teacher = torch.zeros((len(batch), n, NUM_CLASSES), dtype=torch.float32)
    for k, b in enumerate(batch):
        m = len(b["ids"])
        ids[k, :m] = torch.tensor(b["ids"])
        mask[k, :m] = 1
        labels[k, :m] = torch.tensor(b["labels"])
        kl[k, :m] = torch.tensor(b["kl"])
        teacher[k, :m] = torch.from_numpy(b["teacher"])
    return ids, mask, labels, kl, teacher


def distill_loss(logits, labels, kl, teacher, alpha: float, temperature: float):
    import torch.nn.functional as F

    ce = F.cross_entropy(logits.reshape(-1, NUM_CLASSES).float(), labels.reshape(-1), ignore_index=IGNORE)
    if kl.any():
        s = F.log_softmax(logits[kl].float() / temperature, dim=-1)
        t = F.log_softmax(teacher[kl] / temperature, dim=-1)
        kd = F.kl_div(s, t, log_target=True, reduction="batchmean") * temperature ** 2
    else:
        kd = logits.sum() * 0.0
    return (1 - alpha) * ce + alpha * kd, ce, kd


def cmd_train(args: argparse.Namespace) -> int:
    import torch
    from torch.utils.data import DataLoader

    torch.manual_seed(args.seed)
    random.seed(args.seed)
    device = torch.device("cuda")
    sim = SimParams()
    train = TorchDataset(CorpusData(args.corpus, args.teacher, "train", args.fraction, args.seed), sim, args.seed, True)
    val = TorchDataset(CorpusData(args.corpus, args.teacher, "val", 1.0, args.seed), sim, args.seed, False)
    loader = DataLoader(train, batch_size=args.batch, shuffle=True, num_workers=args.workers, collate_fn=collate,
                        persistent_workers=False, drop_last=True)
    val_loader = DataLoader(val, batch_size=128, num_workers=args.workers, collate_fn=collate)
    model = build_model().to(device)
    opt = torch.optim.AdamW(model.parameters(), lr=args.lr, weight_decay=0.01)
    steps = args.epochs * len(loader)
    warm = max(1, int(steps * 0.06))
    sched = torch.optim.lr_scheduler.LambdaLR(opt, lambda s: min((s + 1) / warm, max(0.0, (steps - s) / (steps - warm))))
    args.out.mkdir(parents=True, exist_ok=True)
    log = (args.out / "train.log").open("a", encoding="utf-8")

    def emit(payload: dict[str, Any]) -> None:
        line = json.dumps(payload, ensure_ascii=False)
        print(line, flush=True)
        log.write(line + "\n")
        log.flush()

    emit({"event": "start", "args": {k: str(v) for k, v in vars(args).items() if k != "func"}, "sim": asdict(sim),
          "train": len(train), "val": len(val), "steps": steps})
    step, start = 0, time.time()
    for epoch in range(args.epochs):
        train.epoch = epoch  # workers are re-created each epoch (persistent_workers=False), so they see it
        model.train()
        for ids, mask, labels, kl, teacher in loader:
            ids, mask, labels, kl, teacher = (x.to(device, non_blocking=True) for x in (ids, mask, labels, kl, teacher))
            with torch.autocast("cuda", dtype=torch.bfloat16):
                logits = model(ids, mask)
            loss, ce, kd = distill_loss(logits, labels, kl, teacher, args.alpha, args.temperature)
            opt.zero_grad(set_to_none=True)
            loss.backward()
            torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
            opt.step()
            sched.step()
            step += 1
            if step % 200 == 0:
                emit({"step": step, "epoch": epoch, "loss": round(loss.item(), 4), "ce": round(ce.item(), 4),
                      "kl": round(kd.item(), 4), "lr": sched.get_last_lr()[0], "sec": round(time.time() - start)})
        emit({"event": "val", "epoch": epoch, **validate(model, val_loader, device, args)})
        torch.save(model.state_dict(), args.out / "model.pt")
    (args.out / "config.json").write_text(json.dumps({"student": str(STUDENT), "num_classes": NUM_CLASSES,
                                                      "max_tokens": MAX_TOKENS}, indent=2), encoding="utf-8")
    log.close()
    return 0


def validate(model, loader, device, args) -> dict[str, Any]:
    import torch

    model.eval()
    conf = np.zeros((NUM_CLASSES, NUM_CLASSES), dtype=np.int64)
    losses = []
    with torch.no_grad():
        for ids, mask, labels, kl, teacher in loader:
            ids, mask, labels, kl, teacher = (x.to(device) for x in (ids, mask, labels, kl, teacher))
            with torch.autocast("cuda", dtype=torch.bfloat16):
                logits = model(ids, mask)
            losses.append(distill_loss(logits, labels, kl, teacher, args.alpha, args.temperature)[1].item())
            sel = labels != IGNORE
            np.add.at(conf, (labels[sel].cpu().numpy(), logits[sel].argmax(-1).cpu().numpy()), 1)
    model.train()
    f1 = {}
    for c, name in ((COMMA, "comma"), (PERIOD, "period"), (QUESTION, "question")):
        tp, fp, fn = conf[c, c], conf[:, c].sum() - conf[c, c], conf[c, :].sum() - conf[c, c]
        f1[name] = round(float(2 * tp / max(1, 2 * tp + fp + fn)), 4)
    return {"ce": round(float(np.mean(losses)), 4), "f1": f1, "confusion": conf.tolist()}


# ---------------------------------------------------------------------------
# Prediction on gate0 sets
# ---------------------------------------------------------------------------

def token_windows(n: int, width: int = MAX_TOKENS - 2) -> list[tuple[int, list[int]]]:
    """Split ``n`` content tokens into evenly spaced windows of ``width`` with stride at most
    ``width // 2``. Each token is read from the window where it sits most central; the last token
    (the terminal gap) is only in the last window. Returns ``(start, owned positions)`` per window."""
    if n <= width:
        return [(0, list(range(n)))]
    m = -(-(n - width) // (width // 2)) + 1
    starts = [k * (n - width) // (m - 1) for k in range(m)]
    owned: list[list[int]] = [[] for _ in starts]
    for j in range(n):
        k = min((k for k, s in enumerate(starts) if s <= j < s + width),
                key=lambda k: (abs(2 * (j - starts[k]) - (width - 1)), -k))
        owned[k].append(j)
    return [(s, o) for s, o in zip(starts, owned)]


def gap_logits(forward, encoder: Encoder, texts: Sequence[str], batch: int = 128,
               width: int = MAX_TOKENS - 2) -> list[np.ndarray | None]:
    """Per-character 4-class logits on the real input; None for blank or over-long input.
    Inputs longer than the model run as overlapping windows (``token_windows``).
    ``forward(ids, mask)`` maps int64 (B, T) arrays to (B, T, 4) logits."""
    out: list[np.ndarray | None] = [None] * len(texts)
    todo = []
    for i, t in enumerate(texts):
        if t.strip() and utf16_length(t) <= MAX_INPUT_UTF16:
            ids, gaps = encoder.encode(t)
            content, cgaps = ids[1:-1], gaps[1:-1]
            out[i] = np.tile(np.asarray([0.0, -1e4, -1e4, -1e4], np.float32), (len(t), 1))
            for s, own in token_windows(len(content), width):
                wgaps = [-1] * (min(width, len(content)) + 2)
                for j in own:
                    wgaps[j - s + 1] = cgaps[j]
                todo.append((i, [encoder.cls, *content[s:s + len(wgaps) - 2], encoder.sep], wgaps))
    for k in range(0, len(todo), batch):
        part = todo[k:k + batch]
        n = max(len(ids) for _, ids, _ in part)
        ids_a = np.full((len(part), n), encoder.pad, dtype=np.int64)
        mask = np.zeros_like(ids_a)
        for r, (_, ids, _) in enumerate(part):
            ids_a[r, :len(ids)] = ids
            mask[r, :len(ids)] = 1
        logits = forward(ids_a, mask)
        for r, (i, ids, gaps) in enumerate(part):
            for t, g in enumerate(gaps):
                if g >= 0:
                    out[i][g] = logits[r, t]
    return out


def decode_text(text: str, logits: np.ndarray | None, bias: DualBiasConfig) -> str:
    if logits is None:
        return text
    legal = compute_legal_gap_mask(text)
    return apply_gap_labels(text, decode_gap_logits(logits, legal, find_terminal_gap(text), bias), legal)


def load_model(run: Path, device: str = "cuda"):
    import torch

    model = build_model()
    model.load_state_dict(torch.load(run / "model.pt", map_location="cpu", weights_only=True))
    return model.to(device).eval()


def torch_forward(run: Path):
    import torch

    model = load_model(run)

    def forward(ids: np.ndarray, mask: np.ndarray) -> np.ndarray:
        with torch.no_grad():
            return model(torch.from_numpy(ids).cuda(), torch.from_numpy(mask).cuda()).float().cpu().numpy()

    return forward


def onnx_forward(path: Path, threads: int = 2):
    """The exported graph takes one unpadded sequence, as on the device; returns (forward, metadata)."""
    import onnxruntime as ort

    opts = ort.SessionOptions()
    opts.intra_op_num_threads = threads
    session = ort.InferenceSession(str(path), opts, providers=["CPUExecutionProvider"])

    def forward(ids: np.ndarray, mask: np.ndarray) -> np.ndarray:
        if ids.shape[0] != 1 or not mask.all():
            raise ValueError("the exported model takes one unpadded sequence")
        return session.run(None, {"input_ids": ids})[0]

    return forward, session.get_modelmeta().custom_metadata_map


def cmd_predict(args: argparse.Namespace) -> int:
    encoder = Encoder()
    if args.onnx:
        forward, meta = onnx_forward(args.onnx)
        batch, six = 1, args.bias or json.loads(meta[META_BIAS])
    else:
        forward, batch, six = torch_forward(args.run), 128, args.bias or [0.0] * 6
    bias = DualBiasConfig.from_six(*six)
    for data in args.data:
        rows = read_jsonl(data)
        texts = [r["input"] for r in rows]
        logits = gap_logits(forward, encoder, texts, batch)
        out = args.out_dir / f"{data.stem}.{args.name}.jsonl"
        write_jsonl(out, ({"id": r["id"], "input": r["input"], "output": decode_text(r["input"], g, bias)}
                          for r, g in zip(rows, logits)))
        if args.save_logits:
            write_jsonl(args.out_dir / f"{data.stem}.{args.name}-logits.jsonl",
                        ({"id": r["id"], "input": r["input"], "logits": None if g is None else g.round(4).tolist()}
                         for r, g in zip(rows, logits)))
        print(out)
    return 0


GOLDEN_EDGE_CASES = (
    "After tomorrow 是星期三", "Hello WORLD，ÉCOLE café naïve İstanbul", "ＡＢＣ１２３全角", "小数3.14和v1.2.3版本",
    "多  空格\t制表\r\n换行", "表情😀和𠀀扩展字", "控制\u0000\u200b\ufffd字符", "\u3000全角空格\u00a0不换行",
    "x" * 120 + "超长英文词", "git status --short 然后看一下", "访问 https://example.com/a?b=1 再说",
    "邮箱 a.b@example.org 发过去了", "路径C:\\Users\\a\\b.txt打开", "增长了20%还是1,234.5元", "时间8:30开始2026-12-08",
    "嗯", "a", "？", "Ω≈ç√∫˜µ≤≥÷", "龘靐齉", "ﬁ ﬂ ligature", "e\u0301 combining", "1/2 和 3/4",
    "a[MASK]b [UNK]说", "ΣΑΣ ΟΔΟΣ", "分隔\x1c符\x85换行\x0b", " 行", "ß straße ǅ", "👨‍👩‍👧家庭",
    "私用区≠号", "",
)


def cmd_goldens(args: argparse.Namespace) -> int:
    """Python ↔ Android equivalence goldens from the exported model (batch-1 ORT, as on the device)."""
    encoder = Encoder()
    forward, meta = onnx_forward(args.onnx)
    bias = DualBiasConfig.from_six(*json.loads(meta[META_BIAS]))
    rows = [(f"edge-{i}", t) for i, t in enumerate(GOLDEN_EDGE_CASES)]
    pool = []
    for data in args.data:
        pool += [(r["id"], r["input"]) for r in read_jsonl(data)]
    rows += pool
    for k in range(args.long):  # windowed inputs: consecutive inputs joined up to the UTF-16 limit
        text, i = "", k * 17
        while utf16_length(text + pool[i % len(pool)][1]) <= MAX_INPUT_UTF16 - 30 * k:
            text += pool[i % len(pool)][1]
            i += 1
        rows.append((f"long-{k}", text))
    logits = gap_logits(forward, encoder, [t for _, t in rows], batch=1)
    with args.out.open("w", encoding="utf-8", newline="\n") as f:
        for (rid, text), g in zip(rows, logits):
            ids, gaps = encoder.encode(text)
            row = {"id": rid, "input": text, "ids": ids, "gaps": gaps,
                   "legal": "".join("1" if x else "0" for x in compute_legal_gap_mask(text)),
                   "terminal": find_terminal_gap(text),
                   "logits": None if g is None else [[float(v) for v in r] for r in g.astype(np.float32)],
                   "output": decode_text(text, g, bias)}
            f.write(json.dumps(row, ensure_ascii=False, separators=(",", ":")) + "\n")
    print(args.out, len(rows), "rows", sum(len(e[0]) - 2 > MAX_TOKENS - 2 for e in map(encoder.encode, (t for _, t in rows))), "windowed")
    return 0


# ---------------------------------------------------------------------------
# ONNX export
# ---------------------------------------------------------------------------

META_BIAS = "sayin.punc.bias"


def cmd_export(args: argparse.Namespace) -> int:
    """FP32 graph plus dynamic INT8; the decode contract (bias, limits, label order, vocab) travels as metadata."""
    import hashlib

    import onnx
    import torch
    from onnxruntime.quantization import QuantType, quantize_dynamic

    model = load_model(args.run, "cpu").float()

    class Graph(torch.nn.Module):
        def __init__(self) -> None:
            super().__init__()
            self.model = model

        def forward(self, input_ids):
            return self.model(input_ids, torch.ones_like(input_ids))

    meta = {
        META_BIAS: json.dumps(args.bias),
        "sayin.punc.labels": "KEEP,COMMA,PERIOD,QUESTION",
        "sayin.punc.max_tokens": str(MAX_TOKENS),
        "sayin.punc.max_input_utf16": str(MAX_INPUT_UTF16),
        "sayin.punc.vocab_sha256": hashlib.sha256((STUDENT / "vocab.txt").read_bytes()).hexdigest(),
    }

    def stamp(path: Path) -> None:
        proto = onnx.load(str(path))
        onnx.helper.set_model_props(proto, meta)
        onnx.save(proto, str(path))

    args.out_dir.mkdir(parents=True, exist_ok=True)
    fp32, int8 = args.out_dir / "punc-l1.fp32.onnx", args.out_dir / "punc-l1.int8.onnx"
    sample = torch.tensor([Encoder().encode("你好，今天下午三点开会吗")[0]], dtype=torch.long)
    torch.onnx.export(Graph().eval(), (sample,), str(fp32), input_names=["input_ids"], output_names=["logits"],
                      dynamic_axes={"input_ids": {1: "tokens"}, "logits": {1: "tokens"}}, opset_version=17,
                      dynamo=False)
    stamp(fp32)
    quantize_dynamic(str(fp32), str(int8), weight_type=QuantType.QInt8, op_types_to_quantize=args.int8_ops,
                     per_channel=True)  # per-tensor INT8 cost 2–7 pt of end ？ recall (history, cv, core243)
    stamp(int8)
    for path in (fp32, int8):
        print(f"{path}: {path.stat().st_size} B sha256 {hashlib.sha256(path.read_bytes()).hexdigest()}")
    return 0


def dev_objective(per_set: dict[str, list[dict[str, Any]]]) -> tuple[float, dict[str, Any]]:
    """Mean over dev sets of end accuracy + mid-sentence micro-F1 over ，。？ (each set weighs the same).
    Comma-only F1 left the mid 。/？ biases unconstrained: calibration pushed b_in[。] to -3 and added false periods."""
    from gate0 import f1, headline

    heads, scores = {}, []
    for name, rows in per_set.items():
        tp, fp, fn = (float(sum(sum(r[k][1:]) for r in rows)) for k in ("tp", "fp", "fn"))
        heads[name] = headline(rows) | {"mid_micro_f1": f1(tp, fp, fn)}
        scores.append(heads[name]["end_accuracy"] + heads[name]["mid_micro_f1"])
    return float(np.mean(scores)), heads


def cmd_calibrate(args: argparse.Namespace) -> int:
    """Coordinate search of the six biases on dev-set logits, scored with the gate0 scorer itself."""
    from gate0 import score_row

    sets = {}
    for data in args.data:
        rows = read_jsonl(data)
        cache = {r["id"]: r for r in read_jsonl(args.pred_dir / f"{data.stem}.{args.name}-logits.jsonl")}
        sets[data.stem] = [(r, None if cache[r["id"]]["logits"] is None
                            else np.asarray(cache[r["id"]]["logits"], np.float32)) for r in rows]

    def evaluate(six: Sequence[float]) -> tuple[float, dict[str, Any]]:
        bias = DualBiasConfig.from_six(*six)
        return dev_objective({name: [score_row(r["input"], decode_text(r["input"], g, bias), r["references"])
                                     for r, g in items] for name, items in sets.items()})

    best = [0.0] * 6
    best_score, best_heads = evaluate(best)
    print(json.dumps({"start": best, "score": round(best_score, 4), "heads": best_heads}, ensure_ascii=False))
    grid = [x / 2 for x in range(-8, 9)]
    for _ in range(args.rounds):
        improved = False
        for k in range(6):
            for v in grid:
                trial = list(best)
                trial[k] = v
                score, heads = evaluate(trial)
                if score > best_score + 1e-6:
                    best, best_score, best_heads, improved = trial, score, heads, True
            print(json.dumps({"coord": k, "bias": best, "score": round(best_score, 4)}), flush=True)
        if not improved:
            break
    result = {"bias": best, "score": best_score, "heads": best_heads,
              "metadata": DualBiasConfig.from_six(*best).to_metadata_json()}
    (args.pred_dir / f"{args.name}.bias.json").write_text(json.dumps(result, ensure_ascii=False, indent=2),
                                                          encoding="utf-8")
    print(json.dumps(result, ensure_ascii=False))
    return 0


# ---------------------------------------------------------------------------

def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest="cmd", required=True)

    p = sub.add_parser("corpus", help="build the deduplicated training corpus")
    p.add_argument("--out", type=Path, default=OUT / "corpus.jsonl")
    p.add_argument("--passes", type=int, default=2, help="chunkings of every source sentence/turn")
    p.add_argument("--trunc-ratio", type=float, default=0.12)
    p.add_argument("--commands", type=int, default=3000)
    p.add_argument("--kb-phrases", type=int, default=6000)
    p.add_argument("--short", type=int, default=20000, help="single sentences of <=14 chars")
    p.add_argument("--questions", type=int, default=0, help="targeted questions without a particle + controls")
    p.add_argument("--numbers", type=int, default=0, help="targeted short sentences ending in a number")
    p.add_argument("--val-ratio", type=float, default=0.02)
    p.add_argument("--seed", type=int, default=2026)
    p.set_defaults(func=cmd_corpus)

    p = sub.add_parser("probe", help="write the held-out targeted probe sets (gate0 format)")
    p.add_argument("--out-dir", type=Path, default=OUT / "probe")
    p.set_defaults(func=cmd_probe)

    p = sub.add_parser("teacher", help="cache FireRedPunc logits on bare text")
    p.add_argument("--corpus", type=Path, default=OUT / "corpus.jsonl")
    p.add_argument("--out", type=Path, default=OUT / "teacher.npz")
    p.add_argument("--jobs", type=int, default=5, help="processes, 4 ORT threads each")
    p.add_argument("--chunk", type=int, default=4000)
    p.set_defaults(func=cmd_teacher)

    p = sub.add_parser("train", help="GPU distillation")
    p.add_argument("--corpus", type=Path, default=OUT / "corpus.jsonl")
    p.add_argument("--teacher", type=Path, default=OUT / "teacher.npz")
    p.add_argument("--out", type=Path, required=True)
    p.add_argument("--fraction", type=float, default=1.0)
    p.add_argument("--epochs", type=int, default=3)
    p.add_argument("--batch", type=int, default=64)
    p.add_argument("--lr", type=float, default=1e-4)
    p.add_argument("--alpha", type=float, default=0.7)
    p.add_argument("--temperature", type=float, default=2.0)
    p.add_argument("--seed", type=int, default=42)
    p.add_argument("--workers", type=int, default=4)
    p.set_defaults(func=cmd_train)

    p = sub.add_parser("predict", help="gate0 prediction rows for one or more datasets")
    src = p.add_mutually_exclusive_group(required=True)
    src.add_argument("--run", type=Path, help="training run, PyTorch on the GPU")
    src.add_argument("--onnx", type=Path, help="exported model, ORT CPU with the device's batch-1 contract")
    p.add_argument("--data", type=Path, nargs="+", required=True)
    p.add_argument("--out-dir", type=Path, required=True)
    p.add_argument("--name", required=True)
    p.add_argument("--bias", type=float, nargs=6, metavar=("IN_C", "IN_P", "IN_Q", "END_C", "END_P", "END_Q"),
                   help="default: the ONNX metadata bias, or zeros with --run")
    p.add_argument("--save-logits", action="store_true")
    p.set_defaults(func=cmd_predict)

    p = sub.add_parser("export", help="ONNX FP32 + dynamic INT8 with the decode bias in the metadata")
    p.add_argument("--run", type=Path, required=True)
    p.add_argument("--out-dir", type=Path, required=True)
    p.add_argument("--bias", type=float, nargs=6, required=True,
                   metavar=("IN_C", "IN_P", "IN_Q", "END_C", "END_P", "END_Q"))
    p.add_argument("--int8-ops", nargs="+", default=["MatMul", "Gather"])
    p.set_defaults(func=cmd_export)

    p = sub.add_parser("goldens", help="Android equivalence goldens from the exported model")
    p.add_argument("--onnx", type=Path, required=True)
    p.add_argument("--data", type=Path, nargs="+", required=True, help="project-owned sets only (no private or CV text)")
    p.add_argument("--long", type=int, default=6, help="extra inputs over the model window")
    p.add_argument("--out", type=Path, required=True)
    p.set_defaults(func=cmd_goldens)

    p = sub.add_parser("calibrate", help="six-bias coordinate search on dev-set logits from predict --save-logits")
    p.add_argument("--data", type=Path, nargs="+", required=True)
    p.add_argument("--pred-dir", type=Path, required=True)
    p.add_argument("--name", required=True)
    p.add_argument("--rounds", type=int, default=3)
    p.set_defaults(func=cmd_calibrate)
    return parser


def main(argv: Sequence[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    return args.func(args)


if __name__ == "__main__":
    sys.exit(main())
