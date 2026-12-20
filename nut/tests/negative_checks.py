"""Verify that the offline inspectors reject damaged copies, without starting Minecraft."""
import gzip
from pathlib import Path
import struct
import sys
import tempfile
import zlib

import level_check
import region_check
import ticket_check
import wireless_check


def expect_failure(name, read):
    try:
        read()
    except (ValueError, zlib.error):
        print("PASS rejected", name)
        return
    raise AssertionError(f"Corruption accepted: {name}")


def check_extended():
    # Forge uses a 255 marker and a length prefix, including the extra sector
    # on an exact size boundary. Verify both sides and an overlapping alias.
    for size in (256 * 4096 - 5, 256 * 4096 - 4, 256 * 4096 - 3):
        length = (size + 4) // 4096 + 1
        data = bytearray((length + 3) * 4096)
        struct.pack_into(">II", data, 0, (2 << 8) | 255, ((2 + length) << 8) | 1)
        struct.pack_into(">IB", data, 8192, size, 2)
        struct.pack_into(">IB", data, (2 + length) * 4096, 9, 2)
        def scan():
            return list(region_check.layout(data, "synthetic"))
        if [row[2] for row in scan()] != [length, 1]:
            raise AssertionError("incorrect extended span")
        struct.pack_into(">I", data, 4, ((1 + length) << 8) | 1)
        expect_failure("overlap in extended range", scan)
        struct.pack_into(">I", data, 4, 0)
        del data[-8192:]
        expect_failure("truncated extended range", scan)


def check_cycles(source, scratch):
    """Mix separately valid files from successive releases of a single world."""
    from types import SimpleNamespace
    from pack_lab import verify_cycles

    world = "PERSONAL_DIM_1100"
    args = SimpleNamespace(cycle_worlds=1, pack_lists=True, machines=int((source / ".machines").read_text()),
                           products=int((source / ".products").read_text()), refilled=(source / ".refilled").is_file())
    log = (source / "console.txt").read_text("utf8", errors="replace")
    if (source / ".unique").is_file():
        (scratch / ".unique").touch()
    for path in ("autosave/World.dat", f"World/{world}/uid.dat", "World/level.dat"):
        (scratch / path).parent.mkdir(parents=True, exist_ok=True)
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


def check_industrial(source):
    """Mutate decoded copies only, keeping the actual region file immutable."""
    import json
    from industrial_check import check_chunk
    import industrial_layout

    region = source / "World/PERSONAL_DIM_1100/region"
    span = (source / ".span-industry").is_file()
    count = int((source / ".industrial").read_text())
    state = json.loads((source / ".industry.json").read_text())
    original = industrial_layout.all_tiles(industrial_layout.read_chunks(region, span))
    check_chunk(original, count, state, span)
    energy = next(t[b"mStoredEnergy"] for t in original if (t[b"x"], t[b"y"], t[b"z"]) == (4, 105, 1))
    invalid_stack = {b"Slot": 0, b"id": 1, b"Damage": 0, b"Count": 65}
    duplicate = invalid_stack.copy()
    batch = int(state.get("batch", 4))
    duplicate[b"Count"] = batch // 2
    second = duplicate.copy()
    second[b"Count"] = batch - duplicate[b"Count"]
    edits = [((4, 105, 1), b"mStoredEnergy", energy - 1, "electric furnace state"),
             ((4, 105, 1), b"mStoredEnergy", 2048 if energy != 2048 else 2049, "electric furnace state"),
             ((4, 103, 1), b"Items", [], "wrong stone delivery"),
             ((4, 103, 1), b"Items", [invalid_stack], "wrong stone delivery"),
             ((4, 103, 1), b"Items", [duplicate, second], "wrong stone delivery"),
             ((1, 105, 1), b"mFluid", {b"FluidName": b"steam", b"Amount": 3284}, "turbine state"),
             ((2, 105, 1), b"mConnections", 16, "cable disconnected"),
             ((4, 106, 1), b"Items", [{b"Count": 1}], "hopper inventory"),
             ((4, 95, 4), b"id", b"wrong", "missing anchor")]
    if industrial_layout.loads(state) == 2:
        edits.extend([((3, 105, 1), b"mConnections", 48, "cable disconnected"),
                      ((3, 105, 2), b"mStoredEnergy", energy - 1, "electric furnace state"),
                      ((3, 103, 2), b"Items", [], "wrong stone delivery")])
    if "stock" in state:
        edits.append(((4, 107, 1), b"Items", [{b"Count": 1}], "nonempty source chest"))
        edits.append(((4, 107, 1), b"id", b"Hopper", "nonempty source chest"))
    if span:
        edits.append(((-3, 105, 2), b"mFacing", 4, "turbine state"))
        edits.append(((16, 105, 1), b"mConnections", 0, "cable disconnected"))
    if int(state["completed"]):
        edits.append(((8, 201, 8), b"Inventory", [], "multi-block products"))
        edits.append(((8, 201, 8), b"mOutputItem2", {b"id": 1, b"Damage": 0, b"Count": 1}, "stale pending"))
    else:
        edits.append(((8, 201, 8), b"mOutputItem2", {}, "pending multi-block products"))
        edits.append(((8, 201, 8), b"mProgresstime", 0, "blast did not save progress"))
    for pos, key, value, reason in edits:
        tiles = [dict(t) for t in original]
        tile, = (t for t in tiles if (t[b"x"], t[b"y"], t[b"z"]) == pos)
        tile[key] = value
        try:
            check_chunk(tiles, count, state, span)
        except RuntimeError as error:
            if reason not in str(error):
                raise
            print("PASS rejected", reason)
        else:
            raise AssertionError(f"Undetected industrial edit at {pos} to {key}")


def check_ae(source):
    """Corrupt only new in-memory decodes, never the region on disk."""
    import ae_check

    lines = int((source / ".ae-lines").read_text())
    batch = int((source / ".ae-items").read_text())
    dims = int((source / ".passed").read_text())
    ids = ae_check.registry(source / "World", (source / ".ae-standard").is_file())
    log = (source / "console.txt").read_text("utf8", errors="replace")
    clock, values = ae_check.states(log, dims, lines, ids.capacity)[0]
    count = ae_check.ports(source)
    slots = ae_check.network(0, count)
    saved = source / "autosave"
    before = region_check.NBT(level_check.unpack(saved / "PERSONAL_DIM_1100.dat")).root()[b"Data"][b"Time"]
    world = source / "World"
    final = ae_check.snapshot(world, 0)
    after = region_check.NBT(level_check.unpack(world / "PERSONAL_DIM_1100/level.dat")).root()[b"Data"][b"Time"]

    def verify(tag):
        ae_check.check_snapshot(tag, final, ids, 0, lines, batch, clock, values, before, after, count)

    verify(ae_check.snapshot(saved, 0))
    edits = (
        ("stale ME clock", 0, (b"LastUpdate",), clock - 1),
        ("ME charge rollback", 1, (b"internalCurrentPower",), values[0] + 1),
        ("wrong ME cell type", 1, (b"id",), b"BlockCreativeEnergyCell"),
        ("overcharged ME cell", 1, (b"internalCurrentPower",), ids.capacity + 0.5),
        ("empty ME cell", 1, (b"internalCurrentPower",), 0.0),
        ("wrong ME item count", 2, (b"inv", b"item0", b"tag", b"#0", b"Cnt"), batch + 1),
        ("wrong ME capacity count", 2, (b"inv", b"item0", b"tag", b"ic"), batch + 1),
        ("wrong ME item", 2, (b"inv", b"item0", b"tag", b"#0", b"id"), 99),
        ("duplicate ME input", 3, (b"inv", b"item0"), {b"id": ids.item, b"Count": 1}),
        ("missing return cell", 3, (b"inv", b"item6"), {}),
        ("stale ME port mirror", 3, (b"cells",), {}),
        ("pending ME transfer", 3, (b"moveQueue",), b"\x01" + bytes(23)),
    )
    if count == 4:
        edits += (
            ("wrong fourth ME amount", 2, (b"inv", b"item0", b"tag", b"@3"), batch + 4),
            ("missing north return", 4, (b"inv", b"item6"), {}),
            ("pending south input", 5, (b"inv", b"item0"), {b"id": ids.item, b"Count": 1}),
            ("stale top port", 6, (b"cells",), {}),
        )
    for name, index, path, value in edits:
        tag = ae_check.snapshot(saved, 0)
        data = tag
        if index:
            data, = (t for t in tag[b"TileEntities"] if (t[b"x"], t[b"y"], t[b"z"]) == slots[index - 1])
        for key in path[:-1]:
            data = data[key]
        data[path[-1]] = value
        try:
            verify(tag)
        except RuntimeError:
            print("PASS rejected", name)
        else:
            raise AssertionError("Corruption accepted: " + name)


def check(source):
    build = Path(__file__).resolve().parents[2] / "build"
    if source.parent != build or not source.name.startswith("nut-pack-") or not (source / ".passed").is_file():
        raise ValueError("Use a completed, stopped pack lab")
    check_extended()
    if (source / ".ae-lines").is_file():
        check_ae(source)
    if (source / ".industrial").is_file():
        check_industrial(source)
    world = source / "World"
    if (source / ".wireless-links").is_file():
        count = int((source / ".wireless-links").read_text()) * int((source / ".passed").read_text()) // 2
        path = world / "data/GregTech_WirelessEUWorldSavedData.dat"
        root = region_check.NBT(level_check.unpack(path)).root()
        raw = bytes(root[b"data"][b"GregTech_GlobalEnergy_MapNBTTag"])
        wireless_check.verify_ledger(raw, count)
        edited = bytearray(raw)
        edited[-3] ^= 1
        expect_failure("wireless balance", lambda: wireless_check.verify_ledger(edited, count))
        expect_failure("wireless trailing bytes", lambda: wireless_check.verify_ledger(raw + b"\0", count))
        expect_failure("wireless short map", lambda: wireless_check.verify_ledger(raw[:-1], count))
        expect_failure("wireless count", lambda: wireless_check.verify_ledger(raw, count + 1))
    empty = (world / "forcedchunks.dat").read_bytes()
    ticket_check.verify_file(empty, False)
    expect_failure("trailing empty ticket data", lambda: ticket_check.verify_file(empty + b"\0", False))
    if (source / ".industrial").is_file():
        anchor = (world / "PERSONAL_DIM_1100/forcedchunks.dat").read_bytes()
        ticket_check.verify_file(anchor, True)
        expect_failure("unexpected ticket", lambda: ticket_check.verify_file(anchor, False))
        expect_failure("lost anchor", lambda: ticket_check.verify_file(empty, True))
        changed = anchor.replace(b"Railcraft", b"Rai1craft")
        expect_failure("wrong ticket owner", lambda: ticket_check.verify_file(changed, True))
        expect_failure("trailing anchor data", lambda: ticket_check.verify_file(anchor + b"\0", True))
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
