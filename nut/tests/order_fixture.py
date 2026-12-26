"""Bind the actual merged method and coordinate helpers to the offline callbacks."""
from pathlib import Path


def section(text, marker):
    if text.count(marker) != 1:
        raise ValueError("missing or ambiguous merged source")
    start = text.index(marker)
    return text[start:text.index("\n    }", start) + len("\n    }")]


def order_fixture(root, output):
    source = root / "eclipse/cauldron/src/main/java/net/minecraft/world"
    world = (source / "World.java").read_text("utf8")
    server = (source / "WorldServer.java").read_text("utf8")
    template = (root / "nut/tests/tools/ChunkTickOrder.java.in").read_text("utf8")
    coords = "\n".join(section(world, "    public static " + key) for key in (
        "long chunkToKey(", "int keyToX(", "int keyToZ("))
    tick = section(server, "    protected void func_147456_g()")
    if any(x not in tick for x in ("activeChunkSet_CB.iterator()", "iter.remove()", "updateLCG",
                                   "block.updateTick(", "activeChunkSet_CB.clear()")):
        raise ValueError("unexpected active chunk method")
    result = Path(output) / "ChunkTickOrder.java"
    result.write_text(template.replace("        // COORDINATES", coords)
                      .replace("        // ACTIVE_TICK", tick), encoding="utf8")
    return result
