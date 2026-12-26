"""Cross-check diagnostic windows, optional server timers and locally extracted JFR observations."""
from collections import Counter
import csv
from pathlib import Path

from report_cadence import check
from report_matrix import analyze, rows, trace, write, PERIOD


def phase_summary(text, windows):
    profiles = [p for p in rows(text, "[NutProfile] window=") if "ticks" in p]
    check(len(profiles) == len(windows), "incomplete phase samples")
    records = []
    selected = {}
    for index, (p, frame) in enumerate(zip(profiles, windows), start=1):
        check(int(p["window"]) == index and int(p["ticks"]) == PERIOD and int(p["lastTick"]) == index * PERIOD,
              "nonconsecutive profiler windows")
        for key in ("incomplete", "droppedWindows", "overflowWorlds", "overflowTypes", "overflowPositions",
                    "teLimited", "listenerOverflow", "serverOverflow"):
            check(int(p[key]) == 0, key + " in profile " + str(index))
        if frame["stage"] != "setup":
            check(int(p["worlds"]) == PERIOD * int(frame["worlds"]), "unexpected phase count")
            selected[index] = frame["stage"]
        record = dict(window=index, stage=frame["stage"])
        for key in ("worldNs", "forgeNs", "tickNs", "entityNs", "tileNs", "trackerNs", "networkNs", "queueNs",
                    "chunkIoNs", "schedulerNs", "syncTaskNs", "preNs", "postNs"):
            record[key[:-2] + "Ms"] = int(p[key]) / PERIOD / 1e6
        for key in ("teAdmitted", "teVisited", "tePolicy", "teCheckSamples", "listenerCalls", "listenerSamples",
                    "qFirst", "qRecent", "qTable", "qEmpty", "qAbsent", "qBlock", "qData", "qTile"):
            record[key] = int(p[key])
        records.append(record)
    details = []
    for key, kind in [("NutProfile", "tile"), ("NutListener", "forge"), ("NutServerEvent", "server")]:
        for p in rows(text, "[" + key + "] window="):
            window = int(p["window"])
            if window not in selected or kind == "tile" and ("type" not in p or "at" in p):
                continue
            calls = int(p.get("samples", p.get("calls", "0")))
            ns = int(p.get("sampledNs", p.get("totalNs", 0)))
            details.append(dict(window=window, stage=selected[window], category=kind, phase=p.get("phase", "-"),
                                method=p.get("method", p.get("type")), meta=p.get("meta", "-"),
                                observations=calls, totalNs=ns, peakNs=int(p.get("peakNs", 0))))
    return records, details


def counters(file, windows):
    with file.open(encoding="utf8") as inp:
        lines = list(csv.DictReader(inp))
    end = lines.pop()
    check(end["phase"] == "ticks" and len(windows) * PERIOD <= int(end["calls"]) < (len(windows) + 1) * PERIOD,
          "timer failed or wrong tick count")
    data = []
    unique = set()
    for row in lines:
        number = int(row["window"])
        if number > len(windows):
            continue  # partial shutdown window
        check(number > 0, "invalid window")
        key = number, row["thread"], row["phase"]
        check(key not in unique, "duplicate timer")
        unique.add(key)
        count, ns, peak = (int(row[k]) for k in ("calls", "ns", "peakNs"))
        check(count > 0 and 0 <= peak <= ns, "invalid duration")
        data.append(dict(window=number, stage=windows[number-1]["stage"], thread=row["thread"],
                         phase=row["phase"], calls=count, totalMs=ns / 1e6, peakMs=peak / 1e6))
    return data


def category(trace, group):
    if group == "io":
        for match, cat in (("FileDispatcherImpl.force", "force"), ("WorldDataSaver", "worldData"),
                           ("RegionFile.<init>", "regionOpen"), ("RegionFile.", "regionWrite"),
                           ("Deflater.", "deflate"), ("AnvilChunkLoader", "anvil")):
            if match in trace:
                return cat
        return "otherIO"
    for match, cat in (("RegistryBatch", "registry"), ("GameData.buildItemDataList", "registryBuild"),
                       ("World.func_72904_c", "rangeCheck"), ("ChunkBlockHashMap.", "chunkTable"),
                       ("LongHashSet.contains", "unloadLookup"), ("LightingEngine.", "lighting"),
                       ("ActiveChunkMap.", "activeMap"), ("ForgeChunkManager.getPersistentChunksFor", "tickets"),
                       ("MTECable.transferElectricity", "cable"), ("BaseMetaTileEntity.", "gtTile"),
                       ("BaseMetaPipeEntity.", "gtPipe"), ("TileEntityHopper.", "hopper"),
                       ("EnergyNetLocal.", "ic2Net"), ("TickProfile.", "instrumentation"),
                       ("func_71267_a", "savePass"), ("func_75734_a", "flushWait"),
                       ("nut.test.", "probe"), ("onPreWorldTick", "worldStart"),
                       ("onPostWorldTick", "worldEnd"), ("func_72939_s", "entityAndTile"),
                       ("func_147456_g", "active"), ("func_72788_a", "tracker"),
                       ("func_72955_a", "scheduled"), ("func_72835_b", "worldTick"),
                       ("onPreServerTick", "serverStart"), ("onPostServerTick", "serverEnd"),
                       ("EventBus.post", "event"), ("func_71217_p", "otherTick")):
        if match in trace:
            return cat
    return "other"


def jfr(segments, windows, pace):
    """Join by calibrated epoch intervals. Keep raw Java, native, allocation and lock samples separate."""
    check(all(x is not None for x in pace.offsets), "no JFR clock bridge")
    ranges = []
    for i, window in enumerate(windows):
        offset = pace.offsets[i]
        first = pace.starts[PERIOD*i] + offset
        save = pace.starts[PERIOD*i + PERIOD-1] + offset
        end = save + pace.work[PERIOD*i + PERIOD-1]
        ranges.append((first, save, end, window["stage"]))
    groups, durations, allocated = Counter(), Counter(), Counter()
    for file in segments:
        with Path(file).open(encoding="utf8") as inp:
            for line in inp:
                t, event, role, value, label, stack = line.rstrip("\r\n").split("\t")
                check(event != "DataLoss", "JFR data loss")
                if role not in {"main", "io", "nut"}:
                    continue
                time = int(t)
                for i, (first, save, end, stage) in enumerate(ranges, start=1):
                    if first <= time < end:
                        bucket = category(stack, role)
                        kind = "save" if time >= save else "normal"
                        key = i, stage, kind, role, event, bucket
                        groups[key] += 1
                        if event == "ObjectAllocationSample":
                            allocated[key] += int(value)
                        elif event not in {"NativeMethodSample", "ExecutionSample"}:
                            durations[key] += int(value)
                        break
    return [dict(window=k[0], stage=k[1], period=k[2], thread=k[3], event=k[4], category=k[5],
                 samples=v, durationMs=durations[k] / 1e6, weightedBytes=allocated[k])
            for k, v in sorted(groups.items())]


def flushes(text, windows):
    # A slow flush precedes the NutClock at the end of the current 400 ticks.
    result = []
    index = 0
    for line in text.splitlines():
        if "[NutClock] window=" in line:
            index += 1
        if "[NutFlush] waitNs=" not in line:
            continue
        check(index < len(windows), "flush outside observation")
        value, = rows(line, "[NutFlush] waitNs=")
        row = dict(window=index + 1, stage=windows[index]["stage"])
        for k in ("waitNs", "clearNs", "anvilCalls", "anvilNs", "otherCalls", "otherNs"):
            row[k] = int(value[k])
            check(row[k] >= 0, "negative timing")
        check(row["waitNs"] + row["clearNs"] >= 50_000_000, "unexpected short barrier")
        check(row["anvilNs"] + row["otherNs"] <= row["waitNs"], "overlapping writer callbacks")
        check(value["interrupted"] in ("true", "false"), "unknown interrupt state")
        row.update(interrupted=value["interrupted"])
        result.append(row)
    return result


def entity_cadence(path, frames, times, pace):
    # The body is World.updateEntities, below the WorldServer no-player/no-ticket gate.
    totals = {r["window"]: r["calls"] for r in times if r["thread"] == "main" and r["phase"] == "entityAndTile"}
    limit = len(frames) * PERIOD
    with path.open(encoding="utf8") as inp:
        rows_in = list(csv.DictReader(inp))
    check(limit <= len(rows_in) < limit + PERIOD, "bad body trace length")
    counts = [int(r["calls"]) for r in rows_in[:limit]]
    check(all(i == int(r["tick"]) and int(r["calls"]) >= 0
              for i, r in enumerate(rows_in, 1)), "invalid entity counter")
    data = []
    for i, frame in enumerate(frames):
        a, b = i * PERIOD, (i + 1) * PERIOD
        segment = counts[a:b]
        check(sum(segment) == totals.get(i + 1, 0), "incomplete entity body coverage")
        base, peak = min(segment), max(segment)
        offsets = [n for n in range(a, b) if counts[n] > base]
        normal = [n for n in offsets if n + 1 < b]
        data.append(dict(window=i + 1, stage=frame["stage"], calls=sum(segment), minimum=base, maximum=peak,
                         aboveMin=len(offsets), first=offsets[0]+1 if offsets else 0,
                         last=offsets[-1]+1 if offsets else 0, nonSaveAboveMin=len(normal),
                         nonSaveAboveMinMs=sum(pace.work[t] for t in normal) / 1e6))
    return data


def save_coverage(path, stages, frames, times):
    """Match every measured autosave to the actual WorldServer canSave result."""
    import json
    expected = {r["stage"]: r for r in stages}
    calls = {(r["window"], r["phase"]): r["calls"] for r in times if r["thread"] == "main"}
    data = {}
    with path.open(encoding="utf8") as inp:
        for row in csv.DictReader(inp):
            w, dim, entry, allow, deny, post = (int(row[k]) for k in
                    ("window", "dimension", "entered", "allowed", "declined", "posted"))
            check(0 < w <= len(frames), "missing provider or unrecognized window")
            if frames[w - 1]["stage"] == "setup":
                continue
            current = data.setdefault(w, {})
            check(dim not in current and entry == 1 and (allow, deny, post) in [(1, 0, 1), (0, 1, 0)],
                  "ambiguous save gate or incomplete event")
            current[dim] = allow
    result, refused = [], None
    for i, frame in enumerate(frames, 1):
        stage = frame["stage"]
        if stage == "setup":
            continue
        check(i in data and stage in expected, "missing coverage")
        active = data[i]
        private = set(range(1100, 1100 + int(expected[stage]["n"])))
        other = set(json.loads(expected[stage]["background"]))
        check(not private & other and set(active) == private | other and len(active) == int(frame["worlds"]),
              "wrong save world set")
        denied = {k for k in active if not active[k]}
        check(not denied & private, "target world skipped")
        check(refused is None or refused == denied, "inconsistent background save gate")
        refused = denied
        saved = len(active) - len(denied)
        check(calls.get((i, "saveAllChunks")) == len(active), "missing entry timer")
        for name in ("saveLevel", "worldInfo", "fmlHandler", "saveChunks", "worldSaveEvent", "saveTickets"):
            check(calls.get((i, name)) == saved, "wrong save timer count " + name)
        result.append(dict(window=i, stage=stage, worlds=len(active), target=len(private),
                           targetEvents=sum(active[x] for x in private), backgroundWorlds=len(other),
                           backgroundDeclined=len(denied), totalSaved=saved))
    check(result, "no measured saves")
    return result


def report(folder, label, counter_file, segments, dest):
    stages, windows = analyze(folder, label)
    text = (folder / (label + ".log")).read_text("utf8", errors="replace").split("NutMatrix COMPLETE")[0]
    frames, _, pace = trace(text)
    phases, details = phase_summary(text, windows)
    times = counters(counter_file, windows)
    samples = jfr(segments, windows, pace)
    dest.mkdir(exist_ok=True, parents=True)
    for name, records in [("phases", phases), ("detail", details), ("timers", times), ("jfr", samples)]:
        check(records, "empty " + name)
        write(dest / (name + ".csv"), records)
    counts = counter_file.with_name("matrix-entity.csv")
    if counts.exists():
        write(dest / "entity.csv", entity_cadence(counts, windows, times, pace))
    events = flushes(text.split("NutMatrix ready mode=")[-1], windows)
    if events:
        write(dest / "flushes.csv", events)
    gates = counter_file.with_name("matrix-coverage.csv")
    if gates.exists():
        write(dest / "coverage.csv", save_coverage(gates, stages, windows, times))
    return len(frames), len(times), len(samples)
