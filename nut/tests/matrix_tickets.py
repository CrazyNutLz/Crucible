"""Validate the single late-anchor experiment after the synthetic server exits."""
import statistics

import level_check
import matrix_clocks as clocks
from matrix_storage import dimension
from report_cadence import check
from report_matrix import clean_run, rows, trace
import region_check
import ticket_check

AGES = (0, 1180, 1200, 1400, 1450, 1500, 1580, 1599, 10800)
N = 96


def replay(slot):
    return 32 <= slot < 64


def opportunity(age):
    # At entry the post-increment gate compares the OLD value with 1200.
    # Hodgepodge's callback at the first RETURN tests the new value.
    return 1 if age < 1200 else 200 - age % 200


def row_values(entry, slot):
    keys = ("slot age opened placed firstTicket idleAtTicket firstActive firstReset chunkGone worldGone "
            "lines issued made tick").split()
    r = {k: int(entry[k]) for k in keys}
    age = 10800 if replay(slot) else AGES[slot % 8]
    check(0 <= slot < N and r["slot"] == slot and r["age"] == age, "bad slot")
    check(r["opened"] == 401 + slot and r["placed"] == r["opened"] + age and r["tick"] == 14006,
          "changed placement schedule")
    t = r["firstTicket"]
    limit = r["tick"] - r["placed"]
    for field in ("firstTicket", "firstActive", "firstReset", "chunkGone", "worldGone"):
        check(-1 <= r[field] <= limit, "unobserved tick")
    check(r["chunkGone"] != 0 and r["worldGone"] != 0, "not placed")
    if r["worldGone"] >= 0:
        # The probe tests world presence first and stops after losing the world.
        check(r["chunkGone"] < r["worldGone"], "unobservable chunk after world exit")
    if t < 0:
        check(r["firstActive"] == r["firstReset"] == r["idleAtTicket"] == -1, "unforced activity")
    else:
        check(r["idleAtTicket"] >= 0 and r["worldGone"] == -1, "lost a ticketed world")
        check(all(v < 0 or v >= t for v in (r["firstActive"], r["firstReset"])), "premature activity")
    deadline = (12000 if replay(slot) else 2600) + slot - r["placed"]
    plant = t >= 0 and all(0 <= r[k] <= deadline for k in ("firstActive", "firstReset"))
    check(r["lines"] == 8 * plant, "unexpected plant admission")
    check(r["issued"] == r["made"] == r["lines"] * (8 if replay(slot) else 64), "wrong inventory")
    r["expectedBody"] = opportunity(age)
    return r


def parse(entries, batches):
    check(len(entries) == N and len(batches) == 36, "incomplete matrix")
    data = [row_values(entry, i) for i, entry in enumerate(entries)]
    for j, entry in enumerate(batches):
        r = {k: int(entry[k]) for k in ("round", "offset", "plants", "issued", "made", "tick")}
        step = (0, 190, 600, 1195)[j % 4]
        n = j // 4
        plants = sum(x["lines"] == 8 and replay(x["slot"]) == (n == 8) for x in data)
        issued = plants * 64 * ((n + 1) if n < 8 else 1)
        check(r["round"] == n and r["offset"] == step and r["tick"] == 2801 + n * 1200 + step, "batch tick")
        check(r["plants"] == plants and r["issued"] == issued and 0 <= r["made"] <= issued, "wrong batch")
        if step == 1195:
            check(r["made"] == issued, "unfinished batch")
        elif step == 600 and plants > 0:
            check(issued - 64 * plants < r["made"] < issued, "unobserved production")
    check(all(x["lines"] == 8 for x in data if x["age"] == 0), "control did not start")
    return data


def summary(data):
    result = []
    for age in AGES:
        items = [r for r in data if r["age"] == age]
        check(len(items) == (32 if age == 10800 else 8), "incomplete cohort")
        def lags(field):
            return [r[field] for r in items if r[field] >= 0]
        tickets, active, reset = map(lags, ("firstTicket", "firstActive", "firstReset"))
        first = opportunity(age)
        # A missing world precludes sampling the chunk on that callback. Report
        # first observed absence without imputing an exact chunk removal time.
        missing = [r for r in items if r["firstTicket"] < 0]
        absent = [r for r in missing if max(r["chunkGone"], r["worldGone"]) >= 0]
        delays = [min(x for x in (r["chunkGone"], r["worldGone"]) if x >= 0) for r in absent]
        when = [r["placed"] + d for r, d in zip(absent, delays)]
        result.append(dict(age=age, n=len(items), expectedBody=first, acquired=len(tickets),
                           by168=sum(t <= 168 for t in tickets), atExpected=tickets.count(first),
                           minTicket=min(tickets, default=None), maxTicket=max(tickets, default=None),
                           medianTicket=statistics.median(tickets) if tickets else None,
                           maxActive=max(active, default=None), maxReset=max(reset, default=None),
                           chunkGone=len(lags("chunkGone")), worldGone=len(lags("worldGone")),
                           noTicket=len(missing), stillObserved=len(missing) - len(absent),
                           absentBefore=sum(d < first for d in delays), absentAt=delays.count(first),
                           absentAfter=sum(d > first for d in delays),
                           minAbsent=min(delays, default=None), maxAbsent=max(delays, default=None),
                           minAbsentTick=min(when, default=None), maxAbsentTick=max(when, default=None),
                           activeNext=sum(r["firstActive"] == r["firstTicket"] + 1 for r in items
                                          if r["firstTicket"] >= 0),
                           resetNext=sum(r["firstReset"] == r["firstTicket"] + 1 for r in items
                                         if r["firstTicket"] >= 0),
                           lines=sum(r["lines"] for r in items), made=sum(r["made"] for r in items)))
    return result


def only_anchor(folder):
    tiles, count, positions = [], 0, set()
    for file in (folder / "region").glob("*.mca"):
        for x, z, c in region_check.chunks(file):
            check((x, z) not in positions, "duplicate chunk")
            positions.add((x, z))
            count += 1
            for tile in c[b"TileEntities"]:
                pos = (tile[b"x"], tile[b"y"], tile[b"z"])
                if pos == (4, 95, 4) or tile[b"id"] == b"RCAdminAnchorTile":
                    tiles.append(((x, z), pos, tile[b"id"]))
                check(tile[b"id"] not in (b"BaseMetaTileEntity", b"BaseMetaPipeEntity", b"Hopper"),
                      "unexpected industrial tile")
    check(tiles == [((0, 0), (4, 95, 4), b"RCAdminAnchorTile")], "missing or moved anchor")
    return count


def save_alignment(data):
    """Compare observations to the existing save -> unload -> next callback sequence.

    Sampling occurs before world updates. A first ticket seen on callback s+1
    can already have been acquired in the world tick that ended in save s.
    Do not count an already absent world, or impute the source of an unload.
    """
    hits = []
    for tick in range(400, 14001, 400):
        waiting = []
        for r in data:
            dt = tick - r["placed"]
            if dt < 0 or 0 <= r["worldGone"] <= dt + 1 or 0 <= r["chunkGone"] <= dt + 1:
                continue
            if not 0 <= r["firstTicket"] <= dt + 1:
                waiting.append(r)
        if waiting:
            hits.append(dict(tick=tick, waiting=len(waiting),
                             absentTwoLater=sum(r["worldGone"] == tick+2-r["placed"] for r in waiting)))
    return hits


def inactive_ticks(data, actual):
    # Initially all 256 slots are released on callback 21+i, before the
    # world tick. Only 96 return on callback 401+i. worldGone is observed
    # on the first callback after a disappearance, not the unload tick.
    check(len(data) == N, "missing anchor case")
    result = []
    for i in range(len(clocks.TARGETS)):
        loaded = 20 + i
        if i < N:
            r = data[i]
            end = actual + 1 if r["worldGone"] < 0 else r["placed"] + r["worldGone"]
            check(r["slot"] == i and r["opened"] == 401+i and r["opened"] < end <= actual+1, "bad lifetime")
            loaded += end - r["opened"]
        result.append(actual - loaded)
    return result


def rotations(seed, stopped):
    written, inherited = [], []
    for i, dim in enumerate(clocks.TARGETS):
        directory = f"PERSONAL_DIM_{dim}"
        current = stopped / directory / "level.dat"
        old = stopped / directory / "level.dat_old"
        origin = seed / directory / "level.dat"
        check(all(p.resolve() == p and p.is_file() for p in (current, old, origin)), "invalid level path")
        written.append(current)
        if i < N:
            written.append(old)
        else:
            # Unopened controls save once on release. The previous file must
            # be identical to the entire seed level, including the gzip bytes.
            check(old.read_bytes() == origin.read_bytes(), "control previous level changed")
            inherited.append(old)
    return written, inherited


def validate(seed, stopped, text):
    check(stopped.resolve() == stopped and stopped.parent.name.startswith("nut-pack-")
          and (stopped.parent / ".isolated").read_text() == "256"
          and (stopped.parent / ".matrix").read_text() == "tickets", "not an isolated ticket run")
    check("NutMatrix ready mode=tickets" in text and "NutMatrix COMPLETE mode=tickets tick=14006" in text,
          "not a complete ticket run")
    clean_run(text)
    frames, saves, _ = trace(text.split("NutMatrix COMPLETE")[0])
    check(len(frames) == len(saves) == 35, "wrong save count")
    data = parse(rows(text, "NutMatrix late "), rows(text, "NutMatrix lateBatch "))
    check(not list(stopped.rglob("level.dat_new")), "unfinished level rotation")
    clock = clocks.verify_schedule(seed, stopped, "tickets", 14006, lambda actual: inactive_ticks(data, actual))
    written, inherited = rotations(seed, stopped)
    check(len(written) == 352 and len(inherited) == 160, "wrong generation counts")
    level_check.compare(seed / "level.dat", written, stopped / "level.dat")
    level_check.compare(seed / "level.dat", inherited, seed / "level.dat")
    chunks = 0
    for slot in range(256):
        p = stopped / ("PERSONAL_DIM_" + str(1100 + slot))
        present = slot < N and data[slot]["firstTicket"] >= 0
        ticket_check.verify_file((p / "forcedchunks.dat").read_bytes(), present)
        if slot >= N:
            check(not list((p / "region").glob("*.mca")), "unexpected extra region")
        elif data[slot]["lines"]:
            chunks += dimension(p, 8 if replay(slot) else 64)
        else:
            chunks += only_anchor(p)
    aux = sum(dimension(stopped / f"PERSONAL_DIM_{d}", 16) for d in (1380, 1381))
    result = dict(saves=len(saves), levels=len(written)+len(inherited), inherited=len(inherited),
                  newLevels=len(written), clocks=clock, chunks=chunks, aux=aux,
                  saveAlignment=save_alignment(data),
                  issued=sum(r["issued"] for r in data), made=sum(r["made"] for r in data))
    return result, summary(data)
