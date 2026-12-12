"""Unit tests for decoder.py (monotonicity, no argmax lock-in, FireRed merge, calibration)."""

from __future__ import annotations

import numpy as np
import pytest

from alignment import COMMA, KEEP, PERIOD, QUESTION
from decoder import (
    CalibrationSample,
    DualBiasConfig,
    calibrate_dual_bias,
    decode_gap_logits,
    evaluate_bias,
    map_firered_5class_logits,
)


def test_negative_bias_recovers_comma_when_keep_wins_raw_argmax() -> None:
    """Directly verifies the legacy post-argmax lock-in bug is eliminated."""
    logits = np.array(
        [
            [1.0, 0.9, -2.0, -2.0],  # KEEP wins raw argmax by 0.1
            [1.5, -1.0, 2.0, -2.0],  # terminal PERIOD
        ],
        dtype=np.float32,
    )
    legal = [True, True]
    raw = decode_gap_logits(logits, legal, terminal_gap=1, bias=DualBiasConfig())
    assert raw == [KEEP, PERIOD]

    boosted = decode_gap_logits(
        logits, legal, terminal_gap=1, bias=DualBiasConfig.from_six(in_comma=-0.2)
    )
    assert boosted == [COMMA, PERIOD]


def test_internal_comma_bias_is_strictly_monotonic() -> None:
    rng = np.random.default_rng(2026)
    logits = rng.normal(size=(200, 4)).astype(np.float32)
    legal = [True] * 200
    prev_count = -1
    # Sweep from high bias (+4.0) down to negative bias (-4.0): count must only grow.
    for b in np.linspace(4.0, -4.0, 33):
        preds = decode_gap_logits(
            logits, legal, terminal_gap=199, bias=DualBiasConfig.from_six(in_comma=float(b))
        )
        cnt = sum(1 for p in preds[:-1] if p == COMMA)
        assert cnt >= prev_count, f"Non-monotonic comma count at b={b}: {cnt} < {prev_count}"
        prev_count = cnt


def test_terminal_and_internal_biases_are_decoupled() -> None:
    logits = np.array(
        [
            [0.0, 0.0, 1.5, 0.0],  # internal PERIOD candidate
            [0.0, 0.0, 1.5, 0.0],  # terminal PERIOD candidate
            [0.0, 0.0, 9.9, 0.0],  # trailing space (illegal)
        ],
        dtype=np.float32,
    )
    legal = [True, True, False]
    bias = DualBiasConfig.from_six(end_period=2.0)  # suppress terminal PERIOD only
    preds = decode_gap_logits(logits, legal, terminal_gap=1, bias=bias)
    assert preds == [PERIOD, KEEP, KEEP]


def test_illegal_positions_always_stay_keep() -> None:
    logits = np.array([[0.0, 100.0, 50.0, 50.0]], dtype=np.float32)
    bias = DualBiasConfig.from_six(in_comma=-100.0, end_comma=-100.0)
    assert decode_gap_logits(logits, [False], terminal_gap=0, bias=bias) == [KEEP]


def test_firered_5class_logsumexp_preserves_softmax_mass() -> None:
    rng = np.random.default_rng(7)
    logits_5 = rng.normal(size=(16, 5)).astype(np.float32)
    logits_4 = map_firered_5class_logits(logits_5, mode="logsumexp")

    def _softmax(x: np.ndarray) -> np.ndarray:
        e = np.exp(x - np.max(x, axis=-1, keepdims=True))
        return e / np.sum(e, axis=-1, keepdims=True)

    p5 = _softmax(logits_5)
    p4 = _softmax(logits_4)
    np.testing.assert_allclose(p4[:, KEEP], p5[:, 0], atol=1e-6)
    np.testing.assert_allclose(p4[:, COMMA], p5[:, 1], atol=1e-6)
    np.testing.assert_allclose(p4[:, PERIOD], p5[:, 2] + p5[:, 4], atol=1e-6)
    np.testing.assert_allclose(p4[:, QUESTION], p5[:, 3], atol=1e-6)


def test_dual_bias_metadata_round_trip_and_validation() -> None:
    cfg = DualBiasConfig.from_six(-0.3, 0.2, 0.1, 1.5, 2.4, 1.8)
    restored = DualBiasConfig.from_metadata_json(cfg.to_metadata_json())
    assert restored == cfg

    with pytest.raises(ValueError):
        DualBiasConfig(internal=(0.1, 0.0, 0.0, 0.0))


def test_calibrate_dual_bias_suppresses_terminal_keep_fps() -> None:
    """Simulate a FireRed-like model: strong internal commas, moderate terminal
    period margin on KEEP samples (1.2), strong terminal period margin on real
    sentences (4.5).
    """
    samples: list[CalibrationSample] = []

    # 20 KEEP samples with terminal PERIOD over-confidence (logit diff = +1.2).
    for _ in range(20):
        logits = np.array(
            [
                [3.0, -1.0, -2.0, -2.0],
                [3.0, -1.0, -2.0, -2.0],
                [0.0, -2.0, 1.2, -2.0],  # FP period if b_end == 0
            ],
            dtype=np.float32,
        )
        samples.append(
            CalibrationSample(
                logits=logits,
                legal_mask=np.array([True, True, True]),
                terminal_gap=2,
                gold_labels=np.array([KEEP, KEEP, KEEP]),
                is_keep_sample=True,
            )
        )

    # 20 punctuated samples needing an internal comma (slight margin -0.2) + terminal period (+4.5).
    for _ in range(20):
        logits = np.array(
            [
                [3.0, -2.0, -2.0, -2.0],
                [1.0, 0.8, -2.0, -2.0],  # missed comma unless b_in[COMMA] < -0.2
                [0.0, -2.0, 4.5, -2.0],  # confident period
            ],
            dtype=np.float32,
        )
        samples.append(
            CalibrationSample(
                logits=logits,
                legal_mask=np.array([True, True, True]),
                terminal_gap=2,
                gold_labels=np.array([KEEP, COMMA, PERIOD]),
                is_keep_sample=False,
            )
        )

    raw = evaluate_bias(samples, DualBiasConfig())
    assert raw.keep_fp_rate == 1.0
    assert raw.comma_f1 == 0.0

    res = calibrate_dual_bias(samples, max_keep_fp_rate=0.05)
    assert res.constraint_satisfied is True
    assert res.metrics.keep_fp == 0
    assert res.metrics.comma_f1 == 1.0
    assert res.metrics.punct_exact == 20
