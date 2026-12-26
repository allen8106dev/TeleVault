"""Compare two measure_scroll.py reports from the same device and gallery."""
import argparse
import json
from pathlib import Path
from math import isfinite


def compare(before, after, tolerance):
    if not isfinite(tolerance) or tolerance < 0:
        raise ValueError("Use a nonnegative tolerance percentage.")
    for key in ("package", "gestures", "gesture_ms", "settle_seconds"):
        if before[key] != after[key]:
            raise ValueError(f"Different {key}. Repeat with matching settings.")
    failures = []
    for key in ("main_work_ms", "present_interval_ms"):
        old, new = (report["recent_frames"].get(key) for report in (before, after))
        if not old and not new and key == "present_interval_ms":
            continue  # Some Android versions do not report presentation times.
        if not old or not new or min(old["samples"], new["samples"]) < 30:
            raise ValueError(f"Insufficient samples for {key}.")
        if not all(isfinite(row["p95"]) and row["p95"] > 0 for row in (old, new)):
            raise ValueError(f"Invalid p95 for {key}.")
        if new["p95"] > old["p95"] * (1 + tolerance / 100):
            failures.append(f"{key} p95 rose from {old['p95']} to {new['p95']} ms")
    return failures


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("before", type=Path)
    parser.add_argument("after", type=Path)
    parser.add_argument("--tolerance-percent", type=float, default=15)
    args = parser.parse_args()
    try:
        reports = [json.loads(path.read_text(encoding="utf-8")) for path in (args.before, args.after)]
        regressions = compare(*reports, args.tolerance_percent)
    except (OSError, ValueError, TypeError, KeyError) as error:
        parser.error(str(error))
    if regressions:
        raise SystemExit("\n".join(regressions))
    print("Available p95 timings are within tolerance.")
