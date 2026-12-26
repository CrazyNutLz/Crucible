"""Read just the clocks of PersonalSpace 1.0.41 from a stopped World copy or a copied eBackup ZIP."""
import argparse
from collections import Counter
from pathlib import Path
import re
import struct
import sys
import zipfile
import zlib

MAX = 16 * 1024 * 1024
CONFIG = "personalspace_metadata.cfg"
DIRECTORY = re.compile(r"PERSONAL_DIM_(-?[0-9]+)")
FIELDS = {b"DayTime": (4, "S:worldTime"), b"rainTime": (3, "I:rainTime"),
          b"thunderTime": (3, "I:thunderTime"), b"raining": (1, "B:raining"),
          b"thundering": (1, "B:thundering")}


def require(test):
    if not test:
        raise ValueError("unrecognized or incomplete personal dimension")


class ClockReader:
    """Skip unrelated NBT without decoding names, profiles, or serialized mod payloads."""
    def __init__(self):
        self.fml = None

    def read(self, n):
        pos = self.pos
        require(0 <= n <= len(self.raw) - pos)
        self.pos += n
        return self.raw[pos:self.pos]

    def size(self):
        return struct.unpack(">i", self.read(4))[0]

    def string(self):
        return self.read(int.from_bytes(self.read(2), "big"))

    def visit(self, tag, depth, clock=False):
        require(depth <= 96)
        if 1 <= tag <= 6:
            self.read((1, 2, 4, 8, 4, 8)[tag - 1])
        elif tag == 8:
            self.string()
        elif tag in (7, 11, 12):
            self.read(self.size() * {7: 1, 11: 4, 12: 8}[tag])
        elif tag == 9:
            child = self.read(1)[0]
            n = self.size()
            require(0 <= n <= len(self.raw) - self.pos and (1 <= child <= 12 or child == n == 0))
            for _ in range(n):
                self.visit(child, depth + 1)
        elif tag == 10:
            keys = set()
            while True:
                child = self.read(1)[0]
                if child == 0:
                    return
                key = self.string()
                require(key not in keys)
                keys.add(key)
                if clock and key in FIELDS:
                    require(child == FIELDS[key][0])
                    self.values[key] = int.from_bytes(self.read({1: 1, 3: 4, 4: 8}[child]), "big", signed=True)
                elif depth == 0 and key == b"FML" and child == 10:
                    # The exact same encoded compound often occurs hundreds of times.
                    start = self.pos
                    if self.fml is not None and self.raw.startswith(self.fml, start):
                        self.pos += len(self.fml)
                    else:
                        self.visit(child, depth + 1)
                        self.fml = self.raw[start:self.pos]
                else:
                    self.visit(child, depth + 1, depth == 0 and key == b"Data")
        else:
            raise ValueError("unknown NBT tag")

    def level(self, payload):
        reader = zlib.decompressobj(31)
        self.raw = reader.decompress(payload, MAX + 1)
        require(reader.eof and not reader.unused_data and len(self.raw) <= MAX)
        self.pos, self.values = 0, {}
        require(self.read(3) == b"\x0a\0\0")
        self.visit(10, 0)
        require(self.pos == len(self.raw) and self.values.keys() == FIELDS.keys())
        return self.values


def fields(data, dimension):
    text = data.decode("utf-8-sig").replace("\r\n", "\n")
    ids = re.findall(r"(?m)^[ \t]*I:dimId=(-?[0-9]+)[ \t]*$", text)
    require(ids == [str(dimension)])
    blocks = re.findall(r"(?ms)^[ \t]*time[ \t]*\{([^{}]*)\}", text)
    require(len(blocks) == 1)
    values = {}
    for key, (kind, name) in FIELDS.items():
        raw, = re.findall(r"(?m)^[ \t]*" + re.escape(name) + r"=([^ \t\n]+)[ \t]*$", blocks[0])
        if kind == 1:
            require(raw in ("true", "false"))
            values[key] = int(raw == "true")
        else:
            require(re.fullmatch(r"-?[0-9]{1,20}", raw))
            values[key] = int(raw)
    return values


def direct(path):
    path = Path(path).absolute()
    require(not path.is_symlink() and path.resolve(strict=True) == path)
    return path


def local(path, limit):
    file = direct(path)
    require(file.is_file() and file.stat().st_size <= limit)
    with file.open("rb") as stream:
        data = stream.read(limit + 1)
    require(len(data) <= limit)
    return data


def dimension_id(name):
    found = DIRECTORY.fullmatch(name)
    require(found)
    value = int(found[1])
    # Never pair a config from one directory with another directory's level.
    require(-(2 ** 31) <= value < 2 ** 31 and str(value) == found[1])
    return value


def folders(root):
    for sub in direct(root).iterdir():
        if not sub.name.upper().startswith("PERSONAL_DIM_"):
            continue
        require(direct(sub).is_dir())
        yield dimension_id(sub.name), local(sub / CONFIG, 1024 * 1024), local(sub / "level.dat", MAX)


def archives(copy):
    with zipfile.ZipFile(direct(copy)) as archive:
        entries = {}
        for file in archive.infolist():
            parts = file.filename.replace("\\", "/").split("/")
            if len(parts) < 2 or not parts[1].upper().startswith("PERSONAL_DIM_"):
                continue
            require(parts[0] == "World")
            group = entries.setdefault(dimension_id(parts[1]), {})
            if len(parts) == 3 and parts[-1] in (CONFIG, "level.dat"):
                require(parts[-1] not in group and file.file_size <= (MAX if parts[-1] == "level.dat" else 1024 * 1024))
                group[parts[-1]] = file
        for dim, group in entries.items():
            require(set(group) == {CONFIG, "level.dat"})
            yield dim, archive.read(group[CONFIG]), archive.read(group["level.dat"])


def inspect(records):
    seen = set()
    problems = Counter()
    drift = {}
    parser = ClockReader()
    for dim, config, data in records:
        require(dim not in seen)
        seen.add(dim)
        cfg = fields(config, dim)
        actual = parser.level(data)
        diff = [k.decode("ascii") for k in actual if actual[k] != cfg[k]]
        if diff:
            problems.update(diff)
            drift[dim] = actual[b"DayTime"] - cfg[b"DayTime"]
    require(seen)
    return len(seen), problems, drift


def main():
    ap = argparse.ArgumentParser(description="离线核对私人维度副本中配置时间与 level.dat。无写入，不检查资产完整性。")
    source = ap.add_mutually_exclusive_group(required=True)
    source.add_argument("--world-copy", type=Path)
    source.add_argument("--zip-copy", type=Path)
    ap.add_argument("--expected", type=int, help="可选，已知的私人维度总数")
    ap.add_argument("--details", action="store_true", help="仅在本机列出差异维度编号及时间差")
    args = ap.parse_args()
    try:
        total, problems, drift = inspect(folders(args.world_copy) if args.world_copy else archives(args.zip_copy))
        print(f"读到 {total} 个私人维度，时间或天气字段不一致 {len(drift)} 个。")
        if problems:
            print("差异字段数", dict(problems))
            print(f"level.dat 的 DayTime 减配置 worldTime 为 {min(drift.values())} 至 {max(drift.values())} 刻。")
            if args.details:
                for dim in sorted(drift):
                    print(dim, drift[dim])
        if args.expected is not None and total != args.expected:
            print("维度数量与预期不符。")
            return 2
        return 1 if drift else 0
    except (OSError, ValueError, KeyError, RuntimeError, OverflowError, zipfile.BadZipFile, zlib.error, EOFError):
        print("不能完整核对现有文件，请检查副本目录、压缩包、格式、维度编号或缺失项。", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
