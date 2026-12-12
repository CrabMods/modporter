#!/usr/bin/env python3
"""Opt-in offline check of one trusted independent Fabric H1 archive.

Executes a reviewed mod's Mixin plugins using Knot.init in a fresh directory,
NOT GameProvider.launch. This is not a sandbox or a runtime acceptance test.
"""
from __future__ import annotations

import argparse
from collections import Counter
from io import BytesIO
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import zipfile

from fabric.artifact import _read_artifact
from fabric.qualified_h1 import Compiler, MAX_PROFILE, TOOLS, checked_bytes
from fabric.route import Entry, HASH, MOD_ID, Refused, digest, json_object, render_json, require
import fabric_independent_h1 as build
from fabric_port import publish

HERE = Path(__file__).resolve()
FOLDER = HERE.parent / "fabric/independent"
READER = FOLDER / "ReadWeave.java"
DRIVER = FOLDER / "KnotClientProbe.java"
KIND = "fabric-independent-client-weave.v1"
LABEL = "CLIENT_MIXIN_EXPORTS_ONLY"
RECORD = "weave.json"
FLAGS = {**build.PROTECTED, "provider_launch": "NOT_RUN",
         "dedicated_server": "NOT_RUN", "behavior_acceptance": "NOT_TESTED"}
GAME = "9dbc7b0e9043960039fe77193f5a51a1d159103c1fb1ceabc079cd3b6cc3a4e0"
CONFIG = re.compile(r"[A-Za-z0-9_][A-Za-z0-9_.-]{0,110}\.properties")
BINARY = re.compile(r"[a-zA-Z_$][a-zA-Z0-9_$]*(?:\.[a-zA-Z_$][a-zA-Z0-9_$]*)*")
OWNER = re.compile(r"net/minecraft/class_[0-9]+(?:\$class_[0-9]+)*")
LIMIT = 2 * 1024**2


def config_bytes(document):
    """Only literal booleans in already-reviewed isolated, flat files."""
    require(set(document) == {"kind","archive_sha256","configuration","observed_config_sha256"}
            and document["kind"] == KIND and isinstance(document["archive_sha256"], str)
            and HASH.fullmatch(document["archive_sha256"]), "wrong client profile or archive")
    enabled, observed = document["configuration"], document["observed_config_sha256"]
    require(type(enabled) is dict and type(observed) is dict and len(observed) <= 32
            and enabled.keys() <= observed.keys() and len({k.lower() for k in observed}) == len(observed)
            and all(CONFIG.fullmatch(k) and ".." not in k and isinstance(h,str) and HASH.fullmatch(h)
                    for k,h in observed.items()), "invalid or unbound configuration")
    files = {}
    for name, options in enabled.items():
        require(type(options) is dict and 1 <= len(options) <= 128 and
                all(re.fullmatch(r"[A-Za-z_][A-Za-z0-9_.-]{0,110}", key)
                    and type(v) is bool for key,v in options.items()), "only explicit boolean properties")
        files[name] = "".join(f"{k}={str(v).lower()}\n" for k,v in sorted(options.items())).encode()
    return files


def mixin_plan(archive, measurements):
    with zipfile.ZipFile(BytesIO(archive)) as jar:
        members = set(jar.namelist())
        require(len(members) == len(jar.infolist()) == measurements["archive_entries"] and
                all(f.file_size < 8*1024**2 and not f.flag_bits & 1 for f in jar.infolist()) and
                sum(f.file_size for f in jar.infolist()) < 128*1024**2 and
                not any(p.lower().endswith(".jar") for p in members), "ambiguous or nested archive")
        metadata = json_object(jar.read("fabric.mod.json"), "independent metadata")
        mod, version = metadata["id"], metadata["version"]
        require(not any(p.startswith(("META-INF/services/", "META-INF/versions/")) for p in members),
                "unsupported service or multi-release archive")
        require(MOD_ID.fullmatch(mod) and build.VERSION.fullmatch(version)
                and mod not in {"minecraft","java","mixinextras","fabricloader"}
                and metadata.get("environment","*") in ("client","*")
                and metadata["depends"]["minecraft"] == "1.21.1" and
                not {"entrypoints","jars","languageAdapters","accessWidener","initializers","initializer"}
                .intersection(metadata), "unsupported launch hooks or client")
        configs = metadata["mixins"]
        require(type(configs) is list and 0 < len(configs) <= 128 and len(set(configs)) == len(configs)
                and all(re.fullmatch(r"[A-Za-z0-9_$.+-]+\.mixin\.json", path) for path in configs),
                "missing or ambiguous client mixin configuration")
        active, refmaps = [], set()
        for path in configs:
            doc = json_object(jar.read(path), "active configuration")
            package = doc["package"]
            require(BINARY.fullmatch(package) and doc["required"] is True and
                    doc.get("injectors") == {"defaultRequire":1} and
                    type(doc["injectors"]["defaultRequire"]) is int and
                    not doc.get("server") and "priority" not in doc and "mixinPriority" not in doc,
                    "unexpected Mixin defaults or side")
            refmaps.add(doc["refmap"])
            plugin = doc.get("plugin")
            if plugin is not None:
                require(BINARY.fullmatch(plugin) and plugin.replace(".","/")+".class" in members,
                        "unowned mixin plugin")
            total = len(active)
            for role in ("mixins","client"):
                ls = doc.get(role, [])
                require(type(ls) is list, "invalid Mixin list")
                for simple in ls:
                    require(BINARY.fullmatch(simple), "invalid Mixin identity")
                    owner = (package+"."+simple).replace(".","/")
                    require(owner+".class" in members, "missing Mixin class")
                    active.append(owner)
            require(len(active)>total, "configuration has no client-applicable Mixin")
        require(0 < len(active) == len(set(active)) == measurements["mixin_owners"] <= 256 and
                len(refmaps) == 1, "ambiguous scope, owner or refmap")
        raw = jar.read(refmaps.pop())
        require(digest(raw) == measurements["ap"]["refmap_sha256"], "AP refmap changed")
        refmap = json_object(raw, "actual AP refmap")
        refs = refmap["mappings"]
        require(set(refmap)=={"mappings","data"} and refmap["data"]=={"named:intermediary":refs}
                and type(refs) is dict and refs.keys() <= set(active) and
                len(refs) == measurements["ap"]["refmap_owners"] and
                all(type(v) is dict and all(isinstance(x,str) for x in v.values()) for v in refs.values()),
                "AP namespaces or ownership differ")
    return mod, version, {"mixins":active, "mappings":refs}


def source_args(args):
    # Require a successful, independently trusted materialization. No build
    # substitution here: use the existing CLI's full revalidation and reuse.
    options = {key:getattr(args,key) for key in ("src","projected","lock","projection","intent","profile","toolchain")}
    options.update({"trusted_"+k+"_sha256":getattr(args,"trusted_"+k+"_sha256")
                    for k in ("projection","profile","intent","toolchain")})
    return argparse.Namespace(**options, out=args.build, reuse_receipt_sha256=args.trusted_build_sha256)


def inspect_input(args):
    require(args.allow_reviewed_knot_code, "explicit permission to execute reviewed mod and Mixin code required")
    require(HASH.fullmatch(args.trusted_build_sha256), "a pinned existing independent build is mandatory")
    report = build.run(source_args(args))
    require(report["mode"]=="REUSED_EXACT_EVIDENCE" and all(report[k]==v for k,v in build.PROTECTED.items()),
            "expected a verified independent build, not a primary receipt")
    build_raw = checked_bytes(args.build/build.RECORD, args.trusted_build_sha256, args.src, MAX_PROFILE)
    receipt = json_object(build_raw, "build")
    data = report["archive"]
    archive = checked_bytes(args.build/data["name"], data["sha256"], args.src, 64*1024**2)
    run_profile = checked_bytes(args.client_profile, args.trusted_client_profile_sha256, args.src, MAX_PROFILE)
    profile = json_object(run_profile, "client profile")
    files = config_bytes(profile)
    require(profile["archive_sha256"]==data["sha256"], "client projection for different archive")
    info = mixin_plan(archive,receipt["measurements"])
    identity = {"kind":KIND, "scope":FLAGS, "build_sha256":digest(build_raw),
                "build_inputs_sha256":report["inputs_sha256"], "archive_sha256":digest(archive),
                "client_profile_sha256":digest(run_profile),"game_contents_sha256":GAME,
                "code_sha256":{p.name:digest(p.read_bytes()) for p in (HERE, READER, DRIVER)},
                "plan_sha256":digest(render_json(info[2]))}
    return identity, files, profile["observed_config_sha256"], archive, data["name"], info

def runtime_paths(args, work):
    profile = json_object(checked_bytes(args.profile,args.trusted_profile_sha256,args.src,MAX_PROFILE),"pinned libraries")
    toolchain = json_object(checked_bytes(args.toolchain,args.trusted_toolchain_sha256,args.src,MAX_PROFILE),"toolchain")
    # Reuse the same physical snapshot and loader installer checks as the build.
    paths, _, _, _, cp, _ = build.dependencies(args.src, work, profile, toolchain)
    libraries = cp[1:]  # never put the named development Minecraft JAR on Knot's classpath
    by_hash = {p.stem:p for p in libraries}
    require(set(TOOLS)<=by_hash.keys(), "reviewed ASM, Gson and annotations must be runtime libraries")
    # Deny transitive mod discovery by class path, including a second game
    # provider. This does not turn executing untrusted mods into a safe action.
    for path in libraries:
        if path.stem==build.LOADER:
            continue
        with zipfile.ZipFile(path) as jar:
            require(not {"fabric.mod.json","quilt.mod.json",
                         "META-INF/services/net.fabricmc.loader.impl.game.GameProvider"}.intersection(jar.namelist()),
                    "unexpected extra runtime mod/provider")
    return build.Runner(work, paths), libraries, tuple(by_hash[h] for h in TOOLS)


def verify_game(game):
    # Loader remap ZIP entry times/order can vary. Check the entire uncompressed
    # name->digest table against independently recorded outputs for the pinned
    # 1.21.1 client, intermediary v2 and Loader 0.18.4.
    require(game.resolve(strict=True)==game and 0<game.stat().st_size<=64*1024**2,
            "missing private loader remap")
    with zipfile.ZipFile(game) as jar:
        rows = jar.infolist()
        require(len(rows)==len(set(jar.namelist()))<=48000
                and sum(r.file_size for r in rows) < 256*1024**2
                and all(r.file_size<16*1024**2 and not (r.flag_bits&1) for r in rows), "invalid remapped client")
        index = {r.filename:digest(jar.read(r)) for r in rows if not r.is_dir()}
    require(digest(render_json(index))==GAME, "unreviewed game contents")


def verify_config(directory, expected, requested):
    require(directory.resolve(strict=True)==directory and directory.is_dir()
            and {p.name for p in directory.iterdir()} == set(expected), "effective config file set changed")
    for name,pin in expected.items():
        path = directory/name
        require(path.resolve(strict=True)==path, "linked effective config file")
        current = _read_artifact(path, MAX_PROFILE)
        require(digest(current)==pin, "effective config changed: "+name)
        # Refuse properties escaping, continuation and duplicate-key ambiguity.
        values = {}
        for line in current.decode("ascii").splitlines():
            if line.lstrip().startswith(("#","!")) or not line.strip():
                continue
            match = re.fullmatch(r"[ \t]*([A-Za-z_][A-Za-z0-9_.-]{0,110})[ \t]*=[ \t]*(true|false)[ \t]*", line)
            require(match and match[1] not in values, "unsupported or duplicate effective property")
            values[match[1]] = match[2]
        for row in requested.get(name,b"").decode("ascii").splitlines():
            key,value = row.split("=",1)
            require(values.get(key)==value, "requested option not effective: "+key)


def verifier_digest(folder, tools):
    require(folder.is_dir() and folder.resolve(strict=True)==folder, "linked verifier directory")
    entries = {}
    for p in folder.iterdir():
        require(p.name.endswith(".class") and p.resolve(strict=True)==p,"unexpected verifier output")
        entries[p.name] = digest(_read_artifact(p, 2*1024**2))
    for p in tools:
        require(p.resolve(strict=True)==p and digest(_read_artifact(p, 8*1024**2))==p.stem,
                "client changed verifier dependency")
    require("ReadWeave.class" in entries,"missing verifier")
    return entries


def observed_tree(folder, targets, mixins):
    require(folder.resolve(strict=True)==folder and folder.is_dir(),"unexpected client export tree")
    expected = {n+".class" for n in targets}
    allowed = expected | {n+".class" for n in mixins}
    found = {}
    for p in folder.rglob("*"):
        require(not p.is_symlink() and p.resolve(strict=True)==p,"linked export")
        if p.is_dir():
            continue
        name=p.relative_to(folder).as_posix()
        require(name in allowed,"unexpected additional export: "+name)
        found[name]=digest(_read_artifact(p,4*1024**2))
    require(expected<=found.keys(), "missing transformed game target")
    return found


def summarize(rows, active, owners):
    require([r["mixin"] for r in rows]==active and [r["owner"] for r in rows]==owners
            and len(set(owners))==len(owners)==len(active)>0 and all(OWNER.fullmatch(o) for o in owners),
            "missing, ambiguous or reordered weave proof")
    roles=Counter()
    calls=0
    absent=set()
    for row in rows:
        methods=row["methods"]
        require(methods and len({m["member"] for m in methods})==len(methods),
                "missing or duplicate Mixin member")
        for m in methods:
            role=m["role"]
            roles[role]+=1
            if role.startswith("injection/"):
                method=m["placement"]
                require(method["hits"] and len(set(method["hits"]))==len(method["hits"]),
                        "unproven injection handler")
                calls+=len(method["hits"])
                absent.update(method["absentAliases"])
    return {"owners":len(rows),"methods":sum(roles.values()),"roles":dict(roles),
            "fields":sum(len(r["fields"]) for r in rows),"actual_calls":calls,
            "absent_nonremapped_aliases":sorted(absent)}


def verify_log(log, owners):
    markers=[s for s in log.splitlines() if s.startswith("MODPORTER_KNOT_")]
    require(markers==["MODPORTER_KNOT_LOAD "+o for o in owners]+[f"MODPORTER_KNOT_END {len(owners)}"] and
            not re.search(r"(?im)\b(?:ERROR|FATAL|SEVERE)\b",log), "unexpected client load outcome")


def perform(args, work, initial, files, expected, raw, name, info):
    mod, version, plan = info
    runner, libraries, tools=runtime_paths(args,work)
    source=work/"sources"
    source.mkdir()
    for item in (READER,DRIVER):
        body=item.read_bytes()
        require(digest(body)==initial["code_sha256"][item.name],"changed verifier")
        (source/item.name).write_bytes(body)
    code, driver = work/"verifier", work/"driver"
    loader = next(p for p in libraries if p.stem==build.LOADER)
    for dest, main, cp in ((code, READER, tools), (driver, DRIVER, [loader])):
        dest.mkdir()
        runner.run("javac","--release","21","-proc:none","-implicit:none","-Xlint:all","-Werror","-encoding","UTF-8",
                   "-sourcepath",runner.empty,"-processorpath",runner.empty,"-cp",Compiler.path(cp),
                   "-d",dest,source/main.name)
    inspector = verifier_digest(code, tools)
    config=work/"config"
    config.mkdir()
    for path, contents in files.items():
        (config/path).write_bytes(contents)
    mods=work/"mods"
    mods.mkdir()
    jar=mods/name
    jar.write_bytes(raw)
    proof=work/"plan.json"
    proof.write_bytes(render_json(plan))
    owners_file=work/"owners.txt"
    check_cmd=["-Xmx384m","-cp",Compiler.path([code,*tools]),"ReadWeave",jar,proof]
    owners=runner.run("java",*check_cmd).splitlines()
    require(0 < len(owners)==len(set(owners))==len(plan["mixins"]) and all(OWNER.fullmatch(s) for s in owners),
            "unresolved client owner")
    owners_file.write_text("\n".join(owners)+"\n", encoding="utf-8")
    game=runner.tools["client"]
    cp=Compiler.path([driver,runner.tools["intermediary"],*libraries,game])
    log=runner.run("java","-Xmx920m","-XX:ActiveProcessorCount=2","-Djava.awt.headless=true",
                   "-Duser.home="+str(work),"-Djava.io.tmpdir="+str(work),
                   "-Dfabric.gameJarPath.client="+str(game),"-Dmixin.debug.export=true",
                   "-Dmixin.debug.export.decompile=false","-Dmixin.debug.countInjections=true",
                   "-Dmixin.debug.verify=true","-cp",cp,"KnotClientProbe",jar,mod,version,owners_file)
    verify_log(log, owners)
    require(len(log.encode())<LIMIT and {p.name for p in mods.iterdir()}=={name} and
            jar.resolve(strict=True)==jar and _read_artifact(jar,len(raw))==raw and
            _read_artifact(proof, LIMIT)==render_json(plan),"probe inputs changed")
    verify_config(config, expected, files)
    require(inspector==verifier_digest(code, tools), "verifier changed while executing plugins")
    pristine=work/".fabric/remappedJars/minecraft-1.21.1-0.18.4/client-intermediary.jar"
    verify_game(pristine)
    folder=work/".mixin.out/class"
    exported=observed_tree(folder,owners,plan["mixins"])
    observed=runner.run("java",*check_cmd,pristine,folder)
    require(inspector==verifier_digest(code, tools), "verifier changed during inspection")
    require(len(observed.encode())<LIMIT,"oversized weave proof")
    rows=[json_object(s.encode(),"observed owner") for s in observed.splitlines()]
    totals=summarize(rows,plan["mixins"],owners)
    require(observed_tree(folder,owners,plan["mixins"])==exported,"unstable exports")
    return {"inspector_sha256":inspector,"observed":rows,"totals":totals,"exported_sha256":exported,
            "config_sha256":expected,"loaded_mod":mod,"version":version},log.encode()

def reuse(folder, trusted, fingerprint, archive, info, expected):
    mod, version, plan = info
    active = plan['mixins']
    require(folder.is_dir() and {p.name for p in folder.iterdir()}=={RECORD,"knot.log"},
            "unexpected previous weave layout")
    raw=checked_bytes(folder/RECORD,trusted,archive,LIMIT)
    report=json_object(raw, "weave receipt")
    require(report["kind"]==KIND and report["status"]==LABEL and report["inputs_sha256"]==fingerprint
            and digest(render_json(report["inputs"]))==fingerprint and report["config_sha256"]==expected
            and all(report[k]==v for k,v in FLAGS.items()), "stale or mismatched weave receipt")
    rows=report["observed"]
    owners=[r["owner"] for r in rows]
    exports = report["exported_sha256"]
    inspector = report["inspector_sha256"]
    require(report["loaded_mod"]==mod and report["version"]==version
            and report["totals"]==summarize(rows,active,owners)
            and {x+".class" for x in owners} <= exports.keys() <= {x+".class" for x in owners+active}
            and "ReadWeave.class" in inspector and all(HASH.fullmatch(x) for x in inspector.values())
            and all(HASH.fullmatch(x) for x in exports.values()), "partial weave report")
    log = checked_bytes(folder/"knot.log",report["log_sha256"],archive,LIMIT)
    verify_log(log.decode("utf-8"), owners)
    return report["totals"]


def run(args):
    for key in ("src","projected","lock","build","profile","toolchain","intent","projection","client_profile","out"):
        setattr(args,key,getattr(args,key).absolute())
    protected=(args.src,args.projected,args.build)
    folder=args.out
    controls=(args.lock,args.profile,args.projection,args.toolchain,args.intent,args.client_profile)
    require(folder.parent.resolve(strict=True)==folder.parent and not folder.is_symlink() and
            not any(folder.is_relative_to(p) or p.is_relative_to(folder) for p in protected) and
            not any(c.is_relative_to(folder) or any(c.is_relative_to(p) for p in protected) for c in controls), "unowned paths or mixed control files")
    require(args.reuse_weave_sha256 is None or HASH.fullmatch(args.reuse_weave_sha256), "invalid reuse pin")
    identity,files,expected,raw,name,info=inspect_input(args)
    fingerprint=digest(render_json(identity))
    pin=args.reuse_weave_sha256
    mode="REUSED_EXACT_WEAVE" if pin else "OBSERVED_CLIENT_WEAVE"
    if pin:
        totals=reuse(folder,pin,fingerprint,args.build,info,expected)
    else:
        require(not folder.exists(),"provide a fresh output path or an exact existing weave receipt pin")
        with tempfile.TemporaryDirectory(prefix="modporter-knot-") as path:
            work=Path(path).resolve()
            require(not any(work.is_relative_to(p) for p in (*protected,folder)), "temporary project overlap")
            result,log=perform(args,work,identity,files,expected,raw,name,info)
        # The mod ran code: confirm source, input, controls and producer still
        # match. As at entry this reuses the independent build, never javac/AP.
        require(inspect_input(args)[0]==identity,"inputs changed during probe")
        report={"kind":KIND,"status":LABEL,**FLAGS,"inputs":identity,"inputs_sha256":fingerprint,
                "log_sha256":digest(log),**result}
        written=render_json(report)
        require(len(written)<=LIMIT, "oversized weave record")
        publish(folder,protected,{".":{RECORD:Entry(written,0o644),"knot.log":Entry(log,0o644)}})
        pin,totals=digest(written),result["totals"]
    return {"mode":mode,"status":LABEL,"receipt_sha256":pin,"archive_sha256":identity["archive_sha256"],
            "totals":totals,**FLAGS}


def main(argv=None):
    parser=argparse.ArgumentParser(description=__doc__,allow_abbrev=False)
    for field in ("src","projected","lock","out"):
        parser.add_argument("--"+field,type=Path,required=True)
    for field in ("build","profile","projection","toolchain","intent","client-profile"):
        parser.add_argument("--"+field,type=Path,required=True)
        parser.add_argument("--trusted-"+field+"-sha256",required=True)
    parser.add_argument("--allow-reviewed-knot-code",action="store_true")
    parser.add_argument("--reuse-weave-sha256")
    try:
        sys.stdout.buffer.write(render_json(run(parser.parse_args(argv))))
        return 0
    except (Refused, OSError, ValueError, TypeError, KeyError, AttributeError, IndexError, StopIteration,
            subprocess.TimeoutExpired, zipfile.BadZipFile, RecursionError) as ex:
        print("Independent client weave refused:",ex,file=sys.stderr)
        return 2


if __name__=="__main__":
    sys.exit(main())
