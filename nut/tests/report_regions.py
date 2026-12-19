"""Count logical bytes, active Anvil spans and free sectors in completed lab copies."""
import argparse
from pathlib import Path
from region_check import layout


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


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("folders", type=Path, nargs="+")
    report(cli.parse_args().folders)
