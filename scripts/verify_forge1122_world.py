"""Read native 1.12.2 placement evidence without turning a server-only control into client acceptance."""
import hashlib
import json
from pathlib import Path
import re
import uuid

ACTION = "[ModPorterServerPlacement] "
ALARM = re.compile(r"(?:/(?:ERROR|FATAL|SEVERE)\]|Exception in thread|Caused by:|Ticking entity|Encountered an unexpected exception)")
def require(yes, why):
    if not yes:
        raise ValueError(why)

def sha(path):
    with Path(path).open("rb") as stream:
        return hashlib.file_digest(stream,"sha256").hexdigest()

def validate(key, sample, native_client, sneak_placed=None):
    require(isinstance(sample, dict), "Missing placement object")
    sneak_set = set(sneak_placed or ())
    if key in sneak_set:
        require(sample.get("sneaking") is True, "Expected sneak placement for " + key)
    else:
        require("sneaking" not in sample, "Unexpected sneak placement without manifest binding: " + key)
    require(sample["item"] == key and sample["expected"] == sample["placed"] != "minecraft:air",
            "Wrong registered block for " + key)
    require(re.fullmatch("[a-z0-9_.-]+:[a-z0-9_./-]+",sample["placed"]) is not None, "Bad registered id")
    state = sample["serverState"]
    require(state.split("[",1)[0] == sample["placed"] and sample["before"] == "minecraft:air", "Missing physical state transition")
    require(type(sample["serverTicks"]) is int and sample["serverTicks"] >= 10 and
            type(sample["useEvents"]) is int and sample["useEvents"] == 1 and
            type(sample["placeEvents"]) is int and sample["placeEvents"] == 1, "Missing native event or server persistence")
    require(sample["hand"] == "MAIN_HAND" and sample["face"] == "UP" and
            isinstance(sample["position"], list) and len(sample["position"]) == 3 and
            all(type(value) is int for value in sample["position"]), "Bad placement target")
    uuid.UUID(sample["actor"])
    if native_client:
        require(sample["clientLoaded"] is True and sample["clientState"] == state and
                sample["clientBefore"] == "minecraft:air" and sample["dispatch"] == "KeyBinding.rightClickMouse" and
                sample["actorKind"] == "IntegratedPlayer" and sample["hit"] == "BLOCK", "Unconfirmed placement on both peers")
    else:
        require(not any(field in sample for field in ("clientLoaded","clientState","clientBefore","hit")) and
                sample["actorKind"] == "ForgeFakePlayer" and sample["dispatch"] == "PlayerInteractionManager.processRightClickBlock"
                and sample["result"] == "SUCCESS" and sample["consumed"] is True, "Invalid server-only control")

def _server(path, namespace, pin, session, allow_empty_blocks=False, sneak_placed=None):
    content = Path(path).read_text(encoding="utf-8-sig",errors="strict")
    require("[ModPorterContent]" not in content and not ALARM.search(content), "Server claimed client evidence or logged an error")
    checks = {}
    inventory = None
    restored = False
    actor = None
    for line in content.splitlines():
        if ACTION not in line:
            continue
        require(not restored, "Extra placement record after cleanup")
        op, data = line.partition(ACTION)[2].split(" ",1)
        if op == "BEGIN":
            mod, sha256, nonce, encoded = data.split(" ",3)
            require(inventory is None and (mod,sha256,nonce)==(namespace,pin,session), "Foreign or repeated server inventory")
            inventory = json.loads(encoded)
            from verify_world_content import validate_inventory
            validate_inventory(inventory,namespace)
            if not allow_empty_blocks:
                require(inventory["BLOCK"], "No placed control blocks")
        elif op == "PLACED":
            key, encoded = data.split(" ",1)
            require(inventory is not None and key in inventory["BLOCK"] and key not in checks, "Unregistered or repeated block")
            sample=json.loads(encoded)
            validate(key,sample,False,sneak_placed=sneak_placed)
            if actor is None:
                actor=sample["actor"]
            require(sample["actor"]==actor, "Server actor changed")
            checks[key]=sample
        elif op == "RESTORED":
            require(inventory is not None and list(checks)==inventory["BLOCK"] and data==f"{session} {len(checks)}", "Missing placed item or cleanup")
            require({k for k, s in checks.items() if s.get("sneaking") is True} == set(sneak_placed or ()),
                    "Expected sneak-placed blocks mismatch")
            restored=True
        else:
            raise ValueError("Unknown server event")
    require(restored and "Stopping server" in content and "Saving worlds" in content, "No completed placement and save")
    return dict(schema="modporter.forge1122.server-placement.v1",namespace=namespace,artifact=pin,session=session,
                inventory=inventory,observations=checks,serverRestored=True,client="NOT_RUN")

def verify_server(root,candidate,probe,namespace,session,allow_empty_blocks=False,sneak_placed=None):
    root=Path(root)
    require(re.fullmatch("[0-9a-f]{32}", session) and (root/".modporter-disposable").read_text().splitlines()==[session], "Unbound disposable run")
    pin = sha(candidate)
    installed=[sha(file) for file in (root/"mods").rglob("*.jar")]
    require(installed.count(pin)==1 and installed.count(sha(probe))==1 and sha(probe)!=pin, "Wrong installed control")
    require((root/("qa1122-"+session)/"level.dat").stat().st_size>0, "World was not saved")
    result=json.loads((root/"process.json").read_bytes())
    require(type(result["exit"]) is int and result["exit"]==0 and result["artifactSha256"]==pin
            and result["probeSha256"]==sha(probe) and result["session"]==session, "Failed or foreign launch")
    logs=[root/"console.log",root/"logs/latest.log"]
    require(not logs[0].samefile(logs[1]) and [sha(p) for p in logs]==result["logs"],"Logs changed or duplicated")
    one,two=(_server(p,namespace,pin,session,allow_empty_blocks=allow_empty_blocks,sneak_placed=sneak_placed) for p in logs)
    require(one==two, "Server logs disagree")
    return one


def check_plan(root, process, namespace, role, session, allow_empty=None, allow_empty_blocks=None):
    path = root / "launch-plan.json"
    require(process["role"] == role and sha(path) == process["launchPlanSha256"],
            "Launch plan changed or is for the wrong lane")
    plan = json.loads(path.read_bytes())
    jars = {f.relative_to(root / "mods").as_posix(): sha(f)
            for f in (root / "mods").rglob("*") if f.is_file() and f.suffix.lower() == ".jar"}
    require(plan["gameDir"] == str(root.resolve()) and plan["session"] == session
            and plan["role"] == role and jars == plan["mods"], "Wrong game directory or runtime set")
    settings = {"target": namespace, "root": str(root.resolve()), "sha256": process["artifactSha256"],
                "session": session, "role": role}
    inputs_file = root / "inputs.json"
    inputs_meta = json.loads(inputs_file.read_bytes())
    if allow_empty is None:
        allow_empty = bool(inputs_meta.get("allowEmpty", False))
    if allow_empty_blocks is None:
        allow_empty_blocks = bool(inputs_meta.get("allowEmptyBlocks", False))
    if allow_empty:
        settings["allowEmpty"] = "true"
    if role == "dedicated" and allow_empty_blocks:
        settings["allowEmptyBlocks"] = "true"
    sneak_placed = inputs_meta.get("sneakPlacedBlocks") or []
    if sneak_placed:
        settings["sneakPlacedBlocks"] = ",".join(sneak_placed)
    if role == "integrated":
        canceled_drops = inputs_meta.get("canceledDrops") or []
        if canceled_drops:
            settings["canceledDrops"] = ",".join(canceled_drops)
        self_clearing = inputs_meta.get("selfClearingItems") or []
        if self_clearing:
            settings["selfClearingItems"] = ",".join(self_clearing)
        self_despawning = inputs_meta.get("selfDespawningMobs") or []
        if self_despawning:
            settings["selfDespawningMobs"] = ",".join(self_despawning)
    require(plan["jvmArgs"] == ["-Dmodporter.probe." + k + "=" + v for k, v in settings.items()],
            "Unbound probe settings")
    require(re.fullmatch(r"[0-9a-f]{64}", process["adapterSha256"]), "Missing launch adapter")
    require(sha(inputs_file) == process["inputsSha256"], "Runner input lock changed")
    world = root / ("qa1122-" + session) / "level.dat"
    if role == "dedicated":
        require(world.stat().st_size > 0 and sha(world) == process["worldSha256"], "Dedicated world changed")
    return sha(path)

def verify_client(root,candidate,probe,namespace,session,manifest):
    import verify_dimension_gate as dimensions
    import verify_world_content as content
    require(dimensions.content is content,"Inconsistent shared world reader")
    pin=sha(candidate)
    require(re.fullmatch("[0-9a-f]{32}", session) and (root/".modporter-disposable").read_text().splitlines()==[session],
            "Missing controlled session")
    installed=[sha(file) for file in (root/"mods").rglob("*.jar")]
    require(installed.count(pin)==1 and installed.count(sha(probe))==1 and pin!=sha(probe),"Wrong client artifact")
    process=json.loads((root/"process.json").read_bytes())
    require(type(process["exit"]) is int and process["exit"]==0 and process["artifactSha256"]==pin
            and process["probeSha256"]==sha(probe) and process["session"]==session, "Failed or foreign launch")
    plan_sha = check_plan(root, process, namespace, "integrated", session)
    require(manifest.get("targetModId")==namespace and manifest.get("candidateSha256")==pin
            and isinstance(manifest.get("expectedRegisteredItemIds"),list), "Missing independent item inventory binding")
    expected=manifest["expectedRegisteredItemIds"]
    require(all(isinstance(s,str) and content.ID.fullmatch(s) and s.partition(":")[0]==namespace for s in expected)
            and expected==sorted(set(expected)), "Bad independent item inventory")
    expected_canceled=manifest.get("expectedCanceledDrops",[])
    require(isinstance(expected_canceled,list) and
            all(isinstance(s,str) and content.ID.fullmatch(s) and s.partition(":")[0]==namespace for s in expected_canceled)
            and expected_canceled==sorted(set(expected_canceled)) and set(expected_canceled)<=set(expected),
            "Bad expectedCanceledDrops inventory")
    expected_self_clearing=manifest.get("expectedSelfClearingItems",[])
    require(isinstance(expected_self_clearing,list) and
            all(isinstance(s,str) and content.ID.fullmatch(s) and s.partition(":")[0]==namespace for s in expected_self_clearing)
            and expected_self_clearing==sorted(set(expected_self_clearing)) and set(expected_self_clearing)<=set(expected),
            "Bad expectedSelfClearingItems inventory")
    expected_self_despawning=manifest.get("expectedSelfDespawningMobs",[])
    require(isinstance(expected_self_despawning,list) and
            all(isinstance(s,str) and content.ID.fullmatch(s) and s.partition(":")[0]==namespace for s in expected_self_despawning)
            and expected_self_despawning==sorted(set(expected_self_despawning)),
            "Bad expectedSelfDespawningMobs inventory")
    expected_sneak=manifest.get("expectedSneakPlacedBlocks",[])
    require(isinstance(expected_sneak,list) and
            all(isinstance(s,str) and content.ID.fullmatch(s) and s.partition(":")[0]==namespace for s in expected_sneak)
            and expected_sneak==sorted(set(expected_sneak)) and set(expected_sneak)<=set(expected),
            "Bad expectedSneakPlacedBlocks inventory")
    require(not manifest.get("sourceDropTrials"), "No original replacement adapter for this probe")
    logs=[root/"console.log",root/"logs/latest.log"]
    require(not logs[0].samefile(logs[1]) and [sha(p) for p in logs]==process["logs"],"Logs changed or duplicated")
    state=root/"saves"/("qa1122-"+session)/"level.dat"
    preview=root/"screenshots/windows-client.png"
    require(state.stat().st_size>0 and sha(state)==process["worldSha256"],"World save changed")
    require(preview.read_bytes().startswith(b"\x89PNG\r\n\x1a\n") and sha(preview)==process["imageSha256"],"Missing inventory frame")
    result=dimensions.verify(logs,[candidate],namespace=namespace,manifest=manifest)
    world=result["worldContent"]
    inventory=world["inventory"]
    if not manifest.get("allowEmptyContent"):
        require(any(inventory.values()),"No live subjects")
    expected_inputs={}
    for key,sample in world["observations"].items():
        name=key.split("/",1)[1]
        if key.startswith("BLOCK/"):
            validate(name,sample,True,sneak_placed=expected_sneak)
            require(sample["actor"]==world["player"],"Foreign placement player")
            expected_inputs[key]=["USE_BLOCK"]
        elif key.startswith("ITEM/"):
            if sample.get("dropCancelled") is True and "replacement" not in sample:
                require(name in expected_canceled and sample.get("networkId") == -1 and sample["serverTicks"] >= 10,
                        "Unbound canceled drop item")
            else:
                require(type(sample["networkId"]) is int and sample["networkId"] >= 0 and sample["serverTicks"] >= 10,
                        "No tracked item entity")
            if sample.get("selfCleared") is True:
                require(name in expected_self_clearing, "Unbound self-clearing item")
            else:
                expected_inputs[key] = content.INPUTS
        else:
            require(type(sample["networkId"]) is int and sample["networkId"]>=0 and sample["serverTicks"]>=10,"No tracked living entity")
            if sample.get("selfDespawned") is True:
                require(name in expected_self_despawning, "Unbound self-despawning mob")
    if expected_sneak:
        observed_sneak = {
            k.split("/", 1)[1] for k, s in world["observations"].items()
            if k.startswith("BLOCK/") and s.get("sneaking") is True
        }
        require(observed_sneak == set(expected_sneak),
                f"Expected sneak-placed blocks mismatch: {sorted(observed_sneak ^ set(expected_sneak))}")
    trace=None
    preview_count=min(36,len([s for s in expected if s not in set(expected_self_clearing)]))
    for path in logs:
        text=path.read_text(encoding="utf-8-sig")
        require(not ALARM.search(text) and "MODPORTER1122_CLIENT_FAIL" not in text and
                "[ModPorterServerPlacement]" not in text,"Failed or mixed client log")
        for marker in ("CLIENT_TARGET_OK "+namespace+" "+pin+" "+session,
                       "CLIENT_RENDER_OK "+namespace+" "+str(preview_count),
                       "INTEGRATED_SERVER_STOPPED "+namespace):
            require(sum(line.rstrip().endswith("MODPORTER1122_"+marker) for line in text.splitlines())==1,
                    "Missing or repeated client receipt: "+marker)
        obs=[]
        for line in text.splitlines():
            if "MODPORTER1122_NATIVE_INPUT " not in line:
                continue
            payload=line.partition("MODPORTER1122_NATIVE_INPUT ")[2].strip()
            hit=re.fullmatch(r"(\S+) (\w+) hit=(\w+) held=(\S+) actor=(\S+) target=(\S+)",payload)
            require(hit is not None,"Malformed click")
            key,action,kind,held,actor,target=hit.groups()
            require(key in expected_inputs and action in content.INPUTS and held==key.split("/",1)[1]
                    and actor==world["player"],"Unbound native click")
            subject=action.split("_",1)[1]
            require(kind==("MISS" if subject=="AIR" else subject),"Hit does not match action")
            require((target.isdigit() and int(target)>0) if kind=="ENTITY" else target=="-", "No matching entity hit")
            obs.append((key,action,kind,held,actor,target))
        require([(row[0],row[1]) for row in obs]==[(k,a) for k,seq in expected_inputs.items() for a in seq],
                "Missing or reordered native clicks")
        require(trace is None or obs==trace,"Native inputs differ across logs")
        trace=obs
    return dict(schema="modporter.forge1122.integrated-placement.v1",session=session,namespace=namespace,
                artifact=pin,probe=sha(probe),checks=result,nativeInputs=trace,inventoryFrame=sha(preview),
                worldSave=sha(state),logs=process["logs"],launchPlanSha256=plan_sha)

def verify_pair(root, candidate, probe, namespace, session, manifest, server_root, server_probe):
    """A client readback alone or an isolated dedicated placement cannot satisfy the combined gate."""
    root = root.resolve(strict=True)
    server_root = server_root.resolve(strict=True)
    require(root != server_root and root not in server_root.parents and server_root not in root.parents,
            "The server and the client must run in independent roots")
    require(sha(probe) != sha(server_probe), "Dedicated and integrated probes must be separate")
    server_session = (server_root / ".modporter-disposable").read_text(encoding="ascii").strip()
    require(server_session != session, "A session cannot be reused across roles")
    record = json.loads((server_root / "process.json").read_bytes())
    check_plan(server_root, record, namespace, "dedicated", server_session)
    server_inputs = json.loads((server_root / "inputs.json").read_bytes())
    expected_sneak = manifest.get("expectedSneakPlacedBlocks", [])
    require((server_inputs.get("sneakPlacedBlocks") or []) == expected_sneak, "Cross-role sneakPlacedBlocks mismatch")
    allow_empty_blocks = bool(manifest.get("allowEmptyContent")) or (
        bool(manifest.get("expectedRegisteredItemIds")) and bool(server_inputs.get("allowEmptyBlocks"))
    )
    dedicated = verify_server(server_root, candidate, server_probe, namespace, server_session, allow_empty_blocks=allow_empty_blocks, sneak_placed=expected_sneak)
    integrated = verify_client(root, candidate, probe, namespace, session, manifest)
    world = integrated["checks"]["worldContent"]
    require(dedicated["inventory"] == world["inventory"] and
            dedicated["artifact"] == integrated["artifact"] == sha(candidate), "Cross-role registry or artifact mismatch")
    for name, observation in dedicated["observations"].items():
        same = world["observations"]["BLOCK/" + name]
        require(all(same[field] == observation[field] for field in ("item", "expected", "placed")),
                "Placement registry changed across client and dedicated tests")
        require(same.get("sneaking", False) == observation.get("sneaking", False),
                "Sneak placement state changed across client and dedicated tests")
    return dict(schema="modporter.forge1122.content-pair.v1", namespace=namespace, artifact=sha(candidate),
                dedicated=dedicated, integrated=integrated)

def main():
    import argparse
    cli=argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--role",required=True,choices=("dedicated","integrated","paired"))
    for key in ("root","candidate","probe","output"):
        cli.add_argument("--"+key,type=Path,required=True)
    cli.add_argument("--manifest",type=Path)
    cli.add_argument("--dedicated-root",type=Path)
    cli.add_argument("--dedicated-probe",type=Path)
    cli.add_argument("--namespace",required=True)
    cli.add_argument("--session",required=True)
    cli.add_argument("--allow-empty-blocks",action="store_true")
    cli.add_argument("--allow-empty",action="store_true")
    args=cli.parse_args()
    if args.role in ("integrated","paired"):
        require(args.manifest is not None,"Independent registry expectation required")
        process = json.loads((args.root / "process.json").read_bytes())
        require(sha(args.manifest) == process["manifestSha256"], "Different registry expectation")
        inputs=(args.root,args.candidate,args.probe,args.namespace,args.session,json.loads(args.manifest.read_bytes()))
        if args.role == "paired":
            require(args.dedicated_root and args.dedicated_probe, "Missing independent dedicated evidence")
            result=verify_pair(*inputs,args.dedicated_root,args.dedicated_probe)
        else:
            result=verify_client(*inputs)
        result["manifestSha256"]=sha(args.manifest)
    else:
        process = json.loads((args.root / "process.json").read_bytes())
        check_plan(args.root, process, args.namespace, "dedicated", args.session)
        sneak_placed = json.loads((args.root / "inputs.json").read_bytes()).get("sneakPlacedBlocks") or []
        result=verify_server(args.root,args.candidate,args.probe,args.namespace,args.session,
                             allow_empty_blocks=args.allow_empty_blocks or args.allow_empty,
                             sneak_placed=sneak_placed)
    with args.output.open("x",encoding="utf-8") as output:
        json.dump(result,output,indent=2,sort_keys=True)
        output.write("\n")
    print(result["schema"],args.namespace,result["artifact"])

if __name__=="__main__":
    main()
