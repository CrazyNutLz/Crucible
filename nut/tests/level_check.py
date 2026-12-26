"""Check the exact 1.7.10 FML ItemData wire records without loading Minecraft."""
import hashlib
import struct
import zlib
from region_check import NBT

MARKER = b"\x09\x00\x08ItemData\x0a"


def unpack(file):
    return unpack_bytes(file.read_bytes())


def unpack_bytes(data):
    decoder = zlib.decompressobj(31)
    raw = decoder.decompress(data) + decoder.flush()
    if not decoder.eof or decoder.unused_data or not raw.startswith(b"\x0a\x00\x00"):
        raise ValueError("Expected one complete gzip member and a compound root")
    return raw


def parse_items(raw):
    start = raw.index(MARKER)
    cursor = start + len(MARKER)
    count, = struct.unpack_from(">I", raw, cursor)
    cursor += 4
    names = set()
    for _ in range(count):
        key = value = None
        for _ in range(2):
            tag = raw[cursor:cursor + 4]
            cursor += 4
            if tag == b"\x08\x00\x01K":
                size, = struct.unpack_from(">H", raw, cursor)
                cursor += 2
                key = raw[cursor:cursor + size]
                cursor += size
            elif tag == b"\x03\x00\x01V":
                value, = struct.unpack_from(">i", raw, cursor)
                cursor += 4
            else:
                raise ValueError(f"Bad ItemData tag at {cursor - 4}")
        if not key or key in names or value is None or raw[cursor] != 0:
            raise ValueError(f"Malformed or duplicate mapping at {cursor}")
        names.add(key)
        cursor += 1
    if not count:
        raise ValueError("Empty ItemData")
    return count, raw[start:cursor]


def metadata(raw, items):
    offset = raw.index(MARKER)
    if not raw.startswith(items, offset):
        raise ValueError("ItemData changed")
    # Its exact wire records are checked above. Omit their repeated decoding
    # so we can also inspect the full structure of hundreds of other tags.
    return NBT(raw[:offset] + MARKER + bytes(4) + raw[offset + len(items):]).root()


def list_bytes(raw, name, tag):
    marker = b"\x09" + struct.pack(">H", len(name)) + name
    start = raw.index(marker) + len(marker)
    if raw[start] != tag or raw.find(marker, start) != -1:
        raise ValueError(f"Missing or ambiguous list {name!r}")
    reader = NBT(memoryview(raw)[start:])
    values = reader.tag(9, 0)
    if not values:
        raise ValueError(f"Unexpected empty {name!r}")
    return raw[start:start + reader.pos], values


def compare(reference, files, local=None):
    original = unpack(reference)
    count, items = parse_items(original)
    previous = metadata(original, items)
    registry = previous[b"FML"]
    if local is not None:
        # A previous JVM can iterate registered fluids in a different order.
        # The local shutdown writes use the original (unpacked) list path.
        current = unpack(local)
        expected = metadata(current, items)
        mods, mod_rows = list_bytes(current, b"ModList", 10)
        fluids, fluid_rows = list_bytes(current, b"DefaultFluidList", 8)
        if (registry[b"ModList"] != mod_rows or expected[b"Forge"][b"DefaultFluidList"] != fluid_rows
                or sorted(previous[b"Forge"][b"DefaultFluidList"]) != sorted(fluid_rows)):
            raise ValueError("Different metadata lists in the seed and current shutdown")
    for file in files:
        try:
            raw = unpack(file)
            root = metadata(raw, items)
            if local is not None:
                for key, payload in ((b"ModList", mods), (b"DefaultFluidList", fluids)):
                    marker = b"\x09" + struct.pack(">H", len(key)) + key
                    if raw.count(marker) != 1 or not raw.startswith(payload, raw.index(marker) + len(marker)):
                        raise ValueError(f"Changed wire bytes for {key!r}")
                if root[b"Forge"][b"DefaultFluidList"] != fluid_rows:
                    raise ValueError("Different active fluid list")
            name = file.parent.name if file.name in ("level.dat", "level.dat_old") else file.stem
            if root[b"FML"] != registry or root[b"Data"][b"LevelName"] != name.encode("ascii"):
                raise ValueError("Unexpected FML registry or level name")
        except Exception as error:
            raise ValueError(f"Checking {file} against {reference}") from error
    if local is not None:
        print("verified raw lists in", len(files), "files, mods", len(mod_rows), "fluids", len(fluid_rows))
    print("verified", len(files), "level files,", count, "mappings, sha256", hashlib.sha256(items).hexdigest())


def compare_snapshots(folder, base, files, autosaves, disabled):
    """Compare new lists within the same JVM and verify untouched previous snapshots byte for byte."""
    if not disabled:
        raise ValueError("Missing per-round autosave policy")
    reference = (base or folder) / "World/level.dat"
    # Bukkit can fire a save event even when a dimension provider's canSave is false.
    # Keep the old order only if the entire previous file is identical.
    unchanged = []
    for file in autosaves:
        if base and file.stem != "World" and all(file.stem in names for names in disabled):
            seed = base / "World" / file.stem / "level.dat"
            if seed.is_file():
                if file.read_bytes() != seed.read_bytes():
                    raise ValueError("changed disabled snapshot " + file.name)
                unchanged.append(file)
    compare(reference, files + [file for file in autosaves if file not in unchanged], folder / "World/level.dat")
    if unchanged:
        compare(reference, unchanged)
        print("verified exact previous bytes for disabled snapshots", [file.stem for file in unchanged])
