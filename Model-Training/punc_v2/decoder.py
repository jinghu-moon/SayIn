"""Position-aware dual-bias decoder and calibrator for SayIn punctuation.

Replaces the legacy post-argmax comma-only threshold (which clamped negative
thresholds and truncated the PR curve) with a unified 6-parameter logit bias:

    y_hat[i] = argmax_c (z[i, c] - b[pos(i), c])

where ``b[pos, KEEP] == 0.0`` and ``pos(i)`` distinguishes:
* ``internal``: all legal gaps strictly before ``terminal_gap``
* ``terminal``: the last non-whitespace character gap ``terminal_gap``

Negative biases are explicitly allowed and boost recall even when KEEP wins raw
argmax. Lowering ``b[pos, c]`` is strictly monotonic non-decreasing in the
count of predicted class ``c``.
"""

from __future__ import annotations

from dataclasses import dataclass
import json
from typing import Any, Sequence

import numpy as np

from alignment import COMMA, KEEP, NUM_CLASSES, PERIOD, QUESTION


@dataclass(frozen=True)
class DualBiasConfig:
    """6 free bias floats (index 0 for KEEP is locked to 0.0)."""

    internal: tuple[float, float, float, float] = (0.0, 0.0, 0.0, 0.0)
    terminal: tuple[float, float, float, float] = (0.0, 0.0, 0.0, 0.0)

    def __post_init__(self) -> None:
        if len(self.internal) != NUM_CLASSES or len(self.terminal) != NUM_CLASSES:
            raise ValueError(f"Bias vectors must have length {NUM_CLASSES}")
        if self.internal[KEEP] != 0.0 or self.terminal[KEEP] != 0.0:
            raise ValueError("KEEP bias (index 0) must remain 0.0")

    @classmethod
    def from_six(
        cls,
        in_comma: float = 0.0,
        in_period: float = 0.0,
        in_question: float = 0.0,
        end_comma: float = 0.0,
        end_period: float = 0.0,
        end_question: float = 0.0,
    ) -> "DualBiasConfig":
        return cls(
            internal=(0.0, float(in_comma), float(in_period), float(in_question)),
            terminal=(0.0, float(end_comma), float(end_period), float(end_question)),
        )

    def internal_array(self) -> np.ndarray:
        return np.asarray(self.internal, dtype=np.float32)

    def terminal_array(self) -> np.ndarray:
        return np.asarray(self.terminal, dtype=np.float32)

    def to_dict(self) -> dict[str, Any]:
        return {
            "schema": "sayin.punc.dual_bias.v1",
            "labels": ["KEEP", "COMMA", "PERIOD", "QUESTION"],
            "internal": [float(x) for x in self.internal],
            "terminal": [float(x) for x in self.terminal],
        }

    def to_metadata_json(self) -> str:
        return json.dumps(self.to_dict(), ensure_ascii=False, separators=(",", ":"))

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> "DualBiasConfig":
        internal = tuple(float(x) for x in data["internal"])
        terminal = tuple(float(x) for x in data["terminal"])
        return cls(internal=internal, terminal=terminal)  # type: ignore[arg-type]

    @classmethod
    def from_metadata_json(cls, payload: str) -> "DualBiasConfig":
        return cls.from_dict(json.loads(payload))


def decode_gap_logits(
    logits: np.ndarray,
    legal_mask: Sequence[bool] | np.ndarray,
    terminal_gap: int,
    bias: DualBiasConfig | None = None,
) -> list[int]:
    """Decode per-gap 4-class logits ``shape=(N, 4)`` into label IDs."""
    arr = np.asarray(logits, dtype=np.float32)
    if arr.ndim != 2 or arr.shape[1] != NUM_CLASSES:
        raise ValueError(f"Expected logits shape (N, {NUM_CLASSES}), got {arr.shape}")
    n = arr.shape[0]
    mask = np.asarray(legal_mask, dtype=bool)
    if mask.shape != (n,):
        raise ValueError(f"Expected legal_mask shape ({n},), got {mask.shape}")
    if n == 0:
        return []

    cfg = DualBiasConfig() if bias is None else bias
    adjusted = arr - cfg.internal_array()[None, :]
    if 0 <= terminal_gap < n:
        adjusted[terminal_gap] = arr[terminal_gap] - cfg.terminal_array()

    preds = np.argmax(adjusted, axis=1).astype(np.int64)
    preds[~mask] = KEEP
    return preds.tolist()


def map_firered_5class_logits(
    logits_5: np.ndarray,
    *,
    keep_idx: int = 0,
    comma_idx: int = 1,
    period_idx: int = 2,
    question_idx: int = 3,
    exclamation_idx: int = 4,
    mode: str = "logsumexp",
) -> np.ndarray:
    """Collapse 5-class FireRedPunc logits into SayIn's 4-class space by merging
    exclamation ``！`` into period ``。``.

    Always verify ``*_idx`` against the actual FireRedPunc label map before
    offline distillation.

    ``mode="logsumexp"`` preserves exact post-softmax probability mass:
        softmax(out)[PERIOD] == softmax(in)[period_idx] + softmax(in)[exclamation_idx]
    """
    arr = np.asarray(logits_5, dtype=np.float32)
    if arr.shape[-1] != 5:
        raise ValueError(f"Expected last dim 5, got shape {arr.shape}")

    p_logit = arr[..., period_idx]
    e_logit = arr[..., exclamation_idx]
    if mode == "logsumexp":
        m = np.maximum(p_logit, e_logit)
        merged_period = m + np.log(np.exp(p_logit - m) + np.exp(e_logit - m))
    elif mode == "max":
        merged_period = np.maximum(p_logit, e_logit)
    else:
        raise ValueError(f"Unknown merge mode {mode!r}; expected 'logsumexp' or 'max'")

    return np.stack(
        [
            arr[..., keep_idx],
            arr[..., comma_idx],
            merged_period,
            arr[..., question_idx],
        ],
        axis=-1,
    )


# ---------------------------------------------------------------------------
# Fast dev-set evaluation & coordinate-descent dual-bias calibration
# ---------------------------------------------------------------------------

@dataclass(frozen=True)
class CalibrationSample:
    """Precomputed sample for fast bias sweep/calibration."""

    logits: np.ndarray  # shape (N, 4)
    legal_mask: np.ndarray  # shape (N,), bool
    terminal_gap: int
    gold_labels: np.ndarray  # shape (N,), int
    is_keep_sample: bool


@dataclass(frozen=True)
class CalibrationMetrics:
    keep_total: int
    keep_fp: int
    keep_fp_rate: float
    punct_total: int
    punct_exact: int
    punct_exact_rate: float
    comma_tp: int
    comma_pred: int
    comma_ref: int
    comma_f1: float
    terminal_tp: int
    terminal_pred: int
    terminal_ref: int
    terminal_f1: float
    micro_f1: float
    objective: float


def _f1(tp: int, pred: int, ref: int) -> float:
    if tp == 0:
        return 0.0
    return 2.0 * tp / (pred + ref)


def evaluate_bias(
    samples: Sequence[CalibrationSample],
    bias: DualBiasConfig,
    *,
    w_comma_f1: float = 0.45,
    w_terminal_f1: float = 0.25,
    w_punct_exact: float = 0.30,
) -> CalibrationMetrics:
    """Evaluate a ``DualBiasConfig`` on precomputed ``CalibrationSample`` items."""
    keep_total = 0
    keep_fp = 0
    punct_total = 0
    punct_exact = 0

    comma_tp = comma_pred = comma_ref = 0
    term_tp = term_pred = term_ref = 0
    micro_tp = micro_pred = micro_ref = 0

    b_in = bias.internal_array()
    b_end = bias.terminal_array()

    for s in samples:
        n = s.logits.shape[0]
        if n == 0:
            if s.is_keep_sample:
                keep_total += 1
            continue

        adj = s.logits - b_in[None, :]
        if 0 <= s.terminal_gap < n:
            adj[s.terminal_gap] = s.logits[s.terminal_gap] - b_end
        preds = np.argmax(adj, axis=1)
        preds[~s.legal_mask] = KEEP

        gold = s.gold_labels
        if s.is_keep_sample:
            keep_total += 1
            if np.any(preds != KEEP):
                keep_fp += 1
        else:
            punct_total += 1
            if np.array_equal(preds, gold):
                punct_exact += 1

        # Token-level F1 across ALL samples (so FPs on KEEP samples penalize precision).
        p_c = preds == COMMA
        g_c = gold == COMMA
        comma_tp += int(np.sum(p_c & g_c))
        comma_pred += int(np.sum(p_c))
        comma_ref += int(np.sum(g_c))

        p_t = (preds == PERIOD) | (preds == QUESTION)
        g_t = (gold == PERIOD) | (gold == QUESTION)
        term_tp += int(np.sum((preds == gold) & g_t))
        term_pred += int(np.sum(p_t))
        term_ref += int(np.sum(g_t))

        p_any = preds != KEEP
        g_any = gold != KEEP
        micro_tp += int(np.sum((preds == gold) & g_any))
        micro_pred += int(np.sum(p_any))
        micro_ref += int(np.sum(g_any))

    keep_fp_rate = (keep_fp / keep_total) if keep_total > 0 else 0.0
    punct_exact_rate = (punct_exact / punct_total) if punct_total > 0 else 0.0
    c_f1 = _f1(comma_tp, comma_pred, comma_ref)
    t_f1 = _f1(term_tp, term_pred, term_ref)
    m_f1 = _f1(micro_tp, micro_pred, micro_ref)
    obj = w_comma_f1 * c_f1 + w_terminal_f1 * t_f1 + w_punct_exact * punct_exact_rate

    return CalibrationMetrics(
        keep_total=keep_total,
        keep_fp=keep_fp,
        keep_fp_rate=keep_fp_rate,
        punct_total=punct_total,
        punct_exact=punct_exact,
        punct_exact_rate=punct_exact_rate,
        comma_tp=comma_tp,
        comma_pred=comma_pred,
        comma_ref=comma_ref,
        comma_f1=c_f1,
        terminal_tp=term_tp,
        terminal_pred=term_pred,
        terminal_ref=term_ref,
        terminal_f1=t_f1,
        micro_f1=m_f1,
        objective=obj,
    )


@dataclass(frozen=True)
class CalibrationResult:
    bias: DualBiasConfig
    metrics: CalibrationMetrics
    constraint_satisfied: bool
    baseline_metrics: CalibrationMetrics


def calibrate_dual_bias(
    samples: Sequence[CalibrationSample],
    *,
    max_keep_fp_rate: float = 0.10,
    coarse_grid: Sequence[float] | None = None,
    fine_step: float = 0.1,
    fine_radius: float = 0.6,
    rounds: int = 3,
    w_comma_f1: float = 0.45,
    w_terminal_f1: float = 0.25,
    w_punct_exact: float = 0.30,
) -> CalibrationResult:
    """Coordinate-descent calibration of the 6 dual-bias parameters.

    First searches a coarse uniform terminal/internal shift to enter the
    feasible region (``keep_fp_rate <= max_keep_fp_rate``), then runs
    coordinate descent over all 6 parameters (coarse then fine).
    """
    if not samples:
        raise ValueError("samples must not be empty")

    grid = (
        list(np.round(np.linspace(-2.5, 6.0, 18), 2))
        if coarse_grid is None
        else [float(x) for x in coarse_grid]
    )

    def _eval(vec: list[float]) -> CalibrationMetrics:
        return evaluate_bias(
            samples,
            DualBiasConfig.from_six(*vec),
            w_comma_f1=w_comma_f1,
            w_terminal_f1=w_terminal_f1,
            w_punct_exact=w_punct_exact,
        )

    def _l2(vec: Sequence[float]) -> float:
        return sum(x * x for x in vec)

    def _better(
        cand: CalibrationMetrics,
        cand_vec: Sequence[float],
        best: CalibrationMetrics,
        best_vec: Sequence[float],
    ) -> bool:
        c_ok = cand.keep_fp_rate <= max_keep_fp_rate + 1e-12
        b_ok = best.keep_fp_rate <= max_keep_fp_rate + 1e-12
        if c_ok and not b_ok:
            return True
        if b_ok and not c_ok:
            return False
        if c_ok and b_ok:
            if abs(cand.objective - best.objective) > 1e-9:
                return cand.objective > best.objective
            if abs(cand.keep_fp_rate - best.keep_fp_rate) > 1e-9:
                return cand.keep_fp_rate < best.keep_fp_rate
            return _l2(cand_vec) < _l2(best_vec) - 1e-9
        # Neither feasible yet: minimize KEEP FP rate first, tie-break by objective then L2.
        if abs(cand.keep_fp_rate - best.keep_fp_rate) > 1e-9:
            return cand.keep_fp_rate < best.keep_fp_rate
        if abs(cand.objective - best.objective) > 1e-9:
            return cand.objective > best.objective
        return _l2(cand_vec) < _l2(best_vec) - 1e-9

    baseline_metrics = _eval([0.0] * 6)
    best_vec = [0.0] * 6
    best_metrics = baseline_metrics

    # Stage 1: 2D warm-start (shared internal shift vs shared terminal shift).
    warm_in = [-1.5, -0.5, 0.0, 0.5, 1.5, 3.0]
    warm_end = [-0.5, 0.0, 1.0, 2.0, 3.0, 4.5, 6.0, 8.0]
    for s_in in warm_in:
        for s_end in warm_end:
            vec = [s_in, s_in, s_in, s_end, s_end, s_end]
            m = _eval(vec)
            if _better(m, vec, best_metrics, best_vec):
                best_vec = vec
                best_metrics = m

    # Stage 2: Coarse coordinate descent over the 6 individual biases.
    # Optimize terminal biases first since they dominate KEEP FP control.
    order = (4, 5, 3, 1, 2, 0)
    for _ in range(rounds):
        improved = False
        for dim in order:
            cur_val = best_vec[dim]
            for val in grid:
                if val == cur_val:
                    continue
                cand_vec = list(best_vec)
                cand_vec[dim] = val
                m = _eval(cand_vec)
                if _better(m, cand_vec, best_metrics, best_vec):
                    best_vec = cand_vec
                    best_metrics = m
                    cur_val = val
                    improved = True
        if not improved:
            break

    # Stage 3: Fine local refinement around the coarse optimum.
    if fine_step > 0 and fine_radius > 0:
        steps = max(1, int(round(fine_radius / fine_step)))
        offsets = [round(k * fine_step, 4) for k in range(-steps, steps + 1) if k != 0]
        for dim in order:
            base = best_vec[dim]
            for delta in offsets:
                cand_vec = list(best_vec)
                cand_vec[dim] = round(base + delta, 4)
                m = _eval(cand_vec)
                if _better(m, cand_vec, best_metrics, best_vec):
                    best_vec = cand_vec
                    best_metrics = m

    return CalibrationResult(
        bias=DualBiasConfig.from_six(*best_vec),
        metrics=best_metrics,
        constraint_satisfied=best_metrics.keep_fp_rate <= max_keep_fp_rate + 1e-12,
        baseline_metrics=baseline_metrics,
    )
