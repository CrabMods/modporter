"""Run a test-only Forge 1.12.2 control through an owner-provided launch adapter, never a migration command."""
import argparse
import json
import os
from pathlib import Path
import shutil
import subprocess
import uuid

import hidden_desktop
import verify_forge1122_world as reader


def configured_profile(path, role, root, jvm):
    """A trusted launcher executable, not a shell command. Authentication stays with its owner."""
    profile = json.loads(path.read_text(encoding="utf-8-sig"))
    reader.require(profile["version"] == "1.12.2-14.23.5.2860" and profile["role"] == role,
                   "The launch profile must match the requested runtime and role")
    program = Path(profile["program"]).resolve(strict=True)
    reader.require(reader.sha(program) == profile["sha256"] and program.suffix.lower() not in (".cmd", ".bat"),
                   "Profile executable changed or is a shell script")
    files = [Path(row["path"]).resolve(strict=True) for row in profile["inputs"]]
    hashes = [reader.sha(p) for p in files]
    reader.require(len(files) == len(set(files)) and hashes == [row["sha256"] for row in profile["inputs"]]
                   and "cd3fbf85d7ca744507fd6a37a41b90122d43e616a4f8962332b1b658655e8a64" in hashes,
                   "The runtime must include the pinned Forge universal")
    if role == "dedicated":
        reader.require(program.stem.lower() == "java" and
                       "fe1f9274e6dad9191bf6e6e8e36ee6ebc737f373603df0946aafcded0d53167e" in hashes,
                       "Expected Java 8 and an original 1.12.2 dedicated classpath")
        # ServerLaunchWrapper also checks its local Maven bootstrap installation.
        maven = [p for p in files if p.name == "maven-artifact-3.5.3.jar"]
        reader.require(len(maven) == 1, "Expected one Maven bootstrap jar")
        destination = root / "libraries/org/apache/maven/maven-artifact/3.5.3" / maven[0].name
        destination.parent.mkdir(parents=True)
        shutil.copyfile(maven[0], destination)
        reader.require(reader.sha(destination) == reader.sha(maven[0]), "Failed to install Maven bootstrap")
        argv = ["-Xms160m", "-Xmx1024m", "-Djava.awt.headless=true", "-Duser.home=" + str(root),
                "-Djava.io.tmpdir=" + str(root), "-Dfile.encoding=UTF-8",
                "-Dlog4j2.formatMsgNoLookups=true",
                "-Dforge.disableVersionCheck=true", *jvm, "-cp", os.pathsep.join(map(str, files)),
                "net.minecraftforge.fml.relauncher.ServerLaunchWrapper", "nogui"]
    else:
        # The installed owner launcher supplies the authenticated game session. It must relay both
        # child streams and wait for the foreground client; never put credentials into this profile.
        words = profile["arguments"]
        reader.require(isinstance(words, list) and all(type(word) is str for word in words) and
                       words.count("{gameDir}") == 1 and words.count("{jvmArgs}") == 1,
                       "Expected an explicit fresh gameDir and one JVM-argument expansion")
        argv = []
        for word in words:
            if word == "{jvmArgs}":
                argv.extend(jvm)
            else:
                argv.append(str(root) if word == "{gameDir}" else word)
    return [str(program), *argv], {program: profile["sha256"], **dict(zip(files, hashes))}


def runtime_inputs(args, role, adapter, jars, before):
    """Private, same-root revalidation. Matching one artifact alone never skips the readers."""
    import platform
    import verify_world_content as content
    if args.profile:
        profile = json.loads(adapter.read_text(encoding="utf-8-sig"))
        program = Path(profile["program"]).resolve(strict=True)
        reader.require(reader.sha(program) == profile["sha256"], "Launcher changed")
        before[program] = profile["sha256"]
        for row in profile["inputs"]:
            path = Path(row["path"]).resolve(strict=True)
            reader.require(reader.sha(path) == row["sha256"], "Launcher dependency changed")
            before[path] = row["sha256"]
        for row in profile.get("hostInputs", []):
            path = Path(row["path"]).resolve(strict=True)
            reader.require(reader.sha(path) == row["sha256"], "Changed launcher/platform input")
            before[path] = row["sha256"]
    if role == "dedicated":
        eula = args.eula.resolve(strict=True)
        before[eula] = reader.sha(eula)
    scripts = [
        Path(__file__).resolve(),
        Path(reader.__file__).resolve(),
        Path(content.__file__).resolve(),
        Path(hidden_desktop.__file__).resolve(),
    ]
    before.update({file: reader.sha(file) for file in scripts})
    record = dict(role=role, namespace=args.namespace, executable=platform.python_version(),
                  platform=platform.platform(), profile=bool(args.profile), adapter=str(adapter),
                  jars=[str(p) for p in jars], inputs={str(p):value for p,value in before.items()},
                  allowEmpty=bool(getattr(args, "allow_empty", False)),
                  allowEmptyBlocks=bool(getattr(args, "allow_empty_blocks", False)))
    sneak_placed = sorted(set((getattr(args, "sneak_placed_blocks", None) or ())))
    if sneak_placed:
        record["sneakPlacedBlocks"] = sneak_placed
    support_blocks = getattr(args, "support_blocks", None) or {}
    if support_blocks:
        record["supportBlocks"] = dict(sorted(support_blocks.items()))
    block_item_nbt = getattr(args, "block_item_nbt", None) or {}
    if block_item_nbt:
        record["blockItemNbt"] = dict(sorted(block_item_nbt.items()))
    unplaceable_blocks = sorted(set((getattr(args, "unplaceable_blocks", None) or ())))
    if unplaceable_blocks:
        record["unplaceableBlocks"] = unplaceable_blocks
    if role == "integrated":
        import verify_dimension_gate as dimensions
        record["worldContract"] = dimensions.live_contract()
        canceled = sorted(set((getattr(args, "canceled_drops", None) or ())))
        if canceled:
            record["canceledDrops"] = canceled
        self_clearing = sorted(set((getattr(args, "self_clearing_items", None) or ())))
        if self_clearing:
            record["selfClearingItems"] = self_clearing
        self_despawning = sorted(set((getattr(args, "self_despawning_mobs", None) or ())))
        if self_despawning:
            record["selfDespawningMobs"] = self_despawning
        mob_nbt = getattr(args, "mob_nbt", None) or {}
        if mob_nbt:
            record["mobNbt"] = dict(sorted(mob_nbt.items()))
        inherited_digest = getattr(args, "inherited_assets_digest", None)
        if inherited_digest:
            record["inheritedAssetsDigest"] = inherited_digest
        dep_digests = getattr(args, "dependency_inherited_assets_digests", None)
        if dep_digests:
            record["dependencyInheritedAssetsDigests"] = dep_digests
    return record


def prepare_silent_client_config(root: Path) -> None:
    """Disable splash window, mute all sound channels, and lock windowed/unpaused options."""
    config_dir = root / "config"
    config_dir.mkdir(parents=True, exist_ok=True)
    (config_dir / "splash.properties").write_text("enabled=false\n", encoding="ascii")
    (root / "options.txt").write_text(
        "\n".join(
            [
                "soundCategory_master:0.0",
                "soundCategory_music:0.0",
                "soundCategory_record:0.0",
                "soundCategory_weather:0.0",
                "soundCategory_block:0.0",
                "soundCategory_hostile:0.0",
                "soundCategory_neutral:0.0",
                "soundCategory_player:0.0",
                "soundCategory_ambient:0.0",
                "soundCategory_voice:0.0",
                "narrator:0",
                "pauseOnLostFocus:false",
                "fullscreen:false",
                "maxFps:60",
            ]
        )
        + "\n",
        encoding="utf-8",
    )


def recheck(root, role, namespace, candidate, probe, manifest, lock):
    """Do not silently replace a partial or stale run, and never execute the game on a hit."""
    reader.require((root / "inputs.json").is_file() and
                   json.loads((root / "inputs.json").read_bytes()) == lock, "Evidence inputs differ; use a new root")
    process = json.loads((root / "process.json").read_bytes())
    session = process["session"]
    reader.require(reader.sha(root / "inputs.json") == process["inputsSha256"] and
                   process["adapterSha256"] == lock["inputs"][lock["adapter"]], "Unbound runtime inputs")
    reader.check_plan(root, process, namespace, role, session)
    if role == "integrated":
        manifest_data = json.loads(manifest.read_bytes())
        proof = reader.verify_client(root, candidate, probe, namespace, session, manifest_data)
        proof["manifestSha256"] = reader.sha(manifest)
    else:
        proof = reader.verify_server(root, candidate, probe, namespace, session,
                                     allow_empty_blocks=lock.get("allowEmptyBlocks", False) or lock.get("allowEmpty", False),
                                     sneak_placed=lock.get("sneakPlacedBlocks") or (),
                                     support_blocks=lock.get("supportBlocks") or {},
                                     block_item_nbt=lock.get("blockItemNbt") or {},
                                     unplaceable_blocks=lock.get("unplaceableBlocks") or ())
        if manifest is not None:
            proof["manifestSha256"] = reader.sha(manifest)
    reader.require(json.loads((root / "checked.json").read_bytes()) == proof, "Stale or modified world evidence")
    print("RECHECKED_NO_LAUNCH", role, session, proof["artifact"])
    return proof


def run(args):
    role=args.role
    manifest=None
    manifest_data=None
    reader.require(not any(os.getenv(key) for key in
                           ("CLASSPATH", "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS")),
                   "Remove inherited JVM or classpath overrides first")
    candidate,probe,adapter=(s.resolve(strict=True) for s in (args.candidate,args.probe,args.adapter or args.profile))
    jars=[candidate,probe]+[s.resolve(strict=True) for s in args.library]
    before={p:reader.sha(p) for p in [adapter,*jars]}
    reader.require(len({p.name.lower() for p in jars})==len(jars) and all(p.suffix==".jar" for p in jars),
                   "Namespaced, distinct game jar names are required")
    reader.require(len({before[p] for p in jars})==len(jars),"Repeated artifact")
    if args.manifest is not None:
        manifest = args.manifest.resolve(strict=True)
        before[manifest] = reader.sha(manifest)
        manifest_data = json.loads(manifest.read_bytes())
        args.sneak_placed_blocks = sorted(set(manifest_data.get("expectedSneakPlacedBlocks") or ()))
        args.support_blocks = reader.validate_support_blocks(manifest_data.get("expectedSupportBlocks") or {}, args.namespace)
        args.block_item_nbt = reader.validate_block_item_nbt(manifest_data.get("expectedBlockItemNbt") or {}, args.namespace)
        args.unplaceable_blocks = sorted(set(manifest_data.get("expectedUnplaceableBlocks") or ()))
    if role == "integrated":
        reader.require(args.manifest is not None, "Supply the pinned independent expected registry manifest")
        if manifest_data.get("allowEmptyContent") is True:
            args.allow_empty = True
        args.canceled_drops = sorted(set(manifest_data.get("expectedCanceledDrops") or ()))
        args.self_clearing_items = sorted(set(manifest_data.get("expectedSelfClearingItems") or ()))
        args.self_despawning_mobs = sorted(set(manifest_data.get("expectedSelfDespawningMobs") or ()))
        args.mob_nbt = reader.validate_mob_nbt(manifest_data.get("expectedMobNbt") or {}, args.namespace)
        if manifest_data.get("expectedInheritedAssetDiagnostics") is not None:
            inherited = reader.validate_inherited_asset_diagnostics(
                manifest_data["expectedInheritedAssetDiagnostics"],
                args.namespace,
                candidate,
                runtime_jars=[p.resolve(strict=True) for p in args.library],
            )
            args.inherited_assets_digest = inherited["sourceAssetsDigest"]
        else:
            args.inherited_assets_digest = None
        if manifest_data.get("expectedDependencyInheritedAssetDiagnostics") is not None:
            dep_inherited = reader.validate_dependency_inherited_asset_diagnostics(
                manifest_data["expectedDependencyInheritedAssetDiagnostics"],
                args.namespace,
                candidate,
                runtime_jars=[p.resolve(strict=True) for p in args.library],
            )
            args.dependency_inherited_assets_digests = {
                k: {"jarSha256": v["jarSha256"], "sourceAssetsDigest": v["sourceAssetsDigest"]}
                for k, v in dep_inherited.items()
            }
        else:
            args.dependency_inherited_assets_digests = None
    else:
        reader.require(args.eula is not None and b"eula=true" in args.eula.read_bytes().splitlines(),
                       "Provide a file already accepted by the operator for this server version")
        if args.allow_empty:
            args.allow_empty_blocks = True
    root=args.root.resolve()
    lock = runtime_inputs(args,role,adapter,jars,before)
    if root.exists():
        reader.require(args.profile and not args.adapter, "Opaque adapters require explicit offline verification")
        profile = json.loads(adapter.read_text(encoding="utf-8-sig"))
        reader.require(profile.get("completeRuntimeLock") is True and profile.get("hostInputs"),
                       "Revalidation requires a complete owner-managed platform and runtime lock")
        return recheck(root,role,args.namespace,candidate,probe,manifest,lock)
    root.mkdir(mode=0o700,exist_ok=False)
    (root/"inputs.json").write_text(json.dumps(lock,sort_keys=True,indent=2),encoding="utf-8")
    inputs_sha = reader.sha(root/"inputs.json")
    session=uuid.uuid4().hex
    (root/".modporter-disposable").write_text(session+"\n",encoding="ascii")
    (root/"mods").mkdir()
    for source in jars:
        shutil.copyfile(source,root/"mods"/source.name)
    if role=="dedicated":
        shutil.copyfile(args.eula,root/"eula.txt")
        (root/"server.properties").write_text(
            "level-name=qa1122-"+session+"\nlevel-type=FLAT\nlevel-seed=183719\n"
            "server-ip=127.0.0.1\nserver-port=0\ngenerate-structures=false\nsnooper-enabled=false\n"
            "enable-rcon=false\nenable-query=false\nwhite-list=true\nmax-players=1\nspawn-protection=0\n"
            "view-distance=3\nspawn-monsters=false\nspawn-animals=false\nonline-mode=true\ngamemode=0\n",
            encoding="ascii")
    settings={"target":args.namespace,"root":str(root),"sha256":before[candidate],"session":session,"role":role}
    if args.allow_empty:
        settings["allowEmpty"]="true"
    if role=="dedicated" and args.allow_empty_blocks:
        settings["allowEmptyBlocks"]="true"
    if getattr(args, "sneak_placed_blocks", None):
        settings["sneakPlacedBlocks"]=",".join(args.sneak_placed_blocks)
    if getattr(args, "support_blocks", None):
        settings["supportBlocks"]=",".join(f"{k}={v}" for k, v in sorted(args.support_blocks.items()))
    if getattr(args, "block_item_nbt", None):
        settings["blockItemNbt"]=reader.encode_block_item_nbt(args.block_item_nbt)
    if getattr(args, "unplaceable_blocks", None):
        settings["unplaceableBlocks"]=",".join(args.unplaceable_blocks)
    if role=="integrated" and getattr(args, "canceled_drops", None):
        settings["canceledDrops"]=",".join(args.canceled_drops)
    if role=="integrated" and getattr(args, "self_clearing_items", None):
        settings["selfClearingItems"]=",".join(args.self_clearing_items)
    if role=="integrated" and getattr(args, "self_despawning_mobs", None):
        settings["selfDespawningMobs"]=",".join(args.self_despawning_mobs)
    if role=="integrated" and getattr(args, "mob_nbt", None):
        settings["mobNbt"]=reader.encode_block_item_nbt(args.mob_nbt)
    jvm=["-Dmodporter.probe."+key+"="+value for key,value in settings.items()]
    session_file=root/"launch-plan.json"
    session_file.write_text(json.dumps({"gameDir":str(root),"jvmArgs":jvm,"role":role,"session":session,
                                        "mods":{p.name:before[p] for p in jars}},indent=2),encoding="utf-8")
    plan_sha = reader.sha(session_file)
    # The trusted adapter is supplied by the game owner and must wait for the actual game.
    # It is responsible for the version-specific authenticated classpath, assets and Java 8.
    # Do not write account credentials, access tokens or complete authenticated argv to evidence.
    command = [str(adapter), str(session_file)]
    if args.profile:
        command, private_inputs = configured_profile(adapter, role, root, jvm)
        before.update(private_inputs)
    child_env = os.environ.copy()
    desktop_name = None
    if role == "integrated":
        prepare_silent_client_config(root)
        child_env["ALSOFT_DRIVERS"] = "null"
        if os.name == "nt":
            desktop_name = f"modporter-hidden-{session[:12]}"
    with (root / "console.log").open("xb") as log:
        if role == "integrated" and os.name == "nt":
            rc = hidden_desktop.run_hidden_desktop(
                command, cwd=root, stdout_file=log, env=child_env, desktop_name=desktop_name
            )
        elif os.name == "nt":
            rc = subprocess.run(
                command, cwd=root, stdout=log, stderr=subprocess.STDOUT,
                stdin=subprocess.DEVNULL, env=child_env,
                creationflags=subprocess.CREATE_NO_WINDOW, check=False,
            ).returncode
        else:
            rc = subprocess.run(
                command, cwd=root, stdout=log, stderr=subprocess.STDOUT,
                stdin=subprocess.DEVNULL, env=child_env, check=False,
            ).returncode
    record=dict(exit=rc,session=session,artifactSha256=before[candidate],probeSha256=before[probe],
                adapterSha256=before[adapter],launchPlanSha256=plan_sha,role=role,inputsSha256=inputs_sha)
    if role == "integrated":
        record["desktopIsolation"] = dict(
            enabled=(os.name == "nt"),
            hidden=(os.name == "nt"),
            unfocused=(os.name == "nt"),
            cursorFree=(os.name == "nt"),
            windowed=True,
            silentDevice=True,
            clipboardIsolated=(os.name == "nt"),
            splashDisabled=True,
            alsoftDriver="null",
            fpsLimit=60,
            desktop=desktop_name,
        )
    logs=[root/"console.log",root/"logs/latest.log"]
    record["logs"]=[reader.sha(q) if q.is_file() else None for q in logs]
    if role=="integrated":
        for path,key in [(root/"screenshots/windows-client.png","imageSha256"),
                         (root/"saves"/("qa1122-"+session)/"level.dat","worldSha256")]:
            record[key]=reader.sha(path) if path.is_file() else None
        record["manifestSha256"] = before[manifest]
    else:
        save = root / ("qa1122-" + session) / "level.dat"
        record["worldSha256"] = reader.sha(save) if save.is_file() else None
        if manifest is not None:
            record["manifestSha256"] = before[manifest]
    with (root/"process.json").open("x",encoding="utf-8") as output:
        json.dump(record,output,indent=2)
    reader.check_plan(root,record,args.namespace,role,session)
    reader.require(reader.sha(root/"inputs.json") == inputs_sha, "Inputs receipt changed")
    reader.require(rc==0 and before=={p:reader.sha(p) for p in before},"Failed launch or changed source inputs")
    installed={p.relative_to(root/"mods").as_posix():reader.sha(p) for p in (root/"mods").rglob("*.jar")}
    reader.require(installed=={p.name:before[p] for p in jars},"Runtime mod set changed")
    if role=="integrated":
        proof=reader.verify_client(root,candidate,probe,args.namespace,session,manifest_data)
        proof["manifestSha256"]=before[manifest]
    else:
        proof=reader.verify_server(root,candidate,probe,args.namespace,session,
                                   allow_empty_blocks=args.allow_empty_blocks,
                                   sneak_placed=getattr(args, "sneak_placed_blocks", None) or (),
                                   support_blocks=getattr(args, "support_blocks", None) or {},
                                   block_item_nbt=getattr(args, "block_item_nbt", None) or {},
                                   unplaceable_blocks=getattr(args, "unplaceable_blocks", None) or ())
        if manifest is not None:
            proof["manifestSha256"]=before[manifest]
    with (root/"checked.json").open("x",encoding="utf-8") as output:
        json.dump(proof,output,indent=2,sort_keys=True)
    print(role,proof["schema"],session,record["artifactSha256"])

def main():
    cli=argparse.ArgumentParser(description=__doc__)
    for name in ("candidate","probe","root"):
        cli.add_argument("--"+name,required=True,type=Path)
    launch = cli.add_mutually_exclusive_group(required=True)
    launch.add_argument("--adapter",type=Path)
    launch.add_argument("--profile",type=Path)
    cli.add_argument("--role",choices=("integrated","dedicated"),required=True)
    cli.add_argument("--namespace",required=True)
    cli.add_argument("--library",type=Path,action="append",default=[])
    cli.add_argument("--eula",type=Path)
    cli.add_argument("--manifest",type=Path)
    cli.add_argument("--allow-empty-blocks",action="store_true")
    cli.add_argument("--allow-empty",action="store_true")
    run(cli.parse_args())

if __name__=="__main__":
    main()
