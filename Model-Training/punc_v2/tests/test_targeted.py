import random
import re

import pytest

from alignment import KEEP, PERIOD, QUESTION, compute_legal_gap_mask
from l1 import IGNORE, SimParams, gold_pair, make_example, normalize_gold, usable
from targeted import ALT_VERBS, CONTENT, PARTICLES, WHEN, Slots, filler_part, probe_rows, targeted_samples

WHATS = ("question", "number")


@pytest.mark.parametrize("what", WHATS)
def test_every_gold_mark_sits_on_a_legal_gap(what):
    for row in targeted_samples(random.Random(7), what, 3000):
        text = row["text"]
        assert text == normalize_gold(text) and usable(text, need_end=True), text
        bare, gold = gold_pair(text, "full")
        legal = compute_legal_gap_mask(bare)
        assert all(legal[g] for g, lab in enumerate(gold) if lab != KEEP), text


def test_question_families_end_with_the_right_mark():
    rows = targeted_samples(random.Random(3), "question", 3000)
    for row in rows:
        for sentence in re.findall(r"[^。？]+[。？]", row["text"]):
            assert sentence[-2] not in PARTICLES, sentence
    # The first sentence decides the family; a paired second sentence may be of either polarity.
    single = [r for r in rows if r["text"].count("？") + r["text"].count("。") == 1]
    for row in single:
        family = row["source"].rsplit(":", 1)[1]
        want = QUESTION if family in ("direct", "shibushi", "shifou", "tag") else PERIOD
        assert gold_pair(row["text"], "full")[1][-1] == want, row["text"]
    controls = sum(gold_pair(r["text"], "full")[1][-1] == PERIOD for r in single)
    assert 0.3 < controls / len(single) < 0.6


def test_number_statements_end_with_a_number():
    for row in targeted_samples(random.Random(5), "number", 2000):
        last = row["text"].replace("？", "。").rstrip("。").split("。")[-1]
        assert any(ch.isdigit() for ch in last[-4:]), row["text"]


@pytest.mark.parametrize("what", WHATS)
def test_template_rows_learn_from_gold_only(what):
    rng = random.Random(0)
    for row in targeted_samples(random.Random(2), what, 300):
        assert row["kind"] == "template"
        bare, gold = gold_pair(row["text"], row["kind"])
        ex = make_example(bare, gold, None, row["kind"], random.Random(rng.random()), SimParams())
        assert not any(ex.gap_kl)
        plain = make_example(bare, gold, None, row["kind"], None, SimParams())
        assert plain.text == bare and plain.gap_labels == [lab if ok else IGNORE for lab, ok in
                                                           zip(gold, compute_legal_gap_mask(bare))]


def test_time_words_only_precede_eventive_predicates():
    texts = "\n".join(r["text"] for r in targeted_samples(random.Random(4), "question", 3000))
    whens = [w for w in WHEN if w]
    banned = [w + v for w in whens for v in CONTENT["vnotv"]]
    banned += [w + verb + alt for w in whens for verb in ALT_VERBS for alt in CONTENT["alt"]]
    assert not [b for b in banned if b in texts]
    assert any(w + "有没有" in texts for w in whens)


@pytest.mark.parametrize("what", WHATS)
def test_deterministic_per_seed(what):
    assert targeted_samples(random.Random(11), what, 200) == targeted_samples(random.Random(11), what, 200)
    assert targeted_samples(random.Random(11), what, 200) != targeted_samples(random.Random(12), what, 200)


def test_train_and_probe_fillers_are_disjoint_and_non_empty():
    train, probe = Slots(random.Random(0), "train"), Slots(random.Random(0), "probe")
    for name, values in CONTENT.items():
        assert train.content[name] and probe.content[name], name
        assert not set(train.content[name]) & set(probe.content[name])
        assert sorted(train.content[name] + probe.content[name]) == sorted(values)
    assert filler_part("来公司") == filler_part("来公司")


@pytest.mark.parametrize("what", WHATS)
def test_probe_rows_hold_out_the_final_mark(what):
    rows = probe_rows(what, 150)
    assert len({r["references"][0] for r in rows}) == 150
    for row in rows:
        gold = row["references"][0]
        assert gold[-1] in "。？" and row["input"] == gold[:-1]
    probe_text = "".join(r["references"][0] for r in rows)
    train_only = {v.split("|")[0] for name, vs in CONTENT.items() for v in vs if filler_part(v) == "train"}
    assert not [v for v in train_only if len(v) >= 4 and v in probe_text]
