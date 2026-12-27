"""Offline checks for stopped clones produced by CandidateProbe. Never open a live world."""
import math
from pathlib import Path
import re
from types import SimpleNamespace

import ae_check
import level_check
import matrix_storage
import region_check
import report_matrix
import wireless_check
from report_cadence import check

COUNT = 256
AUX = (1380, 1381)
NETWORKS, LINES, PORTS, BATCH = 16, 8, 4, 8192


def layout(step):
    check(step in (0, 1, 2, 3), "unexpected pass")
    plans = matrix_storage.outputs()
    check(len(plans) == COUNT and set(plans) == {8, 16, 24, 56}, "changed Pilot fixture")
    return {**{1100 + i: min(64, target + step * 8) for i, target in enumerate(plans)},
            **{d: 16 for d in AUX}}


def inventory(step):
    return sum(layout(step).values()) * LINES


def checkpoints(text, prefix):
    return [dict(re.findall(r"(\w+)=(\S+)", row)) for row in text.splitlines() if "NutMatrix " + prefix in row]


def dedicated_dispatch(text, step, *, candidate="rc2"):
    """Only for this frozen pack. Hodgepodge 2.7.221 registers the time limit on the client."""
    check(candidate in ("rc2", "rc3"), "unknown candidate")
    expected = {2: candidate, 3: "rc1-be5ea55"}
    check(step in expected and "Service=LaunchWrapper Env=SERVER" in text, "expected dedicated server")
    check(checkpoints(text, "dispatchProfile=") == [dict(dispatchProfile=expected[step], tick="0")],
          "missing or repeated dispatch guard")
    rows = checkpoints(text, "embedded ")
    check(rows == [dict(first="55", next="0", ticks="2", disconnect="1", tick="766")],
          "unexpected synthetic dispatch")
    return rows[0]


def audited(text, step, limit, restart_recommended=False):
    if restart_recommended and step != 2:
        check(step == 3 and text.count("NutMatrix dispatchProfile=rc1-be5ea55 tick=0") == 1,
              "expected guarded RC.1 rollback after the stopped candidate copy")
    check(step in (1, 2, 3) and 7200 <= limit <= 72000 and limit % 1200 == 0, "run limits")
    beats = [390, *range(700, limit, 400)]
    rows = checkpoints(text, "audit table=")
    check([int(r["tick"]) for r in rows] == beats, "missing or reordered tick audit")
    initial, final = inventory(step - 1), inventory(step)
    previous = initial
    table = "ActiveChunkMap" if step == 1 or restart_recommended else "TLongShortHashMap"
    for t, row in zip(beats, rows):
        count = 9 * (COUNT + len(AUX) + (35 if 700 <= t < 1130 else 0))
        check(row["table"] == table and int(row["forced"]) == count, "active table or forced footprint")
        check(int(row["initial"]) == initial and int(row["input"]) == (0 if t == 390 else final - initial),
              "production resumed from wrong ledger")
        current = int(row["items"])
        check(previous <= current <= final and (t > 390 or current == initial) and (t < 1900 or current == final),
              "GT production regression")
        previous = current
        check(t // 400 - 1 <= int(row["minSaves"]) <= int(row["maxSaves"]), "missing world save events")
    return rows


def transfers(text, step, limit):
    rows = checkpoints(text, "wireless round=")
    ticks = [390, *range(700, limit, 400)]
    check(len(rows) == len(ticks), "incomplete wireless trace")
    for i, (row, tick) in enumerate(zip(rows, ticks)):
        check((int(row["tick"]), int(row["round"])) == (tick, i), "wireless sample order")
        # Two independent schedules. The new dynamos start at tick 390.
        # The hatch manager consumes up to 128000 EU per link at server tick END.
        state = tuple(int(row[k]) for k in ("pending", "delivered", "global"))
        released = step > 1 or tick > 2390
        received = 6144000 if step > 1 or tick > 6000 else 4096000 if tick > 4000 else 0
        supply = 6144528
        expected = (0, received, supply - received) if released else (supply, 0, 0)
        check(state == expected, f"wireless deposit and withdrawals at {tick}: {state} vs {expected}")
    return rows


def network_history(text, step, limit):
    rows = checkpoints(text, "ae round=")
    ticks = [390, *range(700, limit, 400)]
    check(len(rows) == len(ticks), "missing AE checkpoints")
    n = NETWORKS * LINES
    expected = [sum(BATCH - (i * PORTS + p) for i in range(n)) for p in range(PORTS)]
    previous = [0] * PORTS
    last = None
    done = 0
    for i, (row, tick) in enumerate(zip(rows, ticks)):
        check((int(row["round"]), int(row["tick"]), int(row["ports"])) == (i, tick, PORTS), "wrong ME round")
        check(int(row["grids"]) == (n if i else 0), "grid count")
        quantities = list(map(int, row["items"].split(",")))
        check(len(quantities) == PORTS and sum(quantities) == int(row["delivered"])
              and all(a <= b <= c for a, b, c in zip(previous, quantities, expected)), "mixed item balance")
        previous = quantities
        check(done <= int(row["finished"]) <= n * PORTS, "port count")
        done = int(row["finished"])
        charge = float(row["charge"])
        if step == 1 and not i:
            check(charge == 0 and not any(quantities) and done == 0, "nonempty new grid")
            continue
        check(math.isfinite(charge) and 0 < charge <= n * 16000000
              and (last is None or charge < last), "ME charge did not decrease")
        last = charge
        if step > 1 or tick >= 5100:
            check(quantities == expected and done == n * PORTS, "unfinished ME transfer")
    return rows, sum(expected)


def validate_run(console, reference, folder, prior, step, limit, restart_recommended=False):
    check(console.count("NutMatrix ready pass=") == console.count("NutMatrix COMPLETE pass=") == 1, "incomplete probe")
    check(f"NutMatrix ready pass={step} " in console and f"NutMatrix COMPLETE pass={step} " in console,
          "unrecognized restart")
    check("Stopping server" in console and "Save complete." in console and "NutMatrix FAILED" not in console
          and "NutCompat FAILED" not in console and "NutProbe FAILED" not in console, "probe failure")
    check(report_matrix.startup_signature(reference) ==
          report_matrix.startup_signature(console.split("NutMatrix ready pass=")[0]), "different startup errors")
    report_matrix.clean_run(console.replace("NutMatrix ready pass=", "NutMatrix ready mode="))
    compat = {1: ["inventory", "detachedWatcher"], 2: ["inventory", "charge", "worldEdit"], 3: []}
    expected = compat[1] if restart_recommended else compat[step]
    check(re.findall(r"NutCompat PASS (\w+)", console) == expected, "incomplete compatibility run")
    audit = audited(console, step, limit, restart_recommended)
    transfers(console, step, limit)
    rows, amount = network_history(console, step, limit)
    args = SimpleNamespace(dimensions=NETWORKS, ae_lines=LINES, ae_items=BATCH, ae_standard=False,
                           ae_ports=PORTS, wireless_links=4, build_industry=step == 1, rounds=len(rows) - 1)
    # Same wireless probe as the single-world series, different plugin prefix.
    wireless = wireless_check.verify(console.replace("NutMatrix wireless ", "NutProbe wireless "), folder, args)
    if step > 1:
        ae_check.readback(prior, args, rows[0], console)
    print("PASS audit", len(audit), "GT", inventory(step - 1), "->", inventory(step), "AE items", amount)
    return dict(rounds=len(audit), gtBefore=inventory(step - 1), gtEnd=inventory(step),
                gtAdded=inventory(step) - inventory(step - 1), aeItems=amount,
                transferredEU=int(wireless["delivered"]), wirelessEU=int(wireless["global"]))


def observed_saves(console):
    positions = {}
    for line in console.splitlines():
        if "NutProbe aeStored index=" not in line:
            continue
        row = dict(re.findall(r"(\w+)=(\S+)", line))
        d, clock = int(row["index"]), int(row["clock"])
        values = list(map(float, row["energy"].split(",")))
        check(len(values) == LINES and 0 <= d < NETWORKS and all(0 < v <= 16000000 for v in values),
              "invalid save checkpoint")
        key = d, clock
        check(positions.setdefault(key, values) == values, "different charges at same save clock")
    return positions


def check_stop_charge(samples, d, clock, cells):
    """Cross-check this constant-load fixture, without calling a prediction an exact observation."""
    clocks = sorted(t for i, t in samples if i == d)
    check(len(clocks) >= 3, "insufficient settled AE saves")
    a, b, c = clocks[-3:]
    check(c - b == b - a == 400 and 0 < clock - c < 400, "missing save or stale shutdown")
    older, before, recent = (samples[d, x] for x in (a, b, c))
    check(len(older) == len(before) == len(recent) == len(cells) == LINES, "incomplete energy sample")
    # WorldSaveEvent follows the world tick. LastUpdate at shutdown corresponds
    # to the next scheduler phase. This offset is specific to the lab fixture.
    for start, prev, last, charge in zip(older, before, recent, cells):
        check(start - prev == prev - last == 400 * 87.34375, "non-steady ME port")
        check(0 < charge == last - (clock - c + 1) * 87.34375, "wrong final ME charge")


def final_readings(console):
    before, stop, after = console.partition("Stopping server")
    segment, save, later = after.partition("Saving worlds")
    check(stop and save and "NutProbe aeStopping " not in before and "NutProbe aeStopping " not in later,
          "expected AE readings strictly between plugin disable and saving")
    return ae_check.states(segment, NETWORKS, LINES, 16000000, "aeStopping")


def grids(folder, console, backup, restart_recommended=False):
    world = folder / "World"
    ids = ae_check.registry(world, False)
    positions = observed_saves(console)
    stopping = final_readings(console) if restart_recommended else None
    check(not restart_recommended or not backup, "cannot apply a stop observation to a backup")
    links = checkpoints(console, "wireless round=")[-1]
    check((links["dynamo"], links["hatch"]) == ("15040", "207"), "wireless endpoint IDs")
    total = exact = 0
    for d in range(NETWORKS):
        tag = ae_check.snapshot(world, d)
        values = ae_check.check_chunk(tag, ids, d, LINES, BATCH, PORTS)
        wireless_check.verify_tiles(tag[b"TileEntities"], d, 4, links)
        clock = tag[b"LastUpdate"]
        if (d, clock) in positions:
            check(positions[d, clock] == values, f"ME power mismatch on save {d} at {clock}")
            exact += LINES
        else:
            check(not backup, f"missing backup save checkpoint {d} at {clock}")
            check_stop_charge(positions, d, clock, values)
        if stopping is not None:
            check(stopping[d] == (clock, values), f"shutdown sample differs from saved AE cell at {d}")
            check((d, clock) not in positions, "unexpected duplicate shutdown checkpoint")
            exact += LINES
        total += sum(values)
    wireless_check.validate_map(world, 32)
    return dict(energy=total, exactCellsAtSave=exact, predictedOnly=NETWORKS * LINES - exact,
                savedEvents=len(positions))


def prior_generation(old, data):
    # A world saved only once rotates the previous level.dat to level.dat_old.
    # Only accept the exact bytes of this world's direct predecessor.
    if old.name != "level.dat_old":
        return False
    prior = old.with_name("level.dat")
    return prior.is_file() and prior.resolve() == prior and prior.read_bytes() == data


def level_files(base, world, *, rotations=False):
    ref = level_check.unpack(base / "level.dat")
    count, items = level_check.parse_items(ref)
    previous = level_check.metadata(ref, items)
    current = level_check.metadata(level_check.unpack(world / "level.dat"), items)
    liquids = current[b"Forge"][b"DefaultFluidList"]
    check(sorted(liquids) == sorted(previous[b"Forge"][b"DefaultFluidList"]), "fluid list changed")
    seen = unchanged = rotated = 0
    for name in ("level.dat", "level.dat_old"):
        for file in world.rglob(name):
            check(file.is_file() and file.resolve() == file, "redirected level")
            old = base / file.relative_to(world)
            data = file.read_bytes()
            root = level_check.metadata(level_check.unpack_bytes(data), items)
            check(root[b"Data"][b"LevelName"] == file.parent.name.encode("ascii")
                  and root[b"FML"] == previous[b"FML"], "registry or world name drift " + file.parent.name)
            if old.is_file() and data == old.read_bytes():
                unchanged += 1
            elif rotations and prior_generation(old, data):
                check(sorted(root[b"Forge"][b"DefaultFluidList"]) == sorted(liquids), "rotated fluid names changed")
                rotated += 1
            else:
                check(root[b"Forge"][b"DefaultFluidList"] == liquids, "changed fluid order in a fresh level")
            seen += 1
    check(seen >= 2 * 259, "incomplete global or private levels")
    summary = dict(levels=seen, unchangedLevels=unchanged, itemData=count)
    if rotations:
        summary["rotatedLevels"] = rotated
    return summary


TIME_FIELDS = {
    b"I:rainTime": b"rainTime", b"I:thunderTime": b"thunderTime", b"S:worldTime": b"DayTime",
    b"B:raining": b"raining", b"B:thundering": b"thundering",
}


def read_personal(data, level):
    """Keep every other byte and compare the live clock/weather fields to their own level.dat."""
    stable = data
    for field, key in TIME_FIELDS.items():
        value = level[key]
        if field.startswith(b"B:"):
            check(value in (0, 1), "invalid weather state")
            raw = b"true" if value else b"false"
        else:
            raw = str(value).encode("ascii")
        pattern = rb"(?m)^([ \t]*" + re.escape(field) + rb"=)" + raw + rb"(?=\r?$)"
        stable, matches = re.subn(pattern, rb"\g<1><level>", stable)
        check(matches == 1, f"dimension field disagrees with level or missing {key}")
    return stable


def personal(base, world, items):
    def read(path):
        level = level_check.metadata(level_check.unpack(path / "level.dat"), items)[b"Data"]
        return level, read_personal((path / "personalspace_metadata.cfg").read_bytes(), level)

    before, original = read(base)
    after, current = read(world)
    check(current == original, "private dimension settings changed")
    elapsed = after[b"Time"] - before[b"Time"]
    check(elapsed > 0 and after[b"DayTime"] - before[b"DayTime"] == elapsed, "different elapsed world clocks")
    return elapsed


def check_world(prior, folder, step):
    """The normal stopped-save path requires every clock, weather and setting to match."""
    return inspect_assets(prior, folder, step, personal)


def inspect_assets(prior, folder, step, inspect_clocks):
    """Use a separate clock audit for online captures. Report stale sidecars explicitly."""
    for root in (prior, folder):
        check(isinstance(root, Path) and root.resolve() == root and root.name.startswith("nut-pack-")
              and (root / ".isolated").read_text() == "256", "not an isolated fixture")
        check((root / "World").resolve() == root / "World", "not a direct World folder")
    region_check.verify_preserved(prior, folder)
    world, base = folder / "World", prior / "World"
    check(not list(world.rglob("level.dat_new")), "unfinished level.dat rotation")
    names = {"PERSONAL_DIM_" + str(k) for k in layout(step)}
    check({p.name for p in world.glob("PERSONAL_DIM_*")} == names, "dimension set changed")
    missing = [f for f in base.rglob("*") if f.is_file() and f.name != "session.lock"
               and not (world / f.relative_to(base)).is_file()]
    check(not missing, f"missing {len(missing)} original world files")
    meta = level_files(base, world)
    _, items = level_check.parse_items(level_check.unpack(base / 'level.dat'))
    elapsed = []
    for i, target in layout(step).items():
        path = world / f"PERSONAL_DIM_{i}"
        try:
            elapsed.append(inspect_clocks(base / path.name, path, items))
            check((path / "level.dat_old").is_file(), "no prior level")
            matrix_storage.dimension(path, target)
        except Exception as exc:
            raise ValueError("checking private dimension " + str(i)) from exc
    count = 0
    files = list(world.rglob("region/r.*.*.mca"))
    for file in files:
        count += sum(1 for _ in region_check.chunks(file))
    check(count == len(region_check.occupied(world)), "chunk count discrepancy")
    print("PASS asset layout", step, meta, len(files), "regions", count, "saved chunks", inventory(step), "stone")
    return dict(**meta, regions=len(files), chunks=count, items=inventory(step),
                minClock=min(elapsed), maxClock=max(elapsed))
