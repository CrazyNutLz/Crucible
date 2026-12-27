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
