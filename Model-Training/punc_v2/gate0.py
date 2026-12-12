"""Gate 0 for punc_v2: one CLI from the real final-text input to split metrics.

Every model is compared on the text the punctuation stage actually receives in SayIn (X-ASR output after
the Kotlin ``FinalTextPolish``). The polish and ``PunctuationGuard`` steps run through the Kotlin bridge
``PunctuationPipelineExport`` so offline numbers use production code instead of Python ports.

Subcommands:
  build           replay audio sets (synthetic, melo24, FLEURS, Common Voice) through X-ASR, polish them, import text sets
  firered-logits  cache FireRedPunc per-gap 4-class logits for a dataset
  predict         raw / rule / ct / firered outputs for a dataset
  score           sentence-end, mid-sentence and safety metrics with grouped bootstrap CIs
  freeze          dataset manifest with SHA-256 and group / near-duplicate leakage audit

Dataset row: {id, group, input, references, source[, raw]}. Prediction row: {id, input, output}.
"""

from __future__ import annotations

import argparse
import csv
import difflib
import hashlib
import json
import os
import subprocess
import sys
import tempfile
import unicodedata
from collections import Counter
from pathlib import Path
from typing import Any, Iterable, Sequence

import numpy as np

from alignment import (
    COMMA,
    ID_TO_NAME,
    KEEP,
    NUM_CLASSES,
    PERIOD,
    QUESTION,
    TARGET_PUNCTS,
    apply_gap_labels,
    compute_legal_gap_mask,
    find_protected_spans,
    find_terminal_gap,
    map_offsets_to_gaps,
    verify_non_destructive,
)
from decoder import DualBiasConfig, decode_gap_logits, map_firered_5class_logits

ROOT = Path(__file__).resolve().parents[2]
TRAINING = ROOT / "Model-Training"
X_ASR = ROOT / "android/local-asr/assets/models/x-asr-480ms"
SYNTHETIC = ROOT / "refer/sayin-asr-testdata/recording/synthetic"
MELO_AUDIO = TRAINING / "prepared/x-asr-melo-24"
MELO_REFS = TRAINING / "evaluation/x-asr-synthetic-annotations.jsonl"
DIALOGUE = TRAINING / "evaluation/sayin-dialogue-punctuation.jsonl"
# User re-read of desktop history on the phone: input = captured PunctuationRestorer input, hand-checked reference.
# Private plaintext, local only.
HISTORY = TRAINING / "prepared/history/history.jsonl"
FLEURS = TRAINING / "dataset/fleurs/data/cmn_hans_cn"  # CC BY 4.0 read speech
FLEURS_SPLITS = ("dev", "test", "train")
CV_ARCHIVE = TRAINING / "dataset/common-voice/common-voice-scripted-speech-27-0-chines-b098f12c.tar.gz"  # CC0
CV_CACHE = TRAINING / "prepared/cv-gate0"
CV_SEED = 27
FIRERED = TRAINING / "prepared/fireredpunc-q8w"
FIRERED_SHA256 = "5b7cfdd8a8b7228c56b4d2123b4b09a4af34d70cd43f613d1fcccb35bd2ece8f"
MAX_INPUT_UTF16 = 512
CLASS_NAMES = ID_TO_NAME
NO_PUNCT = [0.0, -1e4, -1e4, -1e4]


def read_jsonl(path: Path) -> list[dict[str, Any]]:
    with Path(path).open(encoding="utf-8") as source:
        return [json.loads(line) for line in source if line.strip()]


def write_jsonl(path: Path, rows: Iterable[dict[str, Any]]) -> None:
    Path(path).parent.mkdir(parents=True, exist_ok=True)
    with Path(path).open("w", encoding="utf-8", newline="\n") as sink:
        for row in rows:
            sink.write(json.dumps(row, ensure_ascii=False) + "\n")


def sha256_file(path: Path) -> str:
    return hashlib.sha256(Path(path).read_bytes()).hexdigest()


# ---------------------------------------------------------------------------
# Production bridge and replay
# ---------------------------------------------------------------------------

def run_kotlin_bridge(rows: list[dict[str, Any]]) -> list[dict[str, Any]]:
    """Run FinalTextPolish / PunctuationGuard from the Android sources over ``rows``."""
    with tempfile.TemporaryDirectory() as tmp:
        source, sink = Path(tmp) / "in.jsonl", Path(tmp) / "out.jsonl"
        write_jsonl(source, rows)
        env = {**os.environ, "SAYIN_PUNC_EXPORT_IN": str(source), "SAYIN_PUNC_EXPORT_OUT": str(sink)}
        subprocess.run(
            ["powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", str(ROOT / "scripts/gradle.ps1"),
             ":app:testDebugUnitTest", "--tests", "seeyuer.sayin.asr.PunctuationPipelineExport", "--rerun", "-q"],
            cwd=ROOT, env=env, check=True,
        )
        result = read_jsonl(sink)
    if [r["id"] for r in result] != [r["id"] for r in rows]:
        raise RuntimeError("Kotlin bridge returned rows out of order")
    return result


def join_segments(left: str, right: str) -> str:
    """Mirror of the Android endpoint join: a space only between ASCII words."""
    def ascii_word(ch: str) -> bool:
        return ch.isascii() and ch.isalnum()

    prev = left[-1:]
    spaced = prev and (ascii_word(prev) or prev in ".,!?;:)]") and right[:1] and ascii_word(right[0])
    return left + (" " if spaced else "") + right


Audio = tuple[np.ndarray, int]  # mono float32 samples, sample rate


def load_audio(source: Any) -> Audio:
    """Mono float32 from a path or binary file object (wav or mp3); sherpa resamples non-16 kHz input."""
    import soundfile

    wav, rate = soundfile.read(source, dtype="float32")
    return (wav.mean(1) if wav.ndim > 1 else wav), rate


def replay(items: Iterable[tuple[dict[str, Any], Audio]]) -> list[dict[str, Any]]:
    """Android-equivalent streaming decode; sets ``row["raw"]`` and returns the rows in input order."""
    import sherpa_onnx

    recognizer = sherpa_onnx.OnlineRecognizer.from_transducer(
        tokens=str(X_ASR / "tokens.txt"), encoder=str(X_ASR / "encoder.onnx"),
        decoder=str(X_ASR / "decoder.onnx"), joiner=str(X_ASR / "joiner.onnx"),
        num_threads=4, sample_rate=16000, feature_dim=80, enable_endpoint_detection=True,
        decoding_method="greedy_search", model_type="zipformer2",
    )
    rows = []
    for row, (wav, rate) in items:
        stream, committed, chunk = recognizer.create_stream(), "", rate // 10
        for start in range(0, len(wav), chunk):
            stream.accept_waveform(rate, wav[start:start + chunk])
            while recognizer.is_ready(stream):
                recognizer.decode_stream(stream)
            if recognizer.is_endpoint(stream):
                committed = join_segments(committed, recognizer.get_result(stream).strip())
                recognizer.reset(stream)
        stream.accept_waveform(rate, np.zeros(rate * 6 // 5, dtype="float32"))
        stream.input_finished()
        while recognizer.is_ready(stream):
            recognizer.decode_stream(stream)
        row["raw"] = join_segments(committed, recognizer.get_result(stream).strip())
        rows.append(row)
        if len(rows) % 200 == 0:
            print(f"  replayed {len(rows)}", file=sys.stderr, flush=True)
    return rows


def synth131_items() -> Iterable[tuple[dict[str, Any], Audio]]:
    with (SYNTHETIC / "manifest.tsv").open(encoding="utf-8") as source:
        manifest = [r for r in csv.DictReader(source, delimiter="\t") if not r["id"].startswith("E")]  # E: descriptive refs
    for r in manifest:
        yield ({"id": r["file"], "group": r["id"], "references": r["expected_final"].split("|"),
                "source": "x-asr-replay:synthetic"}, load_audio(SYNTHETIC / r["file"]))


def melo24_items() -> Iterable[tuple[dict[str, Any], Audio]]:
    for r in read_jsonl(MELO_REFS):
        yield ({"id": r["id"], "group": r["id"], "references": [r["expected"]], "source": "x-asr-replay:melo24"},
               load_audio(MELO_AUDIO / f"{r['id']}.wav"))


def read_fleurs_tsv(path: Path) -> dict[str, dict[str, Any]]:
    """FLEURS ``<split>.tsv`` -> {wav name: row}; a sentence id read by several speakers is one group."""
    rows = {}
    with Path(path).open(encoding="utf-8") as source:
        for line in source:
            cols = line.rstrip("\n").split("\t")
            if len(cols) < 3 or not cols[2].strip():
                continue
            rows[cols[1]] = {"group": f"fleurs-{cols[0]}", "references": [cols[2].strip()]}
    return rows


def fleurs_items(splits: Sequence[str]) -> Iterable[tuple[dict[str, Any], Audio]]:
    """Stream wavs straight out of the FLEURS tarballs (no extraction), in archive order."""
    import io
    import tarfile

    for split in splits:
        meta = read_fleurs_tsv(FLEURS / f"{split}.tsv")
        with tarfile.open(FLEURS / f"audio/{split}.tar.gz", "r|gz") as archive:
            for member in archive:
                name = member.name.rsplit("/", 1)[-1]
                if not member.isfile() or name not in meta:
                    continue
                wav = load_audio(io.BytesIO(archive.extractfile(member).read()))
                yield ({"id": f"fleurs-{split}-{name.removesuffix('.wav')}", **meta[name],
                        "source": f"x-asr-replay:fleurs-{split}"}, wav)


def read_cv_tsv(data: bytes, split: str) -> list[dict[str, Any]]:
    """CV ``dev.tsv`` / ``test.tsv`` rows whose sentence ends in 。！？ (unterminated ones are titles / fragments
    whose reference end mark is unknown). A speaker (client_id) is one group."""
    rows = []
    for r in csv.DictReader(data.decode("utf-8").splitlines(), delimiter="\t", quoting=csv.QUOTE_NONE):
        sentence = r["sentence"].strip()
        if sentence[-1:] in ("。", "！", "？"):
            rows.append({"id": f"cv-{split}-{r['path'].removesuffix('.mp3').rsplit('_', 1)[-1]}",
                         "group": f"cv-{r['client_id'][:16]}", "references": [sentence],
                         "source": f"x-asr-replay:cv-{split}", "clip": r["path"]})
    return rows


def select_cv(rows: Sequence[dict[str, Any]], seed: int = CV_SEED) -> list[dict[str, Any]]:
    """Every row with a mark before the end (comma / inner sentence end) or a question, plus as many plain
    single-clause rows drawn with a fixed seed; returned in clip order."""
    import random

    def rich(r: dict[str, Any]) -> bool:
        text = r["references"][0]
        return text.endswith("？") or any(ch in SCORE_CLASS for ch in text[:-1])

    marked = [r for r in rows if rich(r)]
    plain = [r for r in rows if not rich(r)]
    picked = marked + random.Random(seed).sample(plain, min(len(marked), len(plain)))
    return sorted(picked, key=lambda r: r["id"])


def extract_cv() -> list[dict[str, Any]]:
    """One pass over the CV archive: the TSVs come first, then only the selected clips are copied to
    ``CV_CACHE`` (local evaluation copy; CV terms forbid redistribution). Idempotent."""
    import tarfile

    selection = CV_CACHE / "selection.jsonl"
    if selection.exists():
        rows = read_jsonl(selection)
        if all((CV_CACHE / "clips" / r["clip"]).exists() for r in rows):
            return rows
    (CV_CACHE / "clips").mkdir(parents=True, exist_ok=True)
    rows, wanted = [], set()
    with tarfile.open(CV_ARCHIVE, "r|gz") as archive:
        for member in archive:
            folder, _, name = member.name.rpartition("/")
            folder = folder.rsplit("/", 1)[-1]
            if folder != "clips" and name in ("dev.tsv", "test.tsv"):
                rows += read_cv_tsv(archive.extractfile(member).read(), name.removesuffix(".tsv"))
            elif folder == "clips" and not wanted:
                rows = select_cv(rows)
                wanted = {r["clip"] for r in rows}
            if folder == "clips" and name in wanted:
                (CV_CACHE / "clips" / name).write_bytes(archive.extractfile(member).read())
                wanted.discard(name)
                if not wanted:
                    break
    if wanted:
        raise RuntimeError(f"{len(wanted)} selected clips missing from {CV_ARCHIVE}")
    write_jsonl(selection, rows)
    return rows


def cv_items() -> Iterable[tuple[dict[str, Any], Audio]]:
    for r in read_jsonl(CV_CACHE / "selection.jsonl"):
        row = {k: v for k, v in r.items() if k != "clip"}
        yield row, load_audio(CV_CACHE / "clips" / r["clip"])


def dialogue_sets() -> dict[str, list[dict[str, Any]]]:
    dialogue = read_jsonl(DIALOGUE)
    return {
        name: [{"id": r["id"], "group": r["id"], "input": r["text"],
                "references": [r["expected"], *r.get("alternatives", [])], "source": "text:sayin-dialogue"}
               for r in dialogue if r["id"].startswith("rare-") == rare]
        for name, rare in (("core243", False), ("rare72", True))
    }


def text_sets() -> dict[str, list[dict[str, Any]]]:
    keys = ("id", "group", "input", "references", "source")
    return {**dialogue_sets(), "history": [{k: r[k] for k in keys} for r in read_jsonl(HISTORY)]}


AUDIO_SETS = {"synth131": synth131_items, "melo24": melo24_items, "fleurs": lambda: fleurs_items(FLEURS_SPLITS),
              "cv": cv_items}
TEXT_SETS = ("core243", "rare72", "history")


def _replay_shard(name: str, shard: int, shards: int) -> list[dict[str, Any]]:
    return replay((row, wav) for i, (row, wav) in enumerate(AUDIO_SETS[name]()) if i % shards == shard)


def replay_parallel(name: str, jobs: int) -> list[dict[str, Any]]:
    """Replay one audio set in ``jobs`` processes (item i -> shard i % jobs); rows come back in set order."""
    if jobs <= 1:
        return _replay_shard(name, 0, 1)
    from concurrent.futures import ProcessPoolExecutor

    with ProcessPoolExecutor(jobs) as pool:
        shards = list(pool.map(_replay_shard, [name] * jobs, range(jobs), [jobs] * jobs))
    total = sum(map(len, shards))
    return [shards[i % jobs][i // jobs] for i in range(total)]


def cmd_build(args: argparse.Namespace) -> int:
    """Build the requested sets; ``datasets.json`` keeps the entries of sets not rebuilt this run."""
    out = Path(args.out_dir)
    unknown = set(args.sets) - set(AUDIO_SETS) - set(TEXT_SETS)
    if unknown:
        raise ValueError(f"unknown sets: {sorted(unknown)}")
    if "cv" in args.sets:
        extract_cv()
    datasets = {name: replay_parallel(name, args.jobs) for name in args.sets if name in AUDIO_SETS}
    flat = [row for rows in datasets.values() for row in rows]
    if flat:
        polished = run_kotlin_bridge([{"id": f"{i}", "raw": row["raw"]} for i, row in enumerate(flat)])
        for row, done in zip(flat, polished):
            row["input"] = done["polished"]
    if set(args.sets) & set(TEXT_SETS):
        datasets.update({k: v for k, v in text_sets().items() if k in args.sets})

    manifest = out / "datasets.json"
    summary = json.loads(manifest.read_text(encoding="utf-8")) if manifest.exists() else {}
    for name, rows in datasets.items():
        path = out / f"{name}.jsonl"
        write_jsonl(path, rows)
        summary[name] = {"count": len(rows), "sha256": sha256_file(path)}
        print(f"{name}: {len(rows)} rows -> {path}")
    manifest.write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    return 0


# ---------------------------------------------------------------------------
# Models
# ---------------------------------------------------------------------------

QUESTION_ENDINGS = frozenset("吗么")
STRUCTURAL_SPANS = frozenset({"inline_code", "url", "email", "win_path", "unix_path", "cli_cmd_with_flag",
                              "cli_cmd_short", "cli_flag", "version", "identifier"})


def rule_output(text: str, min_chars: int = 1) -> str:
    """L0: close the sentence with 。, or ？ after 吗/么.

    KEEP when the ending is illegal, the input is shorter than ``min_chars`` non-space characters, or the
    text ends inside a structural fragment (path, version, command, code, URL, email).
    """
    terminal = find_terminal_gap(text)
    if terminal < 0 or not compute_legal_gap_mask(text)[terminal]:
        return text
    if sum(1 for ch in text if not ch.isspace()) < min_chars:
        return text
    if any(s.kind in STRUCTURAL_SPANS and s.start <= terminal < s.end for s in find_protected_spans(text)):
        return text
    labels = [KEEP] * len(text)
    labels[terminal] = QUESTION if text[terminal] in QUESTION_ENDINGS else PERIOD
    return apply_gap_labels(text, labels)


def firered_gap_logits(texts: Sequence[str], batch_size: int = 32) -> list[list[list[float]]]:
    """Per-character-gap 4-class logits from FireRedPunc (！ merged into 。 by log-sum-exp)."""
    import onnxruntime as ort
    from tokenizers import Tokenizer

    model = FIRERED / "punc.q8w.onnx"
    if sha256_file(model) != FIRERED_SHA256:
        raise ValueError(f"Unexpected FireRedPunc graph digest for {model}")
    tokenizer = Tokenizer.from_file(str(FIRERED / "tokenizer.json"))
    cls, pad = tokenizer.token_to_id("[CLS]"), tokenizer.token_to_id("[PAD]")
    options = ort.SessionOptions()
    options.intra_op_num_threads = 4
    session = ort.InferenceSession(str(model), sess_options=options, providers=["CPUExecutionProvider"])
    encodings = tokenizer.encode_batch(list(texts), add_special_tokens=False)
    result: list[list[list[float]]] = [[] for _ in texts]
    order = sorted(range(len(texts)), key=lambda i: len(encodings[i].ids))
    for start in range(0, len(order), batch_size):
        batch = order[start:start + batch_size]
        length = 1 + max(len(encodings[i].ids) for i in batch)
        ids = np.full((len(batch), length), pad, dtype=np.int64)
        mask = np.zeros_like(ids)
        for row, i in enumerate(batch):
            ids[row, :len(encodings[i].ids) + 1] = [cls, *encodings[i].ids]
            mask[row, :len(encodings[i].ids) + 1] = 1
        logits = session.run(["logits"], {"input_ids": ids, "attention_mask": mask})[0]
        if logits.shape != (len(batch), length - 1, 5) or not np.isfinite(logits).all():
            raise ValueError(f"Unexpected FireRedPunc logits {logits.shape}")
        four = map_firered_5class_logits(logits)
        for row, i in enumerate(batch):
            gaps = [list(NO_PUNCT) for _ in texts[i]]
            for token, gap in enumerate(map_offsets_to_gaps(encodings[i].offsets, len(texts[i]))):
                if gap >= 0:
                    gaps[gap] = [float(v) for v in four[row, token]]
            result[i] = gaps
    return result


def firered_output(text: str, logits: Sequence[Sequence[float]], bias: DualBiasConfig) -> str:
    if not text:
        return text
    legal = compute_legal_gap_mask(text)
    labels = decode_gap_logits(np.asarray(logits, dtype=np.float32), legal, find_terminal_gap(text), bias)
    return apply_gap_labels(text, labels, legal)


def cmd_firered_logits(args: argparse.Namespace) -> int:
    rows = read_jsonl(args.data)
    logits = firered_gap_logits([r["input"] for r in rows])
    write_jsonl(args.out, ({"id": r["id"], "input": r["input"], "logits": g} for r, g in zip(rows, logits)))
    return 0


def cmd_predict(args: argparse.Namespace) -> int:
    rows = read_jsonl(args.data)
    texts = [r["input"] for r in rows]
    if args.model == "raw":
        outputs = texts
    elif args.model == "rule":
        outputs = [rule_output(t, args.min_chars) for t in texts]
    else:
        if not args.logits:
            raise SystemExit("--logits is required for firered")
        cached = {r["id"]: r for r in read_jsonl(args.logits)}
        b = args.end_bias
        bias = DualBiasConfig.from_six(end_comma=b, end_period=b, end_question=b)
        outputs = []
        for row in rows:
            entry = cached[row["id"]]
            if entry["input"] != row["input"]:
                raise ValueError(f"{row['id']}: logits cache was built from different input")
            outputs.append(firered_output(row["input"], entry["logits"], bias))
    write_jsonl(args.out, ({"id": r["id"], "input": r["input"], "output": o} for r, o in zip(rows, outputs)))
    return 0


# ---------------------------------------------------------------------------
# Scoring
# ---------------------------------------------------------------------------

SCORE_CLASS = {"，": COMMA, ",": COMMA, "；": COMMA, ";": COMMA, "。": PERIOD, ".": PERIOD,
               "！": PERIOD, "!": PERIOD, "？": QUESTION, "?": QUESTION}


def punct_skeleton(text: str) -> tuple[list[str], dict[int, int]]:
    """Split text into scored characters and ``{gap: class}`` where gap k follows the first k characters.

    Whitespace and punctuation are not characters. ASCII punctuation between ASCII alphanumerics
    (``1.5``, ``v1.2``, ``a-b``) stays part of the text. Only the first scored mark per gap counts.
    """
    chars: list[str] = []
    marks: dict[int, int] = {}
    for i, ch in enumerate(text):
        if ch.isspace():
            continue
        if unicodedata.category(ch).startswith("P"):
            prev, nxt = text[i - 1:i], text[i + 1:i + 2]
            inside_word = ch.isascii() and prev.isascii() and prev.isalnum() and nxt.isascii() and nxt.isalnum()
            if not inside_word:
                if chars and ch in SCORE_CLASS:
                    marks.setdefault(len(chars), SCORE_CLASS[ch])
                continue
        chars.append(ch.lower())
    return chars, marks


def inserted_marks(source: str, output: str) -> list[tuple[int, str]]:
    """(source gap after ``source[g]``, -1 = before the text; mark) for every inserted punctuation char."""
    marks, i = [], 0
    for ch in output:
        if i < len(source) and source[i] == ch:
            i += 1
        elif unicodedata.category(ch).startswith("P"):
            marks.append((i - 1, ch))
    return marks


def score_row(source: str, output: str, references: Sequence[str]) -> dict[str, Any]:
    out_chars, out_marks = punct_skeleton(output)
    ref_chars, ref_marks = punct_skeleton(references[0])
    out_end, ref_end = len(out_chars), len(ref_chars)

    aligned: dict[int, int] = {}
    for a, b, n in difflib.SequenceMatcher(None, out_chars, ref_chars, autojunk=False).get_matching_blocks():
        for k in range(n):
            aligned[a + k] = b + k

    tp, fp, fn = Counter(), Counter(), Counter()
    unaligned = 0
    ref_mid = {g: c for g, c in ref_marks.items() if g < ref_end}
    matched: set[int] = set()
    for gap, cls in out_marks.items():
        if gap >= out_end:
            continue
        # Anchor on the character before the mark; fall back to the one after it (ASR substitutions).
        before, after = aligned.get(gap - 1), aligned.get(gap)
        target = before + 1 if before is not None else after
        if target is None:
            unaligned += 1
            fp[cls] += 1
        elif ref_mid.get(target) == cls:
            tp[cls] += 1
            matched.add(target)
        else:
            fp[cls] += 1
    for gap, cls in ref_mid.items():
        if gap not in matched:
            fn[cls] += 1

    compact = "".join(output.split())
    legal = compute_legal_gap_mask(source)
    inserted = inserted_marks(source, output)
    illegal = sum(1 for g, _ in inserted if g < 0 or not legal[g])
    return {
        "end_ref": ref_marks.get(ref_end, KEEP) if ref_end else KEEP,
        "end_out": out_marks.get(out_end, KEEP) if out_end else KEEP,
        "tp": [tp[c] for c in range(NUM_CLASSES)],
        "fp": [fp[c] for c in range(NUM_CLASSES)],
        "fn": [fn[c] for c in range(NUM_CLASSES)],
        "unaligned": unaligned,
        "exact": any(compact == "".join(r.split()) for r in references),
        # Rewrite = text differs even after dropping every inserted mark; foreign = inserted mark outside ，。？.
        "rewritten": not verify_non_destructive(source, output, frozenset(ch for _, ch in inserted)),
        "illegal_insertions": illegal,
        "foreign_marks": sum(1 for _, ch in inserted if ch not in TARGET_PUNCTS),
    }


def f1(tp: float, fp: float, fn: float) -> float:
    return 0.0 if tp == 0 else 2 * tp / (2 * tp + fp + fn)


def headline(rows: Sequence[dict[str, Any]]) -> dict[str, float]:
    """Scalar metrics shared by the point estimate and the bootstrap."""
    n = len(rows)
    keep = [r for r in rows if r["end_ref"] == KEEP]
    question = [r for r in rows if r["end_ref"] == QUESTION]
    tp = np.sum([r["tp"] for r in rows], axis=0) if rows else np.zeros(NUM_CLASSES)
    fp = np.sum([r["fp"] for r in rows], axis=0) if rows else np.zeros(NUM_CLASSES)
    fn = np.sum([r["fn"] for r in rows], axis=0) if rows else np.zeros(NUM_CLASSES)
    return {
        "end_accuracy": sum(r["end_ref"] == r["end_out"] for r in rows) / n if n else 0.0,
        "end_keep_false_add": sum(r["end_out"] != KEEP for r in keep) / len(keep) if keep else 0.0,
        "end_question_recall": sum(r["end_out"] == QUESTION for r in question) / len(question) if question else 0.0,
        "mid_comma_f1": f1(tp[COMMA], fp[COMMA], fn[COMMA]),
        "mid_tp_minus_fp": float(tp[1:].sum() - fp[1:].sum()),
        "exact": sum(r["exact"] for r in rows) / n if n else 0.0,
    }


def summarize(rows: Sequence[dict[str, Any]]) -> dict[str, Any]:
    confusion = [[0] * NUM_CLASSES for _ in range(NUM_CLASSES)]
    for r in rows:
        confusion[r["end_ref"]][r["end_out"]] += 1
    mid = {}
    for c in (COMMA, PERIOD, QUESTION):
        tp, fp, fn = (sum(r[k][c] for r in rows) for k in ("tp", "fp", "fn"))
        mid[CLASS_NAMES[c]] = {"tp": tp, "fp": fp, "fn": fn, "ref": tp + fn,
                               "precision": tp / (tp + fp) if tp + fp else 0.0,
                               "recall": tp / (tp + fn) if tp + fn else 0.0, "f1": f1(tp, fp, fn)}
    return {
        "count": len(rows),
        "headline": headline(rows),
        "end_confusion": {"labels": list(CLASS_NAMES), "ref_by_output": confusion},
        "mid": mid,
        "mid_unaligned_marks": sum(r["unaligned"] for r in rows),
        "safety": {
            "rewritten_rows": sum(r["rewritten"] for r in rows),
            "illegal_insertions": sum(r["illegal_insertions"] for r in rows),
            "foreign_marks": sum(r["foreign_marks"] for r in rows),
        },
    }


def bootstrap(per_model: dict[str, list[dict[str, Any]]], groups: Sequence[str], baseline: str | None,
              samples: int, seed: int) -> dict[str, Any]:
    """Grouped bootstrap: resample groups with replacement; paired deltas reuse the same draw."""
    index: dict[str, list[int]] = {}
    for i, g in enumerate(groups):
        index.setdefault(g, []).append(i)
    members = list(index.values())
    rng = np.random.default_rng(seed)
    draws: dict[str, list[dict[str, float]]] = {name: [] for name in per_model}
    deltas: dict[str, list[dict[str, float]]] = {name: [] for name in per_model if baseline and name != baseline}
    for _ in range(samples):
        picked = [i for k in rng.integers(0, len(members), len(members)) for i in members[k]]
        values = {name: headline([rows[i] for i in picked]) for name, rows in per_model.items()}
        for name, value in values.items():
            draws[name].append(value)
            if name in deltas:
                deltas[name].append({k: value[k] - values[baseline][k] for k in value})

    def interval(series: list[dict[str, float]]) -> dict[str, list[float]]:
        return {k: [float(np.percentile([s[k] for s in series], q)) for q in (2.5, 97.5)] for k in series[0]}

    return {
        "groups": len(members), "samples": samples, "seed": seed, "baseline": baseline,
        "ci95": {name: interval(series) for name, series in draws.items()},
        "delta_ci95": {name: interval(series) for name, series in deltas.items()},
    }


def cmd_score(args: argparse.Namespace) -> int:
    data = read_jsonl(args.data)
    per_model: dict[str, list[dict[str, Any]]] = {}
    for spec in args.pred:
        name, path = spec.split("=", 1)
        predictions = {r["id"]: r for r in read_jsonl(Path(path))}
        if set(predictions) != {r["id"] for r in data}:
            raise ValueError(f"{name}: prediction ids do not match {args.data}")
        rows = []
        for row in data:
            pred = predictions[row["id"]]
            if pred["input"] != row["input"]:
                raise ValueError(f"{name}/{row['id']}: prediction input differs from dataset input")
            rows.append(score_row(row["input"], pred["output"], row["references"]))
        per_model[name] = rows
    if args.baseline and args.baseline not in per_model:
        raise ValueError(f"--baseline {args.baseline} is not among --pred names")
    report = {
        "schema": "sayin.punc.gate0.v1",
        "data": {"path": str(args.data), "sha256": sha256_file(args.data), "count": len(data)},
        "models": {name: summarize(rows) for name, rows in per_model.items()},
        "bootstrap": bootstrap(per_model, [str(r.get("group", r["id"])) for r in data], args.baseline,
                               args.samples, args.seed),
    }
    Path(args.out).parent.mkdir(parents=True, exist_ok=True)
    Path(args.out).write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(format_report(report))
    return 0


def format_report(report: dict[str, Any]) -> str:
    lines = [f"data={report['data']['path']} n={report['data']['count']}",
             "| model | end acc | KEEP false-add | end ？ recall | mid ， tp/fp/fn | mid 。 tp/fp/fn | mid ？ tp/fp/fn | mid tp-fp | exact | rewrite+illegal | foreign marks |",
             "| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |"]
    for name, m in report["models"].items():
        h, mid, s = m["headline"], m["mid"], m["safety"]
        cell = lambda c: f"{mid[c]['tp']}/{mid[c]['fp']}/{mid[c]['fn']}"
        lines.append(
            f"| {name} | {h['end_accuracy']:.3f} | {h['end_keep_false_add']:.3f} | {h['end_question_recall']:.3f} | "
            f"{cell('COMMA')} | {cell('PERIOD')} | {cell('QUESTION')} | {h['mid_tp_minus_fp']:+.0f} | {h['exact']:.3f} | "
            f"{s['rewritten_rows'] + s['illegal_insertions']} | {s['foreign_marks']} |")
    for name, ci in report["bootstrap"]["delta_ci95"].items():
        parts = ", ".join(f"{k} [{lo:+.3f}, {hi:+.3f}]" for k, (lo, hi) in ci.items())
        lines.append(f"Δ {name} - {report['bootstrap']['baseline']}: {parts}")
    return "\n".join(lines)


# ---------------------------------------------------------------------------
# Freeze
# ---------------------------------------------------------------------------

def char_ngrams(text: str, n: int) -> set[str]:
    compact = "".join(ch for ch in text.lower() if not ch.isspace() and ch not in TARGET_PUNCTS)
    if len(compact) < n:
        return {compact} if compact else set()
    return {compact[i:i + n] for i in range(len(compact) - n + 1)}


def jaccard(a: set[str], b: set[str]) -> float:
    if not a and not b:
        return 1.0
    union = len(a | b)
    return len(a & b) / union if union else 0.0


def cmd_freeze(args: argparse.Namespace) -> int:
    splits: dict[str, list[dict[str, Any]]] = {}
    manifest: dict[str, Any] = {}
    for spec in args.split:
        name, path = spec.split("=", 1)
        rows = read_jsonl(Path(path))
        splits[name] = rows
        manifest[name] = {
            "path": path, "count": len(rows), "file_sha256": sha256_file(Path(path)),
            "unique_groups": len({str(r.get("group", r["id"])) for r in rows}),
            "items": [{"id": r["id"], "group": str(r.get("group", r["id"])),
                       "input_sha256": hashlib.sha256(r["input"].encode("utf-8")).hexdigest()} for r in rows],
        }

    names = list(splits)
    group_leaks, text_leaks = [], []
    for i, a in enumerate(names):
        for b in names[i + 1:]:
            shared = sorted({str(r.get("group", r["id"])) for r in splits[a]}
                            & {str(r.get("group", r["id"])) for r in splits[b]})
            if shared:
                group_leaks.append({"splits": [a, b], "shared_groups": shared})
            b_grams = [(r["id"], char_ngrams(r["input"], args.ngram)) for r in splits[b]]
            inverted: dict[str, list[int]] = {}
            for k, (_, grams) in enumerate(b_grams):
                for gram in grams:
                    inverted.setdefault(gram, []).append(k)
            for row in splits[a]:
                grams = char_ngrams(row["input"], args.ngram)
                for k in {k for gram in grams for k in inverted.get(gram, ())}:
                    score = jaccard(grams, b_grams[k][1])
                    if score >= args.jaccard_threshold:
                        text_leaks.append({"splits": [a, b], "a_id": row["id"], "b_id": b_grams[k][0],
                                           "jaccard": round(score, 4)})

    payload = {
        "schema": "sayin.punc.manifest.v1", "ngram": args.ngram, "jaccard_threshold": args.jaccard_threshold,
        "group_leak_count": sum(len(x["shared_groups"]) for x in group_leaks), "text_leak_count": len(text_leaks),
        "group_leaks": group_leaks, "text_leaks": text_leaks[:100], "splits": manifest,
    }
    Path(args.out).parent.mkdir(parents=True, exist_ok=True)
    Path(args.out).write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
    print(f"{args.out}: group_leaks={payload['group_leak_count']} text_leaks={payload['text_leak_count']}")
    return 2 if args.fail_on_leak and (payload["group_leak_count"] or payload["text_leak_count"]) else 0


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest="cmd", required=True)

    p = sub.add_parser("build", help="replay + polish + import evaluation sets")
    p.add_argument("--out-dir", type=Path, required=True)
    p.add_argument("--sets", nargs="+", default=[*AUDIO_SETS, *TEXT_SETS],
                   help=f"subset of {[*AUDIO_SETS, *TEXT_SETS]}; other entries in datasets.json are kept")
    p.add_argument("--jobs", type=int, default=1, help="replay processes per audio set (4 ORT threads each)")
    p.set_defaults(func=cmd_build)

    p = sub.add_parser("firered-logits", help="cache FireRedPunc gap logits")
    p.add_argument("--data", type=Path, required=True)
    p.add_argument("--out", type=Path, required=True)
    p.set_defaults(func=cmd_firered_logits)

    p = sub.add_parser("predict", help="run one model on a dataset")
    p.add_argument("model", choices=["raw", "rule", "firered"])
    p.add_argument("--data", type=Path, required=True)
    p.add_argument("--out", type=Path, required=True)
    p.add_argument("--min-chars", type=int, default=1, help="rule: keep endings of shorter inputs")
    p.add_argument("--logits", type=Path, help="firered: cache from firered-logits")
    p.add_argument("--end-bias", type=float, default=0.0, help="firered: subtracted from every non-KEEP terminal logit")
    p.set_defaults(func=cmd_predict)

    p = sub.add_parser("score", help="split metrics with grouped bootstrap")
    p.add_argument("--data", type=Path, required=True)
    p.add_argument("--pred", action="append", required=True, help="NAME=PATH")
    p.add_argument("--baseline", help="NAME for paired deltas")
    p.add_argument("--samples", type=int, default=2000)
    p.add_argument("--seed", type=int, default=2026)
    p.add_argument("--out", type=Path, required=True)
    p.set_defaults(func=cmd_score)

    p = sub.add_parser("freeze", help="dataset manifest and leakage audit")
    p.add_argument("--split", action="append", required=True, help="NAME=PATH")
    p.add_argument("--ngram", type=int, default=3)
    p.add_argument("--jaccard-threshold", type=float, default=0.5)
    p.add_argument("--fail-on-leak", action="store_true")
    p.add_argument("--out", type=Path, required=True)
    p.set_defaults(func=cmd_freeze)
    return parser


def main(argv: Sequence[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    return args.func(args)


if __name__ == "__main__":
    sys.exit(main())
