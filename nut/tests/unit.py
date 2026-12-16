"""Run with a JDK 21, a server jar and the matching libraries directory."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import shutil

root = Path(__file__).resolve().parents[2]
jar, libs = [Path(arg).resolve(strict=True) for arg in sys.argv[1:3]]
deps = [jar, libs / "net/minecraft/server/1.7.10/server-1.7.10.jar"]
for name in ("guava-17.0.jar", "snakeyaml-1.9.jar", "commons-lang-2.6.jar"):
    deps.append(next(libs.rglob(name)))
with tempfile.TemporaryDirectory() as temp:
    cp = os.pathsep.join(map(str, [temp] + deps))
    subprocess.run(["javac", "--release", "8", "-Xlint:-options", "-proc:none", "-cp", cp, "-d", temp,
                    root / "src/main/java/net/minecraftforge/cauldron/configuration/WorldSaveBatch.java",
                    root / "nut/tests/BatchTest.java", root / "nut/tests/YamlBench.java"], cwd=temp, check=True)
    for flags in ([], ["-Dnut.mergeWorldConfigs=false", "-Dnut.saveTimings=false"]):
        with tempfile.TemporaryDirectory(dir=temp) as run:
            output = subprocess.check_output(["java", *flags, "-cp", cp, "BatchTest"], cwd=run, text=True,
                                             encoding="utf-8", errors="replace")
            if flags and "[NutSave]" in output:
                raise RuntimeError("timings were not disabled")
            print(output.strip())
    if len(sys.argv) > 3:
        with tempfile.TemporaryDirectory(dir=temp) as run:
            for name in ("cauldron.yml", "tileentities.yml", "entities.yml"):
                shutil.copyfile(Path(sys.argv[3]) / name, Path(run) / name)
            (Path(run) / "temporary-benchmark-only").touch()
            subprocess.run(["java", "-Xmx512M", "-XX:ActiveProcessorCount=2", "-cp", cp, "YamlBench"],
                           cwd=run, check=True)
