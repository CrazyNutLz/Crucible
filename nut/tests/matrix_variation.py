"""Explain (never discard) strict cross-run differences in stopped synthetic PersonalSpace chunks.

A separate report, not a replacement for matrix_typed. Retain the strict counts even when
all candidates for normal variation pass. Nothing from this module affects a running server.
"""
from struct import pack

from matrix_typed import compound, integer, records, decode_chunk, signatures, read_dimension
from report_cadence import check


def unsigned_bytes(node, length):
    check(node[0] == 7 and node[1][:4] == pack(">i", length) and len(node[1]) == length + 4, "bad array")
    return node[1][4:]


def ground(sections):
    # Only vanilla grass or dirt at absolute Y=0. The entire high nibble, metadata, light
    # and any extended layer remain in the signature. No pair of arbitrary IDs is accepted.
    mask = 0
    for entry in sections:
        section = compound(entry)
        if integer(section[b"Y"], 1):
            continue
        check(section.keys() <= {b"Blocks", b"Y", b"Data", b"BlockLight", b"SkyLight", b"Add"},
              "unknown layer at Y=0")
        blocks = bytearray(unsigned_bytes(section[b"Blocks"], 4096))
        add = unsigned_bytes(section[b"Add"], 2048) if b"Add" in section else bytes(128)
        for i in range(256):
            high = (add[i >> 1] >> ((i & 1) * 4)) & 15
            if high == 0 and blocks[i] == 2:
                blocks[i] = 3
                mask |= 1 << i
        section[b"Blocks"] = (7, pack(">i", len(blocks)) + bytes(blocks))
    return mask


def sample(raw, x, z, anchors, span_ms):
    # All transformations are on a fresh in-memory parse of a stopped fixture.
    root, (last, inhabited) = decode_chunk(raw, x, z, anchors)
    level = compound(compound(root)[b"Level"])
    check(last >= 0 and inhabited == 0, "unexpected fixture clock")
    mask = ground(records(level[b"Sections"]))
    hoppers, nodes = [], []
    for tag in records(level[b"TileEntities"]):
        data = compound(tag)
        ident = data[b"id"]
        if ident not in ((8, b"\x00\x06Hopper"), (8, b"\x00\x10TileExtendedNode")):
            continue
        key = tuple(integer(data[k], 3) for k in (b"x", b"y", b"z"))
        if ident == (8, b"\x00\x06Hopper"):
            delay = integer(data[b"TransferCooldown"], 3)
            check(1 <= delay <= 8 and not records(data[b"Items"]), "unexpected idle hopper state")
            # Both fixture intervals are eight. Normalize to the absolute next eligible tick
            # modulo that period, not a constant: any one-tick shift must remain visible.
            phase = (last + delay) % 8
            hoppers.append((key, delay, phase))
            data[b"TransferCooldown"] = (3, pack(">i", phase))
        else:
            stamp = integer(data[b"lastActive"], 4)
            check(span_ms[0] <= stamp <= span_ms[1], "node time outside isolated run")
            nodes.append((key, stamp))
            data[b"lastActive"] = (4, bytes(8))
    ordered, sorted_hash = signatures(root)
    return dict(ordered=ordered, sorted=sorted_hash, grass=mask, hoppers=sorted(hoppers), nodes=sorted(nodes))


def audit(world, span_ms):
    anchors, output = set(), {}

    def read(raw, x, z, seen):
        return sample(raw, x, z, seen, span_ms)

    for d in range(1100, 1356):
        count = len(anchors)
        _, chunks = read_dimension(world / ("PERSONAL_DIM_" + str(d)), d, anchors, read)
        check(len(anchors) == count + 1, "anchor count")
        output.update(chunks)
    check(len(output) == 2619, "fixture size")
    return output


def compare(a, b):
    check(a.keys() == b.keys() and a, "different footprint")
    forward = reverse = chunks = hoppers = delays = phase = nodes = stamps = ordered = residual = 0
    for key, prev in a.items():
        now = b[key]
        ordered += prev["ordered"] != now["ordered"]
        residual += prev["sorted"] != now["sorted"]
        forward += (prev["grass"] & ~now["grass"]).bit_count()
        reverse += (now["grass"] & ~prev["grass"]).bit_count()
        chunks += prev["grass"] != now["grass"]
        for field in ("hoppers", "nodes"):
            left, right = prev[field], now[field]
            check(len(left) == len(right), "different dynamic tile population")
            for x, y in zip(left, right):
                check(x[0] == y[0], "dynamic tile moved")
                if field == "hoppers":
                    hoppers += 1
                    delays += x[1] != y[1]
                    phase += x[2] != y[2]
                else:
                    nodes += 1
                    stamps += x[1] != y[1]
    return dict(grassChunks=chunks, grassToDirt=forward, dirtToGrass=reverse, hoppers=hoppers,
                cooldownChanges=delays, phaseMismatch=phase, nodes=nodes, wallClockChanges=stamps,
                residualOrderedChunks=ordered, residualSortedChunks=residual)
