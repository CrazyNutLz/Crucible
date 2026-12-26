"""Build the offline comparison page from anonymous metrics of a completed pack test."""
import argparse
import base64
import csv
import hashlib
import io
import json
import math
from pathlib import Path
from zipfile import ZipFile

import matrix_compare as mc
import matrix_ticks as mt
from report_cadence import check
from report_matrix import stages

SUMMARY = ("meanMs ordinaryMeanMs p95Ms p99Ms maxMs over50 saveMeanMs normalKiB mainCpuMs "
           "processCpuMs heapPeakMiB rssPeakMiB gcCount gcMs tps").split()
DETAIL = SUMMARY + ("ordinaryP95Ms ordinaryP99Ms ordinaryMaxMs ordinaryOver50 saveMaxMs saveMiB "
                    "privateWorldMs gapP50Ms n loaded loadedEnd active tickets lines").split()
BARRIER = "previousTick releases previousSaveMs firstReleaseTickMs firstFlushMs flushTotalMs".split()
RELEASES = ["empty.128", "empty.64", "empty.32", "empty.0", "fixedIdle.32", "scaledIdle.64"]


def numbers(row, fields):
    result = {k: float(row[k]) for k in fields}
    check(all(math.isfinite(x) and 0 <= x < 2**53 for x in result.values()), "invalid metric")
    return result


def extract(archive):
    mt.verify(archive)
    cohort, detail, bands = mc.load(archive)
    data = {}
    for k, lab in mc.ARMS.items():
        entry = {"overall": numbers(cohort[lab, "common25"], SUMMARY)}
        for s in stages():
            if k == "A′" and s == "early.256":
                continue
            values = numbers(detail[lab, s], DETAIL)
            counts = [int(bands.get((lab, s, g), {}).get("count", 0)) for g in mc.BANDS]
            check(0 <= sum(counts) <= 796 and min(counts) >= 0, "invalid pacing counts")
            values["pace"] = counts
            entry[s] = values
        path = f"report/tail/{lab}-barriers.csv"
        check(archive.namelist().count(path) == 1 and archive.getinfo(path).file_size <= 32768,
              "missing or oversized barrier evidence")
        rows = list(csv.DictReader(io.StringIO(archive.read(path).decode("utf8"))))
        check([r["stage"] for r in rows] == RELEASES and all(r["label"] == lab for r in rows),
              "invalid release order")
        entry["barriers"] = [numbers(r, BARRIER) for r in rows]
        data[k] = entry
    return data


def html(data):
    template = Path(__file__).with_suffix(".html").read_text("utf8")
    check(template.count("<script>") == template.count("</script>") == template.count("@@DATA@@")
          == template.count("@@HASH@@") == 1, "incorrect comparison template")
    payload = json.dumps(data, ensure_ascii=False, allow_nan=False, separators=(",", ":"))
    page = template.replace("@@DATA@@", payload.replace("<", r"\u003c"))
    script = page.split("<script>")[1].split("</script>")[0]
    sha = base64.b64encode(hashlib.sha256(script.encode("utf8")).digest()).decode()
    return page.replace("@@HASH@@", sha, 1)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("metrics", type=Path)
    p.add_argument("output", type=Path, help="new HTML file")
    args = p.parse_args()
    check(args.output.suffix.lower() == ".html", "expected an HTML output")
    with ZipFile(args.metrics) as z:
        result = html(extract(z))
    with args.output.open("x", encoding="utf8", newline="\n") as out:
        out.write(result)
