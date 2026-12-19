"""Reproduce the isolated Anvil byte benchmark with a specific built server jar."""
import argparse
import os
from pathlib import Path
import struct
import subprocess
import tempfile
import zlib

import region_check

ROOT = Path(__file__).resolve().parents[2]
BUILD = ROOT / "build"


def sample(path):
    folder = path.resolve(strict=True)
    if (folder.parent != BUILD or not folder.name.startswith("nut-pack-") or not (folder / ".passed").is_file()
            or (folder / ".passed").read_bytes() != (folder / ".isolated").read_bytes()):
        raise ValueError(f"{path} must be a completed local pack lab")
    region = folder / "World/PERSONAL_DIM_1100/region/r.0.0.mca"
    if region.resolve() != region or not any(x == z == 0 for x, z, _ in region_check.chunks(region)):
        raise ValueError("Missing or invalid private marker chunk")
    data = region.read_bytes()
    start = int.from_bytes(data[:3], "big") * 4096
    size, codec = struct.unpack_from(">IB", data, start)
    if codec != 2:
        raise ValueError("Use a zlib Anvil fixture")
    return zlib.decompress(data[start + 5:start + 4 + size])


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("jar", type=Path)
    parser.add_argument("labs", nargs="+", type=Path)
    parser.add_argument("--workers", type=int, default=2, choices=range(1, 5))
    args = parser.parse_args()
    jar = args.jar.resolve(strict=True)
    if not jar.is_relative_to(BUILD) or not jar.name.endswith("-server.jar"):
        parser.error("Use a local server build")
    with tempfile.TemporaryDirectory(dir=BUILD, prefix="nut-chunks-") as tmp:
        samples = []
        for i, folder in enumerate(args.labs):
            output = Path(tmp) / (str(i) + ".nbt")
            output.write_bytes(sample(folder))
            samples.append(output)
            print(folder.name, output.stat().st_size, "raw bytes", flush=True)
        subprocess.run(["javac", "-proc:none", "--release", "8", "-Xlint:-options", "-cp", jar, "-d", tmp,
                        ROOT / "nut/tests/ChunkDeflaterTest.java"], cwd=tmp, check=True)
        subprocess.run(["java", "-XX:ActiveProcessorCount=4", "-Xmx384M", "-Dnut.gzipWorkers=" + str(args.workers),
                        "-Dnut.parallelChunks=true", "-cp", tmp + os.pathsep + str(jar),
                        "io.github.crucible.nut.ChunkDeflaterTest", *samples], cwd=tmp, check=True, timeout=120)
