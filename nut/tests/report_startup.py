"""Compare exact ERROR/FATAL message counts in finished pack labs, without exporting logs."""
import argparse
from collections import Counter
from pathlib import Path
import re


BUILD = Path(__file__).resolve().parents[2] / "build"
HEADER = re.compile(rb"\[\d\d:\d\d:\d\d\] \[.+?/(INFO|ERROR|FATAL)\] (.*)")


def inspect(lines):
    before, after = Counter(), Counter()
    mods = None
    ready = sampled = stopped = False
    for line in lines:
        line = line.rstrip(b"\r\n")
        entry = HEADER.fullmatch(line)
        if not entry:
            if b"/ERROR] " in line or b"/FATAL] " in line:
                raise ValueError("Unrecognized severity prefix")
            continue
        level, message = entry.groups()
        if level != b"INFO":
            (after if ready else before)[level, message] += 1
        elif (match := re.fullmatch(rb"\[FML\]: Forge Mod Loader has successfully loaded (\d+) mods", message)):
            if mods is not None or ready:
                raise ValueError("Multiple FML startup records")
            mods = int(match[1])
        elif message.startswith(b"[InventoryProbe]: NutProbe ready seed="):
            if not mods or ready:
                raise ValueError("Unexpected ready marker")
            ready = True
        elif message.startswith(b"[InventoryProbe]: NutProbe round="):
            if not ready or stopped:
                raise ValueError("Sample outside active run")
            sampled = True
        elif message.endswith(b"]: Stopping server"):
            if not sampled or stopped:
                raise ValueError("Unexpected stop marker")
            stopped = True
    if not stopped:
        raise ValueError("Incomplete pack run")
    return mods, before, after


def read(folder):
    folder = folder.absolute()
    if folder.parent != BUILD or folder.resolve(strict=True) != folder or not folder.name.startswith("nut-pack-"):
        raise ValueError("Expected an isolated pack lab")
    marker, passed, log = [folder / n for n in (".isolated", ".passed", "console.txt")]
    if any(p.resolve(strict=True) != p for p in (marker, passed, log)):
        raise ValueError("Linked sample file")
    original = marker.read_bytes()
    if not original.strip().isdigit() or original != passed.read_bytes():
        raise ValueError("Only completed labs are supported")
    with log.open("rb") as stream:
        return inspect(stream)


def status(reference, sample):
    mods, pre, post = sample
    baseline_mods, baseline, _ = reference
    counts = Counter()
    for (level, _), n in pre.items():
        counts[level] += n
    row = (mods, counts[b"ERROR"], counts[b"FATAL"], sum((pre - baseline).values()),
           sum((baseline - pre).values()), sum(post.values()))
    return row, mods == baseline_mods and pre == baseline and not post


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("labs", nargs="+", type=Path, help="first run is the reference")
    args = parser.parse_args()
    if len(args.labs) < 2 or len(set(p.resolve() for p in args.labs)) != len(args.labs):
        parser.error("Provide at least two distinct completed lab directories")
    print("sample FML_mods startup_ERROR startup_FATAL added missing after_ready")
    reference = None
    ok = True
    for index, lab in enumerate(args.labs, 1):
        sample = read(lab)
        if reference is None:
            reference = sample
        row, match = status(reference, sample)
        print(index, *row)
        ok &= match
    if not ok:
        raise SystemExit("FML count, startup messages or post-ready severity differs. Inspect locally.")
    print("Same startup messages and no ERROR/FATAL records from ready through shutdown.")


if __name__ == "__main__":
    main()
