"""Stand-alone validator for the 1.4 / 1.5 RC operator JVM profile. Does not open an installation."""
import re

JVM_BASE = (
    "-Xms24G", "-Xmx24G", "-XX:+UseG1GC", "-XX:MaxGCPauseMillis=200",
    "-XX:+DisableExplicitGC", "-XX:+AlwaysPreTouch",
    "-Xlog:gc*,safepoint:file=logs/gc.log:time,uptime,level,tags:filecount=5,filesize=20M",
    "-Dfml.readTimeout=180", "-Duser.language=en", "-Dcrucible.skipLibraryVerification=true",
)
PILOT_ONLY = {
    "mergeWorldConfigs": "true", "saveTimings": "true", "saveEnergyCells": "true",
    "notifyIO": "true", "magicTreeGuard": "true", "unloadDelayTicks": "900",
    "unloadsPerTick": "1", "unloadTimings": "true", "gzipWorkers": "2",
    "parallelChunks": "true", "packetWorkers": "0", "stageRegionWrites": "false",
    "guardRegionCache": "false", "sparseChunks": "false", "rangeChecks": "false",
    "compactChunkIndex": "false", "packItemData": "true", "packSaveLists": "false",
    "tickReport": "1200", "tickHistory": "true", "profileTicks": "0",
}
RECOMMENDED = dict(PILOT_ONLY, sparseChunks="true", bulkRegionHeaders="true", flushTimings="true",
                   mergeShutdownConfigs="false", legacyWorldUpdates="false", enderZooChargeRead="false")
RC2_RECOMMENDED = dict(RECOMMENDED, stallWatch="true", hotSampleSeconds="10", singleChunkStep="true")
RC2_TOGGLE = frozenset({"stallWatch", "singleChunkStep"})
RC3_TOGGLE = frozenset("""
    registryLayout registryHeads unloadSnapshot chunkWindow emptyQueue packSaveLists
    sharedListBlocks compactGzipBuffers rangeChecks singleTicketLookup fastIntervals streamSaveLists chunkWords smallEntityQueries splitItemImage
""".split())
RC3_RECOMMENDED = dict(RC2_RECOMMENDED, **dict.fromkeys(RC3_TOGGLE, "true"))
RC15_TOGGLE = frozenset({"activeSlots", "directPresence", "saveGtOnStop"})
RC15_RECOMMENDED = dict(RC3_RECOMMENDED, **dict.fromkeys(RC15_TOGGLE, "true"))
# A deliberately narrower surface than the lab. The operator may switch off
# targeted optimizations, without removing named safeguards or the shared pool limit.
TOGGLE = frozenset("""
    sparseChunks bulkRegionHeaders flushTimings parallelChunks packItemData mergeWorldConfigs
    saveTimings notifyIO unloadTimings tickHistory legacyWorldUpdates enderZooChargeRead
    profileGT profilePhases profileServerEvents profilePeaks profileTileChecks profileQueries
""".split())


def accepted(name, value, *, rc2=False, rc3=False, rc15=False):
    if rc15 and name in RC15_TOGGLE:
        return value in ("true", "false")
    if name in TOGGLE or ((rc2 or rc3 or rc15) and name in RC2_TOGGLE) or ((rc3 or rc15) and name in RC3_TOGGLE):
        return value in ("true", "false")
    if (rc2 or rc3 or rc15) and name == "hotSampleSeconds":
        return value in {"0", "10", "30", "60"}
    if name == "gzipWorkers":
        return value in ("0", "2")
    if name == "unloadDelayTicks":
        return value in ("0", "900")
    if name in {"tickReport", "profileTicks", "profileTop", "listenerStride", "profilePositions", "profileStride"}:
        if not re.fullmatch(r"0|[1-9][0-9]{0,4}", value):
            return False
        n = int(value)
        if name in {"profileTicks", "tickReport"}:
            return n == 0 or 100 <= n <= 12000
        if name == "profileTop":
            return 1 <= n <= 32
        low = {"listenerStride": 0, "profileStride": 1, "profilePositions": 64}[name]
        return low <= n <= 65536 and n & (n - 1) == 0
    return name in RECOMMENDED and value == RECOMMENDED[name]


def validate_profile(data, *, rc2=False, rc3=False, rc15=False):
    """One ASCII argument per line. Reject duplicate keys and hidden Java launcher syntax."""
    if sum((rc2, rc3, rc15)) > 1:
        raise ValueError("ambiguous operator profile")
    if not data or len(data) > 8192 or not all(b in (10, 13) or 32 <= b <= 126 for b in data):
        raise ValueError("invalid file size, encoding or control characters")
    if b"\r" in data.replace(b"\r\n", b""):
        raise ValueError("invalid line ending")
    base, options, retention = [], {}, None
    for line in data.decode("ascii").splitlines():
        if not line or line.startswith("#"):
            continue
        if line.startswith("-Dpdp.historyDays="):
            if retention is not None or not re.fullmatch(r"-Dpdp\.historyDays=[1-7]", line):
                raise ValueError("invalid or repeated history retention")
            retention = int(line[-1])
        elif line.startswith("-Dnut."):
            match = re.fullmatch(r"-Dnut\.([A-Za-z][A-Za-z0-9]*)=(true|false|[0-9]+)", line)
            if match is None:
                raise ValueError("unknown Nut syntax")
            name, val = match.groups()
            if name in options or not accepted(name, val, rc2=rc2, rc3=rc3, rc15=rc15):
                raise ValueError("duplicate or unsupported option " + name)
            options[name] = val
        else:
            base.append(line)
    required = RC15_RECOMMENDED if rc15 else RC3_RECOMMENDED if rc3 else RC2_RECOMMENDED if rc2 else RECOMMENDED
    if tuple(base) != JVM_BASE or not required.keys() <= options.keys() or retention is None:
        raise ValueError("missing required selection or changed JVM baseline")
    if options["gzipWorkers"] == "0" and options["parallelChunks"] != "false":
        raise ValueError("chunk compression needs workers")
    if options["tickHistory"] == "true" and options["tickReport"] == "0":
        raise ValueError("history needs a tick window")
    return options, retention
