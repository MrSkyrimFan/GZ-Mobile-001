#!/usr/bin/env python3
"""Verify every saved GIF frame independently of the Android editor and GIF parser."""

import hashlib
import json
import subprocess
import sys
from decimal import Decimal, ROUND_HALF_UP
from pathlib import Path

from PIL import Image, ImageSequence

CASES = {
    "earth-1080": ((1920, 1080), (1920, 1080), "1:1", 1_152, 37_000, 39_500, 60),
}
GRID = (32, 24)
RGB_BYTES = GRID[0] * GRID[1] * 3


def require(condition, message):
    if not condition:
        raise ValueError(message)


def sha256(file_path):
    digest = hashlib.sha256()
    with file_path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(65_536), b""):
            digest.update(chunk)
    return digest.hexdigest()


def source_boundaries(source, size, sar, source_count, start, end, count):
    data = json.loads(subprocess.check_output([
        "ffprobe", "-v", "error", "-select_streams", "v:0", "-show_streams", "-show_frames",
        "-show_entries", "stream=width,height,sample_aspect_ratio:frame=best_effort_timestamp_time",
        "-of", "json", str(source),
    ]))
    stream, = data["streams"]
    require((stream["width"], stream["height"]) == size, "Unexpected source geometry")
    require(stream["sample_aspect_ratio"] == sar, "Unexpected source sample aspect")
    times = [int((Decimal(frame["best_effort_timestamp_time"]) * 1000).quantize(
        Decimal(1), rounding=ROUND_HALF_UP)) for frame in data["frames"]]
    require(len(times) == source_count and times[0] == 0, "Unexpected independent source frame count or origin")
    selected = [stamp - start for stamp in times if start <= stamp < end]
    require(len(selected) == count and selected[0] == 0, "Unexpected independent selected frame count or origin")
    boundaries = selected + [end - start]
    ticks = [(ms + 5) // 10 for ms in boundaries]
    return [(right - left) * 10 for left, right in zip(ticks, ticks[1:])]


def verify(case, source, saved, observation, output):
    source_size, output_size, sar, source_count, start, end, count = CASES[case]
    duration = end - start
    expected_delays = source_boundaries(source, source_size, sar, source_count, start, end, count)
    require(min(expected_delays) >= 20 and sum(expected_delays) == duration,
            "Independent expected hold schedule is invalid")
    require("sourceSha256=" + sha256(source) in observation, "Input bytes diverged from mounted source")
    checksum = sha256(saved)
    require("stageSha256=" + checksum in observation and "providerSha256=" + checksum in observation,
            "Host-read GIF diverged from Android stage or provider bytes")
    require("stageBytes=" + str(saved.stat().st_size) + " " in observation, "Stage size changed")

    references = subprocess.check_output([
        "ffmpeg", "-v", "error", "-threads", "2", "-ss", str(start / 1000), "-i", str(source),
        "-t", str(duration / 1000), "-map", "0:v:0",
        "-vf", "scale=32:24:flags=area", "-pix_fmt", "rgb24", "-fps_mode", "passthrough",
        "-threads", "2", "-f", "rawvideo", "pipe:1",
    ])
    require(len(references) == count * RGB_BYTES, "Independent source decode omitted frames")
    decoded_digest = hashlib.sha256()
    delay_digest = hashlib.sha256()
    distinct = set()
    errors = []
    with Image.open(saved) as result:
        require(result.format == "GIF" and result.size == output_size, "Unexpected encoded format or geometry")
        require(result.info.get("loop", -1) == -1, "Default GIF loop policy changed")
        require(result.n_frames == count, "Saved GIF omitted or added a frame")
        for index, frame in enumerate(ImageSequence.Iterator(result)):
            actual_delay = frame.info.get("duration", -1)
            require(actual_delay == expected_delays[index], "Wrong independent hold at frame " + str(index))
            delay_digest.update(actual_delay.to_bytes(2, byteorder="little"))
            sample = frame.convert("RGB").resize(GRID, Image.Resampling.BOX).tobytes()
            decoded_digest.update(sample)
            distinct.add(hashlib.sha256(sample).digest())
            expected = memoryview(references)[index * RGB_BYTES:(index + 1) * RGB_BYTES]
            errors.append(sum(abs(a - b) for a, b in zip(sample, expected)) / RGB_BYTES)
    source_distinct = len({references[i:i + RGB_BYTES] for i in range(0, len(references), RGB_BYTES)})
    require(len(errors) == count and source_distinct >= 8 and len(distinct) >= min(20, source_distinct),
            "The independent camera fixture or GIF has insufficient distinct motion")
    ordered_errors = sorted(errors)
    p95 = ordered_errors[(95 * count + 99) // 100 - 1]
    require(p95 <= 30 and ordered_errors[-1] <= 55, "Decoded source/output colors diverged")
    output.write_text(json.dumps({
        "case": case, "source_coded_size": source_size, "source_sample_aspect": sar,
        "output_size": output_size, "frames": count, "duration_ms": duration, "loop": -1, "source_start_ms": start,
        "source_end_ms": end, "source_total_frames": source_count,
        "source_sha256": sha256(source), "saved_gif_sha256": checksum, "saved_gif_bytes": saved.stat().st_size,
        "ordered_rgb_grid_sha256": decoded_digest.hexdigest(), "independent_hold_sha256": delay_digest.hexdigest(),
        "distinct_rgb_grids": len(distinct), "distinct_source_rgb_grids": source_distinct,
        "p95_mean_absolute_rgb_error": p95,
        "max_mean_absolute_rgb_error": ordered_errors[-1],
        "first_middle_last_frame_error": [errors[0], errors[count // 2], errors[-1]],
        "decoder": "Pillow with FFmpeg source RGB reference",
    }, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    if len(sys.argv) != 6:
        raise SystemExit("usage: verify-gif-full-profile.py CASE SOURCE SAVED ANDROID_LOG RECEIPT")
    selected_case = sys.argv[1]
    source_path, gif_path, android_log, output_path = map(Path, sys.argv[2:])
    observations = [line for line in android_log.read_text(encoding="utf-8").splitlines()
                    if "case=" + selected_case + " api=" in line]
    require(len(observations) == 1, "Expected one completed Android observation for " + selected_case)
    verify(selected_case, source_path, gif_path, observations[0], output_path)
