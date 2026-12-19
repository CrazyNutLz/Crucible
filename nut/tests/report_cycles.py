"""Summarize repeated auto-unloads of PersonalSpace dimensions in a stopped lab."""
import argparse
from pathlib import Path
import re
import statistics


def report(folder):
    if not (folder / ".passed").is_file() or (folder / ".passed").read_bytes() != (folder / ".isolated").read_bytes():
        raise ValueError(f"{folder} is not a completed pack lab")
    text = (folder / "console.txt").read_text("utf8", errors="replace")
    count, = map(int, re.findall(r"NutProbe cycleComplete worlds=(\d+)", text))
    for lap in (1, 2):
        begin = text.index(f"NutProbe cycleStart lap={lap} worlds=")
        end = text.index(f"NutProbe cycleReleased lap={lap} ", begin)
        events = text[begin:end]
        ticks, peak, wall = re.search(r"ticks=(\d+) maxGapMs=([\d.]+) wallMs=([\d.]+)", text[end:]).groups()
        saves = [(int(dim), float(save), float(wait)) for dim, save, wait in re.findall(
            r"\[NutUnload\] dim=(\d+) saveMs=([\d.]+) flushMs=([\d.]+)", events) if 1100 <= int(dim) < 1100 + count]
        if sorted(dim for dim, _, _ in saves) != list(range(1100, 1100 + count)):
            raise ValueError("Missing or repeated private world save")
        waited = [int(n) for dim, n in re.findall(r"\[NutUnload\] dim=(\d+) action=(?:unload|limit) ticks=(\d+)", events)
                  if 1100 <= int(dim) < 1100 + count]
        delays = (min(waited), max(waited)) if waited else "off"
        print(folder.name, "lap", lap, "worlds", count, "ticks", ticks, "peak gap ms", peak, "wall ms", wall,
              "deferred ticks range", delays, "deadlines", events.count("action=limit "))
        reloaded = [line for line in text.splitlines() if f"NutProbe reloaded lap={lap} " in line]
        if reloaded:
            row, = [dict(re.findall(r"(\w+)=(\d+)", line)) for line in reloaded]
            if int(row["worlds"]) != count:
                raise ValueError("Wrong number of reloads")
            print("  initDimension + inventory ms", {key[:-2]: round(int(row[key]) / 1e6, 3)
                  for key in ("totalNs", "medianNs", "p95Ns", "maxNs")})
            if "opens" in row:
                before, = [dict(re.findall(r"(\w+)=(\d+)", line)) for line in text.splitlines()
                           if f"NutProbe reloadStart lap={lap} " in line]
                print("  region activity over reload phase",
                      {key: int(row[key]) - int(before[key]) for key in ("opens", "bulk", "created", "openNs")})
        peak_count = re.search(r"^.*maxRemoved=(\d+)", text[end:])
        if peak_count:
            print("  max removals per tick", peak_count[1], "held for a slot after deadline", events.count("action=pace "))
        # A periodic save may land in the middle of the release window.
        # Report it separately from the per-world synchronous flush samples.
        bulk = re.findall(r"\[NutSave\] merged=true complete=true worlds=(\d+)[^\n]*?worldPassMs=([\d.]+)", events)
        autosave_ticks = re.findall(r"\[NutTick\] ticks=[^\n]*?saveTickMs=([\d.]+)", events)
        print("  autosaves during release (worlds, world pass ms)", bulk, "save tick ms", autosave_ticks)
        for key, index in (("save", 1), ("flush", 2)):
            values = sorted(row[index] for row in saves)
            print(f"  {key} ms median={statistics.median(values):.3f} p95={values[(count * 95 - 1) // 100]:.3f}"
                  f" max={max(values):.3f}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("labs", nargs="+", type=Path)
    for lab in parser.parse_args().labs:
        report(lab)
