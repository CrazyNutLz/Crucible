"""Group observed world calls for a conditional four-worker lower bound.

No game code is executed here. A lookup is not necessarily a mutation. Conversely,
shared state in mods can connect dimensions without any of the observed calls.
"""
from collections import Counter
import argparse
import hashlib
import json
from pathlib import Path
import re

import report_parallel
from report_profile import need, parse


COSTS = ("world", "tick", "tile")
READS = ("lookup", "block", "data", "tile")
MAIN = {"window", "worlds", "pairs", "requests", "local", "unknown", "overflow"}
WORLD = {"window", "dim", "calls", "worldNs", "tickNs", "tileNs"}
PAIR = {"window", "source", "target", "reads"}


def parse_row(line):
    need("[Nut-Profile/" in line and line.count("[NutLink] ") == 1, "unexpected link publisher")
    tokens = line.split("[NutLink] ", 1)[1].split()
    row = {}
    for token in tokens:
        key, _, value = token.partition("=")
        need(key not in row and re.fullmatch(r"-?\d+(?:,\d+)*", value), "malformed link field")
        if key in ("local", "unknown", "overflow", "reads"):
            values = tuple(map(int, value.split(",")))
            need(len(values) == len(READS) and min(values) >= 0, "wrong link counters")
            row[key] = values
        else:
            amount = int(value)
            if key in ("dim", "source", "target"):
                need(-(1 << 31) <= amount < 1 << 31, "bad dimension")
            else:
                need(amount >= 0, "negative total")
            row[key] = amount
    need(row.keys() in (MAIN, WORLD, PAIR), "unexpected link record")
    return row


def verify(text, expected):
    sample = text.split("CONSOLE: Forcing save")[0]
    windows = parse(sample)
    need(len(windows) == expected and expected > 0, "incomplete profile windows")
    result = []
    for line in sample.splitlines():
        if "[NutLink]" not in line:
            continue
        row = parse_row(line)
        if "worlds" in row:
            result.append((row, {}, {}))
        need(result and row["window"] == len(result), "link window out of order")
        _, dims, edges = result[-1]
        if "dim" in row:
            d = row["dim"]
            need(d not in dims and row["calls"] > 0 and row["tileNs"] + row["tickNs"] <= row["worldNs"],
                 "invalid or repeated world")
            dims[d] = row
        if "source" in row:
            edge = row["source"], row["target"]
            need(edge[0] in dims and edge[0] != edge[1] and edge not in edges and any(row["reads"]),
                 "invalid or repeated edge")
            edges[edge] = row["reads"]
    need(len(result) == expected, "missing link window")
    for (header, worlds, edges), (profile, ranked, _, _) in zip(result, windows):
        need(header["window"] == int(profile["window"])
             and int(profile["droppedWindows"]) == int(profile["overflowWorlds"]) == 0,
             "missing profile or world")
        need(len(worlds) == header["worlds"] <= 1024 and len(edges) == header["pairs"] <= 256,
             "missing dimension or pair")
        need(sum(d["calls"] for d in worlds.values()) == int(profile["worlds"]), "world call count")
        for key in COSTS:
            field = key + "Ns"
            need(sum(d[field] for d in worlds.values()) == int(profile[field]), "inconsistent cost " + key)
        for top in ranked:
            ref = worlds.get(int(top["dim"]))
            need(ref and all(int(top[k]) == ref[k] for k in WORLD), "ranked world mismatch")
        vectors = [header[k] for k in ("local", "unknown", "overflow")] + list(edges.values())
        totals = tuple(map(sum, zip(*vectors)))
        need(sum(totals) == header["requests"] and not header["unknown"][0]
             and totals[1:] == tuple(int(profile[k]) for k in ("qBlock", "qData", "qTile")),
             "inconsistent directional read totals")
    return result


def positive_control(links, text, dimensions, per_world):
    """Match both directions to each push on the known, isolated fixture."""
    need(2 <= dimensions <= 16 and dimensions % 2 == 0 and per_world > 0, "invalid paired fixture")
    totals = Counter()
    pushes = 0
    markers = [(int(a), int(b)) for a, b in re.findall(
        r"NutProbe moves round=(\d+) read=0 written=(\d+) ", text)]
    need(markers[:1] == [(0, 0)] and len(markers) == len(links) + 1, "incomplete push reports")
    for number, (header, worlds, edges) in enumerate(links, 1):
        need(not any(header["unknown"] + header["overflow"]), "unobserved control reads")
        for (src, dst), reads in edges.items():
            n = reads[0]
            need(1100 <= src < 1100 + dimensions and dst == (src ^ 1) and src in worlds and dst in worlds,
                 "unexpected paired direction")
            need(n > 0 and reads == ((n, n, n, n) if src % 2 == 0 else (n, 0, 2 * n, 0)),
                 "unexpected paired read signature")
            totals[src] += n
            pushes += n
        need(markers[number] == (number, pushes), "control timing differs from physical pushes")
    need(totals == {1100 + i: per_world for i in range(dimensions)}, "incomplete control directions")


def group_ids(worlds, edges):
    """Undirected serialization constraint, retaining outside targets as connectors."""
    parent = {d: d for d in worlds}

    def find(d):
        parent.setdefault(d, d)
        while d != parent[d]:
            parent[d] = parent[parent[d]]
            d = parent[d]
        return d

    for a, b in edges:
        a, b = find(a), find(b)
        if a != b:
            parent[max(a, b)] = min(a, b)
    return {d: find(d) for d in worlds}


def bounds(links, replay, extra=(), lookups=True):
    """Keep connected components serial for the whole interval.

    Each window still has to take at least its original per-tick four-lane
    floor and at least the sum of its largest component's work. Combining
    window totals alone can underestimate the resulting per-tick barrier.
    """
    need(links and len(links) == len(replay), "missing replay")
    worlds = set()
    edges = set(extra)
    for header, dims, pairs in links:
        need(not any(header["overflow"]) and not any(header["unknown"]), "incomplete dependency record")
        worlds.update(dims)
        edges.update(edge for edge, reads in pairs.items() if lookups or any(reads[1:]))
    labels = group_ids(worlds, edges)
    sizes = Counter(labels.values())
    result = Counter()
    for (_, window, _), timing in zip(links, replay):
        for key in COSTS:
            costs = Counter()
            for dim, row in window.items():
                costs[labels[dim]] += row[key + "Ns"]
            floor = max(timing[key][2], max(costs.values(), default=0))
            need(floor <= timing[key][0], "grouped bound above serial measurement")
            result[key] += floor
    return len(sizes), max(sizes.values(), default=0), result


def report(folder, skip=2, show=False):
    build = Path(__file__).resolve().parents[2] / "build"
    need(folder.resolve().parent == build and folder.name.startswith("nut-pack-") and folder.resolve() == folder.absolute()
         and (folder / ".passed").read_bytes() == (folder / ".isolated").read_bytes(), "expected completed lab")
    console = folder / "console.txt"
    jar, = folder.glob("Crucible-*-server.jar")
    run = json.loads((folder / "writer-run.json").read_text("utf8"))
    for path, key in ((console, "linkConsoleDigest"), (jar, "jar")):
        need(path.resolve() == folder.resolve() / path.name
             and hashlib.sha256(path.read_bytes()).hexdigest() == run.get(key), "source mismatch: " + key)
    flags = run["flags"]
    need("-Dnut.profileLinks=true" in flags, "missing instrumentation")

    def option(key):
        value, = [int(s.split("=", 1)[1]) for s in flags if s.startswith("-Dnut.lab." + key + "=")]
        return value

    text = console.read_text("utf8", errors="replace")
    periods = option("rounds")
    need(0 <= skip < periods, "nothing after warmup")
    links = verify(text, periods)
    if "-Dnut.lab.verifyLinks=true" in flags:
        positive_control(links, text, option("dimensions"), option("industrialLines") * option("industrialBatch"))
        print("Positive control contains deliberate paired reads.")
    links = links[skip:]
    replay = report_parallel.analyze(text, skip, periods)
    ticks = sum(row["ticks"] for row in replay)
    edges = Counter()
    seen, missed = Counter(), Counter()
    for header, _, pairs in links:
        for key in ("unknown", "overflow"):
            missed[key] += sum(header[key])
        for pair, reads in pairs.items():
            edges[pair] += sum(reads)
            seen.update(dict(zip(READS, reads)))
    print("ticks", ticks, "pairs", len(edges), "cross requests", {k: seen[k] for k in READS}, "missing", dict(missed))
    if show:
        for (src, dst), n in edges.most_common(16):
            print("  ", src, "->", dst, n)
    if sum(missed.values()):
        print("Incomplete observations. Not grouping dimensions.")
        return

    models = [("world reads", False, []), ("reads + lookups", True, [])]
    radio = folder / ".wireless-links"
    if radio.is_file() or any(f.startswith("-Dnut.lab.wirelessLinks=") for f in flags):
        import wireless_check
        dims, per_pair = option("dimensions"), option("wirelessLinks")
        need(dims == int((folder / ".passed").read_text()) and dims % 2 == 0 and 2 <= dims <= 32
             and int(radio.read_text()) == per_pair and 1 <= per_pair <= 25, "missing wireless fixture")
        wireless_check.validate_map(folder / "World", dims // 2 * per_pair)
        need(all(set(range(1100, 1100 + dims)) <= worlds.keys() for _, worlds, _ in links),
             "not all wireless dimensions present")
        models.append(("reads + lookups + pairs", True, [(d, d + 1) for d in range(1100, 1100 + dims, 2)]))
        models.append(("reads + lookups + ledger", True, [(1100, d) for d in range(1101, 1100 + dims)]))
    print("Four-worker lower bounds with components held serial for the whole interval, ms/tick.")
    print("No game work was moved. Lookups can be read-only. Other shared state can be invisible.")
    print("case | components | largest | " + " | ".join(COSTS))
    def fmt(data):
        return " | ".join(f"{data[k] / ticks / 1e6:.5f}" for k in COSTS)
    for title, index in (("measured serial", 0), ("ignore links", 2)):
        print(title, "| - | - |", fmt({k: sum(row[k][index] for row in replay) for k in COSTS}))
    for title, include_lookups, extra in models:
        count, largest, data = bounds(links, replay, extra, include_lookups)
        print(title, "|", count, "|", largest, "|", fmt(data))


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("lab", type=Path)
    cli.add_argument("--skip", default=2, type=int)
    cli.add_argument("--show-ids", action="store_true", help="locally list the most frequent source/target pairs")
    args = cli.parse_args()
    report(args.lab, args.skip, args.show_ids)
