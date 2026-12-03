"""Read the synchronized API35 GIF diagnostic and retain its timing disposition."""
import importlib.metadata
import json
import re
import sys
from pathlib import Path

from perfetto.trace_processor import TraceProcessor, TraceProcessorConfig


def rows(trace, sql):
    return list(trace.query(sql))


def write_json(path, value):
    path.write_text(json.dumps(value, indent=2) + "\n", encoding="utf-8")


def only(records, tag, prefix):
    matches = [r for r in records if r["tag"] == tag and r["msg"].startswith(prefix)]
    if len(matches) != 1:
        raise ValueError(f"Expected one {tag} {prefix!r} row, got {len(matches)}")
    return matches[0]


def fields(record):
    return dict(re.findall(r"(\w+)=([^\s]+)", record["msg"]))


def require_fields(record, **expected):
    observed = fields(record)
    for key, value in expected.items():
        if observed.get(key) != str(value):
            raise ValueError(f"{record['tag']} {key}={observed.get(key)!r}, expected {value!r}")
    return observed


def thread_coverage(trace, utid, start, end, label):
    state_rows = rows(trace, f"""
        SELECT state, io_wait, SUM(MIN(ts + dur, {end}) - MAX(ts, {start})) AS ns
        FROM thread_state
        WHERE utid = {utid} AND dur > 0 AND ts < {end} AND ts + dur > {start}
        GROUP BY state, io_wait ORDER BY state, io_wait
    """)
    states = [{"state": r.state, "io_wait": r.io_wait, "ns": r.ns} for r in state_rows]
    missing = end - start - sum(r["ns"] for r in states)
    return {"role": label, "utid": utid, "start_ns": start, "end_ns": end,
            "uncovered_ns": missing, "states": states}


def analyze(folder, fixture_sha, binary):
    expected = (folder / "selected.csv").read_text(encoding="utf-8").strip().split(",")
    config = TraceProcessorConfig(bin_path=str(binary))
    with TraceProcessor(trace=str(folder / "g08.pftrace"), config=config) as trace:
        stats = [{"name": r.name, "idx": r.idx, "severity": r.severity, "value": r.value}
                 for r in rows(trace, "SELECT name, idx, severity, value FROM stats WHERE value != 0")]
        write_json(folder / "trace-stats.json", stats)
        loss = re.compile(r"ftrace.*(?:overrun|dropped|lost)|traced_buf.*(?:overwrit|discard)|packet_loss")
        bad = [r for r in stats if r["value"] > 0 and
               (r["severity"] in ("data_loss", "error") or loss.search(r["name"]))]
        if bad or not rows(trace, "SELECT ts FROM clock_snapshot WHERE clock_id = 6 LIMIT 1"):
            raise ValueError(f"Trace loss, error or missing BOOTTIME snapshot: {bad}")

        logs = [{"ts": r.ts, "pid": r.pid, "tid": r.tid, "utid": r.utid, "tag": r.tag, "msg": r.msg}
                for r in rows(trace, """
                    SELECT l.ts, p.pid, t.tid, l.utid, l.tag, l.msg FROM android_logs l
                    LEFT JOIN thread t USING (utid) LEFT JOIN process p USING (upid) ORDER BY l.ts
                """)]
        write_json(folder / "synchronized-logs.json", logs)

        started, finished = [], []
        for row in logs:
            if row["tag"] != "TestRunner":
                continue
            match = re.fullmatch(r"(started|finished): (\w+)\(([\w.]+)\)", row["msg"])
            if match:
                identity = f"{match[3]}#{match[2]}"
                (started if match[1] == "started" else finished).append((identity, row))
        observed = [identity for identity, _ in started]
        if observed != expected or [identity for identity, _ in finished] != expected:
            raise ValueError(f"Expected test order {expected}, observed {observed}")
        pid = started[-1][1]["pid"]
        if not isinstance(pid, int) or any(row["pid"] != pid for _, row in started + finished):
            raise ValueError("The profile and any preceding cases must share one app process.")
        phases = [r for r in logs if r["pid"] == pid and
                  started[-1][1]["ts"] <= r["ts"] <= finished[-1][1]["ts"]]

        source = only(phases, "GzGifLongSourceProfile", "sourceSha256=")
        require_fields(source, sourceSha256=fixture_sha, sourceFrames=3750, sourceDurationMs=125000)
        metadata = only(phases, "GzGifDefaultProfile", "device=")
        require_fields(metadata, api=35, runtimeMaxHeapBytes=201326592, source="1080x1920",
                       sourceFrames=3750, trimStartMs=91200, trimEndMs=93866,
                       canvas="1080x1920", fps="source", speed=100, reverse="false",
                       neutral="true", scheduledFrames=80)
        finish = only(phases, "GzGifDefaultProfile", "completionMs=")
        require_fields(finish, encodedDurationMs=2670, verifiedFrames=80)
        output_sha = "6a70f83a1d0fc350a3b5e906859312e65973e6bade4f7e2790f5cd682eb43384"
        require_fields(only(phases, "GzGifDefaultProfile", "stageBytes="),
                       stageBytes=1139418, stageSha256=output_sha, delayedPicker="true")
        require_fields(only(phases, "GzGifDefaultProfile", "providerSha256="), providerSha256=output_sha)

        action = fields(only(phases, "GzGifLongSourceProfile", "actionBootNanos="))
        click, picker = (int(action[k]) for k in ("actionBootNanos", "pickerCallbackBootNanos"))
        route = only(phases, "GzGifExportRoute", "route=streaming-codec")
        encoded = only(phases, "GzGifEncodeStage", "frames=")
        worker = only(phases, "GzGifExportStage", "frames=")
        job = only(phases, "GzGifJobStage", "outcome=visible")
        if not click <= route["ts"] <= encoded["ts"] <= worker["ts"] <= picker:
            raise ValueError("Worker markers fall outside the captured test action and picker callback.")
        if (not isinstance(route["utid"], int) or
                len({route["utid"], encoded["utid"], worker["utid"]}) != 1 or
                not isinstance(job["utid"], int) or job["tid"] != pid):
            raise ValueError("Worker and UI identities could not be bound to their markers.")
        coverage = [thread_coverage(trace, route["utid"], route["ts"], worker["ts"], "worker"),
                    thread_coverage(trace, job["utid"], click, picker, "main")]
        write_json(folder / "scheduler-coverage.json", coverage)
        if any(window["uncovered_ns"] != 0 for window in coverage):
            raise ValueError("Thread states do not cover both measured brackets.")

        metrics = require_fields(job, frames=80, canvas="1080x1920", bytes=1139418)
        job_ms = {k: int(v) for k, v in metrics.items() if k.endswith("Ms")}
        required = ("startToPickerRequestMs", "startProgressDrawMs", "startUiAcknowledgementMs",
                    "requestPublicationMs", "pipelineTotalMs", "copyTotalMs")
        if any(job_ms.get(key, -1) < 0 for key in required):
            raise ValueError("A required app timing is missing or invalid.")
        return {
            "mode": folder.name, "actual_order": observed, "fixture_sha256": fixture_sha,
            "output_sha256": output_sha, "action_to_registry_ms": (picker - click) / 1_000_000,
            "job_ms": job_ms,
            "worker_log": fields(worker), "encoder_log": fields(encoded),
            "picker_budget_met": job_ms["startToPickerRequestMs"] <= 15_000,
            "progress_budget_met": job_ms["startUiAcknowledgementMs"] <= 250,
            "thread_coverage": coverage, "host_attribution": "not measured",
            "trace_processor_package": importlib.metadata.version("perfetto"),
        }


if __name__ == "__main__":
    out, digest_file = Path(sys.argv[1]), Path(sys.argv[2])
    digest = digest_file.read_text(encoding="utf-8").split()[0]
    receipt = analyze(out, digest, Path(sys.executable).parent.parent / "trace_processor_shell")
    write_json(out / "summary.json", receipt)
    print(json.dumps({"mode": receipt["mode"], "job_ms": receipt["job_ms"],
                      "picker_budget_met": receipt["picker_budget_met"],
                      "progress_budget_met": receipt["progress_budget_met"]}))
