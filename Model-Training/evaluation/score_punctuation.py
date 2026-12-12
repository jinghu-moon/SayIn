import argparse
import json
import re
from collections import Counter, defaultdict
from pathlib import Path


CORE = "，。？"
RARE = {
    "exclamation": "！",
    "colon": "：",
    "semicolon": "；",
    "enumeration": "、",
    "quotes": "“”",
    "parentheses": "（）",
    "dash": "——",
    "ellipsis": "……",
}
MARK = re.compile(r"——|……|[，。？！：；、“”（）]")
PROTECTED = re.compile(
    r"`[^`\n]+`|https?://[^\s，。？！：；、“”（）]+"
    r"|[A-Za-z]:\\[A-Za-z0-9_.\\-]+"
    r"|(?:[A-Za-z0-9_.-]+/)+[A-Za-z0-9_.-]+"
    r"|v?\d+(?:\.\d+)+(?:\:\d+)?|#[A-Fa-f0-9]{6}\b"
    r"|[A-Za-z0-9_-]+\.[A-Za-z][A-Za-z0-9]*(?:\.[A-Za-z][A-Za-z0-9]*)*"
    r"|[A-Za-z][A-Za-z0-9]*(?:[_-][A-Za-z0-9]+)+"
    r"|[A-Za-z][a-z0-9]+(?:[A-Z][A-Za-z0-9]+)+"
    r"|[A-Z][A-Z0-9]+"
)
CLOSERS = {"”": "“", "）": "（"}


def read_rows(path):
    rows = {}
    with path.open(encoding="utf-8-sig") as source:
        for number, line in enumerate(source, 1):
            row = json.loads(line)
            sample_id = row["id"]
            if sample_id in rows:
                raise ValueError(f"{path}:{number}: duplicate ID {sample_id}")
            rows[sample_id] = row
    return rows


def insertions(original, output):
    """Return ordered insertions at gaps indexed by the number of original characters."""
    marks = []
    position = 0
    offset = 0
    while offset < len(output):
        if position < len(original) and output[offset] == original[position]:
            position += 1
            offset += 1
            continue
        match = MARK.match(output, offset)
        if not match:
            return None
        marks.append((position, match.group()))
        offset = match.end()
    return marks if position == len(original) else None


def pairs(marks):
    stack = []
    complete = Counter()
    incomplete = 0
    for position, mark in marks:
        if mark in CLOSERS.values():
            stack.append((position, mark))
        elif mark in CLOSERS:
            if stack and stack[-1][1] == CLOSERS[mark]:
                start, opener = stack.pop()
                complete[(start, position, opener)] += 1
            else:
                incomplete += 1
    return complete, incomplete + len(stack)


def protected_edit(spans, marks):
    return any(start < position < end for position, _ in marks for start, end in spans)


def rate(numerator, denominator):
    return numerator / denominator if denominator else None


def precision_recall(correct, predicted, reference):
    return {
        "correct": correct,
        "predicted": predicted,
        "reference": reference,
        "precision": rate(correct, predicted),
        "recall": rate(correct, reference),
    }


def score(rows, predictions):
    counts = Counter()
    by_mark = defaultdict(Counter)
    controls = defaultdict(Counter)
    for row in rows:
        original = row["text"]
        output = predictions[row["id"]]
        references = [row["expected"], *row.get("alternatives", [])]
        spans = [match.span() for match in PROTECTED.finditer(original)]
        reference_marks = [insertions(original, reference) for reference in references]
        for marks in reference_marks:
            if marks is None or protected_edit(spans, marks) or pairs(marks)[1]:
                raise ValueError(f"Invalid reference: {row['id']}")
        if not row["id"].startswith("rare-"):
            if any(mark not in CORE for marks in reference_marks for _, mark in marks):
                raise ValueError(f"Unsupported mark in core reference: {row['id']}")

        raw_marks = insertions(original, output)
        counts["exact_matches"] += output in references
        counts["invalid_outputs"] += raw_marks is None
        predicted_marks = raw_marks or []
        counts["protected_insertions"] += protected_edit(spans, predicted_marks)
        if all(reference == original for reference in references):
            counts["unchanged_samples"] += 1
            counts["false_insertions"] += bool(predicted_marks)
        if row["id"].startswith("rare-"):
            category = row["id"].split("-")[1]
            target = tuple(RARE[category]) if category in {"quotes", "parentheses"} else (RARE[category],)
            if not any(mark in target for marks in reference_marks for _, mark in marks):
                controls[category]["samples"] += 1
                controls[category]["false_insertions"] += any(mark in target for _, mark in predicted_marks)

        predicted = Counter(predicted_marks)
        # Prefer the exact reference when the same insertions can occur in a different order.
        if output in references:
            selected = reference_marks[references.index(output)]
        else:
            selected = min(
                reference_marks,
                key=lambda marks: (predicted - Counter(marks)).total() + (Counter(marks) - predicted).total(),
            )
        reference = Counter(selected)
        for (position, mark), count in (predicted & reference).items():
            by_mark[mark]["correct"] += count
        for (_, mark), count in predicted.items():
            by_mark[mark]["predicted"] += count
        for (_, mark), count in reference.items():
            by_mark[mark]["reference"] += count

        predicted_pairs, incomplete = pairs(predicted_marks)
        reference_pairs, _ = pairs(selected)
        counts["complete_pairs"] += predicted_pairs.total()
        counts["incomplete_pairs"] += incomplete
        counts["reference_pairs"] += reference_pairs.total()
        counts["correct_pairs"] += (predicted_pairs & reference_pairs).total()

    return {
        "samples": len(rows),
        "exact_matches": counts["exact_matches"],
        "exact_match_rate": rate(counts["exact_matches"], len(rows)),
        "invalid_outputs": counts["invalid_outputs"],
        "protected_insertions": counts["protected_insertions"],
        "unchanged_samples": counts["unchanged_samples"],
        "false_insertions_on_unchanged": counts["false_insertions"],
        "unchanged_false_insertion_rate": rate(counts["false_insertions"], counts["unchanged_samples"]),
        "by_mark": {
            mark: precision_recall(stats["correct"], stats["predicted"], stats["reference"])
            for mark, stats in sorted(by_mark.items())
        },
        "pairs": {
            **precision_recall(
                counts["correct_pairs"], counts["complete_pairs"] + counts["incomplete_pairs"],
                counts["reference_pairs"],
            ),
            "incomplete": counts["incomplete_pairs"],
        },
        "rare_controls": {
            category: {**stats, "false_insertion_rate": rate(stats["false_insertions"], stats["samples"])}
            for category, stats in sorted(controls.items())
        },
    }


def main():
    parser = argparse.ArgumentParser(description="Score SayIn punctuation restoration")
    parser.add_argument("--dataset", type=Path, default=Path(__file__).with_name("sayin-dialogue-punctuation.jsonl"))
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--baseline", choices=("unchanged", "period"))
    source.add_argument("--predictions", type=Path)
    args = parser.parse_args()

    try:
        rows = read_rows(args.dataset)
        if args.predictions:
            predictions = {key: row["output"] for key, row in read_rows(args.predictions).items()}
            if predictions.keys() != rows.keys():
                missing = sorted(rows.keys() - predictions.keys())
                extra = sorted(predictions.keys() - rows.keys())
                raise ValueError(f"Prediction IDs differ: missing={missing[:5]}, extra={extra[:5]}")
            if any(not isinstance(output, str) for output in predictions.values()):
                raise ValueError("Prediction outputs must be strings")
        else:
            predictions = {}
            for key, row in rows.items():
                original = row["text"]
                add_period = args.baseline == "period" and not original.endswith(tuple("。？！.!?…"))
                predictions[key] = original + ("。" if add_period else "")

        core = [row for key, row in rows.items() if not key.startswith("rare-")]
        rare = [row for key, row in rows.items() if key.startswith("rare-")]
        report = {"core": score(core, predictions), "rare": score(rare, predictions)}
    except (KeyError, OSError, TypeError, ValueError) as exc:
        parser.error(str(exc))
    print(json.dumps(report, indent=2, ensure_ascii=True))


if __name__ == "__main__":
    main()
