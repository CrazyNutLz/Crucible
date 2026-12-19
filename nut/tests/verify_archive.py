"""Check a local 1.1.1 / 1.2 lab ZIP or backup without extracting files or starting a server."""
import argparse
import io
from pathlib import Path
import re
import subprocess
import zipfile

from archive_lab import NOTES, PROFILE_FILES, ROOT, need, sha


ROLLBACK = "1.1.1-dev-07413be"
ROLLBACK_HASH = "d31a506a7892d3926d81eeea5480a291275770325526758e3d2661a6177f15d9"
ROLLBACK_JAR = "74361a73c2106371579873355dda96bb8634b89e9e88d64b8dba7bae0122377f"
# The original backup separately preserved two later Markdown updates from 66ff07b.
ROLLBACK_MANIFEST = "9ef41d337322e85c1e84e771079a02328fc6c398b67f413d7200e92e850963fe"
BASE = {"README.md", "开发进度.md", "验证记录.md", "1.1验证记录.md", "1.1.1验证记录.md", "isolated.jvmargs"}
DEV, PROFILE = set(NOTES), set(PROFILE_FILES)


def manifest(data):
    entries = {}
    for line in data.decode("utf8").splitlines():
        digest, sep, key = line.partition("  ")
        need(sep and re.fullmatch("[0-9a-f]{64}", digest) and key and key not in entries, "invalid manifest")
        entries[key] = digest
    return entries


def contents(data, build):
    jar = f"Crucible-1.7.10-nut-{build}-server.jar"
    with zipfile.ZipFile(io.BytesIO(data)) as archive:
        actual = set(archive.namelist())
        need(len(actual) == len(archive.infolist()), "duplicate archive paths")
        if build == ROLLBACK:
            expected = BASE | {jar, "SHA256SUMS.txt"}
        else:
            need(re.fullmatch(r"1\.2\.0-dev-[0-9a-f]{7,12}", build), "unrecognized core name")
            notes = DEV | (PROFILE if "nut/isolated-1.2.jvmargs" in actual else set())
            expected = {"nut/" + name for name in notes} | {jar, "REVISION.txt", "SHA256SUMS.txt"}
        need(actual == expected, "missing or unexpected archive contents")
        payload = {name: archive.read(name) for name in expected}
    need(manifest(payload.pop("SHA256SUMS.txt")) == {k: sha(v) for k, v in payload.items()}, "inner hashes differ")
    if build == ROLLBACK:
        need(sha(payload[jar]) == ROLLBACK_JAR and sha(data) == ROLLBACK_HASH, "rollback digest mismatch")
    else:
        info = payload["REVISION.txt"].decode("utf8").splitlines()
        need(len(info) == 3 and re.fullmatch(r"Core [0-9a-f]{40}", info[0])
             and re.fullmatch(r"Notes [0-9a-f]{40}", info[1])
             and info[0][5:].startswith(build.rsplit("-", 1)[1]), "core revision mismatch")
    with zipfile.ZipFile(io.BytesIO(payload[jar])) as core:
        info = core.read("META-INF/MANIFEST.MF").decode("utf8").splitlines()
        versions = [row for row in info if row.startswith("Implementation-Version:")]
        need(versions == ["Implementation-Version: 1.7.10-nut-" + build], "JAR version differs")
        need("Main-Class: cpw.mods.fml.relauncher.ServerLaunchWrapper" in info
             and "io/github/crucible/nut/TickWindow.class" in core.namelist()
             and core.testzip() is None, "invalid server JAR")
    return payload, jar


def check_source(files, standalone=None):
    def git(*args):
        return subprocess.check_output(["git", *args], cwd=ROOT)
    def compare(ref, name, data):
        repo = git("show", ref + ":" + name)
        need(repo.replace(b"\r\n", b"\n") == data.replace(b"\r\n", b"\n"), f"Git differs for {name}")

    if "REVISION.txt" not in files:
        need(git("rev-parse", "nut-1.1.1-lab^{commit}").decode().startswith("07413be"), "rollback tag mismatch")
        for name in BASE:
            compare("722ccc6", "nut/" + name, files[name])
            if standalone is not None:
                compare("66ff07b", "nut/" + name, standalone[name])
        print("verified rollback tag and 722ccc6 ZIP notes" +
              (" plus 66ff07b standalone notes" if standalone is not None else ""))
        return
    info = files["REVISION.txt"].decode("utf8").splitlines()
    core, docs = info[0][5:], info[1][6:]
    git("merge-base", "--is-ancestor", core, docs)
    for name, data in files.items():
        if name.startswith("nut/"):
            compare(docs, name, data)
    print("verified source history and notes", core[:12], docs[:12])


def verify(path, expected=None, source=False):
    bundle = path.is_dir()
    if bundle:
        directory = path.resolve(strict=True)
        path, = directory.glob("Crucible-Nut-*-lab.zip")
    match = re.fullmatch(r"Crucible-Nut-(.+)-lab\.zip", path.name)
    need(match and path.absolute() == path.resolve(strict=True), "expected a local lab ZIP")
    build = match[1]
    external = None
    if bundle:
        index = directory / "SHA256SUMS.txt"
        need(index.resolve() == index, "linked manifest")
        content = index.read_bytes()
        if build == ROLLBACK:
            need(sha(content) == ROLLBACK_MANIFEST, "changed 1.1.1 backup manifest")
        external = manifest(content)
        reference = external[path.name]
    elif expected is not None:
        reference = expected
    elif build == ROLLBACK:
        reference = ROLLBACK_HASH
    else:
        sidecar = manifest(path.with_name(path.name + ".sha256").read_bytes())
        need(set(sidecar) == {path.name}, "wrong ZIP checksum file")
        reference = sidecar[path.name]
    data = path.read_bytes()
    digest = sha(data)
    need(digest == reference and (expected is None or digest == expected), "outer ZIP digest mismatch")
    files, jar = contents(data, build)
    standalone = None
    if bundle:
        standalone = {}
        for key, payload in files.items():
            name = Path(key).name
            child = directory / name
            need(child.resolve() == child, "linked backup file")
            standalone[name] = child.read_bytes()
            # This exact pair of standalone notes was refreshed after the
            # original 1.1.1 ZIP. Both versions have pinned checksums.
            if build != ROLLBACK or name not in ("1.1.1验证记录.md", "开发进度.md"):
                need(payload == standalone[name], f"ZIP differs from standalone {name}")
        wanted = {name: sha(payload) for name, payload in standalone.items()}
        wanted[path.name] = digest
        need(external == wanted, "backup manifest differs from files")
    if source:
        check_source(files, standalone)
    print("verified", build, "JAR", sha(files[jar]), "ZIP", digest, "payload files", len(files))


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("archive", type=Path)
    cli.add_argument("--sha256", type=str.lower, help="known external digest of the ZIP")
    cli.add_argument("--check-source", action="store_true", help="use local Git to verify revisions and note content")
    args = cli.parse_args()
    verify(args.archive, args.sha256, args.check_source)
