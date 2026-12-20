"""An exclusive local kit of verified test copies. No links or shared writable installs.

Only a newly created pack_lab directory can borrow the kit. Each install has
its own world, config, generated resources, logs, plugins, and server JAR.
After a clean JVM exit the unmodified pack JARs and libraries go back to
the kit. A partial lease or failed integrity check intentionally stays put.
"""
import hashlib
import json
from pathlib import Path
import re
import shutil
import stat


def require(ok, message):
    if not ok:
        raise ValueError(message)


def digest(stream):
    h = hashlib.sha256()
    for part in iter(lambda: stream.read(1024 * 1024), b""):
        h.update(part)
    return h.hexdigest()


def regular(path):
    info = path.lstat()
    require(stat.S_ISREG(info.st_mode) and info.st_nlink == 1 and path.resolve(strict=True) == path
            and not getattr(info, "st_file_attributes", 0) & 1024, "expected private regular lab file")


def directory(path):
    info = path.lstat()
    require(stat.S_ISDIR(info.st_mode) and path.resolve(strict=True) == path and not path.is_symlink()
            and not getattr(info, "st_file_attributes", 0) & 1024, "invalid kit directory")


def target(parent, name, create=False):
    # The names come only from the verified ZIP and the local library seed.
    parts = name.split("/")
    require(all(p not in ("", ".", "..") and not any(c in p for c in "\\:") for p in parts), "unsafe dependency")
    path = parent
    directory(parent)
    for part in parts[:-1]:
        path = path / part
        if create:
            path.mkdir(exist_ok=True)
        directory(path)
    path = path / parts[-1]
    require(path.is_relative_to(parent) and path.resolve() == path, "dependency escaped its parent")
    return path


def unused(path):
    require(not path.exists() and not path.is_symlink(), "will not overwrite a lab file")


class LabKit:
    def __init__(self, build, folder, name):
        require(re.fullmatch(r"[a-z0-9][a-z0-9-]{0,23}", name), "use a short lowercase kit name")
        directory(build)
        directory(folder)
        require(folder.parent == build and folder.name.startswith("nut-pack-"), "invalid new lab")
        regular(folder / ".isolated")
        require(not any((folder / p).exists() for p in ("World", "mods", "libraries", ".passed", "console.txt")),
                "only use an empty lab prepared for this run")
        self.folder = folder
        self.pool = build / ("nut-kit-" + name)
        self.ready = self.pool / "ready"
        self.held = self.pool / "borrowed"
        self.files = {}
        self.proof = None

    def install(self, archive, libs):
        directory(libs)
        sources = {}
        archive_libs = set()
        for item in archive.infolist():
            name = item.filename
            if name.startswith("libraries/") and not item.is_dir():
                archive_libs.add(name)
            if name.startswith("mods/") and name.count("/") == 1 and name.endswith(".jar"):
                require(name not in sources, "duplicate kit jar")
                sources[name] = item
                with archive.open(item) as stream:
                    self.files[name] = digest(stream)
        require(sources, "missing official pack jars")
        for p in sorted(libs.rglob("*")):
            if p.is_dir():
                directory(p)
                continue
            regular(p)
            require(p.suffix in (".jar", ".md5"), "unexpected library file")
            name = "libraries/" + p.relative_to(libs).as_posix()
            sources[name] = p
            with p.open("rb") as stream:
                self.files[name] = digest(stream)
        require(archive_libs <= self.files.keys(), "kit would skip a library from the archive")
        fingerprint = hashlib.sha256(json.dumps(sorted(self.files.items())).encode()).hexdigest()
        self.proof = f"nut-kit-v1 {len(self.files)} {fingerprint}"
        try:
            self.pool.mkdir()
        except FileExistsError:
            directory(self.pool)
            require(self.ready.is_file(), "kit busy or incomplete, preserve it and use a fresh name")
            regular(self.ready)
            require(self.ready.read_text("ascii") == self.proof, "kit content list changed")
            unused(self.held)
            self.ready.rename(self.held)
            self.transfer(self.pool, self.folder)
        else:
            directory(self.pool)
            with self.held.open("x", encoding="ascii") as marker:
                marker.write(self.proof)
            for name, origin in sources.items():
                dest = target(self.folder, name, create=True)
                unused(dest)
                with (origin.open("rb") if isinstance(origin, Path) else archive.open(origin)) as src:
                    with dest.open("xb") as out:
                        shutil.copyfileobj(src, out)
            self.verify(self.folder)
        with (self.folder / ".lab-kit").open("x", encoding="ascii") as out:
            out.write(self.proof)

    def verify(self, parent):
        for name, expected in self.files.items():
            src = target(parent, name)
            regular(src)
            with src.open("rb") as stream:
                require(digest(stream) == expected, "changed dependency, stop without reusing kit")

    def transfer(self, source, dest):
        self.verify(source)
        pairs = [(target(source, name), target(dest, name, create=True)) for name in self.files]
        for _, out in pairs:
            unused(out)
        for src, out in pairs:
            regular(src)
            unused(out)
            src.rename(out)  # Same-volume rename, no link to another running install.

    def finish(self):
        directory(self.pool)
        regular(self.held)
        regular(self.folder / ".lab-kit")
        require(self.proof and self.held.read_text("ascii") == self.proof ==
                (self.folder / ".lab-kit").read_text("ascii"), "lease markers changed")
        unused(self.ready)
        self.transfer(self.folder, self.pool)
        self.held.rename(self.ready)
