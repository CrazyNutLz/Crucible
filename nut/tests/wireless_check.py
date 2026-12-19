"""Cross-dimensional GT wireless fixtures. Never deserialize the Java object stream in Python."""
import hashlib
import re
import uuid
from level_check import unpack
import region_check


def need(ok, what):
    if not ok:
        raise ValueError(what)


def identity(i):
    # Same synthetic name-based UUID as the test plugin. No player profiles.
    name = f"nut.lab.wireless.{i}".encode("ascii")
    return str(uuid.UUID(bytes=hashlib.md5(name, usedforsecurity=False).digest(), version=3)).encode("ascii")


def expected(d, j, per_pair, last):
    i = d // 2 * per_pair + j
    tx = j % 2 == d % 2
    machine = int(last["dynamo" if tx else "hatch"])
    stored = 0 if tx else (256000 if i % 2 == 0 else 128000)
    return machine, stored, identity(i)


def verify_tiles(tiles, d, per_pair, last):
    indexed = {(tile[b"x"], tile[b"y"], tile[b"z"]): tile for tile in tiles if tile[b"y"] == 165}
    need(len(indexed) == per_pair and sum(t[b"y"] == 165 for t in tiles) == per_pair, "wireless placement")
    for j in range(per_pair):
        tile = indexed[1 + j % 5 * 3, 165, 1 + j // 5 * 3]
        machine, stored, owner = expected(d, j, per_pair, last)
        need(tile[b"id"] == b"BaseMetaTileEntity" and tile[b"mID"] == machine, "wrong wireless hatch")
        need(tile[b"mOwnerUuid"] == owner, "wrong wireless owner")
        need(tile[b"mStoredEnergy"] == stored, "wrong wireless buffer")
        need(not tile[b"Inventory"], "unexpected wireless inventory")


def validate_map(root):
    path = root / "data/GregTech_WirelessEUWorldSavedData.dat"
    data = region_check.NBT(unpack(path)).root()[b"data"][b"GregTech_GlobalEnergy_MapNBTTag"]
    need(len(data) > 16 and bytes(data[:4]) == b"\xac\xed\0\5", "missing saved wireless energy stream")
    return len(data)


def verify(text, folder, args):
    checks = [dict(re.findall(r"(\w+)=(\S+)", line)) for line in text.splitlines()
              if "NutProbe wireless round=" in line]
    per_pair = getattr(args, "wireless_links", 0)
    if not per_pair:
        need(not checks, "unexpected wireless workload")
        return None
    need([int(row["round"]) for row in checks] == list(range(args.rounds + 1)), "wireless checkpoints")
    last = checks[-1]
    count = per_pair * args.dimensions // 2
    tail = count * (count + 1) // 2
    total = sum(128000 if i % 2 else 256000 for i in range(count))
    source = total + tail
    previous = 0
    for row in checks:
        remaining, delivered, stored = (int(row[k]) for k in ("pending", "delivered", "global"))
        need(int(row["links"]) == count and row["dynamo"] != row["hatch"]
             and all(row[k] == last[k] for k in ("dynamo", "hatch")), "wireless layout changed")
        need(remaining in (0, source) and delivered % 128000 == 0 and previous <= delivered <= total
             and stored >= 0 and remaining + delivered + stored == source, "wireless energy balance")
        previous = delivered
    need((remaining, delivered, stored) == (0, total, tail), "wireless final balance")
    if args.build_industry:
        need(int(checks[0]["pending"]) == source, "wrong initial charge")
    else:
        need(int(checks[0]["global"]) == tail and int(checks[0]["delivered"]) == total, "wireless restart loss")
    size = validate_map(folder / "World")
    print("verified wireless links", count, "transferred", delivered, "remaining global", stored, "map bytes", size)
    return last
