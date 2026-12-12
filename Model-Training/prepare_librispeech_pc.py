import argparse
from collections import Counter
import json
from pathlib import Path, PurePosixPath
import random
import re
import tarfile
import tempfile


MANIFESTS = {
    "train-clean-100.json": "train",
    "train-clean-360.json": "train",
    "train-other-500.json": "train",
    "dev-clean.json": "dev",
    "dev-other.json": "dev",
    "test-clean.json": "test",
    "test-other.json": "test",
}
MARK = re.compile(r"(?<=\w)[,.?](?=\s|$)")
ABBREVIATION = re.compile(
    r"\b(?:Mr|Mrs|Ms|Dr|Prof|Sr|Jr|St|etc|vs|No|[A-Z]|(?:[A-Za-z]\.)+[A-Za-z])$"
)


def make_example(reference, source_id):
    rng = random.Random(source_id)
    parts = []
    labels = []
    previous = 0
    for match in MARK.finditer(reference):
        position = match.start()
        mark = match.group()
        if mark == "." and ABBREVIATION.search(reference[:position]):
            continue
        if rng.random() >= 0.75:
            continue
        parts.append(reference[previous:position])
        labels.append({"after": position - len(labels) - 1, "mark": mark})
        previous = match.end()
    parts.append(reference[previous:])
    return {"id": source_id, "text": "".join(parts), "labels": labels}


def restore(example):
    marks = {label["after"]: label["mark"] for label in example["labels"]}
    return "".join(char + marks.get(index, "") for index, char in enumerate(example["text"]))


def collect(archive_path, staging):
    counts = {split: Counter() for split in sorted(set(MANIFESTS.values()))}
    speakers = {}
    seen_manifests = set()
    with tarfile.open(archive_path, "r|gz") as archive:
        for member in archive:
            if member.name not in MANIFESTS or not member.isfile():
                continue
            if member.name in seen_manifests:
                raise ValueError(f"Duplicate manifest {member.name}")
            seen_manifests.add(member.name)
            split = MANIFESTS[member.name]
            with archive.extractfile(member) as rows:
                with (staging / f"{split}.jsonl").open("a", encoding="utf-8", newline="\n") as output:
                    for line in rows:
                        row = json.loads(line)
                        reference = row["text"]
                        if not reference.strip():
                            continue
                        source_path = PurePosixPath(row["audio_filepath"])
                        speaker = source_path.parts[-3]
                        if speakers.setdefault(speaker, split) != split:
                            raise ValueError(f"Speaker {speaker} appears in multiple splits")
                        example = make_example(reference, source_path.as_posix())
                        if restore(example) != reference:
                            raise ValueError(f"Label offsets do not match {source_path}")
                        output.write(json.dumps(example, ensure_ascii=False) + "\n")
                        counts[split]["rows"] += 1
                        if not example["labels"]:
                            counts[split]["unchanged"] += 1
                        counts[split].update(label["mark"] for label in example["labels"])
    if seen_manifests != MANIFESTS.keys() or any(not stats["rows"] for stats in counts.values()):
        raise ValueError("Archive did not supply all seven nonempty LibriSpeech-PC manifests")
    return {"source": "LibriSpeech-PC", "license": "CC BY 4.0", "splits": counts}


def main():
    root = Path(__file__).resolve().parent
    parser = argparse.ArgumentParser(description="Prepare English punctuation insertion examples")
    parser.add_argument("--archive", type=Path, default=root / "dataset/manifests.tar.gz")
    parser.add_argument("--output", type=Path, default=root / "prepared/librispeech-pc")
    args = parser.parse_args()
    if args.output.exists():
        parser.error(f"Output already exists: {args.output}")
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=args.output.parent) as temporary:
        staging = Path(temporary) / "data"
        staging.mkdir()
        stats = collect(args.archive, staging)
        summary = json.dumps(stats, indent=2)
        (staging / "summary.json").write_text(summary + "\n", encoding="utf-8")
        staging.rename(args.output)
    print(summary)


if __name__ == "__main__":
    main()
