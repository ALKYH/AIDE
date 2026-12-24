"""Summarize raw UiFrameBenchmark instrumentation logs (one or more runs).
All times in the report are ms. Deadline misses use each frame's Android
budget, not a fixed vsync interval. The GPU and UI may overlap.
"""
import csv
import math
import statistics
import sys
from collections import defaultdict
from pathlib import Path


def percentile(data, fraction=0.95):
    return sorted(data)[math.ceil(fraction * len(data)) - 1] / 1000


def ui(frame):
    return sum(frame[4:8])  # input, animation, layout, draw


def load(path):
    rows = defaultdict(list)
    taps = []
    for line in Path(path).read_text(encoding="utf-8-sig").splitlines():
        if line.startswith("FRAME,"):
            _, name, *values = line.split(",")
            if len(values) != 13:
                raise ValueError(f"Truncated frame in {path}")
            rows[name].append(tuple(map(int, values)))
        elif line.startswith("CUE,"):
            _, name, timestamp, x = line.split(",")
            taps.append((name, int(timestamp), float(x)))
    if not rows:
        raise ValueError(f"No samples in {path}")
    return rows, taps


def summarize(paths):
    samples = defaultdict(list)
    peaks = defaultdict(list)
    gaps = defaultdict(list)
    indices = defaultdict(list)
    for path in paths:
        for line in Path(path).read_text(encoding="utf-8-sig").splitlines():
            if line.startswith("INDEX,"):
                turns, cold, *added = map(int, line.split(",")[1:])
                if len(added) != 24:
                    raise ValueError(f"Truncated index samples in {path}")
                indices[turns].append((cold, added))
        rows, taps = load(path)
        for name, frames in rows.items():
            scenario = name.rsplit("-", 1)[0]
            samples[scenario].extend(frames)
            starts = sorted(f[0] for f in frames)
            gaps[scenario].extend(b - a for a, b in zip(starts, starts[1:]))
        for name, start, x in taps:
            # Include the vsync preceding ACTION_UP when it carries the switch.
            window = [ui(f) for f in rows[name] if -16667 <= f[0] - start < 250000]
            if window:
                peaks[round(x * 4 - 0.5)].append(max(window))
    print("scenario     frames   P50   P95   P99   miss%  UI95  cmd95 GPU95 gap>25ms  lost")
    for name, frames in samples.items():
        total = [f[1] for f in frames]
        budget = [f[1] > f[2] for f in frames if f[2] > 0]
        misses = statistics.mean(budget) * 100 if budget else float("nan")
        # Intended vsync starts can also span idle periods. Never bridge two runs.
        long_gaps = sum(t > 25000 for t in gaps[name])
        gap_count = f"{long_gaps}/{len(gaps[name])}"
        print(f"{name:12} {len(frames):6} {percentile(total,.5):5.1f} "
              f"{percentile(total):5.1f} {percentile(total,.99):5.1f} {misses:7.2f} "
              f"{percentile([ui(f) for f in frames]):5.1f} "
              f"{percentile([f[9] for f in frames]):6.1f} "
              f"{percentile([f[11] for f in frames]):5.1f} "
              f"{gap_count:>8} {sum(f[12] for f in frames):5}")
    for turns, probes in indices.items():
        added = [t for _, group in probes for t in group]
        cold = statistics.median(t for t, _ in probes) / 1000
        print(f"index {turns} turns, cold median {cold:.2f} ms, {len(added)} appends "
              f"P50 {statistics.median(added)/1000:.3f} ms P95 {percentile(added):.3f} ms")
    for index, title in enumerate(("workspace", "output", "chat", "settings")):
        if peaks[index]:
            ms = statistics.median(peaks[index]) / 1000
            print(f"{title:10} {len(peaks[index]):3} taps, median peak UI work {ms:.1f} ms")


def buffers(path):
    # gfxinfo timestamps are nanoseconds. UiFrameBenchmark truncates to microseconds.
    with Path(path).with_suffix(".csv").open(newline="") as raw:
        reader = csv.DictReader(raw)
        if not {"IntendedVsync", "SyncStart", "SyncQueued", "DequeueBufferDuration",
                "QueueBufferDuration"}.issubset(reader.fieldnames or ()):
            return
        index = {int(row["IntendedVsync"]) // 1000: row for row in reader}
    rows, _ = load(path)
    frames = defaultdict(list)
    for name, group in rows.items():
        frames[name.rsplit("-", 1)[0]].extend(group)
    print(Path(path).stem)
    print("diagnostic   matched   late95 rtWait95 swap95 deq95  q95  deq>8ms")
    for name, group in frames.items():
        paired = [(f, index[f[0]]) for f in group if f[0] in index]
        if not paired:
            continue
        rt = [(int(r["SyncStart"]) - int(r["SyncQueued"])) / 1000 for _, r in paired]
        dq = [int(r["DequeueBufferDuration"]) / 1000 for _, r in paired]
        q = [int(r["QueueBufferDuration"]) / 1000 for _, r in paired]
        pct = statistics.mean(v > 8000 for v in dq) * 100
        count = f"{len(paired)}/{len(group)}"
        print(f"{name:11} {count:>9} {percentile([f[3] for f, _ in paired]):7.1f} "
              f"{percentile(rt):8.1f} {percentile([f[10] for f, _ in paired]):6.1f} "
              f"{percentile(dq):5.1f} {percentile(q):4.2f} {pct:7.1f}%")


if __name__ == "__main__":
    if len(sys.argv) < 2:
        sys.exit("Usage: python tools/ui-frame-report.py <instrumentation.log> [...]")
    summarize(sys.argv[1:])
    for path in sys.argv[1:]:
        if Path(path).with_suffix(".csv").is_file():
            buffers(path)
