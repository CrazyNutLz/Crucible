"""Offline, synthetic-only accounting of PersonalSpace world clocks across matrix transitions."""
from collections import Counter
from pathlib import Path
import re

import level_check
from report_cadence import check
from report_matrix import stages

TARGETS = tuple(range(1100, 1356))
AUX = (1380, 1381)
DYNAMIC = {"S:worldTime": b"DayTime", "I:rainTime": b"rainTime", "I:thunderTime": b"thunderTime"}


def inactive_ticks(profile=False):
    """Plan from the matrix probe. A slot always unloads and reloads at the same
    offset (slot modulo 128). Empty fixture reloads in the same tick add zero.
    Auxiliary worlds are handled separately. All begin the run already loaded.
    """
    missing = [0] * len(TARGETS)
    total = 0
    for name in stages(profile):
        kind, count = name.split(".")
        warm = 1600 if kind == "fixedIdle" and count != "32" else 800 if profile and name == "empty.256" else 400
        samples = 400 if profile and not kind.endswith("Run") else 800
        for i in range(int(count), len(TARGETS)):
            missing[i] += warm + samples
        total += warm + samples
    check(total == (16000 if profile else 36000), "unknown schedule")
    return total, missing


def properties(cfg, dim, info):
    """Mask only the three changing numeric fields, after checking the actual saved NBT."""
    seen = {}
    signature = []
    for line in cfg.splitlines():
        key, eq, value = line.strip().partition("=")
        if key in DYNAMIC or key == "I:dimId":
            check(key not in seen and eq and re.fullmatch(r"-?[0-9]{1,20}", value), "invalid metadata key")
            seen[key] = int(value)
            check(seen[key] == (dim if key == "I:dimId" else info[DYNAMIC[key]]), "CFG and NBT disagree")
            if key in DYNAMIC:
                line = line[:line.index("=") + 1]
        signature.append(line)
    check(len(seen) == 4, "missing metadata")
    return signature


def elapsed(before, after, expected):
    check(expected > 0 and all(after[x] - before[x] == expected for x in (b"Time", b"DayTime")),
          "level clock does not match loaded time")


def measure(seed, stopped, profile=False):
    total, excluded = inactive_ticks(profile)
    return verify_schedule(seed, stopped, "profile" if profile else "matrix", total, lambda actual: excluded)


def verify_schedule(seed, stopped, mode, total, missing):
    check(mode in ("matrix", "profile", "tickets"), "unknown schedule")
    roots = (Path(seed), Path(stopped))
    for p in roots:
        check(p.resolve() == p and p.name == "World" and p.parent.name.startswith("nut-pack-")
              and (p.parent / ".isolated").read_text() == "256", "not a synthetic matrix")
    check(roots[0] != roots[1] and (roots[0].parent / ".matrix").read_text() == "seed"
          and (roots[1].parent / ".matrix").read_text() == mode,
          "unexpected lab pair")

    def file(parent, name):
        path = parent / name
        check(path.is_file() and path.resolve() == path, "not a regular lab file")
        return path

    _, items = level_check.parse_items(level_check.unpack(file(roots[0], "level.dat")))

    def info(folder):
        return level_check.metadata(level_check.unpack(file(folder, "level.dat")), items)[b"Data"]

    start, end = map(info, roots)
    actual = end[b"Time"] - start[b"Time"]
    check(total <= actual < total+400, "unexpected stop boundary")
    elapsed(start, end, actual)
    excluded = missing(actual)
    check(len(excluded) == len(TARGETS) and all(0 <= n < actual for n in excluded), "invalid missing ticks")
    for i, dim in enumerate(TARGETS + AUX):
        pair = [p / f"PERSONAL_DIM_{dim}" for p in roots]
        a, b = map(info, pair)
        elapsed(a, b, actual - excluded[i] if i < len(TARGETS) else 19)
        uid0, uid1 = [file(p, "uid.dat").read_bytes() for p in pair]
        check(len(uid0) == 16 and uid0 == uid1, "changed UID")
        cfg = [file(p, "personalspace_metadata.cfg").read_text(encoding="utf8") for p in pair]
        check(properties(cfg[0], dim, a) == properties(cfg[1], dim, b), "unexpected personal metadata difference")
    return dict(scheduled=total, actual=actual, extraTicks=actual-total, targets=len(TARGETS), auxiliary=len(AUX),
                inactiveByCount=dict(sorted(Counter(excluded).items())))
