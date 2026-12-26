"""Offline checks for the joint 1.4 CompatibilityProbe and ticketed industry lab.
Does not launch a server, read player data or mark a run as accepted.
"""
import argparse
from pathlib import Path
import re
from statistics import median

from report_cadence import check
from report_series import check_trial, quantile, verify as series
from report_pacing import verify as pacing
from report_trial import arm, verify as trial


def verify_compat(text):
    check(text.count("Done (") == 1 and text.count("Stopping server") == 1, "expected one complete startup")
    before, run = text.split("Done (")
    check("Forge Mod Loader has successfully loaded" in before and "Save complete." in run
          and "Unloading dimension" in run.split("Stopping server")[1], "incomplete save or stop")
    for marker in ("NutCompat FAILED", "NutProbe FAILED", "Encountered an unexpected exception",
                   "Error occurred while enabling", "Critical injection failure", "Exception in thread"):
        check(marker not in text, marker)
    check(not re.search(r"/(?:ERROR|FATAL)\]", run), "unexpected error after startup")
    run = run.split("Stopping server")[0]
    expected = ["NutCompat PASS inventory",
                "[NutWatcher] encode failed entity=crazypants.enderzoo.charge.EntityPrimedCharge field=2 type=2",
                "[NutCharge] Restored registered EnderZoo charge metadata on read",
                "NutCompat detached=3 originalNulls=3 identical=3",
                "[NutCharge] Unverified charge registration, using original input",
                "NutCompat PASS charge", "NutCompat PASS worldEdit", "NutCompat checks finished"]
    for marker in expected:
        check(text.count(marker) == 1 and marker in run, "missing, out of order or duplicate " + marker)
        run = run.split(marker)[1]
    check(text.count("[NutWatcher] encode failed") == 1, "unexpected extra metadata failure")


def fields(text, keyword):
    return [dict(re.findall(r"(\w+)=([^\s]+)", line))
            for line in text.splitlines() if keyword in line]


def verify_saves(text, rounds):
    check(rounds > 0, "missing autosave windows")
    check(text.count("CONSOLE: Forcing save") == text.count("Stopping server") == 1, "unexpected stop sequence")
    sampled, after = text.split("CONSOLE: Forcing save")
    flush, stop = after.split("Stopping server")
    check("Save complete." in flush and "[NutSave] merged=" not in flush, "unscoped save")
    saves = fields(sampled, "[NutSave] merged=")
    events = fields(sampled, "NutProbe round=")
    final = fields(stop, "[NutSave] merged=")
    check(len(events) == len(saves) == rounds and len(final) == 1, "missing or extra save")
    for row in saves + final:
        worlds = int(row["worlds"])
        check(worlds >= 33 and row["complete"] == row["merged"] == "true"
              and int(row["requests"]) == worlds * 3 and int(row["attempts"]) == 3, "missing or incomplete merge")
        check(row["gzipWorkers"] == "2" and all(row[k] == "0" for k in
              ("zlibRetriesTotal", "zlibFallbacksTotal", "gzipFallbacksTotal")), "compression fallback")
    for i, (row, event) in enumerate(zip(saves, events), 1):
        check(int(event["round"]) == i and row["worlds"] == event["events"] == event["unique"], "event mismatch")
        check(row["itemDataInvalidations"] == "0" and int(row["itemDataHits"]) > 0, "invalid registry cache")
    last = final[0]
    check(int(last["gzipBlocksTotal"]) > 0 and int(last["zlibChunksTotal"]) > 0
          and "itemDataHits" not in last, "shutdown scope or compression coverage")
    tickets = re.findall(r"NutProbe ticketIndustry round=(\d+) chunks=(\d+) policyClasses=(\d+)", text)
    check(tickets == [(str(i), "96", "0" if i == 0 else "3") for i in range(rounds + 1)], "ticket check")
    writers = fields(sampled, "NutProbe writer round=")
    check([(int(row["round"]), row["status"]) for row in writers] ==
          [(i, "idle") for i in range(1, rounds)], "unfinished writer")
    return {"rounds": rounds, "hits": sum(int(s["itemDataHits"]) for s in saves),
            "shutdownRequests": int(last["requests"]), "shutdownAttempts": int(last["attempts"])}


def sparse_observation(text, period, rounds, seed, skip=2):
    """Diagnostic only. Both arms maintain touched slots. Do not combine different workloads."""
    check(0 <= skip < rounds and seed != 0, "invalid warmup or seed")
    sample = text.split("CONSOLE: Forcing save")[0]
    ticks = series(sample, period, rounds)
    pacing(sample, ticks)
    windows = trial(sample, "sparseChunks", seed, period, rounds, True)
    check_trial(ticks, windows, seed)
    groups = [[], []]
    diffs = []
    for index in range(skip, rounds):
        row = windows[index]
        for offset, duration in enumerate(ticks[index][:-1]):
            groups[int(arm(index * period + offset, seed))].append(duration)
        diffs.append((int(row["bNs"]) / int(row["bCount"]) - int(row["aNs"]) / int(row["aCount"])) / 1e6)
    output = {}
    for key, values in zip("ab", groups):
        values.sort()
        allocated = sum(int(row[key + "Bytes"]) for row in windows[skip:])
        output[key] = dict(n=len(values), ms=round(sum(values) / len(values) / 1e6, 5),
                           p95=round(quantile(values, 950) / 1e6, 5), p99=round(quantile(values, 990) / 1e6, 5),
                           over50=sum(t > 50000000 for t in values), bytesPerTick=round(allocated / len(values), 2))
    output.update(wins=sum(delta < 0 for delta in diffs), windows=len(diffs), pairedMs=round(median(diffs), 6))
    return output


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("console", type=Path, help="console capture of a synthetic 32-dimension compatibility lab")
    parser.add_argument("--seed", type=int, required=True)
    parser.add_argument("--rounds", type=int, required=True)
    parser.add_argument("--period", type=int, default=400)
    args = parser.parse_args()
    text = args.console.read_text("utf8", errors="replace")
    verify_compat(text)
    print("PASS inventory, detached charges, WorldEdit")
    print("save counters", verify_saves(text, args.rounds))
    print("ordinary ticks only", sparse_observation(text, args.period, args.rounds, args.seed))
