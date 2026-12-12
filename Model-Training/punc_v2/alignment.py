"""SayIn offline punctuation alignment, protected spans, and mask utilities.

Pure-Python standard library implementation intended as the single source of
truth between Python training/evaluation and Android Kotlin inference.

Core representation
-------------------
For an input string ``text`` of length ``N`` (Python Unicode code points):
* Gap index ``g`` (``0 <= g < N``) denotes the insertion point **immediately
  after** ``text[g]``.
* Punctuation is never inserted before index 0 and never modifies existing
  characters, casing, whitespace, newlines, or existing punctuation.
* Labels are 4-class integers:
    0 -> KEEP ("")
    1 -> COMMA ("，")
    2 -> PERIOD ("。")
    3 -> QUESTION ("？")
"""

from __future__ import annotations

from dataclasses import dataclass
import random
import re
from typing import Iterable, Sequence

# ---------------------------------------------------------------------------
# Label contract (shared with decoder.py and gate0_diagnose.py)
# ---------------------------------------------------------------------------

KEEP: int = 0
COMMA: int = 1
PERIOD: int = 2
QUESTION: int = 3

ID_TO_PUNCT: tuple[str, str, str, str] = ("", "，", "。", "？")
ID_TO_NAME: tuple[str, str, str, str] = ("KEEP", "COMMA", "PERIOD", "QUESTION")
PUNCT_TO_ID: dict[str, int] = {"，": COMMA, "。": PERIOD, "？": QUESTION}
TARGET_PUNCTS: frozenset[str] = frozenset(PUNCT_TO_ID.keys())
NUM_CLASSES: int = 4

# Optional mapping for normalizing source corpora when stripping punctuation.
DEFAULT_SOURCE_PUNCT_MAP: dict[str, int] = {
    "，": COMMA,
    ",": COMMA,
    "。": PERIOD,
    ".": PERIOD,
    "？": QUESTION,
    "?": QUESTION,
    "！": PERIOD,
    "!": PERIOD,
}

# Characters that forbid inserting punctuation immediately after them.
EXISTING_PUNCT: frozenset[str] = frozenset(
    "，。？！；：、,.?!;:…—·～~"
)
OPENING_BRACKETS: frozenset[str] = frozenset("（(【[「『“‘《<{")
CLOSING_BRACKETS: frozenset[str] = frozenset("）)】]」』”’》>}")

# ---------------------------------------------------------------------------
# Protected span regexes (CJK-safe ASCII boundaries instead of \b)
# ---------------------------------------------------------------------------

_PROTECTED_PATTERNS: tuple[tuple[str, re.Pattern[str]], ...] = (
    # Inline code surrounded by backticks
    ("inline_code", re.compile(r"`[^`\n]+`")),
    # URLs (http/https/www)
    ("url", re.compile(r"(?:https?://|www\.)[A-Za-z0-9._~:/?#\[\]@!$&'()*+,;=%-]+")),
    # Email addresses
    (
        "email",
        re.compile(
            r"(?<![A-Za-z0-9._%+-])[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}(?![A-Za-z0-9_])"
        ),
    ),
    # Windows paths, e.g. C:\Users\dev\file.kt or D:/repo/app
    (
        "win_path",
        re.compile(r"(?<![A-Za-z0-9_])[A-Za-z]:[\\/][A-Za-z0-9._~:/\\@%+=$-]+"),
    ),
    # Unix / relative paths, e.g. /usr/local/bin, ./src/main.py, ../a/b
    (
        "unix_path",
        re.compile(r"(?<![A-Za-z0-9_])(?:\.{1,2}/|/)[A-Za-z0-9._~/@%+=:-]+"),
    ),
    # CLI commands with flags or dedicated dev-tool subcommands
    (
        "cli_cmd_with_flag",
        re.compile(
            r"(?<![A-Za-z0-9_])"
            r"(?:git|python|python3|pip|pip3|pytest|adb|npm|npx|pnpm|yarn|cargo|rustc|"
            r"docker|kubectl|gradle|gradlew|cmake|curl|wget|ssh|scp|powershell|pwsh)"
            r"(?:[ \t]+[a-z][a-z0-9_.:/-]*){0,2}"
            r"(?:[ \t]+--?[A-Za-z][A-Za-z0-9_-]*(?:=[A-Za-z0-9._~:/\\@%+-]+)?)+"
            r"(?![A-Za-z0-9_-])"
        ),
    ),
    (
        "cli_cmd_short",
        re.compile(
            r"(?<![A-Za-z0-9_])"
            r"(?:git|pip|pip3|adb|npm|npx|pnpm|yarn|cargo|kubectl|gradlew)"
            r"[ \t]+[a-z][a-z0-9_-]*"
            r"(?![A-Za-z0-9_-])"
        ),
    ),
    # Standalone CLI flags, e.g. --comma-weights=4, -m
    (
        "cli_flag",
        re.compile(
            r"(?<![A-Za-z0-9_-])--?[A-Za-z][A-Za-z0-9_-]*(?:=[A-Za-z0-9._~:/\\@%+-]+)?(?![A-Za-z0-9_-])"
        ),
    ),
    # Semantic / multi-dot versions, e.g. v1.13.5, 2.5.1+cu124, 1.0.0-beta.1
    (
        "version",
        re.compile(
            r"(?<![A-Za-z0-9_])v?\d+(?:\.\d+)+(?:[+-][A-Za-z0-9._-]+)*(?![A-Za-z0-9_])"
        ),
    ),
    # ISO / numeric dates, e.g. 2026-12-07, 2026/04/12
    (
        "date",
        re.compile(r"(?<![A-Za-z0-9_])\d{4}[-/.]\d{1,2}[-/.]\d{1,2}(?![A-Za-z0-9_])"),
    ),
    # Clock times, e.g. 12:30, 08:05:19
    (
        "time",
        re.compile(r"(?<![A-Za-z0-9_])\d{1,2}:\d{2}(?::\d{2})?(?![A-Za-z0-9_])"),
    ),
    # Comma-grouped numbers, e.g. 1,000,000.50%
    (
        "grouped_number",
        re.compile(
            r"(?<![A-Za-z0-9_])\d{1,3}(?:,\d{3})+(?:\.\d+)?%?(?![A-Za-z0-9_])"
        ),
    ),
    # Decimals / percentages, e.g. 3.14, 99.5%, 50%
    (
        "number_pct",
        re.compile(r"(?<![A-Za-z0-9_])\d+(?:\.\d+)?%(?![A-Za-z0-9_])"),
    ),
    # Qualified code identifiers & filenames, e.g. PunctuationRestorer.kt, model.int8.onnx,
    # foo_bar_baz, std::vector, ptr->next
    (
        "identifier",
        re.compile(
            r"(?<![A-Za-z0-9_])[A-Za-z_][A-Za-z0-9_-]*(?:(?:\.|::|->|_)[A-Za-z0-9_-]+)+(?![A-Za-z0-9_])"
        ),
    ),
    # English / alphanumeric words including contractions & hyphenated tokens
    (
        "ascii_word",
        re.compile(r"[A-Za-z0-9]+(?:['’-][A-Za-z0-9]+)*"),
    ),
)

_URL_TRAILING_TRIM = ".,?!;:)】]」』”’"


@dataclass(frozen=True)
class ProtectedSpan:
    """Half-open character span ``[start, end)`` whose interior gaps are locked."""

    start: int
    end: int
    kind: str


@dataclass(frozen=True)
class AlignmentResult:
    """Structured result of aligning ``source_text`` to ``target_text``."""

    ok: bool
    labels: tuple[int, ...] = ()
    reason: str = ""
    detail: str = ""
    illegal_insert_positions: tuple[int, ...] = ()


# ---------------------------------------------------------------------------
# UTF-16 helpers (Android String compatibility, 512 UTF-16 code unit limit)
# ---------------------------------------------------------------------------

def utf16_length(text: str) -> int:
    """Return length of ``text`` in UTF-16 code units (matches Kotlin String.length)."""
    return len(text.encode("utf-16-le")) // 2


def codepoint_to_utf16_offsets(text: str) -> list[int]:
    """Return array ``offsets`` of length ``len(text) + 1`` mapping code point
    index ``i`` to its starting UTF-16 code unit index.
    """
    offsets = [0] * (len(text) + 1)
    u16 = 0
    for i, ch in enumerate(text):
        u16 += 2 if ord(ch) > 0xFFFF else 1
        offsets[i + 1] = u16
    return offsets


def truncate_utf16_safe(text: str, max_utf16_units: int = 512) -> str:
    """Truncate ``text`` so ``utf16_length(result) <= max_utf16_units`` without
    ever splitting a UTF-16 surrogate pair.
    """
    if max_utf16_units <= 0 or not text:
        return ""
    u16 = 0
    for i, ch in enumerate(text):
        step = 2 if ord(ch) > 0xFFFF else 1
        if u16 + step > max_utf16_units:
            return text[:i]
        u16 += step
    return text


# ---------------------------------------------------------------------------
# Protected spans & legal gap mask
# ---------------------------------------------------------------------------

def find_protected_spans(text: str) -> list[ProtectedSpan]:
    """Find all non-empty protected spans in ``text`` and merge overlaps."""
    raw: list[ProtectedSpan] = []
    for kind, pattern in _PROTECTED_PATTERNS:
        for match in pattern.finditer(text):
            start, end = match.span()
            if kind == "url":
                while end > start and text[end - 1] in _URL_TRAILING_TRIM:
                    end -= 1
            if end - start >= 2:
                raw.append(ProtectedSpan(start=start, end=end, kind=kind))

    if not raw:
        return []

    raw.sort(key=lambda s: (s.start, -s.end))
    merged: list[ProtectedSpan] = [raw[0]]
    for span in raw[1:]:
        prev = merged[-1]
        if span.start < prev.end:
            if span.end > prev.end:
                merged[-1] = ProtectedSpan(start=prev.start, end=span.end, kind=prev.kind)
        else:
            merged.append(span)
    return merged


def find_terminal_gap(text: str) -> int:
    """Return index of the last non-whitespace character in ``text``, or ``-1``."""
    for i in range(len(text) - 1, -1, -1):
        if not text[i].isspace():
            return i
    return -1


def compute_legal_gap_mask(
    text: str,
    protected_spans: Sequence[ProtectedSpan] | None = None,
) -> list[bool]:
    """Compute boolean mask ``legal[g]`` for each character gap ``0 <= g < len(text)``.

    A gap ``g`` (immediately after ``text[g]``) is illegal when:
    1. ``text[g]`` is whitespace, existing punctuation, or an opening bracket.
    2. The next non-whitespace character after ``g`` is existing punctuation
       or a closing bracket (prevents ``，，``, ``。，``, ``，）``).
    3. ``g`` lies strictly inside a protected span (``span.start <= g < span.end - 1``).
       The gap right *after* a protected span (``span.end - 1``) stays legal.
    """
    n = len(text)
    if n == 0:
        return []

    legal = [True] * n

    # Precompute next non-whitespace char for each index.
    next_non_ws = [""] * n
    seen = ""
    for i in range(n - 1, -1, -1):
        next_non_ws[i] = seen
        if not text[i].isspace():
            seen = text[i]

    for i, ch in enumerate(text):
        if ch.isspace() or ch in EXISTING_PUNCT or ch in OPENING_BRACKETS:
            legal[i] = False
            continue
        nxt = next_non_ws[i]
        if nxt and (nxt in EXISTING_PUNCT or nxt in CLOSING_BRACKETS):
            legal[i] = False

    spans = find_protected_spans(text) if protected_spans is None else protected_spans
    for span in spans:
        lo = max(0, span.start)
        hi = min(n, span.end)
        for g in range(lo, hi - 1):
            legal[g] = False

    return legal


def build_kl_mask(
    legal_mask: Sequence[bool],
    terminal_gap: int,
    *,
    is_truncated_end: bool = False,
    is_keep_only: bool = False,
    mask_all_for_keep: bool = True,
) -> list[bool]:
    """Build per-gap KL distillation mask to prevent teacher over-punctuation bleed.

    * Always a subset of ``legal_mask``.
    * When ``is_keep_only=True``: disables KL on all gaps (default) or terminal gap,
      so pure-KEEP short phrases/commands only learn from the hard KEEP label.
    * When ``is_truncated_end=True``: disables KL on ``terminal_gap`` so teacher
      end-of-utterance periods/questions are not distilled onto truncated fragments.
    """
    kl = list(legal_mask)
    if is_keep_only:
        if mask_all_for_keep:
            return [False] * len(kl)
        if 0 <= terminal_gap < len(kl):
            kl[terminal_gap] = False
        return kl

    if is_truncated_end and 0 <= terminal_gap < len(kl):
        kl[terminal_gap] = False
    return kl


# ---------------------------------------------------------------------------
# Source <-> Target alignment and lossless reconstruction
# ---------------------------------------------------------------------------

def apply_gap_labels(
    source_text: str,
    labels: Sequence[int],
    legal_mask: Sequence[bool] | None = None,
) -> str:
    """Reconstruct output text by inserting target punctuation strictly after
    ``source_text[g]``. Never alters any original character.
    """
    if len(labels) != len(source_text):
        raise ValueError(
            f"labels length ({len(labels)}) != source_text length ({len(source_text)})"
        )
    if legal_mask is not None and len(legal_mask) != len(source_text):
        raise ValueError(
            f"legal_mask length ({len(legal_mask)}) != source_text length ({len(source_text)})"
        )

    out: list[str] = []
    for i, ch in enumerate(source_text):
        out.append(ch)
        label = int(labels[i])
        if label < 0 or label >= NUM_CLASSES:
            raise ValueError(f"Invalid label {label} at index {i}")
        if label != KEEP and (legal_mask is None or legal_mask[i]):
            out.append(ID_TO_PUNCT[label])
    return "".join(out)


def verify_non_destructive(
    source_text: str,
    output_text: str,
    allowed_insertions: frozenset[str] = TARGET_PUNCTS,
) -> bool:
    """Return True iff ``output_text`` can be obtained from ``source_text`` solely
    by inserting characters from ``allowed_insertions``.
    """
    i = 0
    j = 0
    n_src = len(source_text)
    n_out = len(output_text)
    while i < n_src and j < n_out:
        if source_text[i] == output_text[j]:
            i += 1
            j += 1
        elif output_text[j] in allowed_insertions:
            j += 1
        else:
            return False
    while j < n_out and output_text[j] in allowed_insertions:
        j += 1
    return i == n_src and j == n_out


def extract_gap_labels(
    source_text: str,
    target_text: str,
    *,
    legal_mask: Sequence[bool] | None = None,
    reject_illegal_gaps: bool = False,
    strict_whitespace: bool = True,
) -> AlignmentResult:
    """Align ``source_text`` against ``target_text`` and extract 4-class gap labels.

    Any character edit (insertion of non-target char, deletion, substitution),
    leading punctuation, or duplicate punctuation inserted at the same gap
    returns ``AlignmentResult(ok=False, reason=...)`` with zero silent drops.
    """
    n_src = len(source_text)
    n_tgt = len(target_text)
    labels = [KEEP] * n_src

    i = 0
    j = 0
    last_src = -1
    last_non_ws = -1

    while j < n_tgt:
        if i < n_src and source_text[i] == target_text[j]:
            last_src = i
            if not source_text[i].isspace():
                last_non_ws = i
            i += 1
            j += 1
            continue

        ch = target_text[j]
        if ch in PUNCT_TO_ID:
            if last_src < 0:
                return AlignmentResult(
                    ok=False,
                    reason="leading_punctuation",
                    detail=f"target inserted {ch!r} before index 0",
                )
            gap = last_src if strict_whitespace else last_non_ws
            if gap < 0 or (strict_whitespace and source_text[gap].isspace()):
                return AlignmentResult(
                    ok=False,
                    reason="punct_after_whitespace",
                    detail=f"target inserted {ch!r} after whitespace at src index {last_src}",
                )
            if labels[gap] != KEEP:
                return AlignmentResult(
                    ok=False,
                    reason="duplicate_punctuation",
                    detail=f"multiple target puncts inserted at gap {gap}",
                )
            labels[gap] = PUNCT_TO_ID[ch]
            j += 1
            continue

        src_ctx = source_text[i : i + 8] if i < n_src else "<EOF>"
        tgt_ctx = target_text[j : j + 8]
        return AlignmentResult(
            ok=False,
            reason="text_mismatch",
            detail=f"src[{i}]={src_ctx!r} vs tgt[{j}]={tgt_ctx!r}",
        )

    if i != n_src:
        return AlignmentResult(
            ok=False,
            reason="source_deleted",
            detail=f"unmatched trailing source at src[{i}]={source_text[i : i + 8]!r}",
        )

    illegal_positions: list[int] = []
    if legal_mask is not None:
        if len(legal_mask) != n_src:
            raise ValueError("legal_mask length mismatch")
        for g, lbl in enumerate(labels):
            if lbl != KEEP and not legal_mask[g]:
                illegal_positions.append(g)
        if reject_illegal_gaps and illegal_positions:
            return AlignmentResult(
                ok=False,
                reason="illegal_gap_insertion",
                detail=f"target inserted punct at protected/illegal gaps {illegal_positions}",
                illegal_insert_positions=tuple(illegal_positions),
            )

    return AlignmentResult(
        ok=True,
        labels=tuple(labels),
        illegal_insert_positions=tuple(illegal_positions),
    )


def strip_target_punctuation(
    clean_text: str,
    *,
    keep_ratio: float = 0.0,
    punct_map: dict[str, int] | None = None,
    rng: random.Random | None = None,
) -> tuple[str, list[int]]:
    """Construct ``(source_text, gap_labels)`` from clean punctuated text.

    Protects periods/commas inside URLs, versions, decimals, filenames, etc.
    When ``keep_ratio > 0``, randomly keeps a fraction of target punctuation in
    ``source_text`` to train the partial-punctuation fill-in contract.
    """
    if not (0.0 <= keep_ratio <= 1.0):
        raise ValueError("keep_ratio must be in [0.0, 1.0]")

    mapping = DEFAULT_SOURCE_PUNCT_MAP if punct_map is None else punct_map
    spans = find_protected_spans(clean_text)
    protected_chars = [False] * len(clean_text)
    for sp in spans:
        for k in range(sp.start, sp.end):
            protected_chars[k] = True

    src_chars: list[str] = []
    labels: list[int] = []
    last_non_ws = -1

    for idx, ch in enumerate(clean_text):
        mapped = mapping.get(ch)
        can_strip = (
            mapped is not None
            and not protected_chars[idx]
            and last_non_ws >= 0
            and labels[last_non_ws] == KEEP
            and not clean_text[idx - 1].isspace()
        )
        if can_strip and keep_ratio > 0.0:
            r = rng.random() if rng is not None else random.random()
            if r < keep_ratio:
                can_strip = False

        if can_strip:
            labels[last_non_ws] = mapped
        else:
            src_chars.append(ch)
            labels.append(KEEP)
            if not ch.isspace():
                last_non_ws = len(src_chars) - 1

    return "".join(src_chars), labels


# ---------------------------------------------------------------------------
# Token offset_mapping <-> Character gap mapping
# ---------------------------------------------------------------------------

def map_offsets_to_gaps(
    offset_mapping: Sequence[tuple[int, int]],
    text_length: int,
) -> list[int]:
    """Map each token index ``t`` to the character gap index ``g = end - 1`` it
    predicts, or ``-1`` for special/empty/duplicate-end tokens.

    Works uniformly for HuggingFace Fast tokenizers and Android WordPiece
    tokenizers that emit ``(start, end)`` code-point spans.
    """
    token_to_gap = [-1] * len(offset_mapping)
    seen_end: dict[int, int] = {}

    for t, (start, end) in enumerate(offset_mapping):
        if end <= start:
            continue
        if start < 0 or end > text_length:
            raise ValueError(
                f"Token {t} span ({start}, {end}) out of bounds for text_length={text_length}"
            )
        gap = end - 1
        # If multiple tokens share the exact same end offset, keep the last one.
        if gap in seen_end:
            token_to_gap[seen_end[gap]] = -1
        seen_end[gap] = t
        token_to_gap[t] = gap

    return token_to_gap


def project_gap_labels_to_tokens(
    gap_labels: Sequence[int],
    legal_mask: Sequence[bool],
    offset_mapping: Sequence[tuple[int, int]],
    *,
    ignore_index: int = -100,
) -> tuple[list[int], list[int]]:
    """Project character-gap labels to token-level classification labels.

    Returns ``(token_labels, token_to_gap)``. Any special token or token ending
    on an illegal gap receives ``ignore_index``.
    """
    n = len(gap_labels)
    if len(legal_mask) != n:
        raise ValueError("gap_labels and legal_mask length mismatch")

    token_to_gap = map_offsets_to_gaps(offset_mapping, n)
    token_labels = [ignore_index] * len(offset_mapping)
    for t, g in enumerate(token_to_gap):
        if g >= 0 and legal_mask[g]:
            token_labels[t] = int(gap_labels[g])
    return token_labels, token_to_gap


def scatter_token_preds_to_gaps(
    token_preds: Sequence[int],
    token_to_gap: Sequence[int],
    text_length: int,
    legal_mask: Sequence[bool] | None = None,
) -> list[int]:
    """Scatter token-level predicted labels back to character-gap labels."""
    if len(token_preds) != len(token_to_gap):
        raise ValueError("token_preds and token_to_gap length mismatch")
    gap_preds = [KEEP] * text_length
    for pred, g in zip(token_preds, token_to_gap):
        if 0 <= g < text_length:
            if legal_mask is None or legal_mask[g]:
                gap_preds[g] = int(pred)
    return gap_preds


def iter_inserted_events(
    source_text: str,
    labels: Sequence[int],
) -> Iterable[tuple[int, int, bool]]:
    """Yield ``(gap_index, label_id, is_terminal)`` for every non-KEEP label."""
    terminal_gap = find_terminal_gap(source_text)
    for g, lbl in enumerate(labels):
        if lbl != KEEP:
            yield (g, int(lbl), g == terminal_gap)
