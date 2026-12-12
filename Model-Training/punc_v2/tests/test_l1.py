import random

import numpy as np
import pytest

from alignment import COMMA, KEEP, PERIOD, QUESTION, compute_legal_gap_mask
from decoder import DualBiasConfig, decode_gap_logits
from l1 import (
    IGNORE,
    DedupIndex,
    Encoder,
    SimParams,
    gap_logits,
    gold_pair,
    make_example,
    normalize_gold,
    simulate_xasr,
    token_windows,
    truncate,
)


@pytest.mark.parametrize("raw, gold", [
    ("“你好！”他说：“走吧。”", "你好。他说，走吧。"),
    ("真的吗?", "真的吗？"),
    ("《三体》的作者是谁？", "三体的作者是谁？"),
    ("等一下……", "等一下。"),
    ("等一下……然后呢？", "等一下，然后呢？"),
    ("苹果、香蕉；还有梨。", "苹果、香蕉，还有梨。"),
    ("好！！！", "好。"),
    ("使用 Python 3.12 运行。", "使用Python 3.12运行。"),
    ("ＡＢＣ１２３是代号。", "ABC123是代号。"),
])
def test_normalize_gold(raw, gold):
    assert normalize_gold(raw) == gold


def test_gold_pair_keep_only_kinds():
    assert gold_pair("git status", "command") == ("git status", [KEEP] * 10)
    bare, labels = gold_pair("你好，世界。", "full")
    assert bare == "你好世界"
    assert labels == [KEEP, COMMA, KEEP, PERIOD]


def _strip_inserted(text, src):
    return "".join(ch for ch, s in zip(text, src) if s >= 0)


def test_simulation_is_non_destructive_and_ignores_inserted_gaps():
    bare, gold = gold_pair("我们先去吃饭，然后去看电影。你觉得怎么样？好的，就这样。", "full")
    teacher = np.zeros((len(bare), 4), dtype=np.float32)
    teacher[:, COMMA] = 3.0  # high false-comma pressure
    rng = random.Random(0)
    for _ in range(200):
        text, src = simulate_xasr(bare, gold, teacher, rng, SimParams())
        assert _strip_inserted(text, src) == bare
        assert all(ch in "，。？" for ch, s in zip(text, src) if s < 0)
        ex = make_example(bare, gold, teacher, "full", random.Random(rng.random()), SimParams())
        legal = compute_legal_gap_mask(ex.text)
        for j, ch in enumerate(ex.text):
            nxt = ex.text[j + 1] if j + 1 < len(ex.text) else ""
            if ch in "，。？" or (nxt and nxt in "，。？"):
                assert ex.gap_labels[j] == IGNORE and not ex.gap_kl[j]
            if not legal[j]:
                assert ex.gap_labels[j] == IGNORE


def test_simulation_rates_follow_params():
    bare, gold = gold_pair("一二三，四五六，七八九，十一二，十三四。", "full")
    rng = random.Random(1)
    kept = sum(simulate_xasr(bare, gold, None, rng, SimParams(keep_comma=0.8))[0].count("，") for _ in range(2000))
    assert 0.77 < kept / 8000 < 0.83


def test_kl_mask_for_trunc_phrase_command():
    bare, gold = gold_pair("如果没有其他问题的话", "trunc")
    teacher = np.zeros((len(bare), 4), dtype=np.float32)
    ex = make_example(bare, gold, teacher, "trunc", random.Random(0), SimParams(keep_end=1.0))
    assert ex.gap_labels[-1] == KEEP and not ex.gap_kl[-1]
    assert any(ex.gap_kl[:-1])
    for kind in ("phrase", "command"):
        ex = make_example("当前设备的连接状态", [KEEP] * 9, None, kind, None, SimParams())
        assert ex.gap_labels == [KEEP] * 9 and not any(ex.gap_kl)


def test_missing_teacher_rows_are_not_distilled():
    bare, gold = gold_pair("你好世界", "full")
    teacher = np.zeros((4, 4), dtype=np.float32)
    teacher[1] = [0, -1e4, -1e4, -1e4]  # no token ends at gap 1
    ex = make_example(bare, gold, teacher, "full", None, SimParams())
    assert not ex.gap_kl[1] and ex.gap_kl[0]


def test_truncate_cuts_inside_a_clause():
    rng = random.Random(3)
    for _ in range(50):
        t = truncate("我们明天早上一起去公园散步吧，顺便买点早餐回来。", rng)
        assert t and t[-1] not in "，。？"
        assert "我们明天早上一起去公园散步吧，顺便买点早餐回来。".startswith(t)


def test_dedup_index_matches_near_duplicates():
    index = DedupIndex(["今天天气很好，我们去公园吧。"])
    assert index.hits("今天天气很好我们去公园吧")
    assert not index.hits("明天要下雨，记得带伞。")


def test_comma_bias_monotonic():
    rng = np.random.default_rng(0)
    logits = rng.normal(size=(40, 4)).astype(np.float32)
    legal = [True] * 40
    counts = []
    for b in (2.0, 1.0, 0.0, -1.0, -2.0):
        labels = decode_gap_logits(logits, legal, 39, DualBiasConfig.from_six(b, 0, 0, 0, 0, 0))
        counts.append(sum(1 for x in labels[:39] if x == COMMA))
    assert counts == sorted(counts)
    assert QUESTION >= PERIOD  # class ids are stable for the exported head


@pytest.mark.parametrize("raw, gold", [
    ("营业时间8：00-18：30。", "营业时间8:00-18:30。"),
    ("吉莉安.弗琳写的。", "吉莉安·弗琳写的。"),
])
def test_normalize_gold_keeps_times_and_name_dots(raw, gold):
    assert normalize_gold(raw) == gold


@pytest.mark.parametrize("n, width", [(5, 8), (8, 8), (9, 8), (31, 8), (512, 254)])
def test_token_windows_own_every_token_once(n, width):
    wins = token_windows(n, width)
    owned = sorted(j for _, own in wins for j in own)
    assert owned == list(range(n))
    for s, own in wins:
        assert all(s <= j < s + width for j in own)
    assert n - 1 in wins[-1][1]
    if n > width:  # a window never cuts a token's right context below a quarter window
        assert all(s + width == n or s + width - 1 - j >= width // 4 for s, own in wins for j in own)


def test_windowed_gap_logits_match_full_for_position_free_model():
    encoder = Encoder()
    text = "我们先去吃饭，然后去看电影。Python 3.12 你觉得怎么样？好的就这样" * 3

    def forward(ids, mask):  # depends on the token only, so windows must not change it
        return np.stack([ids % 7, ids % 5, ids % 3, ids % 2], axis=-1).astype(np.float32) * mask[..., None]

    full = gap_logits(forward, encoder, [text], width=10_000)[0]
    for width in (8, 9, 30):
        np.testing.assert_array_equal(gap_logits(forward, encoder, [text], width=width)[0], full)
