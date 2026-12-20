"""Compare G1 and Parallel on the same core, workload, tick series and JVM installation."""
import argparse
import hashlib
import json
from pathlib import Path
import re
from statistics import median

import report_daily
import report_series
from report_cadence import check


OPTIONS = {"g1": "-XX:+UseG1GC", "parallel": "-XX:+UseParallelGC"}
NAMES = {"g1": "G1", "parallel": "Parallel"}
PROOF = ".collector.json"
SOURCES = ("gc-lab.log", "console.txt", "writer-run.json", "crucible-java9args.txt")


def digest(path):
    check(path.resolve(strict=True) == path.absolute(), "redirected input")
    return hashlib.sha256(path.read_bytes()).hexdigest()


def validate(choice, record, log):
    check(choice in OPTIONS, "unsupported collector")
    flags = record["flags"]
    actual = [f for f in flags if f.startswith("-XX:")]
    check(actual == [OPTIONS[choice]], "missing or conflicting VM flags")
    check(record["priority"] == "BELOW_NORMAL_PRIORITY_CLASS" and
          record["jvm"][:3] == ["-XX:ActiveProcessorCount=4", "-Xms1G", "-Xmx9G"], "resource limits changed")
    check("-Dnut.lab.tickSeries=true" in flags, "missing tick series")
    messages = re.findall(r"(?m)^\[.+?\]\[gc\]\s+Using (\S+)\s*$", log)
    check(messages == [NAMES[choice]], "collector not verified in log")


def seal(folder, java, choice):
    check((folder / ".isolated").is_file() and not (folder / ".passed").exists()
          and folder.name.startswith("nut-pack-"), "only seal a fresh lab")
    record = json.loads((folder / "writer-run.json").read_text("utf8"))
    validate(choice, record, (folder / "gc-lab.log").read_text("utf8"))
    runtime = [java, java.parent.parent / "release"]
    data = {"collector": choice, "jdk": [digest(p) for p in runtime],
            "files": {name: digest(folder / name) for name in SOURCES}}
    with (folder / PROOF).open("x", encoding="utf8") as out:
        json.dump(data, out)
    print("verified isolated collector", choice)


def verify(folder, choice):
    manifest = json.loads((folder / PROOF).read_text("utf8"))
    check(manifest["collector"] == choice and len(manifest["jdk"]) == 2 and
          all(re.fullmatch(r"[a-f0-9]{64}", s) for s in manifest["jdk"]), "wrong collector or runtime")
    check(manifest["files"] == {name: digest(folder / name) for name in SOURCES}, "lab inputs changed")
    record = json.loads((folder / "writer-run.json").read_text("utf8"))
    validate(choice, record, (folder / "gc-lab.log").read_text("utf8"))
    return manifest["jdk"], manifest["files"]["crucible-java9args.txt"]


def measure(folder, choice, skip, until):
    runtime = verify(folder, choice)
    (key, shape, spans, probe), build, data = report_daily.collect(folder, skip, until)
    identity, metadata, flags = key
    flags.remove(OPTIONS[choice])
    groups = report_series.partition(report_series.read(folder), skip, until)
    count, mean, p50, p95, p99, tail, peak, over = report_series.summary(groups["ordinary"])
    check(count == spans[1] and abs(mean - data["ordinaryMs"]) < .000051
          and abs(peak - data["worstNormalMs"]) < .000051 and over == data["over50"], "mismatched raw series")
    samples = dict(ordinaryMs=mean, withSavesMs=data["inclSavesMs"], p50=p50, p95=p95, p99=p99, p99_9=tail,
                   worstNormalMs=peak, over50=over, worstSaveMs=data["worstSaveMs"],
                   mainMiB=data["mainMiB"], gcCount=data["gcCount"], gcMs=data["gcMs"])
    return (runtime, build, identity, metadata, flags, shape, spans, probe), samples


def compare(g1, parallel, skip=2, until=None):
    check(len(g1) == len(parallel) > 0 and len({p.resolve() for p in g1 + parallel}) == len(g1 + parallel),
          "need distinct matched processes")
    groups = [[measure(path, choice, skip, until) for path in paths]
              for choice, paths in (("g1", g1), ("parallel", parallel))]
    key = groups[0][0][0]
    check(all(info == key for group in groups for info, _ in group), "runtime, build, probe or workload mismatch")
    print("Ordinary ticks per process", key[-2][1], "All allocation and GC counts include warmup and drain.")
    print("Per-process percentiles, medians across runs except worst times. Delta is Parallel vs G1.")
    for name in groups[0][0][1]:
        fn = max if name.startswith("worst") else median
        raw = [[row[name] for _, row in group] for group in groups]
        old, new = map(fn, raw)
        pct = f"{(new / old - 1) * 100:+.2f}%" if old else "n/a"
        data = " / ".join(",".join(f"{n:.4f}" for n in values) for values in raw)
        print(f"{name:16} {old:10.4f} {new:10.4f} {pct:>10}   {data}")


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--g1", type=Path, nargs="+", required=True)
    cli.add_argument("--parallel", type=Path, nargs="+", required=True)
    cli.add_argument("--skip", default=2, type=int)
    cli.add_argument("--until", type=int)
    args = cli.parse_args()
    compare(args.g1, args.parallel, args.skip, args.until)
