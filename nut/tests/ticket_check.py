"""Verify the exact empty list or Railcraft anchor expected in each synthetic ticket file."""
from region_check import NBT

EMPTY = bytes.fromhex("0a000009000a5469636b65744c697374000000000000")
ANCHOR = {
    b"TicketList": [{b"Owner": b"Railcraft", b"Tickets": [{
        b"Type": 0, b"ChunkListDepth": 25,
        b"ModData": {b"yCoord": 95, b"xCoord": 4, b"zCoord": 4,
                     b"type": b"tile.railcraft.machine.alpha.anchor.admin"}
    }]}]
}


def verify_file(data, anchored):
    if anchored:
        if NBT(data).root() != ANCHOR:
            raise ValueError("unexpected Railcraft ticket, type, depth or position")
    elif data != EMPTY:
        raise ValueError("expected exact serialized empty ticket list")


def verify(root, dimensions, industrial):
    required = {root / "forcedchunks.dat"}
    anchored = set()
    for i in range(1100, 1100 + dimensions):
        path = root / ("PERSONAL_DIM_%d" % i) / "forcedchunks.dat"
        required.add(path)
        if industrial:
            anchored.add(path)
    files = set(root.rglob("forcedchunks.dat"))
    if required - files:
        raise ValueError("missing ticket data for a marker world")
    for path in files:
        verify_file(path.read_bytes(), path in anchored)
    print("verified empty Forge files", len(files - anchored), "Railcraft anchor files", len(anchored))
