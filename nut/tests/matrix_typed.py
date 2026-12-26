"""Retain NBT wire types when comparing completed, generated matrix fixtures.

Use after matrix_storage. Never inspect a live region. Physical allocation, compression and
compound field order are not part of these comparisons. Raw values stay local.
"""
import re
import struct

import matrix_equivalence
import region_check
import ticket_check
from report_cadence import check


ANCHOR = b"RCAdminAnchorTile"
ANCHOR_TAG = (8, struct.pack(">H", len(ANCHOR)) + ANCHOR)


class WireNBT(region_check.NBT):
    def tag(self, kind, depth):
        start = self.pos
        value = super().tag(kind, depth)
        if kind == 10:
            return kind, value
        if kind == 9:
            # Even an empty list has a declared element type on disk.
            child = self.data[start]
            check(child <= 12, "invalid list type")
            return kind, child, value
        # Includes the original type, byte width, string/array length and float bit pattern.
        return kind, bytes(self.data[start:self.pos])


def compound(node):
    check(node[0] == 10, "not a compound")
    return node[1]


def integer(node, kind):
    check(kind in (1, 3, 4) and node[0] == kind, "integer changed type")
    return struct.unpack({1: ">b", 3: ">i", 4: ">q"}[kind], node[1])[0]


def records(node):
    check(node[0] == 9 and (not node[2] or node[1] == 10), "invalid compound list")
    return node[2]


def decode_chunk(raw, x, z, anchors):
    root = WireNBT(raw).root()
    level = compound(compound(root)[b"Level"])
    check(integer(level[b"xPos"], 3) == x and integer(level[b"zPos"], 3) == z, "wrong chunk")
    clocks = []
    for key in (b"LastUpdate", b"InhabitedTime"):
        clocks.append(integer(level[key], 4))
        level[key] = (4, bytes(8))
    tiles = records(level[b"TileEntities"])
    for tag in tiles:
        tile = compound(tag)
        if tile[b"id"] != ANCHOR_TAG:
            continue
        parts = compound(tile[b"uuid"])
        check(parts.keys() == {b"most", b"least"}, "unexpected synthetic anchor identifier")
        identifier = tuple(integer(parts[k], 4) for k in (b"most", b"least"))
        check(any(identifier) and identifier not in anchors, "empty or duplicate anchor identifier")
        anchors.add(identifier)
        for k in parts:
            parts[k] = (4, bytes(8))
    return root, clocks


def signatures(root):
    level = compound(compound(root)[b"Level"])
    sections = records(level[b"Sections"])
    tiles = records(level[b"TileEntities"])
    # Preserve actual order first. Then separate a changed list order from changed contents.
    ordered = matrix_equivalence.digest(root)
    sections.sort(key=lambda n: integer(compound(n)[b"Y"], 1))
    tiles.sort(key=lambda n: tuple(integer(compound(n)[k], 3) for k in (b"x", b"y", b"z")))
    return ordered, matrix_equivalence.digest(root)


def read_chunk(raw, x, z, anchors):
    root, clocks = decode_chunk(raw, x, z, anchors)
    return (*signatures(root), *clocks)


def read_dimension(folder, d, anchors, reader=read_chunk):
    data = (folder / "forcedchunks.dat").read_bytes()
    ticket_check.verify_file(data, True)
    ticket = matrix_equivalence.digest(WireNBT(data).root())
    chunks = {}
    for region in (folder / "region").glob("*.mca"):
        match = re.fullmatch(r"r\.(-?\d+)\.(-?\d+)\.mca", region.name)
        check(match is not None, "bad region name")
        rx, rz = map(int, match.groups())
        data = region.read_bytes()
        for i, sector, length, size, method in region_check.layout(data, region):
            start = sector * 4096
            raw = region_check.inflate(memoryview(data)[start + 4:start + 4 + size], region, i)
            x, z = rx * 32 + i % 32, rz * 32 + i // 32
            check((d, x, z) not in chunks, "duplicate chunk")
            chunks[d, x, z] = reader(raw, x, z, anchors)
    check(all((d, x, z) in chunks for x in range(-1, 2) for z in range(-1, 2)), "missing forced chunk")
    return ticket, chunks


def audit(world, expected=2619):
    anchors = set()
    tickets, coords = {}, {}
    for d in range(1100, 1356):
        before = len(anchors)
        tickets[d], group = read_dimension(world / ("PERSONAL_DIM_" + str(d)), d, anchors)
        check(len(anchors) == before + 1, "expected one anchor per fixture")
        coords.update(group)
    check(len(coords) == expected, "unexpected region footprint")
    # Hashes retain each coordinate in its original dimension. Never publish individual chunk hashes.
    result = dict(tickets=matrix_equivalence.digest([(k, v.encode("ascii")) for k, v in sorted(tickets.items())]),
                  anchors=len(anchors), chunks=len(coords))
    for i, name in enumerate(("ordered", "sorted", "lastUpdate", "inhabitedTime")):
        result[name] = matrix_equivalence.digest([(key, v[i].encode("ascii") if i < 2 else v[i])
                                                  for key, v in sorted(coords.items())])
    return result, coords


def compare(before, after):
    check(before.keys() == after.keys() and before, "different coordinates")
    result = {}
    for i, name in enumerate(("ordered", "sorted", "lastUpdate", "inhabitedTime")):
        result[name + "Changed"] = sum(before[k][i] != after[k][i] for k in before)
        if i >= 2:
            offsets = [after[k][i] - before[k][i] for k in before]
            result[name + "MinDelta"] = min(offsets)
            result[name + "MaxDelta"] = max(offsets)
    return result
