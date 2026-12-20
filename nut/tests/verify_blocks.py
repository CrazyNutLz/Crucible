"""Verify the placed GTNH 2.9.0 fixture itself, independently of saved machine inventories."""
import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path
import struct

from level_check import unpack
import industrial_layout
from region_check import NBT, chunks

# Read block IDs from the saved block registry, never from their item counterparts.
BLOCKS = dict(air=b"minecraft:air", chest=b"minecraft:chest", hopper=b"minecraft:hopper",
              lava=b"minecraft:lava", gt=b"gregtech:gt.blockmachines", shell=b"gregtech:gt.blockcasings4",
              anchor=b"Railcraft:machine.alpha")
MACHINE = b"BaseMetaTileEntity"
PIPE = b"BaseMetaPipeEntity"


def need(ok, what):
    if not ok:
        raise ValueError(what)


def registry(rows):
    names = {b"\x01" + value: key for key, value in BLOCKS.items()}
    mapping = {}
    for entry in rows:
        key = names.get(entry[b"K"])
        if key is not None:
            value = entry[b"V"]
            need(key not in mapping and value not in mapping.values() and 0 <= value < 4096,
                 "ambiguous or invalid fixture block")
            mapping[key] = value
    need(mapping.keys() == BLOCKS.keys() and mapping["air"] == 0, "missing GTNH fixture registry entries")
    return mapping


def sections(rows):
    result = {}
    for row in rows:
        y = row[b"Y"]
        need(0 <= y < 16 and y not in result, "invalid or repeated section")
        for key in (b"Blocks", b"Data", b"Add", b"BlockLight", b"SkyLight"):
            if key in (b"Blocks", b"Data") or key in row:
                need(isinstance(row.get(key), (bytes, bytearray, memoryview))
                     and len(row[key]) == (4096 if key == b"Blocks" else 2048), f"malformed section {key!r}")
        result[y] = row
    return result


def block(index, x, y, z):
    need(0 <= x < 16 and 0 <= z < 16 and 0 <= y < 256 and y >> 4 in index, "missing fixture section")
    part = index[y >> 4]
    i = ((y & 15) << 8) | (z << 4) | x
    shift = (i & 1) << 2
    high = ((part[b"Add"][i >> 1] >> shift) & 15) if b"Add" in part else 0
    return part[b"Blocks"][i] | (high << 8), (part[b"Data"][i >> 1] >> shift) & 15


def fixture(d, machines=0, lines=0, links=0, active=False, span=False, stock=False, fork=False):
    """The layout is chosen before looking at any tile or section in this dimension."""
    need(0 <= machines <= 2048 and 0 <= lines <= 120 and 0 <= links <= 25
         and not (machines and lines) and (lines or not links) and (not span or lines >= 3), "unknown fixture layout")
    yield (4, 90, 4), "chest", 3, b"Chest", None
    for i in range(machines):
        yield (1 + 2 * (i % 8), 110 + 2 * (i // 64), 1 + 2 * ((i // 8) % 8)), "gt", 1, MACHINE, 261
    if not lines:
        return
    yield (4, 95, 4), "anchor", 4, b"RCAdminAnchorTile", None
    for x in range(7, 10):
        for y in range(200, 204):
            for z in range(6, 9):
                xyz = x, y, z
                if xyz == (8, 201, 8):
                    yield xyz, "gt", 14, MACHINE, 140
                elif x == 8 and z == 7 and y > 200:
                    hot = active and y < 203
                    yield xyz, "lava" if hot else "air", int(hot), None, None
                else:
                    yield xyz, "shell", 15, None, None
    for j in range(lines):
        x, y, z = industrial_layout.line(j, span)
        yield (x, y, z), "gt", 1, MACHINE, 1120
        for offset in (1, 2):
            yield (x + offset, y, z), "gt", 9, PIPE, 1246
        for k in range(2 if fork else 1):
            cx, cz = x + 3 - k, z + k
            yield (cx, y, cz), "gt", 1, MACHINE, 261
            for offset in (1, -1):
                yield (cx, y + offset, cz), "hopper", 0, b"Hopper", None
            yield (cx, y - 2, cz), "chest", 3, b"Chest", None
            if stock:
                yield (cx, y + 2, cz), "chest", 3, b"Chest", None
    for j in range(links):
        sender = j % 2 == d % 2
        yield (1 + j % 5 * 3, 165, 1 + j // 5 * 3), "gt", 3 if sender else 1, MACHINE, 15040 if sender else 207


def inspect(tag, mapping, expected, cx=0):
    index = sections(tag[b"Sections"])
    tiles = {(t[b"x"], t[b"y"], t[b"z"]): (t[b"id"], t.get(b"mID")) for t in tag[b"TileEntities"]}
    need(len(tiles) == len(tag[b"TileEntities"]), "repeated tile position")
    observed = {}
    for pos, name, data, kind, machine in expected:
        need(pos not in observed, "overlapping fixture blocks")
        need(pos[0] >> 4 == cx, "wrong fixture chunk")
        state = block(index, pos[0] & 15, pos[1], pos[2])
        need(state == (mapping[name], data), f"wrong block or metadata at {pos}, expected {name}/{data}")
        identity = tiles.get(pos)
        need(identity == ((kind, machine) if kind else None), f"wrong or missing tile at {pos}")
        observed[pos] = state
    return observed


def verify(folder, cycles=False):
    root = folder.resolve(strict=True)
    need(root.name.startswith("nut-pack-") and (root / ".passed").read_bytes() == (root / ".isolated").read_bytes(),
         "only completed pack labs")
    dims = int((root / ".passed").read_text())
    need(1 <= dims <= 256, "need private marker worlds")
    machines = int((root / ".machines").read_text())
    lines = int((root / ".industrial").read_text()) if (root / ".industrial").exists() else 0
    links = int((root / ".wireless-links").read_text()) if (root / ".wireless-links").exists() else 0
    span = (root / ".span-industry").is_file()
    need(not (cycles and span), "cross-chunk fixture does not support reload cycles")
    active = False
    fork = (root / ".fork-industry").is_file()
    need(not fork or span and industrial_layout.valid_branch(dims, lines) and (root / ".ticket-industry").is_file(),
         "invalid branch marker")
    stock = (root / ".supply-chests").is_file()
    need(not stock or span and lines and (root / ".ticket-industry").is_file(), "invalid supply chest marker")
    if lines:
        result = json.loads((root / ".industry.json").read_text("utf8"))
        need((industrial_layout.loads(result) == 2) == fork, "wrong branch result")
        need(("stock" in result) == stock, "stocked layout mismatch")
        active = int(result["completed"]) == 0
        need((active and 0 < int(result["blastStep"]) < 7200) or
             (int(result["completed"]) == dims and int(result["blastStep"]) == 0), "ambiguous blast progress")
    world = root / "World"
    mapping = registry(NBT(unpack(world / "level.dat")).root()[b"FML"][b"ItemData"])
    digest = hashlib.sha256()
    counts = Counter()
    for d in range(dims):
        name = f"PERSONAL_DIM_{1100 + d}"
        parts = industrial_layout.read_chunks(world / name / "region", span)
        expected = list(fixture(d, machines, lines, links, active, span, stock, fork))
        observed = {}
        for cx, tag in parts.items():
            group = [row for row in expected if row[0][0] >> 4 == cx]
            observed.update(inspect(tag, mapping, group, cx))
        need(len(observed) == len(expected), "unverified fixture position")
        if cycles:
            for lap in (1, 2):
                saved = root / f"cycle-{lap}" / name
                need((saved / "uid.dat").read_bytes() == (world / name / "uid.dat").read_bytes(),
                     "cycle identity mismatch")
                snapshot, = (t for x, z, t in chunks(saved / "r.0.0.mca") if not x and not z)
                need(inspect(snapshot, mapping, expected) == observed, "block layout changed over hotload")
        counts.update(t[1] for t in expected)
        for pos, state in sorted(observed.items()):
            digest.update(struct.pack(">iiiiHB", d + 1100, *pos, *state))
    if cycles:
        print("also verified positioned blocks before both reloads", 2 * sum(counts.values()))
    print(root.name, "verified blocks", sum(counts.values()), dict(counts), "layout sha256", digest.hexdigest())
    return counts, digest.digest()


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("labs", nargs="+", type=Path)
    cli.add_argument("--same", action="store_true", help="require the same positioned blocks in all runs")
    cli.add_argument("--cycles", action="store_true", help="check both full pre-hotload snapshots as well")
    args = cli.parse_args()
    reports = [verify(folder, args.cycles) for folder in args.labs]
    if args.same:
        need(len(reports) > 1 and len({p.resolve() for p in args.labs}) == len(reports)
             and all(r == reports[0] for r in reports), "different layouts or repeated samples")
