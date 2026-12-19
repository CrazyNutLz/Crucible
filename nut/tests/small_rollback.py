"""Verify the synthetic 19-world readback against both running core manifests."""
import re
import zipfile

from level_check import compare, metadata, parse_items, unpack
from region_check import chunks, verify_preserved


def version(folder):
    jar, = folder.glob("Crucible-*-server.jar")
    with zipfile.ZipFile(jar) as core:
        manifest = core.read("META-INF/MANIFEST.MF").replace(b"\r\n ", b"")
    value, = re.findall(rb"(?m)^Implementation-Version: ([^\r\n]+)", manifest)
    if jar.name != "Crucible-" + value.decode("ascii") + "-server.jar":
        raise ValueError("Unexpected core version in readback")
    return value


def check_registry(data, expected):
    # This fixture records the core as a MOD. Validate its identity *before*
    # comparing the remaining contents. Never hide a moved or duplicate row.
    registry = data[b"FML"]
    mods = registry[b"ModList"]
    index, = [i for i, row in enumerate(mods) if row[b"ModId"] == b"Crucible"]
    if mods[index] != {b"ModId": b"Crucible", b"ModVersion": expected}:
        raise ValueError("FML does not identify the running core exactly")
    rest = {k: v for k, v in registry.items() if k != b"ModList"}
    return index, mods[:index], mods[index + 1:], rest, sorted(data[b"Forge"][b"DefaultFluidList"])


def verify(before, after):
    verify_preserved(before, after)
    versions = version(before), version(after)
    worlds = [p / "World" for p in (before, after)]
    paths = [{p.relative_to(w) for p in w.rglob("level.dat")} for w in worlds]
    if paths[0] != paths[1] or len(paths[0]) != 19:
        raise ValueError("Different metadata files in the 19-world fixture")
    # Keep strict byte checks within each version. Across versions, use the
    # original packed ItemData bytes and the ordered, version-checked registry.
    count, items = parse_items(unpack(worlds[0] / "level.dat"))
    for world in worlds:
        compare(world / "level.dat", [world / k for k in paths[0]])
        n = sum(1 for path in world.rglob("region/r.*.*.mca") for _ in chunks(path))
        if not n:
            raise ValueError("Missing regions in small fixture")
        print("verified chunk positions", n)
    for key in paths[0]:
        left, right = [check_registry(metadata(unpack(w / key), items), v) for w, v in zip(worlds, versions)]
        if left != right:
            raise ValueError("Readback changed registry, MOD order or fluids in " + str(key))
    print("verified 19 world registries against both core manifests and", count, "original mappings")
