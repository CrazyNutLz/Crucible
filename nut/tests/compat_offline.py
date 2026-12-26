"""Verify pinned development fixtures without starting Minecraft or changing an installation."""
import argparse
import hashlib
import os
from pathlib import Path
import subprocess
import tempfile
import zipfile

TESTS = Path(__file__).resolve().parent
ROOT = TESTS.parents[1]
BUILD = ROOT / "build"
WORLD_EDIT = "01e0e53bbea9fc7fb73ebe2fb1d7b8fc248ddb64ca9e638c2b81db221ce159ea"
ENDER_ZOO = "2a88f5c0e53d4b42f35a90a648b391b938e23abfa70377aab771c6a77939136f"


def fixture(name, digest=None):
    source = Path(name).absolute()
    if (source.resolve(strict=True) != source or not source.is_relative_to(BUILD)
            or not source.is_file() or source.suffix != ".jar"):
        raise ValueError("Use files in this checkout's isolated build directory")
    if digest and hashlib.sha256(source.read_bytes()).hexdigest() != digest:
        raise ValueError("Unexpected isolated fixture " + source.name)
    return source


def check(core, kit, worldedit):
    jar = fixture(core)
    plugin = fixture(worldedit, WORLD_EDIT)
    mod = fixture(Path(kit) / "mods/EnderZoo-1.3.6.jar", ENDER_ZOO)
    libs = mod.parents[1] / "libraries"
    dev = (ROOT / "eclipse/cauldron/build/libs/cauldron.jar").resolve(strict=True)
    # Resolve only the real test dependencies. Do not put mod or plugin jars on the main class path.
    deps = [dev, fixture(libs / "net/minecraft/server/1.7.10/server-1.7.10.jar")]
    for name in ("SpecialSource-1.10.0.jar", "asm-9.4.jar", "asm-tree-9.4.jar", "asm-commons-9.4.jar",
                 "guava-17.0.jar", "snakeyaml-1.9.jar", "commons-lang-2.6.jar", "commons-lang3-3.3.2.jar",
                 "jopt-simple-4.5.jar", "fastutil-8.5.18.jar"):
        file, = libs.rglob(name)
        deps.append(fixture(file))
    deps += [fixture(dep) for dep in sorted(libs.rglob("koloboke*.jar"))]
    with tempfile.TemporaryDirectory(dir=BUILD, prefix="nut-links-") as tmp:
        # Only these packaged helpers precede the merged dev classes. Putting all
        # obfuscated Forge classes first breaks verification of mapped Block.
        with zipfile.ZipFile(jar) as archive:
            if any(n.startswith("nut/test/") for n in archive.namelist()):
                raise ValueError("Unexpected test classes in server jar")
            for name in ("io/github/crucible/nut/ChargeRead.class", "io/github/crucible/nut/ChargeRead$1.class",
                         "thermos/ThermosRemapper.class"):
                target = Path(tmp) / name
                target.parent.mkdir(exist_ok=True, parents=True)
                target.write_bytes(archive.read(name))
        cp = os.pathsep.join(map(str, [tmp] + deps))

        def run(*cmd):
            subprocess.run(cmd, check=True, cwd=tmp, timeout=60)

        compiler = ["javac", "-J-XX:ActiveProcessorCount=2", "-J-Xmx384m", "--release", "8",
                    "-encoding", "UTF-8", "-proc:none", "-Xlint:-options"]
        run(*compiler, "-d", tmp, "-cp", jar, TESTS / "CompatibilityProbe.java")
        run(*compiler, "-d", tmp, "-cp", cp, TESTS / "tools/LegacyMappingTest.java",
            TESTS / "tools/ChargeLinkageTest.java", TESTS / "tools/ChargeInputTest.java")
        stub = Path(tmp) / "BlockEnderCharge.java"
        stub.write_bytes((TESTS / "tools/BlockEnderCharge.java.in").read_bytes())
        out = Path(tmp) / "private-stubs"
        out.mkdir()
        run(*compiler, "-d", out, "-cp", cp + os.pathsep + str(mod), stub)
        vm = ["java", "-XX:ActiveProcessorCount=2", "-Xmx384m", "-cp", cp]
        run(*vm, "LegacyMappingTest", jar, plugin)
        run(*vm, "ChargeLinkageTest", mod)
        for setting in ("false", "true"):
            run(*vm, "-Dnut.enderZooChargeRead=" + setting, "ChargeInputTest", mod, out)
    print("PASS: compatibility probe compiled and offline checks passed")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("core", help="server jar from buildPackages")
    parser.add_argument("kit", help="isolated kit containing mods and libraries")
    parser.add_argument("worldedit", help="isolated WorldEdit 5.6.3 jar")
    options = parser.parse_args()
    check(options.core, options.kit, options.worldedit)
