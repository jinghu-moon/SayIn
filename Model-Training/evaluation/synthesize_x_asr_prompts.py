import csv
import json
from pathlib import Path
import subprocess
import tempfile
import wave

import numpy as np
import sherpa_onnx


ROOT = Path(__file__).resolve().parents[1]
MODEL = ROOT / "prepared/tts-models/vits-melo-tts-zh_en"
OUT = ROOT / "prepared/x-asr-melo-24"


def main():
    model = sherpa_onnx.OfflineTtsVitsModelConfig(
        model=str(MODEL / "model.int8.onnx"),
        lexicon=str(MODEL / "lexicon.txt"),
        tokens=str(MODEL / "tokens.txt"),
        dict_dir=str(MODEL / "dict"),
    )
    config = sherpa_onnx.OfflineTtsConfig(
        model=sherpa_onnx.OfflineTtsModelConfig(vits=model, num_threads=4, provider="cpu"),
        rule_fsts=",".join(str(MODEL / name) for name in (
            "date.fst", "number.fst", "phone.fst", "new_heteronym.fst",
        )),
    )
    tts = sherpa_onnx.OfflineTts(config)
    with Path(__file__).with_name("x-asr-synthetic-prompts.jsonl").open(encoding="utf-8") as source:
        prompts = [json.loads(line) for line in source]
    OUT.mkdir(parents=True, exist_ok=False)
    with tempfile.TemporaryDirectory() as temporary, (OUT / "manifest.tsv").open(
        "w", encoding="utf-8", newline=""
    ) as manifest:
        writer = csv.DictWriter(manifest, fieldnames=[
            "file", "id", "cond", "speech_segments_s", "tts_text", "expected_final", "focus", "source",
        ], delimiter="\t")
        writer.writeheader()
        for prompt in prompts:
            sample = "D" + prompt["id"][1:]
            destination = OUT / f"Q-{sample}.wav"
            audio = tts.generate(prompt["spoken"], sid=0, speed=1.0)
            samples = np.asarray(audio.samples, dtype=np.float32)
            if not len(samples) or not np.isfinite(samples).all() or np.max(np.abs(samples)) < 0.01:
                raise ValueError(f"Invalid synthesis for {sample}")
            frames = np.rint(np.clip(samples, -1, 1) * 32767).astype("<i2")
            intermediate = Path(temporary) / "sample.wav"
            with wave.open(str(intermediate), "wb") as wav:
                wav.setparams((1, 2, audio.sample_rate, 0, "NONE", "not compressed"))
                wav.writeframes(frames.tobytes())
            subprocess.run([
                "ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error", "-y",
                "-i", str(intermediate), "-af", "adelay=300,apad=pad_dur=0.3",
                "-ac", "1", "-ar", "16000", "-c:a", "pcm_s16le", str(destination),
            ], check=True)
            active = np.flatnonzero(np.abs(samples) >= 0.01)
            start = 0.3 + active[0] / audio.sample_rate
            end = 0.3 + (active[-1] + 1) / audio.sample_rate
            writer.writerow({
                "file": destination.name, "id": sample, "cond": "Q",
                "speech_segments_s": f"{start:.3f}-{end:.3f}", "tts_text": prompt["spoken"],
                "expected_final": prompt["spoken"], "focus": prompt["focus"], "source": "MeloTTS INT8",
            })
    print(f"{len(prompts)} synthetic WAV files: {OUT}")


if __name__ == "__main__":
    main()
