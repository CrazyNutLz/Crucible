"""Compare exact, uncompressed electric furnace NBT across paired completed pack labs."""
import argparse
import hashlib
from pathlib import Path
import struct

from region_check import NBT, chunks, check_machines


class MachineTags(NBT):
    class Tile(dict):
        pass

    def tag(self, kind, depth):
        start = self.pos
        item = super().tag(kind, depth)
        if kind == 10 and depth == 3 and item.get(b"id") == b"BaseMetaTileEntity":
            item = self.Tile(item)
            item.encoded = bytes(self.data[start:self.pos])
        return item


def metadata(folder):
    def field(name, default=""):
        path = folder / name
        return path.read_text().strip() if path.is_file() else default

    dims = int(field(".isolated", "0"))
    machines = int(field(".machines", "0"))
    if dims <= 0 or machines <= 0 or field(".passed") != str(dims):
        raise ValueError("Both inputs must be completed electric furnace labs")
    return (dims, machines, int(field(".products", "1")), (folder / ".inflight").is_file(),
            (folder / ".refilled").is_file(), (folder / "World/uid.dat").read_bytes())


def machines_in(folder, dim, meta):
    path = folder / "World" / ("PERSONAL_DIM_%d" % dim) / "region/r.0.0.mca"
    tiles, = [t[b"TileEntities"] for x, z, t in chunks(path, MachineTags) if x == z == 0]
    check_machines(tiles, *meta[1:5])
    records = {(t[b"x"], t[b"y"], t[b"z"]): t.encoded for t in tiles if isinstance(t, MachineTags.Tile)}
    if len(records) != meta[1]:
        raise ValueError("Missing or repeated machine")
    return records


def compare(left, right):
    if left.samefile(right):
        raise ValueError("Two different runs required")
    meta = metadata(left)
    if meta != metadata(right):
        raise ValueError("Different seed, machine layout or recipe outcome")
    digest = hashlib.sha256()
    count = size = 0
    for dim in range(1100, 1100 + meta[0]):
        a, b = [machines_in(folder, dim, meta) for folder in (left, right)]
        if a.keys() != b.keys():
            raise ValueError(f"Different machine positions in {dim}")
        for xyz in sorted(a):
            if a[xyz] != b[xyz]:
                raise ValueError(f"Different machine bytes in {dim} at {xyz}")
            digest.update(struct.pack(">iiiii", dim, *xyz, len(a[xyz])))
            digest.update(a[xyz])
            count += 1
            size += len(a[xyz])
    print("Identical furnace compounds", count, "bytes", size, "positioned sha256", digest.hexdigest())


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("left", type=Path)
    cli.add_argument("right", type=Path)
    args = cli.parse_args()
    compare(args.left, args.right)
