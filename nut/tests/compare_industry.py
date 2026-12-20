"""Compare industrial tile bytes, accounting for three independently validated runtime fields."""
import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path
import re
import struct

from compare_machine_bytes import MachineTags
from industrial_check import check_chunk
import industrial_layout
from level_check import metadata as level, parse_items, unpack
from region_check import NBT, check_chest, chunks
from ticket_check import verify as verify_tickets
from wireless_check import validate_map, verify_tiles


def metadata(folder):
    dims = int((folder / ".isolated").read_text())
    lines = int((folder / ".industrial").read_text())
    if not (industrial_layout.valid_size(dims, lines, (folder / ".large-industry").is_file())
            and (folder / ".passed").read_text() == str(dims)):
        raise ValueError("Both inputs must be completed industrial labs")
    batch_file = folder / ".industrial-batch"
    batch = int(batch_file.read_text()) if batch_file.is_file() else 4
    last = json.loads((folder / ".industry.json").read_text("utf8"))
    stock = (folder / ".supply-chests").is_file()
    loads = industrial_layout.loads(last)
    if ((folder / ".fork-industry").is_file() != (loads == 2)
            or loads == 2 and (not (folder / ".ticket-industry").is_file() or not industrial_layout.valid_branch(dims, lines))):
        raise ValueError("Invalid cable branch marker")
    if stock != ("stock" in last) or stock and not (folder / ".ticket-industry").is_file():
        raise ValueError("Invalid source chest marker")
    if not (4 <= batch <= (1536 if stock else 128) and int(last["lines"]) == dims * lines and int(last.get("batch", 4)) == batch
            and int(last["delivered"]) == dims * lines * batch * loads
            and int(last["used"]) == dims * lines * batch * loads * 512
            and int(last["completed"]) in (0, dims) and (int(last["completed"]) == dims) == (int(last["blastStep"]) == 0)):
        raise ValueError("Wrong batch or incomplete delivery")
    # Timing comparisons have separate, stricter checks in compare_series.
    # Here compare the final game state, including unfinished recipes.
    state = {k: v for k, v in last.items() if k not in ("round", "timer")}
    link_file = folder / ".wireless-links"
    links = int(link_file.read_text()) if link_file.is_file() else 0
    radio = None
    if links:
        if not (1 <= links <= 25 and dims % 2 == 0):
            raise ValueError("Invalid wireless placement")
        count = dims // 2 * links
        validate_map(folder / "World", count)
        text = (folder / "console.txt").read_text("utf8", errors="replace")
        rows = [dict(re.findall(r"(\w+)=(\S+)", line)) for line in text.splitlines()
                if "NutProbe wireless round=" in line]
        if not rows or rows[-1]["round"] != last["round"]:
            raise ValueError("Missing wireless checkpoint")
        radio = {key: rows[-1][key] for key in ("dynamo", "hatch", "delivered", "global", "pending")}
        if (int(rows[-1]["links"]) != count or int(radio["global"]) != count * (count + 1) // 2
                or int(radio["delivered"]) != sum(128000 if i % 2 else 256000 for i in range(count))
                or int(radio["pending"]) != 0):
            raise ValueError("Wrong final wireless readings")
    networks = folder / ".ae-lines"
    me = (int(networks.read_text()), int((folder / ".ae-items").read_text())) if networks.is_file() else (0, 0)
    if me != (0, 0) and not (1 <= me[0] <= 84 and me[0] * dims <= 512 and 1024 <= me[1] <= 1300000):
        raise ValueError("Invalid ME layout")
    import ae_check
    me += ((folder / ".ae-standard").is_file(), ae_check.ports(folder))
    if me[3] == 4 and (not me[0] or me[0] * dims > 128 or me[1] > 300000 or me[2]):
        raise ValueError("Invalid shared ME layout")
    if me[2] and not me[0]:
        raise ValueError("Missing ME networks")
    return (dims, lines, links, state, radio, (folder / "World/uid.dat").read_bytes(),
            (folder / ".unique").is_file(), (folder / ".span-industry").is_file(), me)


def check_tiles(tiles, dim, meta):
    _, lines, links, state, radio, _, unique, span, me = meta
    # Marker chest, anchor, blast, LV lines with optional source chest, wireless and ME nodes.
    per_line = 3 + industrial_layout.loads(state) * (5 if "stock" in state else 4)
    if len(tiles) != 3 + lines * per_line + links + (2 + me[3]) * me[0]:
        raise ValueError(f"Unexpected tile count in {dim}")
    check_chunk(tiles, lines, state, span)
    check_chest(tiles, dim - 1099, unique)
    if radio:
        verify_tiles(tiles, dim - 1100, links, radio)


def replace_one(data, key, value, replacement):
    marker = struct.pack(">H", len(key)) + key
    old = marker + value
    if data.count(marker) != 1 or data.count(old) != 1:
        raise ValueError(f"Missing or ambiguous encoded tag {key!r}")
    return data.replace(old, marker + replacement, 1)


def validated_bytes(tile, age, state, anchors):
    data = tile.encoded
    if tile[b"id"] == b"RCAdminAnchorTile":
        u = tile[b"uuid"]
        if set(u) != {b"most", b"least"}:
            raise ValueError("Invalid Railcraft UUID fields")
        key = (u[b"most"], u[b"least"])
        if key in anchors or ((key[0] >> 12) & 15) != 4 or ((key[1] >> 62) & 3) != 2:
            raise ValueError("Repeated or invalid Railcraft UUID")
        anchors.add(key)

        def pair(parts):
            return (b"\x04\x00\x04most" + struct.pack(">q", parts[0])
                    + b"\x04\x00\x05least" + struct.pack(">q", parts[1]) + b"\x00")

        return replace_one(data, b"uuid", pair(key), pair((0, 0))), "anchor"
    if tile[b"id"] == b"Hopper":
        # The isolated fixture uses identical 8-tick idle and transfer intervals.
        # Compare the next possible update relative to the final checkpoint.
        field, label = b"TransferCooldown", "hopper"
        ticks = tile[field]
        if not 1 <= ticks <= 8:
            raise ValueError("Invalid transfer cooldown")
        relative = (ticks + age) % 8
    elif tile.get(b"mID") == int(state["blast"]) and not int(state["completed"]):
        field, label = b"mProgresstime", "blast"
        ticks = tile[field]
        relative = int(state["blastStep"])
        if not 0 < relative < tile[b"mMaxProgresstime"] or ticks != relative + age:
            raise ValueError("Progress does not match the saved chunk clock")
    else:
        return data, "exact"
    return replace_one(data, field, struct.pack(">i", ticks), struct.pack(">i", relative)), label


def me_context(folder, layout):
    if not layout[0]:
        return None
    import ae_check

    count = int((folder / ".passed").read_text())
    text = (folder / "console.txt").read_text("utf8", errors="replace")
    ids = ae_check.registry(folder / "World", layout[2])
    return ae_check.states(text, count, layout[0], ids.capacity), ids


def me_checkpoint(folder, dim, final, layout, before, after, checkpoints):
    """Compare ME tiles at the common checkpoint, before shutdown ticks can consume more power."""
    lines, batch, _, count = layout
    if not lines:
        return {}
    import ae_check

    d = dim - 1100
    readings, ids = checkpoints
    clock, values = readings[d]
    path = folder / "autosave" / f"PERSONAL_DIM_{dim}/region/r.0.0.mca"
    auto, = (t for x, z, t in chunks(path, MachineTags) if x == z == 0)
    ae_check.check_snapshot(auto, final, ids, d, lines, batch, clock, values, before, after, count)
    index = {(t[b"x"], t[b"y"], t[b"z"]): t for t in auto[b"TileEntities"]}
    return {pos: index[pos].encoded for pos in ae_check.locations(lines, count)}


def records(folder, dim, meta, anchors, items, checkpoints):
    name = f"PERSONAL_DIM_{dim}"
    world = folder / "World" / name
    parts = industrial_layout.read_chunks(world / "region", meta[7], MachineTags)
    tiles = industrial_layout.all_tiles(parts)
    check_tiles(tiles, dim, meta)
    marker = level(unpack(folder / "autosave" / (name + ".dat")), items)[b"Data"][b"Time"]
    final = level(unpack(world / "level.dat"), items)[b"Data"][b"Time"]
    me = me_checkpoint(folder, dim, parts[0], meta[8], marker, final, checkpoints)
    indexed = {}
    for data in parts.values():
        if not 0 <= data[b"LastUpdate"] <= final or not 0 <= marker <= final:
            raise ValueError("Chunk or checkpoint outside final clock")
        age = data[b"LastUpdate"] - marker
        for t in data[b"TileEntities"]:
            xyz = t[b"x"], t[b"y"], t[b"z"]
            if xyz in me:
                indexed[xyz] = (me[xyz], me[xyz], "ME-at-autosave")
            else:
                payload, label = validated_bytes(t, age, meta[3], anchors)
                indexed[xyz] = (t.encoded, payload, label)
    return indexed, marker


def compare(left, right):
    if left.samefile(right):
        raise ValueError("Two different runs required")
    meta = metadata(left)
    if meta != metadata(right):
        raise ValueError("Different seed, industrial layout or outcome")
    items = parse_items(unpack(left / "autosave/World.dat"))[1]
    for folder in (left, right):
        verify_tickets(folder / "World", meta[0], True)
        config = (folder / "spigot.yml").read_text("utf8")
        for key in ("hopper-transfer", "hopper-check"):
            if re.findall(rf"(?m)^[ \t]*{key}:[ \t]*(\S+)", config) != ["8"]:
                raise ValueError("Expected both hopper intervals set to 8")

    exact = hashlib.sha256()
    count = same = size = 0
    changes = Counter()
    seen = (set(), set())
    me = [me_context(folder, meta[8]) for folder in (left, right)]
    for dim in range(1100, 1100 + meta[0]):
        uid = Path("World", f"PERSONAL_DIM_{dim}", "uid.dat")
        if (left / uid).read_bytes() != (right / uid).read_bytes():
            raise ValueError(f"Different world identity in {dim}")
        a, t1 = records(left, dim, meta, seen[0], items, me[0])
        b, t2 = records(right, dim, meta, seen[1], items, me[1])
        if a.keys() != b.keys() or t1 != t2:
            raise ValueError(f"Different tile positions or checkpoint times in {dim}")
        for xyz in sorted(a):
            first, raw, label = a[xyz]
            second, other, name = b[xyz]
            if raw != other or label != name:
                raise ValueError(f"Different {label} state in {dim} at {xyz}")
            count += 1
            if first == second:
                same += 1
                size += len(first)
                exact.update(struct.pack(">iiiii", dim, *xyz, len(first)))
                exact.update(first)
            else:
                changes[label] += 1
    if meta[8][0]:
        print("ME bytes counted at the final automatic checkpoint, including exact recorded power",
              meta[8][0] * meta[0] * (2 + meta[8][3]))
    print("Validated industrial tiles", count, "byte-identical", same, "identical bytes", size,
          "positioned sha256", exact.hexdigest(), "runtime differences", dict(changes))


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("left", type=Path)
    cli.add_argument("right", type=Path)
    args = cli.parse_args()
    compare(args.left, args.right)
