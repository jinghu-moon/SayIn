import argparse
import json
from pathlib import Path
from statistics import median, quantiles
from time import perf_counter_ns

import numpy as np
import onnx
import onnxruntime as ort
import torch
from onnxruntime.quantization import (
    CalibrationDataReader, QuantFormat, QuantType, quantize_static,
)
from onnxruntime.quantization.shape_inference import quant_pre_process

from train_punctuation import (
    MARKS, ROOT, SOURCE_TEXT, Tagger, digest, eligible, read_rows, score, token, write_json,
)


def tokens(text, vocab):
    return np.array([[token(char, vocab) for char in text]], dtype=np.int64)


class Calibration(CalibrationDataReader):
    def __init__(self, source, vocab):
        self.samples = []
        with source.open(encoding="utf-8-sig") as stream:
            for line in stream:
                row = json.loads(line)
                recording = row["utt"].rsplit("_", 2)[0]
                text = row["text"]
                if digest(recording) % 10 and digest(row["utt"]) % 211 == 0 and SOURCE_TEXT.fullmatch(text):
                    self.samples.append({"tokens": tokens(text, vocab)})
                if len(self.samples) == 192:
                    break
        if len(self.samples) != 192:
            raise ValueError("Expected 192 WSC calibration samples")
        self.rewind()

    def get_next(self):
        return next(self.iterator, None)

    def rewind(self):
        self.iterator = iter(self.samples)


def load_session(path):
    options = ort.SessionOptions()
    options.intra_op_num_threads = 1
    options.inter_op_num_threads = 1
    return ort.InferenceSession(path, sess_options=options, providers=["CPUExecutionProvider"])


def restore(text, logits, balanced):
    labels = logits[0].argmax(-1)
    return "".join(
        char + (MARKS[label] if allowed else "")
        for char, label, allowed in zip(text, labels, eligible(text, balanced), strict=True)
    )


def evaluate(model, sessions, vocab, rows, balanced):
    outputs = {name: {} for name in ("pytorch", *sessions)}
    timings = {name: [] for name in sessions}
    max_error = 0.0
    inputs = [(row, tokens(row["text"], vocab)) for row in rows]
    for session in sessions.values():
        session.run(None, {"tokens": inputs[0][1]})
    with torch.inference_mode():
        for row, ids in inputs:
            original = row["text"]
            reference = model(torch.from_numpy(ids)).numpy()
            outputs["pytorch"][row["id"]] = restore(original, reference, balanced)
            for name, session in sessions.items():
                start = perf_counter_ns()
                result = session.run(None, {"tokens": ids})[0]
                timings[name].append((perf_counter_ns() - start) / 1e6)
                if not np.isfinite(result).all():
                    raise ValueError(f"Nonfinite output for {name} on {row['id']}")
                outputs[name][row["id"]] = restore(original, result, balanced)
                if name == "fp32":
                    max_error = max(max_error, float(np.max(np.abs(result - reference))))
    if max_error > 1e-4 or outputs["fp32"] != outputs["pytorch"]:
        raise ValueError(f"FP32 export differs from PyTorch, maximum logit error {max_error}")

    reports = {
        name: score(rows, predictions) for name, predictions in outputs.items()
    }
    return {
        "scores": reports,
        "fp32_max_logit_error": max_error,
        "int8_changed_outputs": [
            key for key, value in outputs["fp32"].items() if outputs["int8"][key] != value
        ],
        "host_inference_ms": {
            name: {"p50": median(times), "p95": quantiles(times, n=20, method="inclusive")[18]}
            for name, times in timings.items()
        },
    }


def main():
    parser = argparse.ArgumentParser(description="Export and verify the SayIn punctuation model")
    parser.add_argument("--checkpoint", type=Path, default=ROOT / "prepared/wsc-balanced/checkpoint.pt")
    parser.add_argument("--wsc", type=Path, default=ROOT / "dataset/wsc_metadata.jsonl")
    parser.add_argument("--output", type=Path, default=ROOT / "prepared/wsc-balanced-onnx")
    args = parser.parse_args()

    torch.set_num_threads(1)
    checkpoint = torch.load(args.checkpoint, weights_only=True, map_location="cpu")
    vocab = checkpoint["vocab"]
    balanced = checkpoint.get("balanced", False)
    model = Tagger(len(vocab) + 5).eval()
    model.load_state_dict(checkpoint["weights"])
    calibration = Calibration(args.wsc, vocab)
    args.output.mkdir(parents=True, exist_ok=False)
    fp32 = args.output / "model.fp32.onnx"
    inferred = args.output / "model.inferred.onnx"
    int8 = args.output / "model.int8.onnx"
    torch.onnx.export(
        model, torch.tensor([[5, 6, 7]], dtype=torch.int64), fp32,
        input_names=["tokens"], output_names=["logits"],
        dynamic_axes={"tokens": {0: "batch", 1: "length"}, "logits": {0: "batch", 1: "length"}},
        opset_version=17, dynamo=False,
    )
    quant_pre_process(fp32, inferred, skip_optimization=True)
    quantize_static(
        inferred, int8, calibration, quant_format=QuantFormat.QDQ,
        activation_type=QuantType.QInt8, weight_type=QuantType.QInt8,
        op_types_to_quantize=["Conv", "MatMul"], per_channel=True,
    )
    inferred.unlink()
    onnx.checker.check_model(fp32)
    onnx.checker.check_model(int8)
    ops = {node.op_type for node in onnx.load(int8).graph.node}
    if not {"QuantizeLinear", "DequantizeLinear"} <= ops:
        raise ValueError("No quantized operations in exported model")

    vocabulary = args.output / "vocab.json"
    write_json(vocabulary, {"vocab": vocab, "marks": MARKS, "balanced": balanced})
    deployment_bytes = int8.stat().st_size + vocabulary.stat().st_size
    if deployment_bytes > 8 * 1024 * 1024:
        raise ValueError("INT8 graph and vocabulary exceed 8 MiB")
    sessions = {"fp32": load_session(fp32), "int8": load_session(int8)}
    datasets = {
        "dialogue": [
            row for row in read_rows(ROOT / "evaluation/sayin-dialogue-punctuation.jsonl").values()
            if not row["id"].startswith("rare-")
        ],
        "x_asr_melo": list(read_rows(ROOT / "evaluation/x-asr-synthetic-annotations.jsonl").values()),
    }
    reports = {
        name: evaluate(model, sessions, vocab, rows, balanced)
        for name, rows in datasets.items()
    }
    report = {
        "checkpoint": str(args.checkpoint),
        "epoch": checkpoint["epoch"],
        "onnxruntime": ort.__version__,
        "calibration_samples": len(calibration.samples),
        "fp32_bytes": fp32.stat().st_size,
        "int8_bytes": int8.stat().st_size,
        "vocab_bytes": vocabulary.stat().st_size,
        "deployment_bytes": deployment_bytes,
        "datasets": reports,
    }
    write_json(args.output / "report.json", report)
    for name, result in reports.items():
        scores = result["scores"]
        print(
            f"{name}: FP32 {scores['fp32']['exact_matches']}/{scores['fp32']['samples']}, "
            f"INT8 {scores['int8']['exact_matches']}/{scores['int8']['samples']}, "
            f"changed {len(result['int8_changed_outputs'])}, "
            f"invalid {scores['int8']['invalid_outputs']}, protected {scores['int8']['protected_insertions']}"
        )
    print(f"INT8 model and vocabulary: {deployment_bytes} bytes")


if __name__ == "__main__":
    main()
