"""Measure an already-open Photos timeline; never taps, installs, clears data or changes settings.

Usage: python scripts/measure_scroll.py --adb PATH --serial SERIAL --output build/performance/before.json
Start each comparison at the same timeline position and use the same build variant/device conditions.
"""
import argparse
import json
from pathlib import Path
import re
import subprocess
import time
from statistics import median


def frame_timings(raw):
    """Summarize only frame timestamps, never window titles or content."""
    spans = {
        "main_work_ms": ("HandleInputStart", "SyncQueued"),
        "render_queue_ms": ("SyncQueued", "SyncStart"),
        "draw_commands_ms": ("IssueDrawCommandsStart", "SwapBuffers"),
        "dequeue_ms": (None, "DequeueBufferDuration"),
    }
    values = {label: [] for label in spans}
    intervals = []
    fields, last = [], 0
    for line in raw.splitlines():
        if line.startswith("Flags,"):
            fields, last = line.strip(",").split(","), 0
            continue
        if not fields or not line.startswith("0,"):
            continue
        try:
            row = dict(zip(fields, map(int, line.strip(",").split(","))))
        except ValueError:
            continue
        for label, (start, end) in spans.items():
            if end in row and (not start or start in row):
                elapsed = row[end] - (row[start] if start else 0)
                if 0 <= elapsed < 10**9:
                    values[label].append(elapsed / 10**6)
        presented = row.get("DisplayPresentTime", 0)
        if 0 < presented < 2**63 - 1 and presented > last:
            # Leave out idle gaps between gestures. Android retains only recent frames here.
            if last and presented - last < 150_000_000:
                intervals.append((presented - last) / 10**6)
            last = presented
    values["present_interval_ms"] = intervals
    return {
        label: {"samples": len(samples), "median": round(median(samples), 2),
                "p95": round(sorted(samples)[int(.95 * (len(samples) - 1))], 2)}
        for label, samples in values.items() if samples
    }

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--adb", required=True)
parser.add_argument("--serial", required=True)
parser.add_argument("--package", default="com.allen.televault")
parser.add_argument("--output", required=True)
parser.add_argument("--gesture-ms", type=int, default=300)
parser.add_argument("--settle-seconds", type=float, default=1.0)
parser.add_argument("--swipes-per-direction", type=int, default=4)
args = parser.parse_args()
if args.gesture_ms < 1 or args.settle_seconds < 0 or args.swipes_per_direction < 1:
    parser.error("Use positive gesture duration/count and nonnegative settle time.")


def shell(*command):
    return subprocess.check_output([args.adb, "-s", args.serial, "shell", *command], text=True, timeout=30)


def require_foreground():
    focus = shell("dumpsys", "window")
    if not any(args.package + "/" in line for line in focus.splitlines() if "mCurrentFocus=" in line):
        raise SystemExit("Open the app's Photos timeline before measuring.")


require_foreground()
sizes = re.findall(r"(\d+)x(\d+)", shell("wm", "size"))
width, height = map(int, sizes[-1])
shell("dumpsys", "gfxinfo", args.package, "reset")
started = time.monotonic()
for reverse in (False, True):
    for _ in range(args.swipes_per_direction):
        require_foreground()
        top, bottom = int(height * .30), int(height * .75)
        start, end = (top, bottom) if reverse else (bottom, top)
        shell("input", "swipe", str(width // 2), str(start), str(width // 2), str(end), str(args.gesture_ms))
        time.sleep(args.settle_seconds)
stats = shell("dumpsys", "gfxinfo", args.package, "framestats")
# Keep performance counters only; no photo names, account data, screenshots or logs.
prefixes = ("Total frames rendered:", "Janky frames:", "50th percentile:", "90th percentile:",
            "95th percentile:", "99th percentile:", "Number ", "50th gpu percentile:", "90th gpu percentile:")
result = {"package": args.package, "duration_seconds": round(time.monotonic() - started, 2),
          "gestures": args.swipes_per_direction * 2, "gesture_ms": args.gesture_ms,
          "settle_seconds": args.settle_seconds,
          "recent_frames": frame_timings(stats),
          "counters": list(dict.fromkeys(line.strip() for line in stats.splitlines() if line.startswith(prefixes)))}
output = Path(args.output)
output.parent.mkdir(parents=True, exist_ok=True)
output.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
print(json.dumps(result, indent=2))
