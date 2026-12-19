"""Compare matched auto-unload probes. Read only completed, isolated labs."""
import argparse
from pathlib import Path
import re


def one(pattern, text):
    match, = re.findall(pattern, text)
    return match


def read(folder):
    if not (folder / ".passed").is_file() or (folder / ".passed").read_bytes() != (folder / ".isolated").read_bytes():
        raise ValueError(f"{folder} is not a completed pack lab")
    text = (folder / "console.txt").read_text("utf8", errors="replace").split("CONSOLE: Forcing save")[0]
    last = list(re.finditer(r"NutProbe round=\d+ events=\d+ unique=\d+", text))[-1]
    text = text[:last.end()]
    start = text.index("NutProbe round=1 ")
    armed = text.index("NutProbe armedEnd ")
    trigger = text.index("NutProbe stallQueuedMs=")
    if not start < armed < trigger < text.index("NutProbe round=2 "):
        raise ValueError(f"{folder} did not trigger immediately after the first save")
    chunks, scenario = one(r"NutProbe armedEnd chunks=(\d+) scenario=(auto|overlap|forge)\b", text)
    delay = one(r"NutProbe stallQueuedMs=(\d+)", text)
    ticks, gap, wall = one(r"NutProbe stallResult ticks=(\d+) maxGapMs=([\d.]+) wallMs=([\d.]+)", text)
    wait = one(r"NutProbe unloadSave=DIM1 waitMs=([\d.]+)", text)
    if int(delay) > 0 and abs(float(one(r"NutProbe stallFinishedMs=([\d.]+)", text)) - int(delay)) > 250:
        raise ValueError(f"{folder} missed the injected duration")
    windows = re.findall(r"\[NutTick\] ticks=(\d+) .*?peakMs=([\d.]+)", text)
    events = re.findall(r"NutProbe round=\d+ events=(\d+)", text)
    # A pending End remains registered, so the intermediate world counts can
    # differ by one. Do not mix this comparison into steady-state MSPT data.
    if len(windows) != len(events) or not events or any(int(e) not in (int(events[0]), int(events[0]) - 1) for e in events):
        raise ValueError("Check saved worlds and tick windows")
    gt = re.findall(r"NutProbe GT machines=(\d+) id=(\d+) inputs=(\d+) running=(\d+) outputs=(\d+) EU=(\d+)", text)
    identity = ((folder / "World/uid.dat").read_bytes(), (folder / ".passed").read_bytes(), events[0],
                [n for n, _ in windows], chunks, scenario, delay, gt)
    queued = re.findall(r"\[NutUnload\] dim=1 action=unload ticks=(\d+) ", text)
    if "dim=1 action=limit" in text or len(queued) > 1:
        raise ValueError(f"{folder} reached a deadline or ran multiple releases")
    deferred = int(queued[0]) if queued else 0
    if scenario == "forge":
        if text.count("NutProbe explicitForgeQueued") != 1 or "dim=1 action=defer" not in text:
            raise ValueError(f"{folder} has no matched duplicate Forge request")
        if queued:
            if "dim=1 action=joinForge ticks=1 " not in text:
                raise ValueError(f"{folder} missed the duplicate at tick 1")
        else:
            # The explicit queue took over after one already-deferred tick.
            if int(ticks) != 1 or "dim=1 action=joinForge " in text:
                raise ValueError(f"{folder} lacks the explicit control")
            deferred = 1
    results = {
        "deferredTicks": deferred,
        "maxHeartbeatGapMs": float(gap), "saveAndFlushMs": float(wait),
        "timeUntilRemovalObservedMs": float(wall), "peakTickAfterFirstSaveMs": max(float(p) for _, p in windows[1:]),
    }
    if int(delay) > 0:
        results["ticksDuringDelay"] = int(ticks)
    return identity, results


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("baseline", type=Path)
    parser.add_argument("candidate", type=Path)
    args = parser.parse_args()
    left, before = read(args.baseline)
    right, after = read(args.candidate)
    if left != right:
        raise ValueError("World identity, workload, trigger, delay, tick windows or recipe outcomes differ")
    print("End after first save, scenario", left[5], "injected delay ms", left[6])
    print(f"{'metric':28} {'baseline':>12} {'candidate':>12}")
    for metric, old in before.items():
        print(f"{metric:28} {old:12.3f} {after[metric]:12.3f}")
