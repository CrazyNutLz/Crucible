"""Create a local-only, allowlisted archive from a passed, instrumented pack test."""
import argparse
import hashlib
import io
import json
from pathlib import Path
import re
import subprocess
import zipfile


ROOT = Path(__file__).resolve().parents[2]
BUILD = ROOT / "build"
NUT = ROOT / "nut"
NOTES = ("README.md", "开发进度.md", "验证记录.md", "1.1验证记录.md", "1.1.1验证记录.md",
         "1.2研发记录.md", "1.2验证记录.md", "isolated.jvmargs")
PROFILE_FILES = ("isolated-1.2.jvmargs", "1.2阶段报告.md")
NOTES_13 = NOTES + PROFILE_FILES + ("1.3研发记录.md", "1.3验证记录.md")
PROFILE_13 = ("isolated-1.3.jvmargs", "1.3阶段报告.md")


def layout(build):
    match = re.fullmatch(r"1\.([23])\.0-dev-[0-9a-f]{7,12}", build)
    need(match, "unrecognized core name")
    if match[1] == "3":
        return "nut/core-1.3", NOTES_13, PROFILE_13
    return "nut/core-1.2", NOTES, PROFILE_FILES


def need(ok, message):
    if not ok:
        raise ValueError(message)


def sha(data):
    return hashlib.sha256(data).hexdigest()


def git(*args):
    return subprocess.check_output(["git", *args], cwd=ROOT, text=True, encoding="utf8").strip()


def check_core(data, build, commit):
    """Match the built manifest to the exact source, even on a detached checkout."""
    branch = "nut/core-1.1" if build.startswith("1.1.1-") else layout(build)[0]
    need(re.fullmatch(r"[a-f0-9]{40}", commit) and commit.startswith(build.rsplit("-", 1)[1]),
         "build does not match the source commit")
    with zipfile.ZipFile(io.BytesIO(data)) as core:
        info = core.read("META-INF/MANIFEST.MF").decode("utf8").replace("\r\n ", "").splitlines()
        for key, value in (("Main-Class", "cpw.mods.fml.relauncher.ServerLaunchWrapper"),
                           ("Implementation-Version", "1.7.10-nut-" + build),
                           ("Thermos-Git-Hash", commit), ("Thermos-Git-Branch", branch)):
            rows = [line for line in info if line.startswith(key + ":")]
            need(rows == [key + ": " + value], "JAR manifest mismatch for " + key)
        need("io/github/crucible/nut/TickWindow.class" in core.namelist()
             and core.testzip() is None, "invalid server JAR")


def check_profile(data, run):
    """The portable file must contain only the exact tested core properties."""
    lines = [line.strip() for line in data.decode("utf8").splitlines()]
    requested = [line for line in lines if line and not line.startswith("#")]
    tested = [line for line in run["flags"] if line.startswith("-Dnut.") and not line.startswith("-Dnut.lab.")]
    need(requested and tested, "no tested core flags")
    for group in (requested, tested):
        need(all(re.fullmatch(r"-Dnut\.[a-zA-Z][a-zA-Z0-9]*=(?:true|false|\d+)", s) for s in group),
             "unsupported setting in the lab profile")
        need(len(group) == len({s.split("=", 1)[0] for s in group}), "duplicate core setting")
    need(set(requested) == set(tested), "lab profile differs from the completed run")
    return len(tested)


def build(path, settings=None):
    lab = path.resolve(strict=True)
    need(lab.parent == BUILD and lab.name.startswith("nut-pack-"), "isolated test directory required")
    need((lab / ".passed").read_bytes() == (lab / ".isolated").read_bytes(), "test did not pass")
    run = json.loads((lab / "writer-run.json").read_text("utf8"))
    need("-Dnut.lab.watchIO=true" in run["flags"], "missing run metadata")
    jar, = lab.glob("Crucible-*-server.jar")
    stem = jar.name.removeprefix("Crucible-1.7.10-nut-").removesuffix("-server.jar")
    _, notes, profile = layout(stem)
    need(jar.name == "Crucible-1.7.10-nut-" + stem + "-server.jar", "wrong lab JAR name")
    revision = stem.rsplit("-", 1)[1]
    need(re.fullmatch(r"[a-f0-9]{7,12}", revision), "unknown core revision")
    commit = git("rev-parse", "--verify", revision + "^{commit}")
    source = BUILD / "nut-full" / jar.name
    need(source.resolve(strict=True) == source and jar.resolve() == jar, "linked core")
    payload = source.read_bytes()
    need(run["jar"] == sha(payload) == sha(jar.read_bytes()), "tested core and archived bytes differ")
    check_core(payload, stem, commit)
    files = {jar.name: payload}
    for name in notes + (profile if settings else ()):
        doc = NUT / name
        need(doc.resolve(strict=True) == doc, "linked note")
        need(not git("status", "--porcelain", "--", doc.relative_to(ROOT).as_posix()), "uncommitted " + name)
        need(git("ls-files", "--", doc.relative_to(ROOT).as_posix()), "untracked note " + name)
        files["nut/" + name] = doc.read_bytes()
    if settings:
        need(not any(s.startswith("-Dnut.lab.trial=") for s in run["flags"]), "use a fixed core for tested settings")
        count = check_profile(files["nut/" + profile[0]], run)
        print("verified exact tested properties", count)
    files["REVISION.txt"] = ("Core " + commit + "\nNotes " + git("rev-parse", "HEAD")
                             + "\nIsolated tests only. No world, plugin, MOD or server configuration included.\n").encode()
    files["SHA256SUMS.txt"] = "".join(sha(data) + "  " + name + "\n" for name, data in files.items()).encode()
    output = BUILD / "nut-artifacts"
    output.mkdir(exist_ok=True)
    need(output.resolve() == output, "linked destination")
    name = "Crucible-Nut-" + stem + "-lab.zip"
    final = output / name
    need(not final.exists() and not (output / (name + ".sha256")).exists(), "preserve existing archive")
    with zipfile.ZipFile(final, "x", zipfile.ZIP_DEFLATED, compresslevel=5) as z:
        for name, data in files.items():
            z.writestr(name, data)
    with zipfile.ZipFile(final) as z:
        need(set(z.namelist()) == set(files) and len(z.namelist()) == len(files), "unexpected archive entries")
        need(z.testzip() is None and all(z.read(k) == v for k, v in files.items()), "archive mismatch")
    digest = sha(final.read_bytes())
    with (output / (final.name + ".sha256")).open("x", encoding="utf8") as out:
        out.write(digest + "  " + final.name + "\n")
    print("verified JAR", sha(payload), "ZIP", digest, final)


if __name__ == "__main__":
    cli = argparse.ArgumentParser()
    cli.add_argument("lab", type=Path)
    cli.add_argument("--with-settings", action="store_true", help="include the matching tested core profile and stage report")
    args = cli.parse_args()
    build(args.lab, args.with_settings)
