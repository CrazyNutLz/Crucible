"""Make a self-contained, local profile explorer for completed GTNH pack tests."""
import argparse
import base64
import hashlib
import json
from pathlib import Path
import re

from archive_lab import BUILD
from report_cadence import windows
from report_parallel import analyze
from report_profile import (CHECKS, PHASES, QUERIES, SERVER, listeners, need, parse, server_rows, verify,
                            verify_listeners, verify_server)

CORE = re.compile(r"Crucible-1\.7\.10-nut-1\.[23]\.0-dev-([0-9a-f]{7,12})-server\.jar")
HEADER = ("ticks", "updates", "samples", "sampledNs", "worldNs", "tileNs", "worlds", *PHASES)
CALLS = ("listenerStride", "listenerCalls", "listenerSamples", "listenerNs")
MAX_INTEGER = 2 ** 53 - 1


def number(value, signed=False):
    n = int(value)
    need((-MAX_INTEGER if signed else 0) <= n <= MAX_INTEGER, "invalid profile number")
    return n


def symbol(value):
    need(re.fullmatch(r"[A-Za-z0-9_.$<>-]{1,256}", value), "unexpected class or method name")
    return value


def lookups(row, sampled=False):
    fields = (*QUERIES, *(("qLocal",) if "qLocal" in row else ()), *(("qCross",) if sampled else ()))
    need(all(k in row for k in fields), "missing query counter")
    return {k: number(row[k]) for k in fields}


def ranked(row, kind):
    timing = {"dim": "worldNs", "server": "totalNs"}.get(kind, "sampledNs")
    total = number(row[timing])
    n = number(row["calls" if kind in ("dim", "server") else "samples"])
    peak = number(row["peakNs"])
    need(n and peak <= total <= peak * n, "invalid ranked total")
    result = dict(total=total, peak=peak, count=n)
    if kind == "dim":
        result.update(dim=number(row["dim"], True), updates=number(row["updates"]), tile=number(row["tileNs"]))
    elif kind in ("event", "server"):
        need(row["phase"] in ("START", "END"), "unknown event phase")
        result.update(type=symbol(row["method"]), phase=row["phase"])
    else:
        result.update(type=symbol(row["type"]), meta=number(row["meta"], True))
        if kind == "machine" and "qFirst" in row:
            result["queries"] = lookups(row, True)
        if kind == "pos":
            pos = [number(item, True) for item in row["at"].split(",")]
            need(len(pos) == 4, "incomplete location")
            result["at"] = pos
    return result


def read(folder, positions=False):
    root = folder.resolve(strict=True)
    need(root.parent == BUILD and root.name.startswith("nut-pack-"), "isolated pack lab required")

    def get(name, default=None):
        path = root / name
        need(path.resolve() == path, "linked lab file")
        if default is not None and not path.exists():
            return default
        return path.read_text("utf8", errors="replace")

    dims = number(get(".isolated"))
    need(get(".passed") == str(dims), "only use successful runs")
    jar, = root.glob("Crucible-*-server.jar")
    matched = CORE.fullmatch(jar.name)
    run = json.loads(get("writer-run.json"))
    need(matched and jar.resolve() == jar and hashlib.sha256(jar.read_bytes()).hexdigest() == run["jar"],
         "the tested 1.2 or 1.3 JAR or its metadata changed")
    machines = number(get(".machines"))
    lines = number(get(".industrial", "0"))
    batch = number(get(".industrial-batch", "4"))
    text = get("console.txt").split("CONSOLE: Forcing save")[0]
    timings, _ = windows(text)
    frames = parse(text)
    need(len(frames) == len(timings) > 0, "missing sampling windows")
    head = frames[0][0]
    stride = number(head["stride"])
    period = number(head["ticks"])
    checks = "teVisited" in head
    events = "listenerCalls" in head
    parallel = "tileReplay4Ns" in head
    need(stride > 0 and period > 0 and "forgeNs" in head, "enable --profile-phases with --profile-stride")
    server = "serverHandlers" in head
    queries = "qFirst" in head
    flags = run["flags"]
    span = "-Dnut.lab.spanIndustry=true" in flags
    networks = number(get(".ae-lines", "0"))
    need(queries == ("-Dnut.profileQueries=true" in flags), "missing or unexpected lookup profile")
    need(span == (root / ".span-industry").is_file() and (not span or lines >= 3), "changed line placement")
    need((["-Dnut.lab.aeLines=" + str(networks)] if networks else [])
         == [f for f in flags if f.startswith("-Dnut.lab.aeLines=")], "changed ME grid count")
    verify(text, period, stride, dims, machines, len(frames), True, checks, queries)
    methods = listeners(text)
    need(server == ("-Dnut.profileServerEvents=true" in flags), "missing or unexpected server event profile")
    if server:
        verify_server(text, len(frames))
        handlers = server_rows(text)
    if events:
        verify_listeners(text, int(head["listenerStride"]), len(frames))
    if parallel:
        analyze(text, expected=len(frames))
    rows = []
    for (numbered, tick, save), (h, by_dim, by_type, by_coord) in zip(timings, frames):
        need(numbered == int(h["window"]) and int(h["lastTick"]) == numbered * period
             and int(tick["ticks"]) == period, "profile and tick intervals differ")
        item = {key: number(h[key]) for key in (*HEADER, *(CHECKS if checks else ()), *(CALLS if events else ()))}
        item.update(mean=float(tick["meanMs"]), normal=float(tick["ordinaryMs"]),
                    save=float(tick["saveTickMs"]), worldsSaved=number(save["worlds"]))
        if server:
            item.update({k: number(h[k]) for k in SERVER})
        if queries:
            item["queries"] = lookups(h)
        if parallel:
            item.update(floor=number(h["tileFloor4Ns"]), replay=number(h["tileReplay4Ns"]))
        groups = {"dim": by_dim, "machine": by_type}
        if positions:
            groups["pos"] = by_coord
        if events:
            groups["event"] = methods[numbered]
        if server:
            groups["server"] = handlers[numbered]
        item["groups"] = {key: [ranked(r, key) for r in group] for key, group in groups.items()}
        rows.append(item)
    return dict(revision=matched[1], dims=dims, stride=stride, machines=machines, lines=lines,
                span=span, networks=networks, batch=batch, windows=rows)


def render(values):
    template = Path(__file__).with_suffix(".html").read_text("utf8")
    need(template.count("@@DATA@@") == template.count("@@HASH@@") == 1, "bad template")
    # Only the fixed local script may execute. JSON never becomes markup.
    code, = re.findall(r"<script>(.*?)</script>", template, re.S)
    token = base64.b64encode(hashlib.sha256(code.encode("utf8")).digest()).decode("ascii")
    data = json.dumps(values, ensure_ascii=True, separators=(",", ":"), allow_nan=False)
    escaped = data.replace("<", r"\u003c").replace(">", r"\u003e").replace("&", r"\u0026")
    return template.replace("@@HASH@@", token).replace("@@DATA@@", escaped)


def build(labs, name, positions=False):
    need(re.fullmatch(r"[a-z0-9][a-z0-9-]{0,47}", name), "use a short lowercase report name")
    need(len(set(p.resolve() for p in labs)) == len(labs) and labs, "use distinct labs")
    output = BUILD / "nut-artifacts" / ("profile-" + name + ".html")
    need(output.resolve() == output and not output.exists(), "preserve existing results and use a local path")
    data = render([read(folder, positions) for folder in labs])
    output.parent.mkdir(exist_ok=True, parents=True)
    with output.open("x", encoding="utf8", newline="\n") as dest:
        dest.write(data)
    print("Local diagnostic only" + (", includes positions" if positions else ""), output)


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("labs", nargs="+", type=Path)
    cli.add_argument("--name", default="local")
    cli.add_argument("--include-coordinates", action="store_true", help="include ranked synthetic lab coordinates")
    args = cli.parse_args()
    build(args.labs, args.name, args.include_coordinates)
