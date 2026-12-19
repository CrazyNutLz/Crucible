"""Verify that the offline inspectors reject damaged copies, without starting Minecraft."""
import gzip
from pathlib import Path
import struct
import sys
import tempfile
import zlib

import level_check
import region_check


def expect_failure(name, read):
    try:
        read()
    except (ValueError, zlib.error):
        print("PASS rejected", name)
        return
    raise AssertionError(f"Corruption accepted: {name}")


def check_cycles(source, scratch):
    """Mix separately valid files from successive releases of a single world."""
    from types import SimpleNamespace
    from pack_lab import verify_cycles

    world = "PERSONAL_DIM_1100"
    args = SimpleNamespace(cycle_worlds=1, machines=int((source / ".machines").read_text()),
                           products=int((source / ".products").read_text()), refilled=(source / ".refilled").is_file())
    log = (source / "console.txt").read_text("utf8", errors="replace")
    if (source / ".unique").is_file():
        (scratch / ".unique").touch()
    for path in ("autosave/World.dat", f"World/{world}/uid.dat"):
        (scratch / path).parent.mkdir(parents=True)
        (scratch / path).write_bytes((source / path).read_bytes())
    for lap in (1, 2):
        folder = Path(f"cycle-{lap}") / world
        (scratch / folder).mkdir(parents=True)
        for file in ("uid.dat", "level.dat", "level.dat_old", "r.0.0.mca"):
            (scratch / folder / file).write_bytes((source / folder / file).read_bytes())
    verify_cycles(scratch, log, args)
    for name, reason in (("r.0.0.mca", "Bad chest"), ("level.dat", "stale unload clock")):
        path = scratch / "cycle-2" / world / name
        before = path.read_bytes()
        path.write_bytes((scratch / "cycle-1" / world / name).read_bytes())
        try:
            verify_cycles(scratch, log, args)
        except (ValueError, RuntimeError) as error:
            if reason not in str(error):
                raise
            print("PASS rejected stale but internally valid", name)
        else:
            raise AssertionError(f"Stale {name} accepted")
        finally:
            path.write_bytes(before)


def check(source):
    build = Path(__file__).resolve().parents[2] / "build"
    if source.parent != build or not source.name.startswith("nut-pack-") or not (source / ".passed").is_file():
        raise ValueError("Use a completed, stopped pack lab")
    world = source / "World"
    original = (world / "level.dat").read_bytes()
    raw = level_check.unpack_bytes(original)
    _, records = level_check.parse_items(raw)
    expect_failure("truncated gzip", lambda: level_check.unpack_bytes(original[:-1]))
    expect_failure("second gzip member", lambda: level_check.unpack_bytes(original + original))
    bad = bytearray(original)
    bad[-8] ^= 1
    expect_failure("bad gzip CRC", lambda: level_check.unpack_bytes(bad))
    bad = bytearray(raw)
    bad[raw.index(records) + len(records) - 2] ^= 1
    repacked = gzip.compress(bad)
    expect_failure("changed FML row with valid gzip", lambda: level_check.metadata(level_check.unpack_bytes(repacked), records))

    region = (world / "region/r.0.0.mca").read_bytes()
    start = int.from_bytes(region[:3], "big") * 4096
    length = struct.unpack_from(">I", region, start)[0]
    with tempfile.TemporaryDirectory(dir=build, prefix="nut-corruption-") as tmp:
        file = Path(tmp) / "r.0.0.mca"
        def read():
            return list(region_check.chunks(file))
        file.write_bytes(region)
        if not read() or not start:
            raise AssertionError("Expected the marker chunk at 0,0")
        file.write_bytes(region[:-1])
        expect_failure("truncated region", read)
        file.write_bytes(region[:4] + region[:4] + region[8:])
        expect_failure("overlapping sectors", read)
        bad = bytearray(region)
        bad[start + 3 + length] ^= 1
        file.write_bytes(bad)
        expect_failure("bad zlib checksum", read)
        file = Path(tmp) / "r.1.0.mca"
        file.write_bytes(region)
        expect_failure("chunk in wrong region", read)
        first, second = Path(tmp) / "before", Path(tmp) / "after"
        for folder in (first, second):
            (folder / "World/region").mkdir(parents=True)
            (folder / "World/level.dat").write_bytes(original)
            (folder / "World/uid.dat").write_bytes(bytes(16))
            (folder / "World/region/r.0.0.mca").write_bytes(region)
        def retained():
            region_check.verify_preserved(first, second)
        copied = second / "World/region/r.0.0.mca"
        copied.write_bytes(bytes(4) + region[4:])
        expect_failure("lost chunk slot", retained)
        copied.write_bytes(region)
        (second / "World/uid.dat").write_bytes(bytes(range(16)))
        expect_failure("world UUID changed", retained)
        (second / "World/uid.dat").write_bytes(bytes(16))
        (first / "World/DIM1").mkdir()
        (first / "World/DIM1/level.dat").write_bytes(original)
        expect_failure("missing dimension metadata", retained)
        if (source / "cycle-1").is_dir():
            check_cycles(source, Path(tmp))


if __name__ == "__main__":
    check(Path(sys.argv[1]).resolve(strict=True))
