"""Assert physical GT lines, item transfers, energy balance and restart inventories."""
import json
import re
import region_check
import industrial_layout
import report_profile
import wireless_check


def need(ok, what):
    if not ok:
        raise RuntimeError(what)


def check_stock(checks, lines, batch, building):
    start = lines * batch if building else 0
    values = [int(row["stock"]) for row in checks]
    need(values[0] == start and values[-1] == 0 and all(a >= b for a, b in zip(values, values[1:])),
         "invalid stock progression")
    for stock, row in zip(values, checks):
        need(0 <= stock <= int(row["inputs"]) <= lines * batch, "wrong upstream count")


def verify(text, folder, args):
    checks = [dict(re.findall(r"(\w+)=(\S+)", line)) for line in text.splitlines()
              if "NutProbe industrial round=" in line]
    need([int(row["round"]) for row in checks] == list(range(args.rounds + 1)), checks)
    need(all(int(b["timer"]) - int(a["timer"]) == args.period for a, b in zip(checks[1:], checks[2:])),
         "world clock cadence")
    for a, b in zip(checks[1:], checks[2:]):
        if int(a["blastStep"]) and int(b["blastStep"]):
            need(int(b["blastStep"]) - int(a["blastStep"]) == args.period, ("blast cadence", a, b))
        if int(a["blastStep"]) and int(b["completed"]):
            need(int(a["blastStep"]) + args.period >= 7200, "blast completed early")
    count = args.industrial_lines * args.dimensions
    last = checks[-1]
    loads = 2 if getattr(args, "fork_industry", False) else 1
    need((folder / ".fork-industry").is_file() == (loads == 2)
         and all(industrial_layout.loads(row) == loads for row in checks), "branch layout changed")
    batch = int(last.get("batch", 4))
    need(batch == getattr(args, "industrial_batch", 4), "wrong batch")
    stock = getattr(args, "supply_chests", False)
    need((folder / ".supply-chests").is_file() == stock
         and all(("stock" in row) == stock for row in checks), "supply fixture mismatch")
    if stock:
        check_stock(checks, count * loads, batch, args.build_industry)
    amps = loads * ((batch * 512 + 2048 + 29) // 30)
    budget = 3283 + (3072 + amps * 33) // 3 * 7
    expected = {"lines": count, "anchors": args.dimensions, "formed": args.dimensions,
                "completed": 0 if args.partial_blast else args.dimensions,
                "connected": count, "inputs": 0, "running": 0, "waiting": 0, "delivered": count * batch * loads,
                "used": count * 512 * batch * loads, "steam": count * 3283, "generated": count * (3072 + amps * 33)}
    need(all(int(last[k]) == v for k, v in expected.items()), last)
    need((0 < int(last["blastStep"]) < 7200) if args.partial_blast else last["blastStep"] == "0",
         "wrong blast state")
    for row in checks:
        if "supplied" in row:
            need(int(row["batch"]) == batch and 0 <= int(row["supplied"]) <= budget * count
                 and (int(row["supplied"]) - int(row["steam"])) * 3 == int(row["generated"]) * 7,
                 ("steam accounting", row))
        need(int(row["generated"]) == sum(int(row[k]) for k in ("stored", "emitterLoss", "cableLoss", "used")),
             ("unbalanced LV line", row))
    need(int(last["emitterLoss"]) == count * amps and int(last["cableLoss"]) == count * 2 * amps, "LV loss")
    if args.base and not args.build_industry:
        previous = json.loads((args.base / ".industry.json").read_text())
        need("NutProbe steam supplied" not in text, "unexpected fuel on restart")
        if int(previous["blastStep"]):
            path = args.base / "World/PERSONAL_DIM_1100/region/r.0.0.mca"
            tiles = next(t[b"TileEntities"] for x, z, t in region_check.chunks(path) if not x and not z)
            controller, = (t for t in tiles if (t[b"x"], t[b"y"], t[b"z"]) == (8, 201, 8))
            progress = controller[b"mProgresstime"]
            need(progress <= int(checks[0]["blastStep"]) <= progress + int(checks[0]["timer"]),
                 ("lost or gained steps on restart", progress, checks[0]))
            print("verified persisted blast progress", progress, "observed", checks[0]["blastStep"])
        for data in checks:
            for key, value in previous.items():
                if key not in ("round", "timer", "formed", "connected", "anchors", "completed", "blastStep"):
                    need(data[key] == value, ("restart drift", key, value, data[key]))
    else:
        need(int(checks[0]["inputs"]) == count * batch * loads and int(checks[0]["delivered"]) == 0
             and int(checks[0]["stored"]) == 0 and int(checks[0]["steam"]) == 0, "unexpected energy/items")
        if "supplied" in last:
            fills = [int(n) for n in re.findall(r"NutProbe steam supplied amount=(\d+)", text)]
            need(fills and fills[0] == 21000 * count and all(n > 0 for n in fills)
                 and sum(fills) == count * budget == int(last["supplied"]), ("supply budget", fills))
            need((len(fills) > 1) == (batch > 4 or loads == 2), "wrong number of fuel top-ups")
        else:
            need(text.count("NutProbe steam supplied") == 1, "wrong number of steam loads")
        need(any(int(row["blastStep"]) > 0 for row in checks), "no multi-block progress observed")
    wireless = wireless_check.verify(text, folder, args)
    if args.profile_stride:
        check_profile(text, args, last, wireless)
    for dim in range(1100, 1100 + args.dimensions):
        path = folder / "World" / ("PERSONAL_DIM_%d" % dim) / "region"
        parts = industrial_layout.read_chunks(path, args.span_industry)
        tiles = industrial_layout.all_tiles(parts)
        check_chunk(tiles, args.industrial_lines, last, args.span_industry)
        if wireless:
            wireless_check.verify_tiles(tiles, dim - 1100, args.wireless_links, wireless)
    state = folder / ".industry.json"
    if (folder / ".passed").exists():
        need(json.loads(state.read_text()) == last, "changed industrial summary")
    else:
        state.write_text(json.dumps(last, sort_keys=True))
    print("industrial", last)
    print("verified", count, "steam lines,", count * 2, "cables,", count * loads, "furnaces,", count * 2 * loads,
          "hoppers,", count * loads * batch, "stone,", args.dimensions, "brick blast furnaces")


def check_profile(text, args, last, wireless=None):
    expected = {(8, 201, 8): last["blast"]}
    for j in range(args.industrial_lines):
        x, y, z = industrial_layout.line(j, args.span_industry)
        for i, label in enumerate(("turbine", "tin", "tin", "furnaces")):
            expected[x + i, y, z] = last[label]
        if industrial_layout.loads(last) == 2:
            expected[x + 2, y, z + 1] = last["furnaces"]
    observed, locations = set(), set()
    for head, dims, types, coords in report_profile.parse(text):
        for row in types + coords:
            if not row["type"].startswith("gregtech.api.metatileentity.BaseMeta"):
                continue
            observed.add(row["meta"])
            if "at" in row:
                d, x, y, z = map(int, row["at"].split(","))
                want = expected.get((x, y, z))
                if wireless and y == 165 and 1 <= x <= 13 and 1 <= z <= 13 and x % 3 == z % 3 == 1:
                    j = (x - 1) // 3 + 5 * ((z - 1) // 3)
                    need(j < args.wireless_links, row)
                    want = str(wireless_check.expected(d - 1100, j, args.wireless_links, wireless)[0])
                need(1100 <= d < 1100 + args.dimensions and want == row["meta"], row)
                locations.add(row["at"])
    if args.profile_stride <= 32:
        need(locations and set(expected.values()) <= observed, ("missing industrial profile classes", observed))
    print("verified industrial GT profile IDs", sorted(observed), "ranked positions", len(locations))


def check_chunk(tiles, count, last, span=False):
    loads = industrial_layout.loads(last)
    batch = int(last.get("batch", 4))
    final_eu = 30 * ((batch * 512 + 2048 + 29) // 30) - batch * 512
    index = {(t[b"x"], t[b"y"], t[b"z"]): t for t in tiles}
    need(len(index) == len(tiles), "duplicate tile location")
    need(index[4, 95, 4][b"id"] == b"RCAdminAnchorTile", "missing anchor")
    controller = index[8, 201, 8]
    need(controller[b"mID"] == int(last["blast"]), "missing bricked blast furnace")
    output = last["recipe"].split(">")[1].rsplit("-", 1)[0].split("+")
    expected = []
    for i, stack in enumerate(output):
        if stack == "_":
            continue
        code, qty = stack.split("x")
        item, meta = code.split(".")
        expected.append((i + 3, int(item), int(meta), int(qty)))
    actual = sorted((s[b"IntSlot"], s[b"id"], s[b"Damage"], s[b"Count"]) for s in controller[b"Inventory"])
    staged = [(3 + i, stack[b"id"], stack[b"Damage"], stack[b"Count"]) for i in range(3)
              if (stack := controller.get(b"mOutputItem%d" % i))]
    if int(last["completed"]):
        need(not staged, "stale pending products")
        need(expected == actual and not controller[b"mMaxProgresstime"] and not controller[b"mProgresstime"],
             ("multi-block products", actual, expected))
    else:
        need(staged == expected, ("pending multi-block products", staged, expected))
        need(not actual and 0 < controller[b"mProgresstime"] < controller[b"mMaxProgresstime"]
             == int(last["recipe"].rsplit("-", 1)[1]), "blast did not save progress")
    for j in range(count):
        x, y, z = industrial_layout.line(j, span)
        gen, a, b, furnace = (index[x + k, y, z] for k in range(4))
        for t, key in ((gen, "turbine"), (a, "tin"), (b, "tin"), (furnace, "furnaces")):
            need(t[b"mID"] == int(last[key]), ("machine ID", key, t[b"mID"]))
        need(gen[b"mFacing"] == 5 and gen[b"mStoredEnergy"] == 3072 and not gen[b"Inventory"]
             and gen[b"mFluid"][b"FluidName"] == b"steam" and gen[b"mFluid"][b"Amount"] == 3283, "turbine state")
        need(a[b"id"] == b[b"id"] == b"BaseMetaPipeEntity" and a[b"mConnections"] == 48
             and b[b"mConnections"] == (56 if loads == 2 else 48), "cable disconnected")
        for k in range(loads):
            cx, cz = x + 3 - k, z + k
            furnace = index[cx, y, cz]
            need(furnace[b"id"] == b"BaseMetaTileEntity" and furnace[b"mID"] == int(last["furnaces"]),
                 "wrong furnace branch")
            need(furnace[b"mStoredEnergy"] == final_eu and (furnace[b"mMainFacing"], furnace[b"mFacing"]) == ((2, 3) if k == 0 else (4, 5)),
                 "electric furnace state")
            need(not furnace[b"Inventory"] and not furnace[b"mMaxProgresstime"]
                 and not furnace[b"mProgresstime"] and b"mOutputItem0" not in furnace, "incomplete furnace")
            for dy in (1, -1):
                hopper = index[cx, y + dy, cz]
                need(hopper[b"id"] == b"Hopper" and not hopper[b"Items"], "hopper inventory")
            if "stock" in last:
                source = index.get((cx, y + 2, cz))
                need(source and source[b"id"] == b"Chest" and not source[b"Items"] and int(last["stock"]) == 0,
                     "missing or nonempty source chest")
            box = index[cx, y - 2, cz]
            stacks = box[b"Items"]
            need(box[b"id"] == b"Chest" and len({s[b"Slot"] for s in stacks}) == len(stacks)
                 and all(0 <= s[b"Slot"] < 27 and s[b"id"] == 1 and s[b"Damage"] == 0
                         and 0 < s[b"Count"] <= 64 for s in stacks)
                 and sum(s[b"Count"] for s in stacks) == batch, "wrong stone delivery")
