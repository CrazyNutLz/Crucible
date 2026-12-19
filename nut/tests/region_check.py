"""Offline Anvil structural and inventory checks for stopped, synthetic pack labs."""
from pathlib import Path
import re
import struct
import sys
import zlib


class NBT:
    """Keep modified UTF-8 bytes opaque. All field names we inspect are ASCII."""
    def __init__(self, data):
        self.data = memoryview(data)
        self.pos = 0

    def read(self, length):
        start = self.pos
        self.pos += length
        if length < 0 or self.pos > len(self.data):
            raise ValueError(f"Bad NBT length {length} at {start}")
        return self.data[start:self.pos]

    def number(self, kind):
        return struct.unpack(">" + kind, self.read(struct.calcsize(">" + kind)))[0]

    def string(self):
        return bytes(self.read(self.number("H")))

    def tag(self, kind, depth):
        if depth > 512:
            raise ValueError("Too many nested NBT tags")
        if 1 <= kind <= 6:
            return self.number("bhiqfd"[kind - 1])
        if kind == 8:
            return self.string()
        if kind == 10:
            tags = {}
            while True:
                child = self.number("B")
                if child == 0:
                    return tags
                name = self.string()
                if name in tags:
                    raise ValueError(f"Duplicate tag {name!r}")
                tags[name] = self.tag(child, depth + 1)
        if kind == 9:
            child, length = self.number("B"), self.number("i")
            if not 0 <= length <= len(self.data) - self.pos:
                raise ValueError("Bad list length")
            return [self.tag(child, depth + 1) for _ in range(length)]
        if kind in (7, 11, 12):
            return self.read(self.number("i") * {7: 1, 11: 4, 12: 8}[kind])
        raise ValueError(f"Unknown NBT type {kind}")

    def root(self):
        if self.number("B") != 10 or self.string():
            raise ValueError("Expected an unnamed compound root")
        root = self.tag(10, 0)
        if self.pos != len(self.data):
            raise ValueError("Trailing NBT bytes")
        return root


def layout(buf, path):
    """Use the same extended-sector marker and boundary rule as Crucible."""
    if len(buf) < 8192 or len(buf) % 4096:
        raise ValueError(f"Invalid region length {path}")
    used = {0, 1}
    for i, (entry,) in enumerate(struct.iter_unpack(">I", buf[:4096])):
        if not entry:
            continue
        sector, length = entry >> 8, entry & 255
        start = sector * 4096
        if not length or not 2 <= sector < 0x800000 or start + 5 > len(buf):
            raise ValueError(f"Invalid location {path} index {i}")
        size, method = struct.unpack_from(">IB", buf, start)
        if length == 255:
            length = (size + 4) // 4096 + 1
        span = range(sector, sector + length)
        if (sector + length) * 4096 > len(buf) or not used.isdisjoint(span):
            raise ValueError(f"Overlapping or invalid sectors {path} index {i}")
        used.update(span)
        if size <= 1 or size + 4 > length * 4096 or method not in (1, 2):
            raise ValueError(f"Bad chunk header {path} index {i}")
        yield i, sector, length, size, method


def inflate(payload, path, i):
    method = payload[0]
    if method not in (1, 2):
        raise ValueError(f"Unknown chunk compression {path} index {i}")
    d = zlib.decompressobj(31 if method == 1 else 15)
    raw = d.decompress(payload[1:], 32 * 1024 * 1024)
    if not d.eof or d.unused_data or d.unconsumed_tail:
        raise ValueError(f"Bad compressed chunk {path} index {i}")
    return raw


def chunks(path, decoder=NBT):
    match = re.fullmatch(r"r\.(-?\d+)\.(-?\d+)\.mca", path.name)
    if not match:
        raise ValueError(path)
    rx, rz = map(int, match.groups())
    buf = path.read_bytes()
    for i, sector, length, size, method in layout(buf, path):
        start = sector * 4096
        raw = inflate(memoryview(buf)[start + 4:start + 4 + size], path, i)
        tag = decoder(raw).root()[b"Level"]
        x, z = rx * 32 + i % 32, rz * 32 + i // 32
        if (tag[b"xPos"], tag[b"zPos"]) != (x, z):
            raise ValueError(f"Misplaced chunk {path} index {i}")
        yield x, z, tag


def check_machines(tiles, count, products, in_flight, refilled):
    remaining = {(1 + 2 * (n % 8), 110 + 2 * (n // 64), 1 + 2 * ((n // 8) % 8)) for n in range(count)}
    for tile in tiles:
        if tile[b"id"] != b"BaseMetaTileEntity":
            continue
        location = tile[b"x"], tile[b"y"], tile[b"z"]
        remaining.remove(location)
        if (tile[b"mID"], tile[b"mMainFacing"], tile[b"mFacing"]) != (261, 2, 3):
            raise ValueError(f"Wrong machine or orientation at {location}")
        step, maximum, energy = tile[b"mProgresstime"], tile[b"mMaxProgresstime"], tile[b"mStoredEnergy"]
        if in_flight:
            if not (0 < step < maximum == 128 and tile[b"mEUt"] == 4 and energy == 1536 - 4 * step):
                raise ValueError(f"Expected active furnace at {location}, got {step}/{maximum}, EU {energy}")
            pending = tile[b"mOutputItem0"]
            if (pending[b"id"], pending[b"Count"], pending[b"Damage"]) != (1, 1, 0):
                raise ValueError(f"Missing pending output at {location}")
        elif (step, maximum, energy) != (0, 0, 1536 if refilled else 2048 - 512 * products) or b"mOutputItem0" in tile:
            raise ValueError(f"Wrong machine progress or energy at {location}")
        result, = tile[b"Inventory"]
        if (result[b"IntSlot"], result[b"id"], result[b"Count"], result[b"Damage"]) != (6, 1, products, 0):
            raise ValueError(f"Wrong machine output at {location}")
    if remaining:
        raise ValueError(f"Lost {len(remaining)} machines")


def check_resumed_ticks(steps, samples):
    """Match the synchronized, fully charged 4 EU/t fixture at each probe, including timer zero."""
    total = len(steps)
    if not total or len(samples) < 2 or not all(0 < step < 128 for step in steps):
        raise ValueError("Missing or invalid in-progress furnace sample")
    previous = -1
    for i, sample in enumerate(samples):
        machines, inputs, running, outputs, stored, timer = map(int, sample)
        if timer <= previous or (i == 0 and timer != 0):
            raise ValueError("Expected an initial pre-tick read and increasing GT timers")
        # No fuel or input is ever added to this second batch after restart.
        # Each completed furnace holds its previous stone and one new stone.
        remaining = [max(0, 128 - step - timer) for step in steps]
        active = sum(t > 0 for t in remaining)
        expected = (total, 0, active, 2 * total - active, 1024 * total + 4 * sum(remaining))
        if (machines, inputs, running, outputs, stored) != expected:
            raise ValueError(f"Bad resumed GT sample at timer {timer}, expected {expected}")
        previous = timer
    if active:
        raise ValueError("Second batch did not finish")


def verify_resume(base, dimensions, machines, samples):
    # .energy is sampled BEFORE the in-flight second batch starts. Read
    # actual stopped chunk payloads instead of trusting this older counter.
    steps = []
    for dim in range(1100, 1100 + dimensions):
        path = base / "World" / f"PERSONAL_DIM_{dim}" / "region/r.0.0.mca"
        tiles, = [t[b"TileEntities"] for x, z, t in chunks(path) if x == z == 0]
        check_machines(tiles, machines, 1, True, False)
        steps.extend(t[b"mProgresstime"] for t in tiles if t[b"id"] == b"BaseMetaTileEntity")
    check_resumed_ticks(steps, samples)
    print("verified in-flight restart", len(steps), "furnaces,", len(samples), "samples, remaining EU cost",
          4 * sum(128 - step for step in steps))


def occupied(root):
    """Track all saved slots, including unmarked chunks in otherwise empty worlds."""
    entries = set()
    for path in root.rglob("region/r.*.*.mca"):
        key = path.relative_to(root)
        with path.open("rb") as stream:
            header = stream.read(4096)
        if len(header) != 4096:
            raise ValueError(f"Incomplete location table in {key}")
        entries.update((key, slot) for slot, (entry,) in enumerate(struct.iter_unpack(">I", header)) if entry)
    return entries


def verify_preserved(previous, folder):
    """These isolated tests never delete old chunks or replace existing identities."""
    source, target = previous / "World", folder / "World"
    if not source.is_dir() or not target.is_dir():
        raise ValueError("Both World directories are required")
    before, after = occupied(source), occupied(target)
    missing = before - after
    if missing:
        raise ValueError(f"Lost {len(missing)} saved chunk slots, first {min(missing)}")
    ids = list(source.rglob("uid.dat"))
    for uid in ids:
        new = target / uid.relative_to(source)
        if not new.is_file() or uid.read_bytes() != new.read_bytes():
            raise ValueError(f"Replaced world ID {uid}")
    for level in source.rglob("level.dat"):
        if not (target / level.relative_to(source)).is_file():
            raise ValueError(f"Lost world metadata {level}")
    print("preserved", len(ids), "world IDs and", len(before), "previous chunk slots, added", len(after - before))


def check_chest(tiles, n, unique, extra=0):
    chest, = (te for te in tiles if (te[b"x"], te[b"y"], te[b"z"]) == (4, 90, 4))
    actual = sorted((t[b"Slot"], t[b"id"], t[b"Count"], t[b"Damage"]) for t in chest[b"Items"])
    expected = [(7, 264, n % 61 + 1 + extra, 0)]
    if unique:
        expected.append((8, 388, n // 61 + 1, 0))
    if chest[b"id"] != b"Chest" or actual != expected:
        raise ValueError(f"Bad chest at marker {n}, expected {expected}, found {actual}")


def verify(folder):
    root = folder / "World"
    dims = int((folder / ".isolated").read_text())
    unique = (folder / ".unique").is_file()
    machines = int((folder / ".machines").read_text()) if (folder / ".machines").is_file() else 0
    products = int((folder / ".products").read_text()) if (folder / ".products").is_file() else 1
    markers = {root: 0}
    markers.update({root / f"PERSONAL_DIM_{1100 + i}": i + 1 for i in range(dims)})
    files = list(root.rglob("region/r.*.*.mca"))
    count = 0
    for path in files:
        for x, z, tag in chunks(path):
            count += 1
            world = path.parent.parent
            if x or z or world not in markers:
                continue
            n = markers.pop(world)
            if n and machines:
                check_machines(tag[b"TileEntities"], machines, products, (folder / ".inflight").is_file(),
                               (folder / ".refilled").is_file())
            check_chest(tag[b"TileEntities"], n, unique)
    if markers:
        raise ValueError(f"Missing test chunks in {list(markers)}")
    print("verified", len(files), "regions,", count, "chunks,", dims + 1, "chests,", machines * dims, "GT machines on disk")


if __name__ == "__main__":
    for run in sys.argv[1:]:
        verify(Path(run))
