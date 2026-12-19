"""Count logical bytes, active Anvil spans and free sectors in completed lab copies."""
import argparse
from collections import Counter
import json
from pathlib import Path
from region_check import NBT, inflate, layout


def measure(folder):
    folder = folder.resolve(strict=True)
    if not folder.name.startswith("nut-pack-") or not (folder / ".passed").read_text().strip() \
            or (folder / ".passed").read_bytes() != (folder / ".isolated").read_bytes():
        raise ValueError("use a stopped, successful synthetic lab")
    root = folder / "World"
    files = sizes = live = payload = 0
    slots = set()
    for path in root.rglob("region/r.*.*.mca"):
        buf = path.read_bytes()
        files += 1
        sizes += len(buf)
        live += 8192
        for slot, _, count, size, _ in layout(buf, path):
            slots.add((path.relative_to(root), slot))
            live += count * 4096
            payload += size - 1
    if not slots or live > sizes:
        raise ValueError("missing or inconsistent region contents")
    print(folder.name, "files", files, "chunks", len(slots), "bytes", sizes, "free bytes", sizes - live,
          "payload bytes", payload)
    return (root / "uid.dat").read_bytes(), slots, sizes


def report(folders):
    results = [measure(path) for path in folders]
    if len(results) > 1:
        if not all(row[:2] == results[0][:2] for row in results):
            raise ValueError("cannot compare different seeds or saved chunk locations")
        print("relative to first file set", [f"{size / results[0][2] - 1:+.2%}" for _, _, size in results[1:]])


class StoredLists(NBT):
    class Sequence(list):
        pass

    def tag(self, kind, depth):
        position = self.pos
        data = super().tag(kind, depth)
        if kind == 9 and depth == 2:
            data = self.Sequence(data)
            data.encoded = self.data[position:self.pos]
        return data


def payloads(root, relative):
    path = root / relative
    if not path.exists():
        return {}
    if path.resolve() != path:
        raise ValueError("linked region file")
    data = memoryview(path.read_bytes())
    return {i: data[s * 4096 + 4:s * 4096 + 4 + length] for i, s, _, length, _ in layout(data, path)}


def diagnose_sections(first, second, relative, counts):
    """Explain a failure, never treat a missing all-air section as byte-identical."""
    from verify_blocks import sections, block

    area = relative.parts[0]
    if area.startswith("PERSONAL_DIM_"):
        area = "private"
    elif area not in ("DIM1", "region"):
        area = "other"
    left, right = (sections(level[b"Sections"]) for level in (first, second))
    counts[area, "chunks"] += 1
    counts[area, "unmatched section heights"] += len(left.keys() ^ right.keys())
    for y in left.keys() | right.keys():
        if left.get(y) == right.get(y):
            continue
        for offset in range(4096):
            pos = offset & 15, (y << 4) + (offset >> 8), (offset >> 4) & 15
            a = block(left, *pos) if y in left else (0, 0)
            b = block(right, *pos) if y in right else (0, 0)
            if a != b:
                counts[area, "block/meta", a, b] += 1


def differences(x, y, relative, i, diagnostic=None):
    if x == y:
        return "wire", set()
    a, b = [inflate(v, relative, i) for v in (x, y)]
    if a == b:
        return "encoding", set()
    first, second = [StoredLists(raw).root()[b"Level"] for raw in (a, b)]
    if not all(isinstance(d.get(b"Sections"), StoredLists.Sequence) for d in (first, second)):
        raise ValueError("missing section list")
    fields = {k for k in first.keys() | second.keys() if first.get(k) != second.get(k)}
    if first[b"Sections"].encoded != second[b"Sections"].encoded:
        if diagnostic is None:
            raise ValueError(f"Different section bytes in {relative} at slot {i}")
        diagnose_sections(first, second, relative, diagnostic)
        return "sections", fields
    return "nonsection", fields


def validate_slots(seed, left, right, *, collect=False):
    if not seed or not seed <= left or not seed <= right:
        raise ValueError("lost seed slots")
    counts = []
    for side in (left - right, right - left):
        # The base fixture can generate a different neighbour in the End.
        # Report it explicitly, never count it as a matched chunk.
        if any(path.parent != Path("DIM1/region") for path, _ in side):
            raise ValueError("unmatched chunks outside the End")
        counts.append(len(side))
    if not collect and counts not in ([0, 0], [1, 1]):
        raise ValueError("unexpected number of unmatched End chunks")
    return counts


def compare_sections(seed, left, right):
    from archive_lab import BUILD
    from level_check import parse_items, unpack

    runs = [p.resolve(strict=True) for p in (seed, left, right)]
    if len(set(runs)) != 3 or any(p.parent != BUILD or not p.name.startswith("nut-pack-") for p in runs):
        raise ValueError("use three distinct local labs")
    seed, left, right = runs
    measurements = [measure(path) for path in runs]
    if len({uid for uid, _, _ in measurements}) != 1:
        raise ValueError("different world identity")
    records = [json.loads((p / "writer-run.json").read_text("utf8")) for p in (left, right)]
    if records[0]["mods"] != records[1]["mods"] or any(r["base"] != seed.name for r in records):
        raise ValueError("different base or MODs")
    roots = [p / "World" for p in runs]
    mapping = parse_items(unpack(roots[0] / "level.dat"))
    if any(parse_items(unpack(w / "level.dat")) != mapping for w in roots[1:]):
        raise ValueError("changed ItemData mapping")
    base, a, b = (s for _, s, _ in measurements)
    # Count common section differences even for unmatched additions, and
    # still fail the strict slot check after printing the diagnostic.
    extra = validate_slots(base, a, b, collect=True)
    counts, fields, diagnostic = Counter(), Counter(), Counter()
    retained = [0, 0]
    for path in sorted({p for p, _ in a | b}):
        previous, x, y = [payloads(w, path) for w in roots]
        for j, current in enumerate((x, y)):
            retained[j] += sum(current[k] == value for k, value in previous.items())
        for i in x.keys() & y.keys():
            key, changes = differences(x[i], y[i], path, i, diagnostic)
            counts[key] += 1
            fields.update(changes)
    if sum(counts.values()) != len(a & b):
        raise ValueError("incomplete coverage")
    print("exact Sections payloads", len(a & b) - counts["sections"], "of", len(a & b), "seed slots", len(base),
          "unmatched new End slots", extra)
    print("unchanged compressed payloads vs seed", retained, "pair categories", dict(counts))
    print("decoded Level field differences", dict(fields))
    mismatches = []
    if counts["sections"]:
        print("section differences, absent treated as air only to count block changes", diagnostic.most_common(24))
        mismatches.append(f"Different section bytes in {counts['sections']} common chunks")
    if extra not in ([0, 0], [1, 1]):
        mismatches.append("unexpected number of unmatched End chunks")
    if mismatches:
        raise ValueError(", ".join(mismatches))


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("folders", type=Path, nargs="+")
    cli.add_argument("--sections-from", type=Path, help="check the section data in two replays of this seed")
    args = cli.parse_args()
    if args.sections_from:
        if len(args.folders) != 2:
            cli.error("supply two replays")
        compare_sections(args.sections_from, *args.folders)
    else:
        report(args.folders)
