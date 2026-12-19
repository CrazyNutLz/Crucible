"""Upper bounds and a four-worker replay from measured per-tick world costs.
No game code is executed here. The three experiments overlap and cannot be summed.
"""
import argparse
from pathlib import Path
import re

from report_profile import need, parse


SCENARIOS = ("world", "tick", "tile")


def analyze(text, skip=0, expected=None):
    text = text.split("CONSOLE: Forcing save")[0]
    profiles = parse(text)
    times = [dict(re.findall(r"(\w+)=([\d.]+)", line)) for line in text.splitlines()
             if "[NutTick] ticks=" in line]
    if expected is not None:
        profiles = profiles[:expected]
        times = times[:expected]
        need(len(profiles) == len(times) == expected, "missing matched samples")
    need(0 <= skip < len(profiles) <= len(times), "not enough matched windows")
    rows = []
    end = 0
    for index, ((head, dimensions, _, _), tick) in enumerate(zip(profiles, times)):
        count = int(head["ticks"])
        end += count
        need(count == int(tick["ticks"]) and end == int(head["lastTick"])
             and index + 1 == int(head["window"]) and int(head["droppedWindows"]) == 0,
             "tick and profile counters do not match")
        total = count * float(tick["meanMs"]) * 1e6
        need(int(head["worldNs"]) <= total + 51 * count, "world cost exceeds whole tick interval")
        row = dict(ticks=count, nanos=total, calls=int(head["worlds"]))
        for key in SCENARIOS:
            serial = int(head[key + "Ns"])
            lower = [int(head[key + f"Floor{n}Ns"]) for n in (2, 4, 8)]
            replay = int(head[key + "Replay4Ns"])
            # Each tick keeps its own barrier. The sum of per-tick maxima
            # bounds any single dimension's total, even if ranks change.
            biggest = max((int(d[key + "Ns"]) for d in dimensions), default=0)
            need(serial >= lower[0] >= lower[1] >= lower[2] >= biggest
                 and serial >= replay >= lower[1]
                 and all(n * cost >= serial for n, cost in zip((2, 4, 8), lower)),
                 ("broken scheduling bound", key, serial, lower, replay, biggest))
            row[key] = (serial, *lower, replay)
        if index >= skip:
            rows.append(row)
    return rows


def report(folder, skip=2):
    need((folder / ".passed").is_file() and (folder / ".passed").read_bytes() == (folder / ".isolated").read_bytes(),
         "only completed pack labs")
    rows = analyze((folder / "console.txt").read_text("utf8", errors="replace"), skip)
    ticks = sum(r["ticks"] for r in rows)
    calls = sum(r["calls"] for r in rows)
    total = sum(r["nanos"] for r in rows)
    print("ticks", ticks, "world calls", calls, "measured ms/tick including saves", round(total / ticks / 1e6, 4))
    print("Hypothetical and mutually exclusive. Barrier every tick. No cost for dependencies or handoff.")
    print("phase  serial_ms/t  floor2  floor4  floor8  replay4  headroom_us/t  ceiling4_pct_of_whole_tick")
    for key in SCENARIOS:
        serial, f2, f4, f8, cost = (sum(x) for x in zip(*(r[key] for r in rows)))
        values = [f"{ns / ticks / 1e6:.5f}" for ns in (serial, f2, f4, f8, cost)]
        print(f"{key:6}", *values, f"{(serial - cost) / ticks / 1000:.2f}", f"{(serial - f4) * 100 / total:.2f}")


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("folder", type=Path)
    cli.add_argument("--skip", default=2, type=int)
    args = cli.parse_args()
    report(args.folder, args.skip)
