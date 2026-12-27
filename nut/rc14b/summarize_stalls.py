"""Read a local copy of a Nut RC.2 stall ring. Never open live game data or issue commands."""
import argparse
from collections import Counter, defaultdict
from datetime import datetime
import json
import os
from pathlib import Path
import re
import stat
import sys

NET = "entry lock select channel disconnect outbound transition queue packet report handler flush failure join exit".split()
PHASES = NET + "start scheduler worlds unload players save tally serverEnd tail".split()
BASE = ("epochMs runMs id tick kind elapsedNs phase phaseNs networkPhase networkNs handler packet "
        "managers packets errors state lock dropped writeFailures sampleFailures").split()
COUNTS = ("managers", "packets", "errors")
ISSUES = ("dropped", "writeFailures", "sampleFailures")
COSTS = [name + "Ns" for name in PHASES]
COLUMNS = [*BASE, *COSTS, "frames"]
TEXT = {"kind", "phase", "networkPhase", "handler", "packet", "state", "lock", "frames"}
HEADER = ",".join(COLUMNS)
STATES = {"NEW", "RUNNABLE", "BLOCKED", "WAITING", "TIMED_WAITING", "TERMINATED"}
SYMBOL = r"[A-Za-z0-9_.$]{1,160}"
FRAME = re.compile(SYMBOL + "#" + SYMBOL + r":-?[0-9]{1,10}")
LIMIT = 1024 * 1024
SAMPLES = "epochMs runMs id tick phase elapsedNs state lock captureNs chances other moving failures frames".split()


def need(condition, reason):
    if not condition:
        raise ValueError(reason)


def parse(line):
    parts = line.split(",")
    need(len(parts) == len(COLUMNS), "wrong width")
    row = dict(zip(COLUMNS, parts))
    for key in COLUMNS:
        if key in TEXT:
            continue
        need(re.fullmatch(r"-?[0-9]{1,19}", row[key]), "invalid number")
        row[key] = int(row[key])
        lo = -(2 ** 31) if key == "tick" else (-1 if key in (*COSTS, *COUNTS, "networkNs", "phaseNs") else 0)
        hi = 2 ** 31 if key == "tick" else 2 ** 63
        need(lo <= row[key] < hi, "out of range")
    for k in ("epochMs", "runMs"):
        need(946684800000 <= row[k] < 4102444800000, "unexpected clock")
    kind, phase, net = row["kind"], row["phase"], row["networkPhase"]
    need(kind in ("ready", "end", "stack") and (kind == "ready") == (row["id"] == 0), "invalid kind or id")
    need(phase in PHASES + ["-"] and net in NET + ["-"], "unregistered phase")
    for name in ("handler", "packet", "lock"):
        need(row[name] == "-" or re.fullmatch(SYMBOL, row[name]), "invalid symbol")
    if kind == "end":
        need(row["elapsedNs"] >= 250_000_000, "end below threshold")
        need(min(row[k] for k in (*COSTS, *COUNTS)) >= 0, "negative total")
        need(sum(row[k] for k in COSTS) == row["elapsedNs"], "stage totals do not add up")
        need(phase != "-" and 0 < row["phaseNs"] <= row[phase + "Ns"], "bad peak")
        need(0 <= row["networkNs"] <= row["phaseNs"], "bad connection cost")
        need((net == "-" and row["networkNs"] == sum(row[p + "Ns"] for p in NET) == 0)
             or (net != "-" and 0 < row["networkNs"] <= row[net + "Ns"]), "bad network peak")
        if phase in NET:
            need(phase == net and row["phaseNs"] == row["networkNs"], "disagreeing maxima")
    else:
        need(net == "-" and all(row[k] == -1 for k in (*COSTS, *COUNTS, "networkNs")), "premature totals")
        need((phase == "-" and row["phaseNs"] == -1) or (phase != "-" and
             0 <= row["phaseNs"] <= row["elapsedNs"]), "bad current interval")
        if kind == "ready":
            need(phase == "-" and row["tick"] == row["elapsedNs"] == 0, "bad startup")
    if kind == "stack":
        need(row["state"] in STATES, "unknown thread state")
        if row["frames"] != "-":
            trace = row["frames"].split("|")
            need(len(trace) <= 24 and all(FRAME.fullmatch(f) for f in trace), "bad frames")
    else:
        need(row["state"] == row["frames"] == row["lock"] == "-", "unexpected trace")
    source = net if kind == "end" else phase
    if source not in ("packet", "report"):
        need(row["packet"] == "-", "unrelated packet")
    if source not in ("outbound", "transition", "packet", "report", "handler"):
        need(row["handler"] == "-", "unrelated handler")
    return row


def safe(path):
    st = path.lstat()
    need(not stat.S_ISLNK(st.st_mode) and not getattr(st, "st_file_attributes", 0) & 0x400, "redirected path")
    return st


def parse_sample(line):
    parts = line.split(",")
    need(len(parts) == len(SAMPLES), "wrong sample width")
    row = dict(zip(SAMPLES, parts))
    for k in SAMPLES:
        if k in TEXT:
            continue
        need(re.fullmatch(r"-?[0-9]{1,19}", row[k]), "invalid sample number")
        row[k] = int(row[k])
        need((-2**31 <= row[k] < 2**31) if k == "tick" else (0 <= row[k] < 2**63), "sample out of range")
    for k in ("epochMs", "runMs"):
        need(946684800000 <= row[k] < 4102444800000, "unexpected sample clock")
    need(row["phase"] in ("worlds", "serverEnd") and row["state"] in STATES and row["id"] > 0,
         "invalid sample context")
    need(row["elapsedNs"] < 250000000, "sample already slow")
    need(row["other"] + row["moving"] + row["failures"] < row["chances"], "sample counters")
    need(row["lock"] == "-" or re.fullmatch(SYMBOL, row["lock"]), "bad lock class")
    trace = [] if row["frames"] == "-" else row["frames"].split("|")
    need(len(trace) <= 24 and all(FRAME.fullmatch(f) for f in trace), "bad sample stack")
    row["frames"] = [frame.partition(":")[0] for frame in trace]
    return row


def sample_report(rows, torn=0, top=12):
    by_phase = defaultdict(list)
    runs = defaultdict(list)
    for item in rows:
        by_phase[item["phase"]].append(item)
        runs[item["runMs"]].append(item)
    totals = Counter()
    for group in runs.values():
        ordered = sorted(group, key=lambda q: q["chances"])
        for a, b in zip(ordered, ordered[1:]):
            missed = 0
            for key in ("other", "moving", "failures"):
                need(a[key] <= b[key], "decreasing counters")
                missed += b[key] - a[key]
            need(a["chances"] + missed < b["chances"] and a["id"] < b["id"], "repeated or misordered sample")
        for key in ("chances", "other", "moving", "failures"):
            totals[key] += ordered[-1][key]
    result = {"retained": len(rows), "runs": len(runs), "tornTail": torn, **totals}
    costly = Counter(r["runMs"] for r in rows if r["captureNs"] >= 20000000)
    result["costlyRetained"] = sum(costly.values())
    # The engine stops sampling after three expensive captures in one process.
    # A rejected capture can count there without producing a row here.
    result["runsWithThreeCostly"] = sum(count >= 3 for count in costly.values())
    result["phases"] = {}
    for phase, items in by_phase.items():
        heads, inclusive, states = Counter(), Counter(), Counter()
        for item in items:
            frames = item["frames"]
            states[item["state"]] += 1
            if frames:
                heads[frames[0]] += 1
                inclusive.update(dict.fromkeys(frames, 1))
        cost = sorted(r["captureNs"] for r in items)
        result["phases"][phase] = dict(retained=len(items), states=dict(states), head=dict(heads.most_common(top)),
                                      inclusive=dict(inclusive.most_common(top)),
                                      captureP95Us=cost[(95 * len(cost) - 1) // 100] / 1000,
                                      captureMaxUs=cost[-1] / 1000)
    return result


def print_samples(value):
    print("Wall-clock samples. Counts are not CPU time or call totals. Inclusive methods overlap.")
    print(" ".join(f"{k}={n}" for k, n in value.items() if isinstance(n, int)))
    for phase, data in value["phases"].items():
        print(phase, data["retained"], "states", data["states"], "observer p95 us", data["captureP95Us"])
        for kind in ("head", "inclusive"):
            for name, count in data[kind].items():
                print(f"  {kind} {count:6} {name}")


def read(folder, *, samples=False):
    root = Path(os.path.abspath(folder))
    need(root.resolve(strict=True) == root and stat.S_ISDIR(safe(root).st_mode), "expected a local directory")
    data, torn, used = [], 0, 0
    stem, slots, size, header, decode = (("samples", 8, 2 * LIMIT, ",".join(SAMPLES), parse_sample) if samples
                                          else ("stalls", 4, LIMIT, HEADER, parse))
    for i in range(slots):
        path = root / (f"{stem}-{i}.csv")
        try:
            entry = safe(path)
        except FileNotFoundError:
            continue
        need(stat.S_ISREG(entry.st_mode) and entry.st_nlink == 1 and entry.st_size <= size, "unsafe file or size")
        with path.open("rb") as f:
            raw = f.read(size + 1)
        need(len(raw) == entry.st_size, "file changed")
        head, *lines, tail = raw.split(b"\n") if b"\n" in raw else [b"", b""]
        need(head == header.encode("ascii"), "wrong header")
        torn += bool(tail)
        used += 1
        for n, line in enumerate(lines, 2):
            try:
                need(0 < len(line) <= 12288 and line.isascii(), "invalid line")
                data.append(decode(line.decode("ascii")))
            except ValueError as exc:
                raise ValueError(f"slot {i}, row {n}: {exc}") from None
    need(used and data, "no complete records")
    return data, torn


def report(rows, torn=0, top=12, *, network=False):
    groups, counters, ready = defaultdict(list), {}, set()
    for row in rows:
        run = row["runMs"]
        values = counters.setdefault(run, Counter())
        for k in ISSUES:
            values[k] = max(values[k], row[k])
        if row["kind"] == "ready":
            need(run not in ready, "duplicate startup")
            ready.add(run)
        else:
            groups[run, row["id"]].append(row)
    totals, steps = Counter(), Counter()
    ends = net_slow = net_seconds = pending = sampled = 0
    issues = {k: sum(c[k] for c in counters.values()) for k in ISSUES}
    cases = []
    for (run, ident), items in groups.items():
        need(len({r["tick"] for r in items}) == 1, "tick mismatch")
        final = [r for r in items if r["kind"] == "end"]
        samples = sorted((r for r in items if r["kind"] == "stack"), key=lambda x: x["elapsedNs"])
        need(len(final) <= 1 and len(samples) <= 6, "duplicate end or too many samples")
        need(len({r["elapsedNs"] for r in samples}) == len(samples), "duplicate sample")
        last = final[0] if final else samples[-1]
        if final:
            need(not samples or samples[-1]["elapsedNs"] <= last["elapsedNs"], "sample past completion")
            ends += 1
            total = sum(last[p + "Ns"] for p in NET)
            net_slow += total >= 250_000_000
            net_seconds += total >= 1_000_000_000
            if total >= 250_000_000:
                steps[last["networkPhase"]] += 1
            totals.update({p: last[p + "Ns"] for p in PHASES})
        else:
            total = None  # A missing end is neither a completed tick nor proof of a crash.
            pending += 1
        sampled += len(samples)
        cases.append(dict(runMs=run, id=ident, tick=last["tick"], epochMs=last["epochMs"],
                          completed=bool(final), elapsedMs=last["elapsedNs"] / 1e6, phase=last["phase"],
                          phasesMs={p: last[p + "Ns"] / 1e6 for p in PHASES if last[p + "Ns"] > 0} if final else {},
                          phaseMs=None if last["phaseNs"] < 0 else last["phaseNs"] / 1e6,
                          networkMs=None if total is None else total / 1e6,
                          networkPhase=last["networkPhase"], networkPeakMs=last["networkNs"] / 1e6 if final else None,
                          packet=last["packet"], handler=last["handler"], packets=last["packets"],
                          managers=last["managers"], errors=last["errors"],
                          stacks=[dict(ms=r["elapsedNs"] / 1e6, state=r["state"], phase=r["phase"],
                                       lock=r["lock"], packet=r["packet"], handler=r["handler"],
                                       frames=[] if r["frames"] == "-" else r["frames"].split("|")) for r in samples]))
    if network:
        # The normal top-N by entire tick is often full of saves. Keep all
        # global counters, but rank these cases by connection time alone.
        cases = [c for c in cases if c["completed"] and c["networkMs"] >= 250]
    key = "networkMs" if network else "elapsedMs"
    cases.sort(key=lambda v: (-v[key], v["runMs"], v["id"]))
    return dict(runs=len(counters), ready=len(ready), completed=ends, samples=sampled, missingEnd=pending,
                tornTail=torn, network250=net_slow, network1000=net_seconds, **issues,
                observedMs={k: x / 1e6 for k, x in totals.most_common() if x},
                networkPeakCount=dict(steps.most_common()), rankedBy=key, slowest=cases[:top])


def print_report(value):
    print("Retained slow ticks only. Network peak = one step. Network total = all connection steps.")
    print(" ".join(f"{k}={n}" for k, n in value.items() if isinstance(n, int)))
    print("Completed ms:", " ".join(f"{k}={n:.2f}" for k, n in value["observedMs"].items()))
    if value["rankedBy"] == "networkMs":
        print("Cases ranked by connection time >= 250 ms. Summary counters include the entire ring.")
    for case in value["slowest"]:
        time = datetime.fromtimestamp(case["epochMs"] / 1000).astimezone().isoformat(timespec="milliseconds")
        label = "end" if case["completed"] else "last sample, end missing"
        spent = case["phaseMs"]
        phase_time = "unknown" if spent is None else f"{spent:.2f}ms"
        print(f'{time} run={case["runMs"]} tick={case["tick"]} {label} {case["elapsedMs"]:.2f}ms'
              f' phase={case["phase"]} step={phase_time}')
        if case["phase"] == "players":
            print("  This interval also includes later tasks and dedicated console commands. Check their frames.")
        if case["completed"]:
            print(f'  network={case["networkMs"]:.2f}ms peak={case["networkPhase"]} {case["networkPeakMs"]:.2f}ms'
                  f' managers={case["managers"]} packets={case["packets"]} errors={case["errors"]}'
                  f' packet={case["packet"]} handler={case["handler"]}')
        for s in case["stacks"]:
            print(f'  +{s["ms"]:.1f}ms {s["state"]} phase={s["phase"]} lock={s["lock"]}'
                  f' packet={s["packet"]} handler={s["handler"]}')
            # The operation that led to a registry write or a dispatch may be
            # much deeper than the first few IO or collection frames.
            print("    " + " > ".join(s["frames"]))


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    parser.add_argument("--top", type=int, default=12)
    parser.add_argument("--json", action="store_true")
    view = parser.add_mutually_exclusive_group()
    view.add_argument("--samples", action="store_true", help="read periodic wall-time samples only")
    view.add_argument("--network", action="store_true", help="rank completed ticks with >= 250 ms of connection work")
    args = parser.parse_args(argv)
    try:
        need(1 <= args.top <= 100, "top must be between 1 and 100")
        if args.samples:
            result = sample_report(*read(args.folder, samples=True), top=args.top)
        else:
            result = report(*read(args.folder), top=args.top, network=args.network)
    except OSError:
        print("Unable to open local copy.", file=sys.stderr)
        return 2
    except (ValueError, RuntimeError) as exc:
        print("Invalid ring:", exc, file=sys.stderr)
        return 2
    if args.json:
        print(json.dumps(result, indent=2))
    elif args.samples:
        print_samples(result)
    else:
        print_report(result)
    if args.samples:
        return int(bool(result["failures"] or result["tornTail"] or result["runsWithThreeCostly"]))
    return int(any(result[k] for k in (*ISSUES, "tornTail", "missingEnd")))


if __name__ == "__main__":
    sys.exit(main())
