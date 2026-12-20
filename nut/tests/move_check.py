"""Verify Bukkit push events against each physical chest transfer in the selected pack."""
import re


def verify(text, lines, batch, rounds, enabled, redirected):
    def collect(tag):
        result = [dict(re.findall(r"(\w+)=(\S+)", line)) for line in text.splitlines()
                  if "NutProbe " + tag + " round=" in line]
        if [int(r["round"]) for r in result] != list(range(rounds + 1)):
            raise ValueError("Missing or repeated " + tag + " reports")
        return result

    rows = collect("moves")
    previous = (0, 0, 0)
    count = lines * batch
    for i, (row, industrial) in enumerate(zip(rows, collect("industrial"))):
        if row.get("invalid") != "0" or row.get("firstError") != "none":
            raise ValueError(("Bukkit move observer failed", row))
        read, written, done, owners = [int(row[k]) for k in ("read", "written", "complete", "chestOwners")]
        removed = int(row["removed"])
        if not (row["pullRedirect"] == str(redirected).lower() and int(row["observed"]) == lines
                and read == (0 if redirected else removed)
                and removed + int(industrial["stock"]) == count and written == int(industrial["delivered"])
                and 0 <= written <= removed <= count and 0 <= done <= lines and done * batch <= written
                and owners == (read + written if enabled else 0)
                and all(a <= b for a, b in zip(previous, (removed, written, done)))
                and (i != 0 or removed == 0)):
            raise ValueError(("Inconsistent move totals", row))
        previous = removed, written, done
    if previous != (count, count, lines):
        raise ValueError(("Missing individual transfers", previous))
    return rows[-1]
