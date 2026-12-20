"""Compare matched, completed pack labs. Ignore startup and shutdown windows."""
import argparse
import hashlib
from pathlib import Path
import re
import statistics


def read(folder, skip=1, quiet=False):
    def field(name, fallback=""):
        f = folder / name
        return f.read_text().strip() if f.exists() else fallback

    if not field(".passed") or field(".passed") != field(".isolated"):
        raise ValueError(f"{folder} is not a completed pack lab")
    text = (folder / "console.txt").read_text("utf8", errors="replace")
    sample = text.split("CONSOLE: Forcing save")[0]
    checkpoints = list(re.finditer(r"NutProbe round=\d+ events=\d+ unique=\d+", sample))
    if not checkpoints:
        raise ValueError(f"No completed rounds in {folder}")
    sample = sample[:checkpoints[-1].end()]
    def rows(prefix):
        return [dict(re.findall(r"(\w+)=([^\s]+)", line)) for line in sample.splitlines() if prefix in line][skip:]

    saves = rows("[NutSave] merged=true")
    ticks = rows("[NutTick] ticks=")
    if not saves or len(saves) != len(ticks) or any(t["saves"] != "1" for t in ticks):
        raise ValueError("Use one tick report per autosave with at least 100 ticks per window")
    worlds = [r["worlds"] for r in saves]
    identity = (
        hashlib.sha256((folder / "World/uid.dat").read_bytes()).digest(),
        field(".passed"), field(".machines", "0"), field(".products", "1"), field(".industrial", "0"),
        re.findall(r"NutProbe industrial round=.*? used=\d+", sample),
        field(".wireless-links", "0"), re.findall(r"NutProbe wireless round=.*? global=\d+", sample),
        field(".ae-lines", "0"), field(".ae-items", "0"), (folder / ".span-industry").is_file(),
        (folder / ".ae-standard").is_file(), (folder / ".ticket-industry").is_file(),
        field(".ae-ports", "1"), (folder / ".supply-chests").is_file(), (folder / ".fork-industry").is_file(),
        re.findall(r"NutProbe industrial round=.*? stock=(\d+)", sample),
        re.findall(r"NutProbe ae round=\d+ grids=\d+ delivered=\d+ finished=\d+ charge=\S+"
                   r"(?: ports=\d+ items=[0-9,]+)?", sample),
        [t["ticks"] for t in ticks], worlds,
        re.findall(r"NutProbe GT machines=(\d+) id=(\d+) inputs=(\d+) running=(\d+) outputs=(\d+) EU=(\d+)", sample)
    )
    fields = {}
    for batch, keys in [(saves, ("worldPassMs", "levelMs", "fmlMs", "chunkProviderMs", "otherWorldMs", "configMs")),
                        (ticks, ("meanMs", "ordinaryMs", "medianMs", "p95Ms", "p99Ms", "saveTickMs"))]:
        for key in keys:
            fields[key] = statistics.median(float(row[key]) for row in batch)
    fields["maximumTickMs"] = max(float(row["peakMs"]) for row in ticks)
    fields["allTicksMeanMs"] = statistics.mean(float(row["meanMs"]) for row in ticks)
    if not quiet:
        print(folder.name, "worlds", worlds, "worldPassMs", [float(s["worldPassMs"]) for s in saves])
    return identity, fields


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("baseline", type=Path)
    parser.add_argument("candidate", type=Path)
    parser.add_argument("--skip", type=int, default=1, help="discard the same number of initial windows in both runs")
    args = parser.parse_args()
    if args.skip < 0:
        parser.error("--skip must be non-negative")
    left, baseline = read(args.baseline, args.skip)
    right, candidate = read(args.candidate, args.skip)
    if left != right:
        raise ValueError("World identity, workload, recipe outcomes, tick windows or active dimension counts differ")
    print("Skipped initial windows", args.skip, "in each run. Medians except for maximumTickMs and allTicksMeanMs.")
    for key, old in baseline.items():
        new = candidate[key]
        change = f"{(new / old - 1) * 100:+.1f}%" if old else "n/a"
        print(f"{key:18} {old:10.4f} {new:10.4f} {change:>8}")
