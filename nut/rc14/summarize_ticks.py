"""Read a copied Nut numeric ring offline. No console logs, player profiles or world files."""
import argparse
import csv
from datetime import datetime
import io
import json
import math
from pathlib import Path
from statistics import median
import sys


HEADER = ("epochMs,uptimeMs,window,ticks,intervals,spanMs,tps,meanMs,p95Ms,p99Ms,maxMs,"
          "maxGapMs,over50,over100,over1000,saveTicks,saveMeanMs,saveMaxMs,heapUsedBytes,"
          "heapCommittedBytes,heapMaxBytes,gcCount,gcMs,droppedWindows").split(",")
FLOATS = set("spanMs tps meanMs p95Ms p99Ms maxMs maxGapMs saveMeanMs saveMaxMs".split())


def require(condition):
    if not condition:
        raise ValueError("invalid or incomplete numeric ring")


def parse(raw):
    require(len(raw) <= 2 * 1024 * 1024 and raw.endswith(b"\n"))
    reader = csv.reader(io.StringIO(raw.decode("ascii")), strict=True)
    require(next(reader, None) == HEADER)
    rows = []
    for entries in reader:
        require(len(entries) == len(HEADER) and all(0 < len(x) <= 32 for x in entries))
        row = {k: (float(v) if k in FLOATS else int(v)) for k, v in zip(HEADER, entries)}
        require(all(math.isfinite(v) and (v >= 0 or (k in ("gcMs", "gcCount") and v == -1))
                    for k, v in row.items()))
        n, saves = row["ticks"], row["saveTicks"]
        require(100 <= n <= 12000 and 0 <= saves <= n and row["window"] >= 1)
        require(row["intervals"] == n - int(row["window"] == 1))
        require(row["spanMs"] > 0 and abs(row["tps"] - row["intervals"] * 1000 / row["spanMs"]) <= .001)
        require(row["p95Ms"] <= row["p99Ms"] <= row["maxMs"] and row["meanMs"] <= row["maxMs"])
        require(n >= row["over50"] >= row["over100"] >= row["over1000"])
        require(row["saveMeanMs"] <= row["saveMaxMs"] <= row["maxMs"])
        require(saves > 0 or row["saveMaxMs"] == 0)
        require(n * (row["meanMs"] + .00011) >= saves * row["saveMeanMs"])
        require(row["heapUsedBytes"] <= row["heapCommittedBytes"] <= row["heapMaxBytes"])
        rows.append(row)
    return rows


def load(folder):
    folder = Path(folder).absolute()
    require(folder.is_dir() and folder.resolve() == folder)
    rows = []
    for i in range(8):
        p = folder / f"ticks-{i}.csv"
        if not p.exists() and not p.is_symlink():
            continue
        require(p.resolve(strict=True) == p and p.is_file() and p.stat().st_nlink == 1)
        with p.open("rb") as f:
            rows.extend(parse(f.read(2 * 1024 * 1024 + 1)))
    require(rows)
    return rows


def segments(rows):
    """Never combine windows across a restart, a gap or a suspected clock discontinuity."""
    ordered = sorted(rows, key=lambda x: x["epochMs"])
    current = []
    for row in ordered:
        if current:
            prev = current[-1]
            require(prev["epochMs"] != row["epochMs"])
            wall = row["epochMs"] - prev["epochMs"]
            uptime = row["uptimeMs"] - prev["uptimeMs"]
            if (row["window"] != prev["window"] + 1 or uptime <= 0 or row["ticks"] != prev["ticks"]
                    or row["heapMaxBytes"] != prev["heapMaxBytes"] or row["gcCount"] < prev["gcCount"]
                    or row["gcMs"] < prev["gcMs"] or row["droppedWindows"] < prev["droppedWindows"]
                    or abs(wall - row["spanMs"]) > 2000 or abs(wall - uptime) > 2000):
                yield current
                current = []
        current.append(row)
    if current:
        yield current


def summary(rows):
    first, last = rows[0], rows[-1]
    ticks = sum(x["ticks"] for x in rows)
    saves = sum(x["saveTicks"] for x in rows)
    total = sum(x["meanMs"] * x["ticks"] for x in rows)
    saved = sum(x["saveMeanMs"] * x["saveTicks"] for x in rows)

    def delta(key):
        return last[key] - first[key] if len(rows) > 1 and first[key] >= 0 and last[key] >= first[key] else None

    return dict(firstWindow=first["window"], lastWindow=last["window"], windows=len(rows), ticks=ticks,
                tps=1000 * sum(x["intervals"] for x in rows) / sum(x["spanMs"] for x in rows),
                meanMs=total / ticks, ordinaryMs=max(0, total - saved) / (ticks - saves) if ticks > saves else None,
                windowP95MedianMs=median(x["p95Ms"] for x in rows),
                windowP99MedianMs=median(x["p99Ms"] for x in rows),
                worstWindowP99Ms=max(x["p99Ms"] for x in rows),
                maxMs=max(x["maxMs"] for x in rows), gapMs=max(x["maxGapMs"] for x in rows),
                over50=sum(x["over50"] for x in rows), over100=sum(x["over100"] for x in rows),
                over1000=sum(x["over1000"] for x in rows), saveTicks=saves,
                saveMeanMs=saved / saves if saves else None, saveMaxMs=max(x["saveMaxMs"] for x in rows),
                heapSampleMaxMiB=max(x["heapUsedBytes"] for x in rows) / 2**20,
                gcCountDelta=delta("gcCount"), gcMsDelta=delta("gcMs"), droppedTotal=last["droppedWindows"])


def display(rows, stats):
    def show(x):
        return "—" if x is None else f"{x:.3f}"

    start = datetime.fromtimestamp(rows[0]["epochMs"] / 1000)
    last = datetime.fromtimestamp(rows[-1]["epochMs"] / 1000)
    print(f"\n窗口结束时间 {start:%Y-%m-%d %H:%M:%S} 至 {last:%Y-%m-%d %H:%M:%S}（本机时区）")
    print("窗口 {firstWindow}–{lastWindow}，共 {ticks} 刻，TPS {tps:.3f}，含保存 {meanMs:.3f} MSPT，"
          .format(**stats) + "普通刻估算 " + show(stats["ordinaryMs"]) + " ms")
    print("窗口 P95 中位 {windowP95MedianMs:.3f} ms，窗口 P99 中位 {windowP99MedianMs:.3f} ms，"
          "最差窗口 P99 {worstWindowP99Ms:.3f} ms".format(**stats))
    print("最大刻 {maxMs:.3f} ms，最大刻末间隔 {gapMs:.3f} ms，超过 50 / 100 / 1000 ms 共 "
          "{over50} / {over100} / {over1000} 刻".format(**stats))
    print(f"保存 {stats['saveTicks']} 刻，均值 {show(stats['saveMeanMs'])} ms，最大 {stats['saveMaxMs']:.3f} ms")
    print("采样堆峰值 {heapSampleMaxMiB:.1f} MiB，首末窗口 GC 增量 {gcCountDelta} 次 / {gcMsDelta} ms，"
          "进程累计丢窗 {droppedTotal}".format(**stats))


def main():
    ap = argparse.ArgumentParser(description="仅离线读取数值历史副本。不会写入或上传文件。")
    ap.add_argument("copy", type=Path, help="含 ticks-0.csv 等八卷历史的本地副本目录")
    ap.add_argument("--json", action="store_true", help="仅输出各段数字摘要，不含时间和路径")
    args = ap.parse_args()
    try:
        parts = list(segments(load(args.copy)))
        if args.json:
            print(json.dumps([summary(x) for x in parts], indent=2, allow_nan=False))
        else:
            for records in parts:
                display(records, summary(records))
    except (OSError, ValueError, OverflowError, RuntimeError, csv.Error):
        print("未取得完整历史，请核对目录、文件头、记录长度及时间戳，重新复制完整八卷中已生成的文件。", file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
