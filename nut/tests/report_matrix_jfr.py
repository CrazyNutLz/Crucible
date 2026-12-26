"""Classify stopped synthetic JFR segments by tick, event onset and stack.
The source TSVs from MatrixJfr must stay local. No raw times or stacks in results.
"""
import argparse
from bisect import bisect_right
from collections import Counter
import json
from pathlib import Path
import re

import report_matrix as matrix
from report_cadence import check
from report_matrix_profile import category
from report_matrix_tail import expected_ids

PERIOD = matrix.PERIOD
CPU = ("ExecutionSample", "NativeMethodSample")
ALLOCATION = "ObjectAllocationSample"
FILE_TYPES = ("unknown", "level", "tickets", "region", "session", "config", "dat", "other")
SAVE_CLASSES = (
    ("RegistryBatch$Order.matches", "compare"), ("RegistryBatch.capture", "capture"),
    ("ForgeChunkManager.saveWorld", "saveTickets"), ("ForgeChunkManager", "ticketAccess"),
    ("GameData.buildItemDataList", "build"), ("saveWorldInfo", "metadata"),
    ("AnvilChunkLoader", "snapshot"), ("checkSessionLock", "session"), ("FMLContainer", "fml"))
# Only known code namespaces, never arbitrary names or event arguments.
NAMESPACES = ("java.", "javax.", "jdk.", "sun.", "net.minecraft.", "net.minecraftforge.",
              "org.bukkit.", "org.spigotmc.", "cpw.mods.", "co.aikar.", "org.apache.",
              "gregtech.", "com.google.", "com.gtnewhorizon.", "com.gtnewhorizons.", "com.falsepattern.",
              "gnu.trove.", "org.eclipse.collections.", "thermos.", "io.github.crucible.",
              "mods.railcraft.", "ic2.", "cauldron.", "it.unimi.", "com.koloboke.", "nut.labmeter.")


def symbol(value):
    if re.fullmatch(r"\[+[BCDFIJSZ]", value):
        return value
    value = re.sub(r"^\[+L(.+);$", r"\1[]", value)
    value = re.sub(r"\$\$Lambda[\w.$]*/0x[0-9a-fA-F]+", "$$Lambda", value)
    if value.startswith(NAMESPACES) and re.fullmatch(r"[A-Za-z0-9_.$<>\[\]]{1,220}", value):
        return value
    return "other"


def classify(event, thread, period, detail, trace):
    group, resource = category(trace, thread), "-"
    if event.startswith("File"):
        check(detail in FILE_TYPES, "unclassified path")
        resource = detail
    if thread == "main" and event.startswith("JavaMonitor"):
        for name in ("ThreadedFileIOBase", "AnvilChunkLoader", "RegionFileCache", "RegistryBatch"):
            if name in trace:
                resource = name
                break
    if thread == "main" and period == "save":
        for name, label in SAVE_CLASSES:
            if name in trace:
                group = label
                break
    if thread == "io" and (event in CPU or event == ALLOCATION):
        if "RegionFile.<init>" in trace and "RandomAccessFile.readInt" in trace:
            group = "openReadInt"
        if "WorldDataSaver" in trace and "FileDispatcherImpl.force" in trace:
            group = "metadataForce"
        if "WorldDataSaver" in trace and "Deflater" in trace:
            group = "metadataDeflate"
    return group, resource


def releases(text):
    probes = {}
    for part in text.split("NutMatrix preparing stage=")[1:]:
        target = part.split()[0]
        ids = expected_ids(target, True)
        if ids:
            start = int(matrix.fields(part.splitlines()[0])["tick"]) - 1
            for delta in {i % 128 for i in ids}:
                check(start+delta not in probes, "overlapping preparation times")
                probes[start+delta] = "firstRelease" if delta == ids[0] % 128 else "otherRelease"
    check(sum(v == "firstRelease" for v in probes.values()) == 3, "missing unload sequence")
    return probes


def locate(starts, work, windows, probes, time, thread):
    i = bisect_right(starts, time) - 1
    if i < 0 or time >= starts[-1] + work[-1]:
        return None
    w = i // PERIOD
    stage = windows[w]["stage"]
    if stage == "setup" and i not in probes:
        return None
    elapsed = time - starts[i]
    # No main-thread attribution while the server is waiting for its next tick.
    # The file thread and workers keep executing across this gap.
    if thread == "main" and elapsed >= work[i]:
        return None
    default = "save" if i % PERIOD == PERIOD-1 else "normal"
    near = min(elapsed, abs(work[i] - elapsed)) < 1_000_000
    return w + 1, stage, probes.get(i, default), near


def analyze(folder, label):
    check(label.isalnum(), "invalid test identifier")
    proof = json.loads((folder / (label + ".validated.json")).read_text("utf8"))
    check(proof["stages"] == 16 and proof["windows"] == 40 and not proof["anomalies"],
          "expected a validated diagnostic run")
    src = (folder / (label + ".log")).read_text("utf8", errors="replace")
    matrix.clean_run(src)
    txt = src.split("NutMatrix COMPLETE")[0]
    frames, _, pace = matrix.trace(txt)
    _, windows = matrix.analyze(folder, label)
    check(len(frames) == 40 and all(v is not None for v in pace.offsets), "incomplete JFR calibration")
    starts = [s + pace.offsets[i // PERIOD] for i, s in enumerate(pace.starts)]
    check(all(x < y for x, y in zip(starts, starts[1:])), "clock reversal")
    probes = releases(txt)
    keys = ("window", "stage", "period", "thread", "event", "category", "resource")
    counter, weights, durations, maximum, edge = (Counter() for _ in range(5))
    paths, allocations, near_paths = Counter(), Counter(), Counter()
    segments = sorted((folder / "jfr").glob(label + "-*.tsv"))
    check(len(segments) == 16, "missing JFR segment")
    for path in segments:
        with path.open(encoding="utf8") as fp:
            for line in fp:
                t, event, role, value, detail, stack = line.rstrip("\r\n").split("\t")
                check(event != "DataLoss", "JFR data loss")
                if role not in ("main", "io", "nut"):
                    continue
                pos = locate(starts, pace.work, windows, probes, int(t), role)
                if pos is None:
                    continue
                ix, stage, period, near = pos
                cat, resource = classify(event, role, period, detail, stack)
                key = ix, stage, period, role, event, cat, resource
                n = int(value)
                check(n >= 0, "negative event duration or weight")
                counter[key] += 1
                edge[key] += int(near)
                if event in CPU or event == ALLOCATION:
                    leaf = symbol(stack.partition(" ")[0])
                    kind = symbol(detail) if event == ALLOCATION else "-"
                    path_key = stage, period, role, event, cat, leaf, kind
                    paths[path_key] += 1
                    near_paths[path_key] += int(near)
                    if event == ALLOCATION:
                        weights[key] += n
                        allocations[path_key] += n
                else:
                    durations[key] += n
                    maximum[key] = max(maximum[key], n)
    data = [dict(**dict(zip(keys, k)), count=v, bytes=weights[k], durationMs=durations[k]/1e6,
                 maxMs=maximum[k]/1e6, nearBoundary=edge[k]) for k, v in sorted(counter.items())]
    fields = ("stage", "period", "thread", "event", "category", "leaf", "allocatedType")
    hot = [dict(**dict(zip(fields, k)), count=v, bytes=allocations[k], nearBoundary=near_paths[k])
           for k, v in sorted(paths.items())]
    check(sum(weights.values()) == sum(allocations.values()) > 0, "allocation weight mismatch")
    check(sum(paths.values()) == sum(v for k, v in counter.items() if k[4] in CPU or k[4] == ALLOCATION),
          "stack counts changed")
    for filename, values in [("slices", data), ("hotspots", hot)]:
        matrix.write(folder / ("timers-" + label) / (filename + ".csv"), values)
    print("Verified events", sum(counter.values()), "stack groups", len(hot),
          "maximum clock shift ms", max(abs(x-y) for x, y in zip(pace.offsets, pace.offsets[1:])) / 1e6)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    parser.add_argument("label")
    args = parser.parse_args()
    analyze(args.folder, args.label)
