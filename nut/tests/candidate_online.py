"""Separate lab checks for an online, per-world eBackup capture. Never claim atomicity."""
from collections import Counter
import re

import ae_check
import candidate_check as core
import level_check
import wireless_check
from report_cadence import check


def times(folder, items):
    level = level_check.metadata(level_check.unpack(folder / "level.dat"), items)[b"Data"]
    binary = (folder / "personalspace_metadata.cfg").read_bytes()
    fields = {}
    for name, key in core.TIME_FIELDS.items():
        raw, = re.findall(rb"(?m)^[ \t]*" + re.escape(name) + rb"=([a-z0-9-]+)\r?$", binary)
        fields[key] = int(raw == b"true") if raw in (b"true", b"false") else int(raw)
    return level, fields, core.read_personal(binary, fields)


def clocks(prior, folder, step, console=None):
    # The previous launch might itself be reading the raw online archive.
    # Detect a discontinuity and prove which time the mod actually chose.
    loaded = {}
    if console is not None:
        for row in core.checkpoints(console, "clock dim="):
            dim = int(row["dim"])
            check(dim not in loaded, "duplicate first clock")
            loaded[dim] = int(row["day"]), int(row["total"]), int(row["tick"])
        check(loaded.keys() == core.layout(step).keys(), "missing first-load observations")
    differences, inherited = [], []
    start = Counter()
    changed = Counter()
    first = []

    def examine(base, current, items):
        dim = int(current.name.rsplit("_", 1)[-1])
        initial, cfg, before = times(base, items)
        last, actual, after = times(current, items)
        check(before == after, "non-clock private settings changed")
        drift_before = initial[b"DayTime"] - cfg[b"DayTime"]
        inherited.append(drift_before)
        delta = last[b"Time"] - initial[b"Time"]
        check(delta > 0, "world clock did not advance")
        if loaded:
            day, absolute, tick = loaded[dim]
            elapsed = absolute - initial[b"Time"]
            check(0 < elapsed <= tick, "wrong regular time at startup")
            first.append(tick - elapsed)
            if day == cfg[b"DayTime"] + elapsed:
                start["same" if not drift_before else "config"] += 1
            else:
                check(day == initial[b"DayTime"] + elapsed, "unexpected startup time source")
                start["level"] += 1
            origin = day - elapsed
        else:
            check(not drift_before, "need cold-load samples for mixed prior")
            origin = initial[b"DayTime"]
        check(last[b"DayTime"] == origin + delta, "in-run day counter drift")
        for key, val in actual.items():
            if val != last[key]:
                changed[key.decode("ascii")] += 1
        offset = last[b"DayTime"] - actual[b"DayTime"]
        differences.append(offset)
        check(0 <= offset <= delta, "sidecar clock outside launch")
        return delta

    result = core.inspect_assets(prior, folder, step, examine)
    result.update(startClock=dict(start), inconsistentFields=dict(changed),
                  maxInheritedLag=max(inherited), minInheritedLag=min(inherited),
                  clockFieldsMatch=not bool(changed), minSidecarLag=min(differences), maxSidecarLag=max(differences),
                  ageSpread=result["maxClock"] - result["minClock"])
    if first:
        result.update(firstOffsets=sorted(set(first)))
    print("clock state", result)
    return result


def scheduler_samples(text):
    rows = {}
    for line in text.splitlines():
        if "NutProbe aeScheduler " not in line:
            continue
        row = dict(re.findall(r"(\w+)=(\S+)", line))
        key = int(row["index"]), int(row["clock"])
        values = list(map(float, row["energy"].split(",")))
        check(key not in rows and 0 <= key[0] < core.NETWORKS and len(values) == core.LINES
              and all(0 < v <= 16000000 for v in values), "invalid scheduler observation")
        rows[key] = values
    return rows


def check_grid_clock(events, sampled, d, tick, cells):
    # The first round had no scheduler probe. Use two bracketing Bukkit saves
    # and this constant, settled workload as an independent prediction ONLY.
    lo = max(t for i, t in events if i == d and t < tick)
    hi = min(t for i, t in events if i == d and t > tick)
    check(hi - lo == 400, "missing bracketing automatic save")
    charge = events[d, lo]
    after = events[d, hi]
    check(len(cells) == len(charge) == len(after) == core.LINES, "missing cell")
    check(all(a > v > b for a, v, b in zip(charge, cells, after)), "outside bracketing energy")
    if sampled:
        check(sampled.get((d, tick)) == cells, "snapshot differs from exact scheduler reading")
        return len(cells)
    per_tick = [(a - b) / (hi - lo) for a, b in zip(charge, after)]
    check(all(rate == 87.34375 for rate in per_tick), "fixture not in steady state")
    check([v - (tick + 1 - lo) * rate for v, rate in zip(charge, per_tick)] == cells,
          "first run energy prediction disagrees")
    return 0


def backup_grids(folder, console, step):
    world = folder / "World"
    ids = ae_check.registry(world, False)
    events = core.observed_saves(console)
    samples = scheduler_samples(console)
    check(bool(samples) == (step > 1), "missing backup phase measurements")
    links = core.checkpoints(console, "wireless round=")[-1]
    check((links["dynamo"], links["hatch"]) == ("15040", "207"), "wireless endpoint IDs")
    total = exact = 0
    for d in range(core.NETWORKS):
        tag = ae_check.snapshot(world, d)
        cells = ae_check.check_chunk(tag, ids, d, core.LINES, core.BATCH, core.PORTS)
        wireless_check.verify_tiles(tag[b"TileEntities"], d, 4, links)
        exact += check_grid_clock(events, samples, d, tag[b"LastUpdate"], cells)
        total += sum(cells)
    wireless_check.validate_map(world, 32)
    return dict(energy=total, exactSchedulerCells=exact, predictedOnly=core.NETWORKS * core.LINES - exact)
