#!/usr/bin/env python3
"""Only instrument two declared fixtures. Read the exact matched B2 evidence."""

import json
import re
import statistics
import sys
from pathlib import Path

CLASS = "AndroidGifPreparationProfileTest"
PROFILE = "originalSizeNeutralPortraitTrimMeasuresPreparationBeforeDestinationPicker"
NAMES = ("cold", "warm-first", "warm-second")
HASH = re.compile(r"[0-9a-f]{64}")


def require(condition, message):
    if not condition:
        raise ValueError(message)


def instrument(path):
    source = path.read_text(encoding="utf-8")
    klass = "class " + CLASS + " {"
    method = "    @Test fun " + PROFILE + "() {"
    source_guard = "            assertArrayEquals(originalHash, hash(source))"
    require(all(source.count(anchor) == 1 for anchor in (klass, method, source_guard)), "Unexpected exact profile fixture")
    source = source.replace(klass, "@org.junit.FixMethodOrder(org.junit.runners.MethodSorters.NAME_ASCENDING)\n" + klass)
    marker = (
        '        Log.i("GzGifB2Pair", "sample=" + sample + " pid=" + android.os.Process.myPid() +\n'
        '            " runtimeMaxHeapBytes=" + Runtime.getRuntime().maxMemory())\n'
    )
    methods = "\n".join([
        '    @Test fun b2Cold() = runProfile("cold")',
        '    @Test fun b2WarmFirst() = runProfile("warm-first")',
        '    @Test fun b2WarmSecond() = runProfile("warm-second")',
        "",
        "    private fun runProfile(sample: String) {",
        marker,
    ])
    source = source.replace(method, methods)
    evidence = '''
            val savedDigest = hash(destination).joinToString("") { "%02x".format(it.toInt() and 255) }
            val sourceDigest = originalHash.joinToString("") { "%02x".format(it.toInt() and 255) }
            Log.i("GzGifB2Pair", "savedSha256=" + savedDigest + " sourceSha256=" + sourceDigest +
                " frames=" + metadata.sourceTimesMs.size + " durationMs=" + metadata.durationMs +
                " width=" + metadata.width + " height=" + metadata.height + " loop=" + metadata.loopCount)
'''
    source = source.replace(source_guard, source_guard + "\n" + evidence)
    path.write_text(source, encoding="utf-8")


def fields(line):
    return dict(re.findall(r"([A-Za-z][A-Za-z0-9]*)=([^ ]+)", line))


def item(lines, tag, marker):
    matches = [line.rsplit("): ", maxsplit=1)[-1] for line in lines if tag in line and marker in line]
    require(len(matches) == 1, "Expected one " + tag + " " + marker)
    return fields(matches[0])


def collect(filename, role, media_hash, expected_heap):
    lines = filename.read_text(encoding="utf-8").splitlines()
    indices = [i for i, line in enumerate(lines) if "GzGifB2Pair" in line and "sample=" in line]
    require(len(indices) == len(NAMES), "Wrong number of cold/warm observations")
    outputs = []
    for label, start, end in zip(NAMES, indices, indices[1:] + [len(lines)]):
        part = lines[start:end]
        begin = fields(lines[start].rsplit("): ", maxsplit=1)[-1])
        require(begin["sample"] == label, "Unexpected measurement order")
        work = item(part, "GzGifDefaultProfile", "preparationToPickerMs=")
        reader = item(part, "GzGifExportStage", "sourceReadMs=")
        proof = item(part, "GzGifB2Pair", "savedSha256=")
        stage = item(part, "GzGifJobStage", "outcome=written")
        colors = [float(fields(line.rsplit("): ", maxsplit=1)[-1])["meanChannelError"])
                  for line in part if "GzGifDefaultProfile" in line and "meanChannelError=" in line]
        require(len(colors) == 3 and max(colors) <= 24.0, "Missing independent decoded reference colors")
        require(proof["sourceSha256"] == media_hash, "Mounted source differs from the declared camera fixture")
        require(HASH.fullmatch(proof["savedSha256"]), "Missing exact provider GIF")
        size = (proof["width"], proof["height"])
        require(size == ("1080", "1920") and proof["frames"] == "80" and proof["durationMs"] == "2670",
                "The declared B2 geometry or schedule changed")
        require(begin.get("runtimeMaxHeapBytes") == str(expected_heap), "Cold/warm heap budget mismatch")
        require(work.get("trimStartMs") == "0" and work.get("trimEndMs") == "2665", "The declared B2 trim changed")
        outputs.append({
            "sample": label, "pid": int(begin["pid"]), "preparing_ms": int(work["preparationToPickerMs"]),
            "source_read_ms": int(reader["sourceReadMs"]), "saved_gif_sha256": proof["savedSha256"],
            "loop": int(proof["loop"]), "sampled_mean_channel_errors": colors,
            "visible_ms": int(stage["startProgressDrawMs"]) if role == "current" else
                int(stage["startUiAcknowledgementMs"]),
            "raw_stage_ms": {k: int(v) for k, v in stage.items() if k.endswith("Ms")},
        })
    require(len({entry["pid"] for entry in outputs}) == 1, "Warm observations re-launched the process")
    require(len({entry["saved_gif_sha256"] for entry in outputs}) == 1, "Same source and recipe changed within an arm")
    return outputs


def compare(directory, api):
    media_hashes = (directory / "identical-source-sha256.txt").read_text(encoding="utf-8").splitlines()
    require(len(media_hashes) == 2 and media_hashes[0] == media_hashes[1] and HASH.fullmatch(media_hashes[0]),
            "Reference and current unencoded source identities differ")
    heap = {29: 256, 35: 192}[api] * 1024 * 1024
    reference = collect(directory / "reference-observations.txt", "reference", media_hashes[0], heap)
    current = collect(directory / "current-observations.txt", "current", media_hashes[0], heap)
    cancel = (directory / "current-cancel-observations.txt").read_text(encoding="utf-8").splitlines()
    stopped = item(cancel, "GzGifJobStage", "outcome=stopped")
    visible = item(cancel, "GzGifJobStage", "outcome=cancel-visible")
    observed = item(cancel, "GzGifCancellationProfile", "observedStopMs=")
    cancel_facts = {
        "actual_worker_stop_ms": int(stopped["cancelWorkerStopMs"]),
        "visible_ms": int(visible["cancelUiAcknowledgementMs"]),
        "fixture_observed_stop_ms": int(observed["observedStopMs"]),
    }
    misses = []
    for old, new in zip(reference, current):
        label = new["sample"]
        require(old["loop"] == new["loop"], "The declared default loop differs")
        if new["preparing_ms"] > 10_000:
            misses.append(label + " exceeds 10000 ms to picker")
        if new["preparing_ms"] * 2 > old["preparing_ms"]:
            misses.append(label + " has under 50% picker reduction")
        if new["source_read_ms"] * 2 > old["source_read_ms"]:
            misses.append(label + " has under 50% source-read reduction")
        if new["visible_ms"] > 250:
            misses.append(label + " exceeds 250 ms visible response")
    if cancel_facts["visible_ms"] > 250:
        misses.append("Cancel exceeds 250 ms visible response")
    if cancel_facts["actual_worker_stop_ms"] > 1_000 or cancel_facts["fixture_observed_stop_ms"] > 1_000:
        misses.append("Cancel exceeds 1000 ms local stop")
    report = {
        "api": api, "declared_original_sha256": media_hashes[0], "runtime_max_heap": heap,
        "role_order": (directory / "sequence.txt").read_text(encoding="utf-8").splitlines(),
        "reference": reference, "current": current, "cancel": cancel_facts, "misses": misses,
        "reference_warm_median_ms": statistics.median(row["preparing_ms"] for row in reference[1:]),
        "current_warm_median_ms": statistics.median(row["preparing_ms"] for row in current[1:]),
    }
    (directory / "matched-observations.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    require(not misses, ", ".join(misses))


if __name__ == "__main__":
    mode = sys.argv[1]
    if mode == "instrument":
        for arg in sys.argv[2:]:
            instrument(Path(arg))
    elif mode == "compare":
        compare(Path(sys.argv[2]), int(sys.argv[3]))
    else:
        raise SystemExit("Unknown B2 evidence operation")
