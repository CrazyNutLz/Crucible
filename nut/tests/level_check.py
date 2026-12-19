"""Check the exact 1.7.10 FML ItemData wire records without loading Minecraft."""
import hashlib
import struct
import zlib

MARKER = b"\x09\x00\x08ItemData\x0a"


def unpack(file):
    decoder = zlib.decompressobj(31)
    raw = decoder.decompress(file.read_bytes()) + decoder.flush()
    if not decoder.eof or decoder.unused_data or not raw.startswith(b"\x0a\x00\x00"):
        raise ValueError(f"{file}: expected one complete gzip member and a compound root")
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


def compare(reference, files):
    count, items = parse_items(unpack(reference))
    for file in files:
        raw = unpack(file)
        if not raw.startswith(items, raw.index(MARKER)):
            raise ValueError(f"ItemData differs from {reference} in {file}")
    print("verified", len(files), "level files,", count, "mappings, sha256", hashlib.sha256(items).hexdigest())
