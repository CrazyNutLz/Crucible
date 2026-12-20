"""Fixture positions are chosen independently of the stored NBT."""
from region_check import NBT, chunks


def valid_size(dimensions, lines, large):
    if not (1 <= dimensions <= 32 and 1 <= lines <= 120):
        return False
    count = dimensions * lines
    if large:
        return dimensions <= 16 and 1024 < count <= 1920
    return count <= 1024


def valid_branch(dimensions, lines):
    return valid_size(dimensions, lines, False) and dimensions <= 16 and lines >= 3 and dimensions * lines <= 960


def loads(row):
    if "loads" not in row:
        return 1
    if row["loads"] != "2":
        raise ValueError("Invalid branch count")
    return 2


def valid_stock(batch, duration, period, building):
    # A single chest feeds another single chest. Leave three slots free.
    # Longer experiments still observe at most 180 automatic checkpoints.
    return (4 <= batch <= 1536 and 100 <= period <= 6000 and duration <= 180 * period
            and (1000 <= duration <= 6500 or 7400 <= duration <= 202000)
            and (not building or duration >= 128 * batch + 300))


def line(j, span):
    lane = j % 3
    x = (1, 15 - j // 3 % 3, -3)[lane] if span else 1 + 5 * lane
    y = 105 + 6 * (j // 15)
    z = 1 + 3 * (j // 3 % 5) + int(span and lane == 2)
    return x, y, z


def read_chunks(region, span, decoder=NBT):
    expected = {-1, 0, 1} if span else {0}
    found = {}
    for region_x in sorted({x >> 5 for x in expected}):
        for x, z, tag in chunks(region / f"r.{region_x}.0.mca", decoder):
            if z or x not in expected:
                continue
            if x in found or x >> 5 != region_x:
                raise ValueError("wrong chunk in industrial fixture")
            for tile in tag[b"TileEntities"]:
                if tile[b"x"] >> 4 != x or tile[b"z"] >> 4 != 0:
                    raise ValueError("tile in wrong industrial chunk")
            found[x] = tag
    if found.keys() != expected:
        raise ValueError("missing industrial chunk")
    return found


def all_tiles(parts):
    return [t for part in parts.values() for t in part[b"TileEntities"]]
