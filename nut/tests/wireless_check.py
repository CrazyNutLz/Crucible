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


def verify_ledger(raw, count):
    """Match this JDK's HashMap<UUID,BigInteger> wire layout without loading Java objects.

    The synthetic fixture deliberately uses unique UUIDs and distinct positive
    residues. Accept only these exact records in any hash iteration order.
    """
    import struct

    def utf(value):
        return struct.pack(">H", len(value)) + value

    def desc(name, sid, flags, fields=()):
        layout = b"\x72" + utf(name) + bytes.fromhex(sid) + struct.pack(">BH", flags, len(fields))
        for code, field in fields:
            layout += code + utf(field)
            if code == b"[":
                layout += b"\x74" + utf(b"[B")
        return layout + b"\x78"

    position = 0

    def take(size):
        nonlocal position
        end = position + size
        need(end <= len(raw), "incomplete wireless map")
        block = bytes(raw[position:end])
        position = end
        return block

    def expect(data):
        need(take(len(data)) == data, "unexpected wireless map representation")

    def ref(index):
        return b"\x71\x00\x7e\x00" + bytes([index])

    need(1 <= count <= 400, "wireless map bounds")
    expect(b"\xac\xed\x00\x05\x73")
    expect(desc(b"java.util.HashMap", "0507dac1c31660d1", 3, ((b"F", b"loadFactor"), (b"I", b"threshold"))) + b"p")
    load, threshold = struct.unpack(">fi", take(8))
    expect(b"\x77\x08")
    capacity, entries = struct.unpack(">ii", take(8))
    # The bundled GT initializes GlobalEnergy with (100, 0.9f). Standalone
    # JDK serialization fixtures use the default 0.75f. Neither determines
    # ownership or balances, which are validated independently below.
    need(struct.pack(">f", load) in (struct.pack(">f", 0.75), struct.pack(">f", 0.9))
         and count <= threshold <= capacity and capacity & (capacity - 1) == 0
         and entries == count, "wireless map size")
    owners = {}
    for i in range(count):
        key = uuid.UUID(identity(i).decode("ascii")).bytes
        owners[key[8:] + key[:8]] = i + 1
    key_desc = desc(b"java.util.UUID", "bc9903f7986d852f", 2, ((b"J", b"leastSigBits"), (b"J", b"mostSigBits")))
    value_desc = desc(b"java.math.BigInteger", "8cfc9f1fa93bfb1d", 3,
                      ((b"I", b"bitCount"), (b"I", b"bitLength"), (b"I", b"firstNonzeroByteNum"),
                       (b"I", b"lowestSetBit"), (b"I", b"signum"), (b"[", b"magnitude")))
    number = desc(b"java.lang.Number", "86ac951d0b94e08b", 2)
    byte_array = desc(b"[B", "acf317f8060854e0", 2)
    for i in range(count):
        expect(b"s" + (key_desc + b"p" if i == 0 else ref(2)))
        expected = owners.pop(take(16), None)
        need(expected is not None, "lost, duplicated or substituted wireless owner")
        expect(b"s" + (value_desc + number + b"p" if i == 0 else ref(4)))
        expect(struct.pack(">iiiii", -1, -1, -2, -2, 1))
        expect(b"u" + (byte_array + b"p" if i == 0 else ref(8)))
        size = (expected.bit_length() + 7) // 8
        expect(struct.pack(">i", size))
        need(int.from_bytes(take(size), "big") == expected, "wrong wireless balance on disk")
        expect(b"x")
    expect(b"x")
    need(not owners and position == len(raw), "incomplete or trailing wireless records")


def validate_map(root, count=None):
    path = root / "data/GregTech_WirelessEUWorldSavedData.dat"
    data = region_check.NBT(unpack(path)).root()[b"data"][b"GregTech_GlobalEnergy_MapNBTTag"]
    need(len(data) > 16 and bytes(data[:4]) == b"\xac\xed\0\5", "missing saved wireless energy stream")
    if count is not None:
        verify_ledger(data, count)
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
    size = validate_map(folder / "World", count)
    print("verified wireless links", count, "transferred", delivered, "remaining global", stored, "map bytes", size)
    return last
