"""Unit tests for alignment.py (invariants, protected spans, UTF-16, offsets, KL mask)."""

from __future__ import annotations

import random
import pytest

from alignment import (
    COMMA,
    KEEP,
    PERIOD,
    QUESTION,
    apply_gap_labels,
    build_kl_mask,
    codepoint_to_utf16_offsets,
    compute_legal_gap_mask,
    extract_gap_labels,
    find_protected_spans,
    find_terminal_gap,
    map_offsets_to_gaps,
    project_gap_labels_to_tokens,
    scatter_token_preds_to_gaps,
    strip_target_punctuation,
    truncate_utf16_safe,
    utf16_length,
    verify_non_destructive,
)


def _assert_interior_locked(text: str, substring: str) -> None:
    mask = compute_legal_gap_mask(text)
    start = text.index(substring)
    end = start + len(substring)
    for g in range(start, end - 1):
        assert mask[g] is False, (
            f"Expected interior gap {g} (after {text[g]!r}) inside {substring!r} to be locked"
        )


@pytest.mark.parametrize(
    "text,protected",
    [
        (r"打开C:\Users\dev\app.kt然后重启", r"C:\Users\dev\app.kt"),
        ("查看 /usr/local/bin/python 是否存在", "/usr/local/bin/python"),
        ("配置文件在 ./config/dev.yaml 里", "./config/dev.yaml"),
        ("上级目录 ../docs/plan.md 已更新", "../docs/plan.md"),
        ("访问 https://example.com/a/b?x=1&y=2 查看详情", "https://example.com/a/b?x=1&y=2"),
        ("发邮件到 dev.team@sayin.app 联系我们", "dev.team@sayin.app"),
        ("升级到v1.13.5版本", "v1.13.5"),
        ("当前环境是2.5.1+cu124没问题", "2.5.1+cu124"),
        ("圆周率大约是3.14159吧", "3.14159"),
        ("命中率提升到了92.5%左右", "92.5%"),
        ("共处理了1,234,567条样本", "1,234,567"),
        ("日期是2026-12-07时间14:30", "2026-12-07"),
        ("日期是2026-12-07时间14:30", "14:30"),
        ("入口在PunctuationRestorer.kt里面", "PunctuationRestorer.kt"),
        ("模型文件model.int8.onnx只有72兆", "model.int8.onnx"),
        ("调用std::vector和ptr->next", "std::vector"),
        ("调用std::vector和ptr->next", "ptr->next"),
        ("变量名是max_keep_fp_rate", "max_keep_fp_rate"),
        ("运行 git commit -m 然后推送", "git commit -m"),
        ("加上参数 --comma-weights=4 重跑", "--comma-weights=4"),
        ("内联代码 `a, b = 1, 2` 不要动", "`a, b = 1, 2`"),
        ("使用ct-transformer和sherpa-onnx", "ct-transformer"),
        ("I don't think SayIn breaks words", "don't"),
    ],
)
def test_protected_span_interiors_are_locked(text: str, protected: str) -> None:
    _assert_interior_locked(text, protected)


def test_gap_immediately_after_protected_span_is_legal() -> None:
    text = "请打开config.json然后修改它"
    mask = compute_legal_gap_mask(text)
    end_gap = text.index("config.json") + len("config.json") - 1
    assert mask[end_gap] is True
    labels = [KEEP] * len(text)
    labels[end_gap] = COMMA
    assert apply_gap_labels(text, labels, mask) == "请打开config.json，然后修改它"


def test_url_trailing_punctuation_not_swallowed() -> None:
    text = "见 https://example.com/path。"
    spans = find_protected_spans(text)
    assert any(text[s.start : s.end] == "https://example.com/path" for s in spans)


def test_existing_punctuation_and_brackets_prevent_duplicates() -> None:
    text = "你好，世界 （测试） 真的吗？"
    mask = compute_legal_gap_mask(text)
    # Right before existing comma ('好') and right on comma ('，') must be illegal.
    assert mask[text.index("好")] is False
    assert mask[text.index("，")] is False
    # After opening bracket and before closing bracket must be illegal.
    assert mask[text.index("（")] is False
    assert mask[text.index("试")] is False
    # After closing bracket IS legal.
    assert mask[text.index("）")] is True
    # Before existing question mark ('吗') and on '？' must be illegal.
    assert mask[text.index("吗")] is False
    assert mask[text.index("？")] is False


def test_space_before_existing_punctuation_is_blocked() -> None:
    text = "你好 ，世界"
    mask = compute_legal_gap_mask(text)
    assert mask[text.index("好")] is False
    assert mask[text.index(" ")] is False


def test_extract_and_apply_round_trip_with_partial_punct() -> None:
    src = "今天天气不错，我们去公园吧 你觉得呢"
    tgt = "今天天气不错，我们去公园吧， 你觉得呢？"
    mask = compute_legal_gap_mask(src)
    res = extract_gap_labels(src, tgt, legal_mask=mask, reject_illegal_gaps=True)
    assert res.ok
    rebuilt = apply_gap_labels(src, res.labels, mask)
    assert rebuilt == tgt
    assert verify_non_destructive(src, rebuilt)


def test_extract_round_trip_with_emoji_and_newlines() -> None:
    src = "太棒了😀\n明天继续🚀"
    tgt = "太棒了😀，\n明天继续🚀。"
    res = extract_gap_labels(src, tgt)
    assert res.ok
    assert apply_gap_labels(src, res.labels) == tgt
    assert verify_non_destructive(src, tgt)


@pytest.mark.parametrize(
    "src,tgt,expected_reason",
    [
        ("你好", "，你好", "leading_punctuation"),
        ("你好", "你好，，", "duplicate_punctuation"),
        ("你好世界", "你好！世界", "text_mismatch"),
        ("你好世界", "你好世", "source_deleted"),
        ("你好 世界", "你好 ，世界", "punct_after_whitespace"),
    ],
)
def test_extract_rejects_invalid_alignments(src: str, tgt: str, expected_reason: str) -> None:
    res = extract_gap_labels(src, tgt, strict_whitespace=True)
    assert not res.ok
    assert res.reason == expected_reason


def test_extract_rejects_illegal_protected_insertion() -> None:
    src = "打开app.kt"
    tgt = "打开app，.kt"
    mask = compute_legal_gap_mask(src)
    res = extract_gap_labels(src, tgt, legal_mask=mask, reject_illegal_gaps=True)
    assert not res.ok
    assert res.reason == "illegal_gap_insertion"


def test_strip_target_punctuation_preserves_protected_dots_and_partial_keep() -> None:
    clean = "版本v1.13.5已发布，下载https://a.b/c.zip，测试通过！"
    src, labels = strip_target_punctuation(clean, keep_ratio=0.0)
    assert src == "版本v1.13.5已发布下载https://a.b/c.zip测试通过"
    assert apply_gap_labels(src, labels) == "版本v1.13.5已发布，下载https://a.b/c.zip，测试通过。"

    # With keep_ratio=1.0, nothing is stripped and all labels are KEEP.
    src_full, labels_full = strip_target_punctuation(clean, keep_ratio=1.0, rng=random.Random(0))
    assert src_full == clean
    assert all(x == KEEP for x in labels_full)


def test_utf16_safe_truncation_never_splits_surrogate_pairs() -> None:
    # Each 😀 occupies 2 UTF-16 code units.
    s = "a😀b🚀"
    assert utf16_length(s) == 6
    assert codepoint_to_utf16_offsets(s) == [0, 1, 3, 4, 6]
    assert truncate_utf16_safe(s, 2) == "a"
    assert truncate_utf16_safe(s, 3) == "a😀"
    assert truncate_utf16_safe(s, 5) == "a😀b"
    assert truncate_utf16_safe(s, 6) == s
    # Validate 512 UTF-16 boundary with trailing emoji
    boundary = "中" * 511 + "😀"
    truncated = truncate_utf16_safe(boundary, 512)
    assert len(truncated) == 511
    assert utf16_length(truncated) == 511


def test_token_offset_projection_and_scatter_round_trip() -> None:
    text = "打开SayIn😀吧"
    # Simulate WordPiece tokens: [CLS], 打, 开, Say, ##In, [UNK](😀), 吧, [SEP]
    offsets = [(0, 0), (0, 1), (1, 2), (2, 5), (5, 7), (7, 8), (8, 9), (0, 0)]
    mask = compute_legal_gap_mask(text)
    gap_labels = [KEEP] * len(text)
    gap_labels[6] = COMMA  # after 'n' in SayIn
    gap_labels[8] = PERIOD  # after '吧'

    tok_labels, tok_to_gap = project_gap_labels_to_tokens(gap_labels, mask, offsets)
    assert tok_to_gap == [-1, 0, 1, 4, 6, 7, 8, -1]
    assert tok_labels[0] == -100
    assert tok_labels[3] == -100  # gap 4 ('y' inside SayIn) is illegal
    assert tok_labels[4] == COMMA
    assert tok_labels[6] == PERIOD
    assert tok_labels[7] == -100

    # Scatter back and reconstruct verbatim (including emoji [UNK]!).
    tok_preds = [x if x != -100 else KEEP for x in tok_labels]
    restored_gaps = scatter_token_preds_to_gaps(tok_preds, tok_to_gap, len(text), mask)
    assert apply_gap_labels(text, restored_gaps, mask) == "打开SayIn，😀吧。"


def test_map_offsets_to_gaps_handles_duplicate_end() -> None:
    t2g = map_offsets_to_gaps([(0, 2), (1, 2)], text_length=2)
    assert t2g == [-1, 1]


def test_kl_mask_rules() -> None:
    text = "你好世界  "
    mask = compute_legal_gap_mask(text)
    term = find_terminal_gap(text)
    assert term == 3

    # Truncated fragment: only terminal gap KL masked off.
    kl_trunc = build_kl_mask(mask, term, is_truncated_end=True)
    assert kl_trunc[:3] == [True, True, True]
    assert kl_trunc[3] is False

    # Pure KEEP phrase: all KL masked off by default.
    kl_keep = build_kl_mask(mask, term, is_keep_only=True)
    assert kl_keep == [False] * len(text)

    # Pure KEEP phrase with terminal-only mask option.
    kl_keep_term = build_kl_mask(mask, term, is_keep_only=True, mask_all_for_keep=False)
    assert kl_keep_term[:3] == [True, True, True]
    assert kl_keep_term[3] is False


def test_extract_rejects_space_replaced_by_comma() -> None:
    # Replacing a whitespace character with a comma is destructive and must fail alignment.
    res = extract_gap_labels("我们去公园吧 你觉得呢", "我们去公园吧，你觉得呢")
    assert not res.ok
    assert res.reason == "text_mismatch"


def test_normal_english_prose_with_python_not_over_protected() -> None:
    text = "I use python to train models"
    mask = compute_legal_gap_mask(text)
    # Gap right after 'python' should stay legal so natural English prose is not locked.
    end_python = text.index("python") + len("python") - 1
    assert mask[end_python] is True
