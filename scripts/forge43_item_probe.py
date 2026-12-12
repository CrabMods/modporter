"""Offline Forge 43.5 integrated-client gate, for non-block item registries only.

Prepare a new, one-use game root. The owner supplies the exact candidate, release dependencies,
test harness and expected effects, launches the *real* Forge client there, then verifies its
independent console and game logs. No network, process launch, credential or save editing here.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import secrets
import shutil
import uuid
import zipfile

import verify_dimension_gate as dimensions
import verify_world_content as content


def require(ok, message):
    if not ok:
        raise ValueError(message)


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def no_duplicates(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, f"Repeated JSON key {key}")
        result[key] = value
    return result


def read(path):
    require(path.is_file() and not path.is_symlink(), f"Missing or linked file: {path}")
    return json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=no_duplicates)


def emit(path, value):
    with path.open("x", encoding="utf-8", newline="\n") as output:
        output.write(value)


def read_plan(path):
    plan = read(path)
    require(set(plan) == {"schema", "targetModId", "minecraft", "forge", "targetSha256", "dependencySha256",
                          "expectedRegisteredItemIds", "expectations"}, "Unexpected item contract")
    require(plan["schema"] == "modporter.survival-support-pairs.v1"
            and plan["minecraft"] == "1.19.2" and plan["forge"] == "43.5.0", "Wrong profile")
    target = plan["targetModId"]
    require(re.fullmatch(r"[a-z][a-z0-9_]{1,63}", target)
            and target not in {"mpitem43", "minecraft", "forge"}, "Bad namespace")
    items = plan["expectedRegisteredItemIds"]
    roles = plan["expectations"]
    require(isinstance(roles, dict) and roles and sorted(roles) == items
            and all(content.ID.fullmatch(name) and name.startswith(target + ":") for name in roles),
            "Every source registry ID must carry one distinct effect")
    for name, role in roles.items():
        require(set(role) == {"placed", "charge"} and all(type(n) is int for n in role.values())
                and (role["placed"], role["charge"]) in {(0, 0), (2, 0), (2, 2)}, f"Unbound support role: {name}")
    require(any(role["placed"] == 2 for role in roles.values()), "No positive placement check")
    require(isinstance(plan["dependencySha256"], list), "Missing dependencies")
    jars = [plan["targetSha256"], *plan["dependencySha256"]]
    require(len(set(jars)) == len(jars) and all(re.fullmatch(r"[0-9a-f]{64}", sha) for sha in jars),
            "Every release file needs its own SHA-256 pin")
    return plan


def fingerprint(project):
    require(project.is_dir() and (project / "src/main").is_dir(), "Supply the original project, not the release jar")
    rows = {}
    for sub in ("src/main", "src/generated/resources", "build/resources/main"):
        home = project / sub
        if not home.exists():
            continue
        require(home.resolve(strict=True) == home, "Linked input directory")
        for file in sorted(home.rglob("*")):
            require(not file.is_symlink(), "Linked source")
            if file.is_file():
                rows[file.relative_to(project).as_posix()] = digest(file)
    require(any(name.startswith("src/main/") and name.endswith((".kt", ".java")) for name in rows),
            "Original sources required")
    return hashlib.sha256(json.dumps(rows, sort_keys=True, ensure_ascii=True).encode()).hexdigest()


def binding(args, nonce, directory):
    plan = read_plan(args.plan)
    role_jars = [args.candidate, *args.dependency, args.probe]
    hashes = [plan["targetSha256"], *plan["dependencySha256"], args.probe_sha256]
    require(re.fullmatch("[0-9a-f]{32}", nonce) and re.fullmatch("[0-9a-f]{64}", args.probe_sha256),
            "Bad observer binding or nonce")
    require(len(role_jars) == len(set(hashes)) == len(hashes), "Unexpected mod count")
    mapping = {}
    for src, expected in zip(role_jars, hashes):
        require(src.is_file() and not src.is_symlink() and digest(src) == expected, f"Changed JAR: {src.name}")
        require(re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9_+.-]*\.jar", src.name)
                and src.name.casefold() not in {s.casefold() for s in mapping}, "Unsafe or duplicate mod name")
        mapping[src.name] = expected
    with zipfile.ZipFile(args.probe) as jar:
        gate = jar.read("com/modporter/validation/item43/ItemInputGate.class")
        require(b"net/minecraft/client/KeyMapping" in gate and jar.testzip() is None, "Wrong client observer")
    require(not dimensions.dimension_ids([args.project, args.candidate]), "Requires the full dimension gate")
    source_hash = fingerprint(args.project)
    require(source_hash == args.source_sha256, "Project differs from the independently pinned source snapshot")
    modules = args.java_home / "lib/modules"
    require(modules.is_file(), "Use an installed Java 17 runtime")
    layout = "".join(mapping[name] + "  " + name + "\n" for name in sorted(mapping))
    return {"modules": digest(modules), "installed": hashlib.sha256(layout.encode("ascii")).hexdigest(),
            "schema": "modporter.item43.binding.v1", "nonce": nonce, "world": "mp-" + nonce,
            "root": str(directory), "manual": args.manual, "target": plan["targetModId"],
            "sha256": plan["targetSha256"], "mods": mapping, "planSha256": digest(args.plan),
            "observer": args.probe_sha256, "projectSha256": source_hash,
            "contract": dimensions.live_contract(), "verifierSha256": digest(Path(__file__))}


def flags(record):
    args = {"mode": "client", "manual": "true" if record["manual"] else "false"}
    args.update({key: record[key] for key in ("root", "world", "nonce", "target", "sha256",
                                             "planSha256", "observer", "modules", "installed")})
    return "".join('"-Dmodporter.probe.' + k + '=' + v.replace("\\", "\\\\") + '"\n' for k, v in args.items())


def prepare(args):
    nonce = secrets.token_hex(16)
    parent = args.parent.resolve(strict=True)
    root = parent / ("mp-item43-" + nonce)
    require(not any(c in str(root) for c in ('"', "\r", "\n", "\t", "%")), "Use a plain launch path")
    bound = binding(args, nonce, root)
    root.mkdir(mode=0o700)
    require(root.resolve(strict=True) == root, "Linked game root")
    mods = root / "mods"
    mods.mkdir()
    for src in [args.candidate, *args.dependency, args.probe]:
        dest = mods / src.name
        with src.open("rb") as origin, dest.open("xb") as copy:
            shutil.copyfileobj(origin, copy)
        require(digest(dest) == bound["mods"][src.name], "Mod changed during copy")
    with (root / "probe.json").open("xb") as file:
        file.write(args.plan.read_bytes())
    require(digest(root / "probe.json") == bound["planSha256"], "Plan changed during copy")
    emit(root / "owner-binding.json", json.dumps(bound, sort_keys=True, ensure_ascii=True))
    emit(root / "probe.jvmargs", flags(bound))
    emit(root / ".modporter-disposable", nonce)
    return {"root": str(root), "world": bound["world"], "jvmArgsFile": str(root / "probe.jvmargs"),
            "command": "/mpitem43 start", "manual": args.manual, "verificationPending": True}

CALLBACK = {"ATTACK_AIR": "ServerSwing", "ATTACK_BLOCK": "LeftClickBlock", "ATTACK_ENTITY": "AttackEntity",
            "USE_AIR": "RightClickItem", "USE_ENTITY": "EntityInteract", "USE_BLOCK": "RightClickBlock"}


def actions(path, bound, plan, coverage):
    """Check the native action trace, *in addition to* the shared content and dimension contract."""
    rows = []
    begun = False
    finished = False
    with path.open(encoding="utf-8-sig", errors="strict") as log:
        for line in log:
            line = content.ANSI.sub("", line).rstrip()
            if begun and not finished:
                require(not content.ERROR.search(line), "Client or integrated-server failure during action trace")
            if "[Item43] " in line:
                require(not finished and line.count("[Item43] ") == 1, "Duplicate or post-completion action")
                row = line.split("[Item43] ", 1)[1].split(" ")
                require(row and row[0] != "FAIL", "Native observer rejected this trial")
                rows.append(row)
                begun = True
                finished = row[0] == "END"
    require(finished, "No complete action trace")
    seq = iter(rows)

    def take(kind, size):
        row = next(seq, [])
        require(len(row) == size and row[0] == kind, f"Out-of-order or malformed {kind}")
        return row[1:]

    def source(item, action):
        observed = take("INPUT", 5)
        modes = {"keyboard", "mouse"} if bound["manual"] else {"queued"}
        require(observed[:3] == [bound["nonce"], item, action] and observed[3] in modes, "Wrong input mode")

    start = take("START", 12)
    who = coverage["player"]
    nonce = bound["nonce"]
    require(start[:4] == [nonce, bound["sha256"], who, "manual" if bound["manual"] else "queued"]
            and start[7:] == [bound["planSha256"], bound["observer"], bound["modules"], bound["installed"]], "Foreign launch or harness")
    x, y, z = map(int, start[4:7])
    require(y == 147 and x % 16 == 7 and z % 16 == 8, "Foreign support plane")
    seen = {str(uuid.UUID(who))}
    serials = set()
    last = -1
    for item, effect in plan["expectations"].items():
        sample = coverage["observations"]["ITEM/" + item]
        require(take("ISSUE", 7) == [nonce, item, "DROP", "MISS", "-", "0/0/0"], "Unbound physical drop")
        source(item, "DROP")
        ground = take("GROUND", 7)
        require(ground[:3] == [nonce, item, sample["uuid"]] and str(uuid.UUID(ground[2])) not in seen and
                ground[4] == str(sample["serverTicks"]) and int(ground[4]) >= 10 and int(ground[5]) > 0,
                "Client/server do not confirm one grounded item")
        seen.add(str(uuid.UUID(ground[2])))
        require(int(ground[3]) > 0 and int(ground[3]) not in serials, "Reused network ID")
        serials.add(int(ground[3]))
        for action in content.INPUTS:
            effectful = action == "USE_BLOCK"
            hit = action.split("_")[1]
            initial = "0/3/0" if effectful else "0/0/0"
            after = (f'{effect["placed"]}/{3-effect["placed"]}/{effect["charge"]}' if effectful else initial)
            dispatch = take("ISSUE", 7)
            require(dispatch[:4] == [nonce, item, action, "MISS" if hit == "AIR" else hit]
                    and dispatch[5] == initial, "Wrong crosshair or initial inventory")
            subject = dispatch[4]
            if hit == "ENTITY":
                require(str(uuid.UUID(subject)) == subject and subject not in seen, "Shared interaction entity")
                seen.add(subject)
            else:
                require(subject == "-", "Unexpected entity on a miss or block use")
            source(item, action)
            server = take("SERVER", 11)
            require(server[:6] == [nonce, item, action, CALLBACK[action], initial, after]
                    and server[-2:] == [who, subject], "Server callback or item effect disagrees")
            tick, confirmed = map(int, server[6:8])
            require(tick > last and tick + 5 <= confirmed, "Overlapping or premature server readback")
            last = confirmed
            client = take("CLIENT", 8)
            require(client == [nonce, item, action, CALLBACK[action], after, str(confirmed), who],
                    "Unsynchronized client inventory or placement")
    require(take("END", 4) == [nonce, who, str(len(plan["expectations"]))] and next(seq, None) is None,
            "Missing or duplicate end of action run")
    return rows


def verify(args):
    root = args.root.resolve(strict=True)
    require(root == args.root.absolute() and root.is_dir(), "Use the original one-use game root")
    claims = read(root / "owner-binding.json")
    nonce = claims["nonce"]
    require(root.name == "mp-item43-" + nonce, "Wrong disposable folder")
    require(claims == binding(args, nonce, root), "Prepared and current independent inputs differ")
    for name in (".probe-started", ".modporter-disposable"):
        require((root / name).read_bytes() == nonce.encode("ascii"), "Missing owner launch binding")
    require((root / "probe.jvmargs").read_bytes() == flags(claims).encode(), "Changed JVM arguments")
    require(digest(root / "probe.json") == claims["planSha256"], "Changed plan")
    require({path.name: digest(path) for path in (root / "mods").iterdir()
             if path.resolve(strict=True) == path} == claims["mods"]
            and len(list((root / "mods").iterdir())) == len(claims["mods"]), "Changed installed mods")
    world = root / "saves" / claims["world"]
    require(world.resolve(strict=True) == world and (world / "level.dat").is_file(), "No saved disposable world")
    plan = read_plan(args.plan)
    harness = read(root / "probe-native.json")
    for key, expected in (("nonce", nonce), ("manual", args.manual), ("targetSha256", claims["sha256"]),
                          ("observer", claims["observer"]), ("planSha256", claims["planSha256"]),
                          ("installed", claims["installed"]), ("modules", claims["modules"])):
        require(type(harness.get(key)) is type(expected) and harness[key] == expected, f"Bad native binding: {key}")
    logs = [args.console.resolve(strict=True), root / "logs/latest.log"]
    require(not logs[0].samefile(logs[1]) and digest(logs[0]) != digest(logs[1]),
            "Provide separate native launcher output and game logs")
    report = dimensions.verify(logs, inputs=[args.project, args.candidate], harness=harness,
                               manifest=plan, namespace=claims["target"])
    coverage = report["worldContent"]
    require(report["expectedDimensions"] == report["runtime"]["dimensions"] == []
            and coverage["inventory"] == {"ITEM": plan["expectedRegisteredItemIds"], "BLOCK": [], "MOB": []},
            "This narrower observer cannot attest other content or dimensions")
    first, second = (actions(log, claims, plan, coverage) for log in logs)
    require(first == second, "Launcher trace disagrees with game action trace")
    return {"passed": True, "scope": "integrated-client-item-actions", "wholeModStrict": False,
            "inputMode": "manual" if args.manual else "queued", "binding": claims, "dimensions": report,
            "supportEffect": plan["expectations"], "actionRows": first, "logs": list(map(digest, logs)),
            "levelHash": digest(world / "level.dat"), "native": digest(root / "probe-native.json")}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    modes = parser.add_subparsers(dest="mode", required=True)
    modes.add_parser("source-digest").add_argument("--project", type=Path, required=True)
    for mode in ("prepare", "verify"):
        cli = modes.add_parser(mode)
        for name in ("project", "candidate", "probe", "plan"):
            cli.add_argument("--" + name, type=Path, required=True)
        cli.add_argument("--dependency", type=Path, action="append", default=[])
        cli.add_argument("--probe-sha256", required=True)
        cli.add_argument("--source-sha256", required=True)
        cli.add_argument("--java-home", type=Path, required=True)
        cli.add_argument("--manual", action="store_true", help="require manual attack/use/drop instead of queued keys")
        for name in (("parent",) if mode == "prepare" else ("root", "console")):
            cli.add_argument("--" + name, type=Path, required=True)
    args = parser.parse_args()
    try:
        args.project = args.project.resolve(strict=True)
        if args.mode == "source-digest":
            print(fingerprint(args.project))
            return
        result = prepare(args) if args.mode == "prepare" else verify(args)
    except (ValueError, TypeError, KeyError, OSError, zipfile.BadZipFile) as exc:
        parser.error(str(exc))
    print(json.dumps(result, sort_keys=True, ensure_ascii=True, indent=2))


if __name__ == "__main__":
    main()
