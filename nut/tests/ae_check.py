"""Validate independent, finite-power AE2 networks in disposable pack copies."""
import math
import re
from dataclasses import dataclass

from level_check import unpack
from region_check import NBT, chunks
from verify_blocks import block, sections


@dataclass(frozen=True)
class NetworkIds:
    blocks: tuple
    item: int
    power_tile: bytes
    capacity: int


def need(ok, what):
    if not ok:
        raise RuntimeError(what)


def registry(world, standard):
    entries = NBT(unpack(world / "level.dat")).root()[b"FML"][b"ItemData"]
    return resolve_ids(entries, standard)


def resolve_ids(entries, standard):
    power = b"BlockEnergyCell" if standard else b"BlockDenseEnergyCell"
    names = (b"\x01appliedenergistics2:tile." + power, b"\x01appliedenergistics2:tile.BlockDrive",
             b"\x01appliedenergistics2:tile.BlockIOPort", b"\x02appliedenergistics2:item.ItemAdvancedStorageCell.256k")
    mapping = []
    for key in names:
        matches = [r[b"V"] for r in entries if r[b"K"] == key]
        need(len(matches) == 1 and 0 < matches[0] < (32768 if key == names[-1] else 4096), key)
        mapping.append(matches[0])
    need(len(set(mapping)) == len(names), "ambiguous AE mapping")
    return NetworkIds(tuple(mapping[:3]), mapping[3], power, 2000000 if standard else 16000000)


def snapshot(world, d):
    path = world / f"PERSONAL_DIM_{1100 + d}/region/r.0.0.mca"
    tag, = (t for x, z, t in chunks(path) if not x and not z)
    return tag


def capture(folder, dimensions):
    """The writer is drained. Preserve the region before save-all or shutdown."""
    from shutil import copyfile
    for d in range(dimensions):
        path = f"PERSONAL_DIM_{1100 + d}/region/r.0.0.mca"
        out = folder / "autosave" / path
        out.parent.mkdir(parents=True)
        copyfile(folder / "World" / path, out)


def states(text, dimensions, lines, capacity, event="aeStored"):
    result = {}
    for raw in text.splitlines():
        if "NutProbe " + event + " " not in raw:
            continue
        row = dict(re.findall(r"(\w+)=(\S+)", raw))
        d = int(row["index"])
        values = list(map(float, row["energy"].split(",")))
        need(d not in result and 0 <= d < dimensions and len(values) == lines
             and all(0 < v <= capacity for v in values), "bad saved ME event")
        result[d] = int(row["clock"]), values
    need(len(result) == dimensions, "missing ME save events")
    return result


def cell(tile, size, slot, item, tag):
    value = {b"id": item, b"Damage": 0, b"Count": 1, b"tag": tag}
    expected = {b"item%d" % k: (value if k == slot else {}) for k in range(size)}
    need(tile[b"inv"] == expected, ("wrong ME cell or content", tile[b"id"]))
    return value


KINDS = (1, 4, 3, 20)  # stone, cobblestone, dirt, glass, all metadata zero


def ports(folder):
    marker = folder / ".ae-ports"
    if not marker.is_file():
        return 1
    need(marker.read_text() == "4", "bad shared ME layout marker")
    return 4


def position(j, count=1):
    need(count in (1, 4), "ME ports must be one or four")
    if count == 4:
        return 1 + 5 * (j % 3), 180 + 3 * (j // 12), 2 + 4 * (j // 3 % 4)
    return 1 + 5 * (j % 3), 180 + 3 * (j // 21), 1 + 2 * (j // 3 % 7)


def network(j, count):
    x, y, z = position(j, count)
    return ((x, y, z), (x + 1, y, z), (x + 2, y, z), (x + 1, y, z - 1),
            (x + 1, y, z + 1), (x + 1, y + 1, z))[:2 + count]


def locations(lines, count=1):
    return {pos for j in range(lines) for pos in network(j, count)}


def contents(tag, first, count):
    # The cell's list order can vary. Every item must be present once with
    # matching item, amount and matching parallel slot count in this cell.
    need(count in (1, 4) and first >= count and isinstance(tag, dict), "bad ME drive")
    expected = {b"ic": sum(first - n for n in range(count)), b"it": count}
    remaining = dict(zip(KINDS[:count], range(first, first - count, -1)))
    for index in range(count):
        key = b"#%d" % index
        entry = tag.get(key)
        need(isinstance(entry, dict) and entry.get(b"id") in remaining, "duplicate or unknown ME item")
        kind = entry[b"id"]
        size = remaining.pop(kind)
        expected[key] = {b"Craft": 0, b"Cnt": size, b"id": kind, b"Count": 0, b"Damage": 0, b"Req": 0}
        expected[b"@%d" % index] = size
    need(not remaining and tag == expected, "wrong ME drive contents")
    return expected


def check_chunk(tag, ids, d, lines, batch, count=1):
    index = sections(tag[b"Sections"])
    tiles = {(t[b"x"], t[b"y"], t[b"z"]): t for t in tag[b"TileEntities"]}
    need(len(tiles) == len(tag[b"TileEntities"]), "repeated tile position")
    charge = []
    for j in range(lines):
        layout = network(j, count)
        for k, pos in enumerate(layout):
            kind = (ids.power_tile, b"BlockDrive", b"BlockIOPort")[min(2, k)]
            state, data = block(index, *pos)
            need(state == ids.blocks[min(2, k)] and (0 <= data <= 8 if not k else data == 0)
                 and pos in tiles and tiles[pos][b"id"] == kind, ("missing ME fixture", d, pos))
        power, drive = (tiles[pos] for pos in layout[:2])
        value = power.get(b"internalCurrentPower", 0)
        need(0 < value <= ids.capacity, "missing or empty ME power supply")
        charge.append(value)
        amount = batch - (d * lines + j) * count
        content = drive[b"inv"][b"item0"].get(b"tag")
        cell(drive, 10, 0, ids.item, contents(content, amount, count))
        for pos in layout[2:]:
            port = tiles[pos]
            empty = cell(port, 12, 6, ids.item, {})
            need(port.get(b"cells") == {b"#6": empty} and not any(port[b"moveQueue"])
                 and port[b"OPERATION_MODE"] == port[b"FULLNESS_MODE"] == b"EMPTY", "pending or duplicated ME input")
    return charge


def observations(text, args):
    rows = [dict(re.findall(r"(\w+)=(\S+)", line)) for line in text.splitlines() if "NutProbe ae round=" in line]
    grids = args.dimensions * args.ae_lines
    count = getattr(args, "ae_ports", 1)
    lanes = grids * count
    need(count in (1, 4) and lanes <= 512, "invalid ME port count")
    total = lanes * args.ae_items - lanes * (lanes - 1) // 2
    need([int(row["round"]) for row in rows] == list(range(args.rounds + 1)), "ME checkpoints")
    need(re.findall(r"NutProbe ae supplied=(\d+)", text) == ([str(grids)] if args.build_ae else []),
         "ME supply count")
    if count == 4:
        expected = [sum(args.ae_items - i * count - p for i in range(grids)) for p in range(count)]
        previous = [0] * count
        for row in rows:
            values = [int(x) for x in row.get("items", "").split(",") if x]
            need(row.get("ports") == "4" and len(values) == count
                 and sum(values) == int(row["delivered"])
                 and all(low <= x <= high for low, x, high in zip(previous, values, expected)),
                 "shared ME per-item balance")
            previous = values
        need(previous == expected, "incomplete shared ME move")
    else:
        need(all("ports" not in row and "items" not in row for row in rows), "unexpected shared ME results")
    first = rows[0]
    need(int(first["grids"]) == 0 and int(first["delivered"]) == (0 if args.build_ae else total)
         and int(first["finished"]) == (0 if args.build_ae else lanes)
         and (float(first["charge"]) == 0 if args.build_ae else float(first["charge"]) > 0), "initial ME balance")
    for row in rows[1:]:
        need(int(row["grids"]) == grids and 0 <= int(row["delivered"]) <= total
             and 0 <= int(row["finished"]) <= lanes and math.isfinite(float(row["charge"]))
             and float(row["charge"]) > 0, ("ME status", row))
    for a, b in zip(rows[1:], rows[2:]):
        need(int(b["delivered"]) >= int(a["delivered"]) and int(b["finished"]) >= int(a["finished"])
             and float(b["charge"]) < float(a["charge"]), "ME progress or charge")
    for row in rows[-1:] if args.build_ae else rows[1:]:
        need(int(row["delivered"]) == total and int(row["finished"]) == lanes, "ME items outstanding")
    return rows, total


def readback(base, args, initial, text):
    world = base / "World"
    ids = registry(world, args.ae_standard)
    count = getattr(args, "ae_ports", 1)
    need(ports(base) == count, "different ME port count at restart")
    expected = []
    at_load = states(text, args.dimensions, args.ae_lines, ids.capacity, "aeLoaded")
    for d in range(args.dimensions):
        saved = snapshot(world, d)
        before = check_chunk(saved, ids, d, args.ae_lines, args.ae_items, count)
        clock, loaded = at_load[d]
        need(before == loaded, ("ME restart power mismatch", d, clock, before, loaded))
        expected.extend(before)
    first = float(initial["charge"])
    need(0 < first <= sum(expected), ("ME startup power", sum(expected), initial))
    print("verified per-cell restart slots and exact power", sum(expected), "used before first probe", sum(expected) - first)


def check_snapshot(saved, final, ids, d, lines, batch, clock, actual, before, after, count=1):
    need(before == clock == saved[b"LastUpdate"] and clock <= final[b"LastUpdate"] <= after,
         ("stale ME chunk", d, clock, before, saved[b"LastUpdate"], final[b"LastUpdate"], after))
    values = check_chunk(saved, ids, d, lines, batch, count)
    end = check_chunk(final, ids, d, lines, batch, count)
    need(values == actual and all(b <= a for a, b in zip(values, end)), ("ME power drift", d, values, actual))
    return sum(end)


def verify(text, folder, args):
    rows, total = observations(text, args)
    count = getattr(args, "ae_ports", 1)
    need(ports(folder) == count, "missing or unexpected shared ME marker")
    if not args.build_ae:
        readback(args.base, args, rows[0], text)
    world = folder / "World"
    auto = folder / "autosave"
    ids = registry(world, args.ae_standard)
    marks = states(text, args.dimensions, args.ae_lines, ids.capacity)
    charge = 0
    for d in range(args.dimensions):
        name = f"PERSONAL_DIM_{1100 + d}"
        clock, actual = marks[d]
        saved = snapshot(auto, d)
        final = snapshot(world, d)
        before = NBT(unpack(auto / (name + ".dat"))).root()[b"Data"][b"Time"]
        after = NBT(unpack(world / name / "level.dat")).root()[b"Data"][b"Time"]
        charge += check_snapshot(saved, final, ids, d, args.ae_lines, args.ae_items, clock, actual, before, after, count)
    need(charge <= sum(sum(a) for _, a in marks.values()), "invalid saved ME charge")
    print("verified independent ME grids", args.ae_lines * args.dimensions, "transferred", total, "remaining AE", charge)
