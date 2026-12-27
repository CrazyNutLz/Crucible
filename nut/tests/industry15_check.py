"""Cold audit of a stopped, synthetic Industry15Probe sandbox only."""
import ae_check
import candidate_check
import industrial_layout
import matrix_storage
from report_cadence import check


def position(lane, span):
    check(span and 0 <= lane < 360, "invalid lane")
    x, y, z = industrial_layout.line(lane % 180, True)
    return x, y, z - 15 * (lane // 180)


def verify(folder, seed, log, prior=None):
    check(folder.resolve() == folder and folder.name.startswith("nut-pack-h")
          and (folder / ".isolated").read_text() == "256"
          and (folder / ".industry15").read_text() == ("2" if prior else "1"), "not an industry lab")
    check("NutMatrix FAILED" not in log and log.count("NutMatrix COMPLETE") == 1
          and "lines=17280 output=552960" in log and "Stopping server" in log, "incomplete run")
    world = folder / "World"
    check(not list(world.rglob("level.dat_new")), "incomplete level rotation")
    levels = matrix_storage.metadata(seed / "World", world, None)
    total = 0
    for d in range(256):
        lanes = 360 if d < 8 else 90 if d < 168 else 0
        total += matrix_storage.dimension(world / f"PERSONAL_DIM_{1100+d}", 32, lanes=lanes, layout=position)
    ids = ae_check.registry(world, False)
    final = candidate_check.final_readings(log)
    loaded = ae_check.states(log, 16, 8, 16000000, "aeLoaded") if prior else None
    charge = 0
    for d in range(16):
        tag = ae_check.snapshot(world, d)
        values = ae_check.check_chunk(tag, ids, d, 8, 131072, 4)
        check(final[d] == (tag[b"LastUpdate"], values), f"AE shutdown mismatch {d}")
        if prior:
            previous = ae_check.snapshot(prior / "World", d)
            before = ae_check.check_chunk(previous, ids, d, 8, 131072, 4)
            check(loaded[d][1] == before and all(0 < x < y for x, y in zip(values, before)),
                  f"AE restart mismatch {d}")
        charge += sum(values)
    return dict(levels=levels, chunks=total, grids=128, energy=charge, rollback=bool(prior))


def blast_state(folder, clocks, log, *, require_current=False, previous=None):
    """Check all 168 in-progress recipes at stop or at the older core's reload checkpoint.

    Use after verify() and candidate_check.personal() for the same stopped
    worlds. The fixture samples site d before world tick 5700+d or 1350+d.
    A reference run can measure stale data, never waive it for the candidate.
    """
    import re
    import level_check
    import region_check

    world = folder / "World"
    _, data = level_check.parse_items(level_check.unpack(world / "level.dat"))
    check(len(clocks) == 168 and len(set(clocks)) == 1, "inconsistent elapsed clocks")
    current = []
    progress = []
    lags = []
    for d in range(168):
        site = world / f"PERSONAL_DIM_{1100+d}"
        clock = level_check.metadata(level_check.unpack(site / "level.dat"), data)[b"Data"][b"Time"]
        chunk, = [c for x, z, c in region_check.chunks(site / "region/r.0.0.mca") if x == z == 0]
        tile, = [t for t in chunk[b"TileEntities"] if (t[b"x"], t[b"y"], t[b"z"]) == (8, 201, 8)]
        check(tile[b"id"] == b"BaseMetaTileEntity" and tile[b"mID"] == 140 and tile[b"mMaxProgresstime"] == 7200
              and tile[b"mOutputItem0"][b"Count"] == 1, "unexpected blast controller or product")
        lag = clock - chunk[b"LastUpdate"]
        step = tile[b"mProgresstime"]
        check(0 < step < 7200 and lag >= 0, "invalid recipe state")
        if require_current:
            check(lag == 0, f"stale shutdown chunk in site {d}")
        lags.append(lag)
        progress.append(step)
        current.append(step + lag)
    check(len(set(current[k] + k for k in range(168))) == 1 or previous is not None,
          "production rate diverged across worlds")
    total = int(re.search(r"NutMatrix COMPLETE .*blastProgress=(\d+)", log)[1])
    if previous is None:
        observed = [value - (clocks[d] - (5700 + d) + 1) for d, value in enumerate(current)]
        check(sum(observed) == total == 168 * 5154, "controller timing differs from in-memory audit")
    else:
        check(len(previous) == 168, "wrong controller count")
        # This pack needs two initialization ticks. Observe the existing rate
        # without compensating for it in the game or writing any machine state.
        check(all(value == previous[d] + clocks[d] - 2 for d, value in enumerate(current)),
              "rollback reloaded different recipe progress")
        check(total == sum(previous[d] + 1350 + d - 3 for d in range(168)), "cold recipe checkpoint")
    return progress, lags
