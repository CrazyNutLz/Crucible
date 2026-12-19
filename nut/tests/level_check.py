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


def compare(reference, files):
    original = unpack(reference)
    count, items = parse_items(original)
    registry = metadata(original, items)[b"FML"]
    for file in files:
        try:
            root = metadata(unpack(file), items)
            name = file.parent.name if file.name == "level.dat" else file.stem
            if root[b"FML"] != registry or root[b"Data"][b"LevelName"] != name.encode("ascii"):
                raise ValueError("Unexpected FML registry or level name")
        except Exception as error:
            raise ValueError(f"Checking {file} against {reference}") from error
    print("verified", len(files), "level files,", count, "mappings, sha256", hashlib.sha256(items).hexdigest())
