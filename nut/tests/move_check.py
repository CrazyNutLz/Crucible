"""Verify a read-only Bukkit observer on the two chest-facing hopper paths."""
import re


def verify(text, lines, batch, rounds, enabled):
    rows = [dict(re.findall(r"(\w+)=(\S+)", line)) for line in text.splitlines() if "NutProbe moves round=" in line]
    if [int(r["round"]) for r in rows] != list(range(rounds + 1)):
        raise ValueError("Missing or repeated move reports")
    previous = (0, 0, 0)
    count = lines * batch
    for i, row in enumerate(rows):
        if row.get("invalid") != "0" or row.get("firstError") != "none":
            raise ValueError(("Bukkit move observer failed", row))
        read, written, done, owners = [int(row[k]) for k in ("read", "written", "complete", "chestOwners")]
        if not (0 <= written <= read <= count and 0 <= done <= lines and done * batch <= written
                and owners == (read + written if enabled else 0)
                and all(a <= b for a, b in zip(previous, (read, written, done)))
                and (i != 0 or read == 0)):
            raise ValueError(("Inconsistent move totals", row))
        previous = read, written, done
    if previous != (count, count, lines):
        raise ValueError(("Missing individual transfers", previous))
    return rows[-1]
