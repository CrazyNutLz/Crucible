"""Offline checks for the synthetic dimension matrix. Use only after a confirmed stop."""
import json
from pathlib import Path

import industrial_layout
import level_check
import region_check
import ticket_check
from report_cadence import check
from report_matrix import stages, zone


def outputs(profile=False):
    targets = [0] * 256
    for stage in stages(profile):
        if stage.split(".")[0].endswith("Run"):
            for d in range(zone(stage)[2] // 8):
                targets[d] += 8
    return targets


def line(index, lane, target, layout=industrial_layout.line):
    x, y, z = layout(lane, True)
    gen, a, b, furnace = (index[x + k, y, z] for k in range(4))
    check(gen[b"id"] == b"BaseMetaTileEntity" and gen[b"mID"] == 1120 and gen[b"mFacing"] == 5,
          "changed LV turbine or facing")
    check(gen[b"mStoredEnergy"] == 3072 and not gen[b"Inventory"] and gen[b"mFluid"][b"FluidName"] == b"steam"
          and gen[b"mFluid"][b"Amount"] == 3283, "invalid saved turbine state")
    for wire in (a, b):
        check(wire[b"id"] == b"BaseMetaPipeEntity" and wire[b"mID"] == 1246
              and wire[b"mConnections"] == 48, "unconnected or changed tin cable")
    eu = 30 * ((512 * target + 2048 + 29) // 30) - 512 * target
    check(furnace[b"id"] == b"BaseMetaTileEntity" and furnace[b"mID"] == 261
          and (furnace[b"mMainFacing"], furnace[b"mFacing"]) == (2, 3) and furnace[b"mStoredEnergy"] == eu,
          "invalid saved LV furnace")
    check(not furnace[b"Inventory"] and not furnace[b"mMaxProgresstime"] and not furnace[b"mProgresstime"]
          and b"mOutputItem0" not in furnace, "unfinished furnace")
    for side in (1, -1):
        hopper = index[x + 3, y + side, z]
        check(hopper[b"id"] == b"Hopper" and not hopper[b"Items"], "nonempty hopper")
    chest = index[x + 3, y - 2, z]
    items = chest[b"Items"]
    check(chest[b"id"] == b"Chest" and len(items) == 1 and items[0][b"Slot"] == 0 and items[0][b"id"] == 1
          and items[0][b"Damage"] == 0 and items[0][b"Count"] == target, "incorrect stone inventory")


def dimension(folder, target, observer=None, *, lanes=8, layout=industrial_layout.line):
    ticket_check.verify_file((folder / "forcedchunks.dat").read_bytes(), True)
    tiles, seen = {}, set()
    for file in (folder / "region").glob("*.mca"):
        for x, z, chunk in region_check.chunks(file):
            check((x, z) not in seen, "duplicate chunk")
            seen.add((x, z))
            if observer is not None:
                observer.observe(int(folder.name.rsplit("_", 1)[-1]), x, z, chunk)
            for tile in chunk[b"TileEntities"]:
                pos = tile[b"x"], tile[b"y"], tile[b"z"]
                check((pos[0] >> 4, pos[2] >> 4) == (x, z) and pos not in tiles, "misplaced or duplicate tile")
                tiles[pos] = tile
    check(all((x, z) in seen for x in range(-1, 2) for z in range(-1, 2)), "missing forced chunk")
    check(tiles[4, 95, 4][b"id"] == b"RCAdminAnchorTile"
          and sum(t[b"id"] == b"RCAdminAnchorTile" for t in tiles.values()) == 1, "wrong number of anchors")
    for i in range(lanes):
        line(tiles, i, target, layout)
    return len(seen)


def freshness(seed, stopped, snapshot):
    proof = json.loads((snapshot / "proof.json").read_text())
    check(proof["stage"] in ("fixedIdle.256", "fixedRun.256", "settled.256", "anchor.256")
          and proof["tick"] % 400 == 1 and proof["period"] == 400, "unrecognized observation")
    first = proof["epochStart"] - 12
    end = proof["epochEnd"] + 12
    check(first < end, "invalid save interval")
    anchor_count = 32 if proof["stage"].startswith("fixed") else 256
    files = [snapshot / f"PERSONAL_DIM_{1100+i}" / "level.dat" for i in range(256)]
    level_check.compare(seed / "level.dat", files, stopped / "level.dat")
    _, items = level_check.parse_items(level_check.unpack(seed / "level.dat"))
    current = 0
    ages = []
    for i, f in enumerate(files):
        ticket_check.verify_file((f.parent / "forcedchunks.dat").read_bytes(), i < anchor_count)
        data = level_check.metadata(level_check.unpack(f), items)[b"Data"]
        last = data[b"LastPlayed"]
        if first <= last <= end:
            current += 1
        ages.append(round(end - last))
    print("observed", current, "matching LastPlayed in 256 files, min/max age in ms", min(ages), max(ages),
          "polling edges", proof["history"][0], proof["history"][-1])
    check(current == 256, "not all level.dat files belonged to the observed save")
    return current


def metadata(seed, stopped, snapshot):
    targets = [f"PERSONAL_DIM_{d}" for d in range(1100, 1356)]
    files = [stopped / d / f for d in targets for f in ("level.dat", "level.dat_old")]
    if snapshot is not None:
        files.extend(snapshot / d / "level.dat" for d in targets)
    level_check.compare(seed / "level.dat", files, stopped / "level.dat")
    for d in targets:
        if snapshot is not None:
            ticket_check.verify_file((snapshot / d / "forcedchunks.dat").read_bytes(), True)
        check((stopped / d / "uid.dat").read_bytes() == (seed / d / "uid.dat").read_bytes(), "world ID drift")
        check((stopped / d / "personalspace_metadata.cfg").is_file(), "missing dimension metadata")
    return len(files)


def verify(seed, stopped, snapshot, status, observer=None):
    check(stopped.resolve() == stopped and stopped.parent.name.startswith("nut-pack-")
          and (stopped.parent / ".isolated").read_text() == "256", "not a matrix lab")
    outcome = json.loads(Path(status).read_text())
    check("level.dat" in outcome["world"] and len(outcome["world"]) > 256, "missing cold run status")
    check(not list(stopped.rglob("level.dat_new")), "incomplete level rotation")
    levels = metadata(seed, stopped, snapshot)
    profile = (stopped.parent / ".matrix").read_text() == "profile"
    targets = outputs(profile)
    chunks = 0
    for i, target in enumerate(targets):
        try:
            chunks += dimension(stopped / f"PERSONAL_DIM_{1100+i}", target, observer)
        except Exception as exc:
            raise ValueError(f"matrix dimension {1100+i}") from exc
    auxiliary = sum(dimension(stopped / f"PERSONAL_DIM_{d}", 16) for d in (1380, 1381))
    print("PASS stopped matrix", levels, "level files,", chunks, "target chunks,", auxiliary,
          "auxiliary chunks, 2048 lines,", sum(targets) * 8, "stone")
    return levels, chunks, auxiliary, 8 * sum(targets)
