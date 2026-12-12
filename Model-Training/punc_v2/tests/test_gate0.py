from __future__ import annotations

import json

import pytest

import gate0
from alignment import COMMA, KEEP, PERIOD, QUESTION


def test_skeleton_normalizes_marks_and_keeps_in_word_ascii_punctuation():
    chars, marks = gate0.punct_skeleton("版本 v1.2 好了, 对吗? 是的！")
    assert "".join(chars) == "版本v1.2好了对吗是的"
    assert marks == {8: COMMA, 10: QUESTION, 12: PERIOD}


def test_skeleton_ignores_other_punctuation_and_keeps_first_mark_per_gap():
    chars, marks = gate0.punct_skeleton("“你好”：，。世界")
    assert "".join(chars) == "你好世界"
    assert marks == {2: COMMA}


def test_end_and_mid_scoring_against_first_reference():
    row = gate0.score_row("今天天气很好我们出去玩", "今天天气很好，我们出去玩", ["今天天气很好，我们出去玩。"])
    assert (row["end_ref"], row["end_out"]) == (PERIOD, KEEP)
    assert row["tp"][COMMA] == 1 and row["fp"][COMMA] == 0 and row["fn"][COMMA] == 0
    assert row["exact"] is False and not row["rewritten"] and row["illegal_insertions"] == 0


def test_mid_false_positive_false_negative_and_alternative_exact_match():
    row = gate0.score_row("打开设置然后返回", "打开，设置然后返回。", ["打开设置，然后返回", "打开，设置然后返回。"])
    assert row["fp"][COMMA] == 1 and row["fn"][COMMA] == 1 and row["tp"][COMMA] == 0
    assert (row["end_ref"], row["end_out"]) == (KEEP, PERIOD)
    assert row["exact"] is True


def test_mid_scoring_survives_asr_character_errors():
    row = gate0.score_row("我明天去北经出差", "我明天去北经，出差", ["我明天去北京，出差"])
    assert row["tp"][COMMA] == 1 and row["unaligned"] == 0


def test_safety_counts_destructive_output_and_protected_insertions():
    assert gate0.score_row("abc", "abd", ["abc"])["rewritten"] is True
    row = gate0.score_row("支持图片视频音频", "支持图片视频、音频。", ["支持图片、视频、音频。"])
    assert not row["rewritten"] and row["foreign_marks"] == 1 and row["illegal_insertions"] == 0
    row = gate0.score_row("运行 v1.2.3 版本", "运行 v1，1.2.3 版本", ["运行 v1.2.3 版本"])
    assert row["illegal_insertions"] == 1


def test_rule_closes_sentences_and_respects_illegal_or_short_endings():
    assert gate0.rule_output("今天天气不错") == "今天天气不错。"
    assert gate0.rule_output("你吃饭了吗") == "你吃饭了吗？"
    assert gate0.rule_output("已经结束了。") == "已经结束了。"
    assert gate0.rule_output("打开 v1.2") == "打开 v1.2"
    assert gate0.rule_output("运行 ./gradlew") == "运行 ./gradlew"
    assert gate0.rule_output("我在用 Python") == "我在用 Python。"
    assert gate0.rule_output("好的", min_chars=3) == "好的"
    assert gate0.rule_output("") == ""


def test_firered_output_decodes_cached_gap_logits_with_end_bias():
    text = "你好世界"
    logits = [list(gate0.NO_PUNCT)] * 4
    logits = [logits[0], [0.0, 5.0, -1.0, -1.0], logits[2], [0.0, -1.0, 2.0, -1.0]]
    assert gate0.firered_output(text, logits, gate0.DualBiasConfig()) == "你好，世界。"
    biased = gate0.DualBiasConfig.from_six(end_period=3.0, end_question=3.0)
    assert gate0.firered_output(text, logits, biased) == "你好，世界"


def test_firered_cli_end_bias_suppresses_every_terminal_class(tmp_path):
    data, logits, out = tmp_path / "d.jsonl", tmp_path / "l.jsonl", tmp_path / "p.jsonl"
    _write(data, [{"id": "a", "group": "a", "input": "你好", "references": ["你好"]}])
    _write(logits, [{"id": "a", "input": "你好", "logits": [list(gate0.NO_PUNCT), [0.0, 9.0, 8.0, 7.0]]}])
    args = ["predict", "firered", "--data", str(data), "--logits", str(logits), "--out", str(out)]
    assert gate0.main(args + ["--end-bias", "8.5"]) == 0
    assert json.loads(out.read_text(encoding="utf-8"))["output"] == "你好，"
    assert gate0.main(args + ["--end-bias", "9.5"]) == 0
    assert json.loads(out.read_text(encoding="utf-8"))["output"] == "你好"


def _rows(name: str, n: int):
    return [{"end_ref": KEEP if i % 2 else PERIOD, "end_out": PERIOD, "tp": [0, i % 3, 0, 0],
             "fp": [0, 1, 0, 0], "fn": [0, 1, 0, 0], "unaligned": 0, "exact": False,
             "rewritten": False, "illegal_insertions": 0, "foreign_marks": 0} for i in range(n)]


def test_bootstrap_is_deterministic_and_paired_delta_of_identical_models_is_zero():
    rows = _rows("a", 12)
    groups = [f"g{i // 2}" for i in range(12)]
    first = gate0.bootstrap({"base": rows, "same": rows}, groups, "base", 200, 7)
    second = gate0.bootstrap({"base": rows, "same": rows}, groups, "base", 200, 7)
    assert first == second
    assert first["groups"] == 6
    assert all(ci == [0.0, 0.0] for ci in first["delta_ci95"]["same"].values())


def test_headline_keep_false_add_rate():
    h = gate0.headline(_rows("a", 4))
    assert h["end_keep_false_add"] == 1.0 and h["end_accuracy"] == 0.5


def _write(path, rows):
    path.write_text("\n".join(json.dumps(r, ensure_ascii=False) for r in rows) + "\n", encoding="utf-8")


def test_score_cli_checks_ids_and_inputs(tmp_path):
    data = tmp_path / "d.jsonl"
    _write(data, [{"id": "a", "group": "a", "input": "你好", "references": ["你好。"]}])
    good, bad = tmp_path / "p.jsonl", tmp_path / "bad.jsonl"
    _write(good, [{"id": "a", "input": "你好", "output": "你好。"}])
    _write(bad, [{"id": "a", "input": "您好", "output": "您好。"}])
    out = tmp_path / "r.json"
    assert gate0.main(["score", "--data", str(data), "--pred", f"x={good}", "--out", str(out), "--samples", "10"]) == 0
    assert json.loads(out.read_text(encoding="utf-8"))["models"]["x"]["headline"]["exact"] == 1.0
    with pytest.raises(ValueError):
        gate0.main(["score", "--data", str(data), "--pred", f"x={bad}", "--out", str(out)])


def test_freeze_detects_group_and_near_duplicate_leaks(tmp_path):
    a, b, c = tmp_path / "a.jsonl", tmp_path / "b.jsonl", tmp_path / "c.jsonl"
    _write(a, [{"id": "1", "group": "s1", "input": "今天我们去公园散步吧"}])
    _write(b, [{"id": "2", "group": "s2", "input": "今天我们去公园散步，吧。"}])
    _write(c, [{"id": "3", "group": "s1", "input": "完全不同的一句话"}])
    out = tmp_path / "m.json"
    assert gate0.main(["freeze", "--split", f"a={a}", "--split", f"b={b}", "--split", f"c={c}",
                       "--fail-on-leak", "--out", str(out)]) == 2
    report = json.loads(out.read_text(encoding="utf-8"))
    assert report["group_leak_count"] == 1 and report["text_leak_count"] == 1
    assert gate0.main(["freeze", "--split", f"b={b}", "--split", f"c={c}", "--fail-on-leak", "--out", str(out)]) == 0


def test_fleurs_tsv_groups_by_sentence_id_and_keeps_punctuated_reference(tmp_path):
    tsv = tmp_path / "dev.tsv"
    tsv.write_text("1636\ta.wav\t西班牙人开始了殖民时期。\t西 班 牙\t78720\tFEMALE\n"
                   "1636\tb.wav\t西班牙人开始了殖民时期。\t西 班 牙\t80000\tMALE\n"
                   "7\tc.wav\t\t\t1\tMALE\n", encoding="utf-8")
    rows = gate0.read_fleurs_tsv(tsv)
    assert set(rows) == {"a.wav", "b.wav"}
    assert rows["a.wav"] == {"group": "fleurs-1636", "references": ["西班牙人开始了殖民时期。"]}
    assert rows["a.wav"]["group"] == rows["b.wav"]["group"]


def test_fleurs_items_stream_from_tar_and_skip_unlisted(tmp_path, monkeypatch):
    soundfile = pytest.importorskip("soundfile")
    import io
    import tarfile

    import numpy as np

    (tmp_path / "audio").mkdir()
    (tmp_path / "dev.tsv").write_text("9\tx.wav\t你好。\tn\t1\tF\n", encoding="utf-8")
    with tarfile.open(tmp_path / "audio/dev.tar.gz", "w:gz") as tar:
        for name in ("x.wav", "unlisted.wav"):
            buf = io.BytesIO()
            soundfile.write(buf, np.zeros(1600, dtype="float32"), 16000, format="WAV")
            info = tarfile.TarInfo(f"dev/{name}")
            info.size = buf.tell()
            buf.seek(0)
            tar.addfile(info, buf)
    monkeypatch.setattr(gate0, "FLEURS", tmp_path)
    items = list(gate0.fleurs_items(["dev"]))
    assert [row for row, _ in items] == [{"id": "fleurs-dev-x", "group": "fleurs-9", "references": ["你好。"],
                                          "source": "x-asr-replay:fleurs-dev"}]
    wav, rate = items[0][1]
    assert wav.shape == (1600,) and rate == 16000


def test_build_rejects_unknown_sets(tmp_path):
    with pytest.raises(ValueError):
        gate0.main(["build", "--out-dir", str(tmp_path), "--sets", "nope"])


CV_HEADER = "client_id\tpath\tsentence_id\tsentence\tsentence_domain\tup_votes\tdown_votes\n"


def cv_line(client: str, clip: int, sentence: str) -> str:
    return f"{client}\tcommon_voice_zh-CN_{clip}.mp3\tsid\t{sentence}\t\t2\t0\n"


def test_cv_tsv_keeps_terminated_sentences_grouped_by_speaker():
    data = (CV_HEADER + cv_line("a" * 40, 1, "今天天气很好。") + cv_line("a" * 40, 2, "普兰人口变化图示")
            + cv_line("b" * 40, 3, "你吃饭了吗？")).encode()
    rows = gate0.read_cv_tsv(data, "dev")
    assert [r["id"] for r in rows] == ["cv-dev-1", "cv-dev-3"]
    assert rows[0] == {"id": "cv-dev-1", "group": "cv-" + "a" * 16, "references": ["今天天气很好。"],
                       "source": "x-asr-replay:cv-dev", "clip": "common_voice_zh-CN_1.mp3"}


def test_select_cv_keeps_all_marked_rows_and_as_many_plain_rows():
    def row(i, text):
        return {"id": f"cv-dev-{i:02d}", "references": [text]}

    marked = [row(0, "好的，走吧。"), row(1, "你好吗？"), row(2, "第一句。第二句。")]
    plain = [row(i, "单句。") for i in range(3, 20)]
    picked = gate0.select_cv(marked + plain)
    assert len(picked) == 6 and all(r in picked for r in marked)
    assert [r["id"] for r in picked] == sorted(r["id"] for r in picked)
    assert picked == gate0.select_cv(plain + marked)  # deterministic regardless of input order


def test_extract_cv_copies_only_selected_clips_in_one_pass(tmp_path, monkeypatch):
    import io
    import tarfile

    archive = tmp_path / "cv.tar.gz"
    tsv = (CV_HEADER + cv_line("a" * 40, 1, "好的，走吧。") + cv_line("a" * 40, 2, "没有句末")).encode()
    with tarfile.open(archive, "w:gz") as tar:
        for name, data in (("cv/zh-CN/dev.tsv", tsv), ("cv/zh-CN/test.tsv", CV_HEADER.encode()),
                           ("cv/zh-CN/clips/common_voice_zh-CN_2.mp3", b"two"),
                           ("cv/zh-CN/clips/common_voice_zh-CN_1.mp3", b"one")):
            info = tarfile.TarInfo(name)
            info.size = len(data)
            tar.addfile(info, io.BytesIO(data))
    monkeypatch.setattr(gate0, "CV_ARCHIVE", archive)
    monkeypatch.setattr(gate0, "CV_CACHE", tmp_path / "cache")
    rows = gate0.extract_cv()
    assert [r["id"] for r in rows] == ["cv-dev-1"]
    assert sorted(p.name for p in (tmp_path / "cache/clips").iterdir()) == ["common_voice_zh-CN_1.mp3"]
    assert (tmp_path / "cache/clips/common_voice_zh-CN_1.mp3").read_bytes() == b"one"
    archive.unlink()
    assert gate0.extract_cv() == rows  # cached: archive not reopened
