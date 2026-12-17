"""Replay the local ASR corpus on a Windows-connected Android device."""
import argparse
import csv
import ctypes
from ctypes import wintypes
import hashlib
import json
from pathlib import Path
import re
import subprocess
import tarfile
import tempfile
import uuid
import wave
from contextlib import contextmanager

ROOT = Path(__file__).resolve().parents[1]
PACKAGE = "seeyuer.sayin.imagetest"
RUNNER = f"{PACKAGE}.test/androidx.test.runner.AndroidJUnitRunner"
SMOKE = ("Q-A06", "Q-E02", "Q-E05", "Q-E09", "Q-E10", "N2-E10", "S-E10", "Q-E08")
APKS = ("imageTest/app-imageTest.apk", "androidTest/imageTest/app-imageTest-androidTest.apk")


@contextmanager
def device_lease(serial):
    kernel = ctypes.WinDLL("kernel32", use_last_error=True)
    kernel.CreateMutexW.argtypes = (wintypes.LPVOID, wintypes.BOOL, wintypes.LPCWSTR)
    kernel.CreateMutexW.restype = wintypes.HANDLE
    kernel.WaitForSingleObject.argtypes = (wintypes.HANDLE, wintypes.DWORD)
    kernel.ReleaseMutex.argtypes = kernel.CloseHandle.argtypes = (wintypes.HANDLE,)
    handle = kernel.CreateMutexW(None, False, f"Local\\SayIn-Android-{serial}")
    if not handle:
        raise ctypes.WinError(ctypes.get_last_error())
    try:
        if kernel.WaitForSingleObject(handle, 0) not in (0, 0x80):
            raise RuntimeError(f"Device {serial} is busy")
        try:
            yield
        finally:
            kernel.ReleaseMutex(handle)
    finally:
        kernel.CloseHandle(handle)


def load_manifest(folder):
    with (folder / "manifest.tsv").open(encoding="utf-8-sig", newline="") as stream:
        rows = {}
        for row in csv.DictReader(stream, delimiter="\t"):
            sample = f"{row['cond']}-{row['id']}"
            audio = (folder / row["file"]).resolve()
            if sample in rows or not re.fullmatch(r"[A-Z][0-9]?-[A-E][0-9]{2}", sample):
                raise ValueError(f"Invalid or duplicate sample: {sample}")
            if not audio.is_relative_to(folder) or audio.stem != sample:
                raise ValueError(f"Unexpected WAV path: {audio}")
            rows[sample] = row | {"path": audio}
    return rows


def stage_corpus(adb, folder, destination, remote, rows):
    archive = folder / "corpus.tar"
    durations = {}
    with tarfile.open(archive, "w", format=tarfile.USTAR_FORMAT) as bundle:
        for sample, row in rows.items():
            with wave.open(str(row["path"]), "rb") as audio:
                frames = audio.getnframes()
                if (audio.getframerate(), audio.getnchannels(), audio.getsampwidth()) != (16000, 1, 2):
                    raise ValueError(f"{sample}: expected PCM16 mono at 16 kHz")
                pcm = audio.readframes(frames)
                if not frames or len(pcm) != 2 * frames:
                    raise ValueError(f"{sample}: truncated or empty audio")
            durations[sample] = frames // 16
            file = folder / f"{sample}.pcm"
            file.write_bytes(pcm)
            bundle.add(file, arcname=file.name)
    with archive.open("rb") as stream:
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
    adb("push", str(archive), remote)
    if adb("shell", "sha256sum", remote).split()[0] != digest:
        raise RuntimeError("Device corpus checksum mismatch")
    adb("shell", "run-as", PACKAGE, "mkdir", "-p", destination)
    adb("shell", "run-as", PACKAGE, "tar", "-xf", remote, "-C", destination)
    return durations


def pipeline_completed(result, fixture, continuous):
    sample, end, final = (result[key] for key in ("id", "end", "final"))
    if sample.endswith("-E09"):
        return end == "NoSpeech" and result["issue"] == "NoSpeech" and not final
    speech_end = float(fixture["speech_segments_s"].split(";")[-1].split("-")[-1])
    return bool(
        result["finished"]
        and result["issue"] is None
        and end == ("Manual" if continuous or sample.endswith("-E10") else "Silence")
        and final
        and result["captured_ms"] >= round(speech_end * 1000) - 10
    )


def matches_reference(result, fixture):
    sample, final = result["id"], result["final"]
    if sample.endswith("-E09"):
        return not final
    case = sample.split("-")[1]
    if case[0] != "E":
        return final in fixture["expected_final"].split("|")
    if case == "E10":
        return final.rstrip("。！？.!?").endswith("给你")
    if case == "E08":
        return all(term in final for term in ("三件事", "第一", "第二", "第三", "完成第一轮真机测试"))
    if case == "E05":
        return "还是明天再决定吧" in final
    return re.sub(r"[\s，。！？,.!?]", "", final) == re.sub(r"[\s，。！？,.!?]", "", fixture["tts_text"])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--corpus", type=Path, default=ROOT / "refer/sayin-asr-testdata/recording/synthetic")
    parser.add_argument("--model", default="x-asr-bundled")
    parser.add_argument("--report", type=Path, required=True)
    parser.add_argument("--continuous", action="store_true")
    parser.add_argument("--silence-ms", type=int)
    parser.add_argument("--install", action="store_true", help="Install the built isolated APKs")
    parser.add_argument("--root-install", action="store_true", help="Use existing su authorization for APK installation")
    selection = parser.add_mutually_exclusive_group()
    selection.add_argument("--all", action="store_true")
    selection.add_argument("--samples", nargs="+")
    args = parser.parse_args()
    if not re.fullmatch(r"[a-zA-Z0-9._:-]+", args.serial) or not re.fullmatch(r"[a-zA-Z0-9._-]+", args.model):
        parser.error("Invalid device serial or model ID")
    if args.root_install and not args.install:
        parser.error("--root-install requires --install")
    manifest = load_manifest(args.corpus.resolve())
    samples = list(manifest) if args.all else args.samples or SMOKE
    if not samples or len(samples) != len(set(samples)) or not set(samples) <= manifest.keys():
        parser.error("Unknown, empty or duplicate sample selection")
    rows = {sample: manifest[sample] for sample in samples}
    args.report.parent.mkdir(parents=True, exist_ok=True)
    log = args.report.with_suffix(".instrumentation.log")
    run = uuid.uuid4().hex
    destination = f"files/asr-replay/{run}"
    remote = f"/data/local/tmp/sayin-asr-{run}.tar"

    def adb(*command, timeout=120, check=True):
        result = subprocess.run(
            ["adb", "-s", args.serial, *command], capture_output=True, text=True, encoding="utf-8",
            errors="replace", timeout=timeout,
        )
        if check and result.returncode:
            raise RuntimeError(f"ADB {command[0]} failed: {result.stderr or result.stdout}")
        return result.stdout

    with device_lease(args.serial), tempfile.TemporaryDirectory(prefix="sayin-asr-") as temporary:
        state = adb("shell", "dumpsys", "activity")
        if re.search(r"mRunningInstrumentation=InstrumentationRecord|Active instrumentation:", state):
            raise RuntimeError("Another instrumentation is running on the selected device")
        try:
            if args.install:
                for index, apk in enumerate(APKS):
                    path = ROOT / "android/app/build/outputs/apk" / apk
                    if args.root_install:
                        install_path = remote + f".{index}.apk"
                        try:
                            adb("push", str(path), install_path)
                            output = adb("shell", f"su -c 'pm install -r -t {install_path}'")
                        finally:
                            adb("shell", "rm", "-f", install_path, check=False)
                    else:
                        output = adb("install", "-r", "-t", str(path))
                    if "Success" not in output.splitlines():
                        raise RuntimeError(f"APK installation failed: {output}")
            durations = stage_corpus(adb, Path(temporary), destination, remote, rows)
            options = ["-e", "asrSilenceMillis", str(args.silence_ms)] if args.silence_ms is not None else []
            print(f"Replaying {len(rows)} samples with {args.model}. Progress: {log}", flush=True)
            with log.open("wb") as stream:
                subprocess.run(
                    ["adb", "-s", args.serial, "shell", "am", "instrument", "-w", "-r",
                     "-e", "class", "seeyuer.sayin.asr.LocalAsrReplayInstrumentedTest#replaysCorpusThroughSpeechRecognition",
                     "-e", "asrFixtureRun", run, "-e", "asrCorpus", ",".join(samples),
                     "-e", "asrModelId", args.model, "-e", "asrContinuous", str(args.continuous).lower(),
                     *options, RUNNER],
                    stdout=stream, stderr=subprocess.STDOUT, check=True, timeout=180 + 125 * len(samples),
                )
        finally:
            adb("shell", "run-as", PACKAGE, "rm", "-rf", destination, check=False)
            adb("shell", "rm", "-f", remote, check=False)

    output = log.read_text(encoding="utf-8", errors="replace")
    results = [json.loads(line) for line in re.findall(r"^INSTRUMENTATION_STATUS: asr_replay=(.+)$", output, re.M)]
    if not re.search(r"^OK \(1 test\)$", output, re.M) or [item["id"] for item in results] != list(samples):
        raise RuntimeError(f"Incomplete instrumentation results. See {log}")
    for item in results:
        sample = item["id"]
        item["audio_ms"] = durations[sample]
        item["reference"] = rows[sample]["expected_final"]
        item["pipeline_completed"] = pipeline_completed(item, rows[sample], args.continuous)
        item["matches_reference"] = matches_reference(item, rows[sample])
    args.report.write_text(json.dumps(results, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    matches = sum(item["matches_reference"] for item in results)
    incomplete = [item["id"] for item in results if not item["pipeline_completed"]]
    failed_smoke = [
        item["id"] for item in results
        if item["id"] in SMOKE and item["id"] != "Q-E08" and not item["matches_reference"]
    ]
    if any(
        item["id"] == "Q-E08" and (item["first_text_ms"] is None or "完成第一轮" not in item["final"])
        for item in results
    ):
        failed_smoke.append("Q-E08")
    completed = sum(item["pipeline_completed"] for item in results)
    print(f"Pipeline checks: {completed}/{len(results)}. Reference checks: {matches}/{len(results)}. Report: {args.report}")
    if incomplete or failed_smoke:
        raise SystemExit(f"Incomplete sessions: {incomplete}. Representative text differences: {failed_smoke}.")


if __name__ == "__main__":
    main()
