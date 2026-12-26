"""Compare logical values in stopped, synthetic target regions. Never emit asset values."""
from collections import Counter
from hashlib import sha256
from struct import pack

from report_cadence import check


def update(out, value):
    # region_check decodes numbers into int/float and primitive arrays as bytes.
    # Hash the decoded values, not physical sector locations or compressed bytes.
    if isinstance(value, dict):
        out.update(b"D" + pack(">I", len(value)))
        for k in sorted(value):
            update(out, k)
            update(out, value[k])
    elif isinstance(value, (tuple, list)):
        out.update(b"L" + pack(">I", len(value)))
        for v in value:
            update(out, v)
    elif isinstance(value, (bytes, memoryview)):
        out.update((b"S" if isinstance(value, bytes) else b"A") + pack(">I", len(value)))
        out.update(value)
    elif isinstance(value, int):
        out.update(b"I" + pack(">q", value))
    elif isinstance(value, float):
        out.update(b"F" + pack(">d", value))
    else:
        raise TypeError(type(value).__name__)


def digest(value):
    out = sha256()
    update(out, value)
    return out.hexdigest()


def parts(chunk):
    terrain, lighting = [], []
    levels = set()
    for section in sorted(chunk[b"Sections"], key=lambda s: s[b"Y"]):
        check(section[b"Y"] not in levels, "duplicate section")
        levels.add(section[b"Y"])
        light = (b"SkyLight", b"BlockLight")
        terrain.append({k: v for k, v in section.items() if k not in light})
        lighting.append({k: v for k, v in section.items() if k in light or k == b"Y"})
    tiles, identifiers = [], []
    for tile in sorted(chunk[b"TileEntities"], key=lambda t: (t[b"x"], t[b"y"], t[b"z"])):
        if tile[b"id"] == b"RCAdminAnchorTile":
            check(tile.get(b"uuid"), "missing anchor ID")
            identifiers.append(digest(tile[b"uuid"]))
            tile = {k: v for k, v in tile.items() if k != b"uuid"}
        tiles.append(tile)
    groups = {
        "terrain": terrain,
        "lighting": [lighting, chunk[b"LightPopulated"]],
        "tiles": tiles,
        "entities": chunk[b"Entities"],
        "pending": {k: v for k, v in chunk.items() if k == b"TileTicks"},
        "clocks": {k: v for k, v in chunk.items() if k in (b"LastUpdate", b"InhabitedTime")},
        "other": {k: v for k, v in chunk.items() if k not in (
            b"Sections", b"LightPopulated", b"TileEntities", b"Entities", b"TileTicks",
            b"LastUpdate", b"InhabitedTime")},
    }
    return {k: digest(v) for k, v in groups.items()}, identifiers


class Snapshot:
    def __init__(self):
        self.coords = {}
        self.anchors = set()

    def observe(self, dimension, x, z, chunk):
        key = dimension, x, z
        check(key not in self.coords, "duplicate coordinate")
        values, ids = parts(chunk)
        for identifier in ids:
            check(identifier not in self.anchors, "repeated anchor ID")
            self.anchors.add(identifier)
        self.coords[key] = values

    def finish(self, expected=256):
        check(len(self.anchors) == expected, "wrong number of anchor IDs")
        check(len({k[0] for k in self.coords}) == expected, "incorrect dimension count")
        # Include coordinates in every digest. Keep per-chunk hashes local only.
        rows = sorted(self.coords.items())
        return {k: digest([(coord, v[k].encode("ascii")) for coord, v in rows]) for k in rows[0][1]}


def changes(left, right):
    check(left.keys() == right.keys(), "different set of saved chunks")
    counts = Counter()
    for coord, prior in left.items():
        current = right[coord]
        check(prior.keys() == current.keys(), "incorrect value categories")
        for name, value in prior.items():
            counts[name] += int(current[name] != value)
    return dict(counts)
