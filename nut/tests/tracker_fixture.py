"""Compile the actual merged tracker loops against deterministic entries."""
from pathlib import Path


def tracker_test(source, directory):
    def extract(start, stop):
        a = source.index(start)
        return source[a:source.index(stop, a)]

    pieces = [
        extract("public void waitForLock()", "public void addEntityToTracker("),
        "private void watchOnJoin(EntityPlayerMP entityplayermp) {\n" +
        extract("EntityPlayerMP entityplayermp = (EntityPlayerMP)p_72786_1_;",
                "else if (p_72786_1_ instanceof EntityFishHook)").split(";", 1)[1],
        extract("public void removeEntityFromAllTrackingPlayers(", "public void func_151247_a("),
        extract("public void removePlayerFromTrackers(", "/* ======================================== FORGE START"),
    ]
    template = Path(__file__).with_name("tools").joinpath("TrackerTest.java.in").read_text("utf8")
    dest = Path(directory, "TrackerTest.java")
    dest.write_text(template.replace("// MERGED_TRACKER", "\n".join(pieces)), encoding="utf8")
    return dest
