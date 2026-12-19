"""Replay a completed local test level's split fields. Never use a running world."""
from pathlib import Path
import struct
import subprocess
import sys
import tempfile

here = Path(__file__).resolve().parent
root = here.parents[2]
sys.path.insert(0, str(here.parent))
import level_check

lab = Path(sys.argv[1]).resolve(strict=True)
if lab.parent != root / "build" or not lab.name.startswith("nut-pack-") or not (lab / ".passed").is_file():
    raise ValueError("use a passed isolated pack lab")
raw = level_check.unpack(lab / "World/level.dat")
fields = [level_check.list_bytes(raw, name, kind)[0] for name, kind in
          ((b"ModList", 10), (b"ItemData", 10), (b"DefaultFluidList", 8))]
parts, offset = [], 0
for field in sorted(fields, key=raw.index):
    index = raw.index(field)
    parts.extend((raw[offset:index], field))
    offset = index + len(field)
parts.append(raw[offset:])
if b"".join(parts) != raw or not all(parts):
    raise ValueError("expected three separate payloads and intervening metadata")
with tempfile.TemporaryDirectory() as work:
    fragments = Path(work) / "fields.bin"
    fragments.write_bytes(b"".join(struct.pack(">I", len(p)) + p for p in parts))
    sources = root / "src/main/java/io/github/crucible/nut"
    subprocess.run(["javac", "-proc:none", "--release", "8", "-Xlint:-options", "-d", work,
                    sources / "ParallelGzip.java", sources / "ChunkDeflater.java", sources / "CompressionActivity.java",
                    here / "GzipBench.java",
                    here.parent / "GzipTest.java"], check=True, cwd=work)
    print("field sizes", [len(p) for p in parts], flush=True)
    for lists, reuse in (("false", "false"), ("true", "false"), ("true", "true"), ("false", "true")):
        subprocess.run(["java", "-XX:ActiveProcessorCount=3", "-Xms128M", "-Xmx384M", "-Dnut.gzipWorkers=2",
                        "-Dnut.sharedListBlocks=" + lists, "-Dnut.reuseDeflaters=" + reuse,
                        "-cp", work, "io.github.crucible.nut.GzipBench", fragments], cwd=work, check=True, timeout=90)
