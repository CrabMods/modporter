"""Positive & negative tests for strict functional-blocking Fabric runtime evidence verification."""
from __future__ import annotations

import hashlib
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import zipfile

HERE = Path(__file__).resolve().parent
SCRIPTS_DIR = HERE.parent
for _p in (HERE, SCRIPTS_DIR):
    if str(_p) not in sys.path:
        sys.path.insert(0, str(_p))
import verify_fabric_runtime_evidence as vre
import verify_dimension_gate as vdg

AUDIT_SCRIPT = SCRIPTS_DIR / "audit_fabric_diagnostics.py"
EXACT_LAG_MC = (
    "[12:00:01] [Server thread/WARN] [minecraft/MinecraftServer]: "
    "Can't keep up! Is the server overloaded? Running 2295ms or 45 ticks behind"
)
EXACT_LAG_FQ = (
    "[12:00:01] [Server thread/WARN] [net.minecraft.server.MinecraftServer/]: "
    "Can't keep up! Is the server overloaded? Running 2295ms or 45 ticks behind"
)


def write_jar(path: Path, payload: bytes, *, year: int = 2024) -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(path, "w") as zf:
        zf.writestr(zipfile.ZipInfo("pkg/Mod.class", (year, 1, 1, 0, 0, 0)), payload)
    return path


def sha(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def make_core_logs(world: str = "verify", *, target_mod_id: str = "appleskin", include_extra: list[str] | None = None,
                   console_tail: list[str] | None = None, game_tail: list[str] | None = None) -> tuple[str, str, str]:
    dim_json = json.dumps({
        "schema": "modporter.dimension-visits.v1",
        "player": "00000000-0000-3000-8000-000000000001",
        "origin": "minecraft:overworld",
        "dimensions": [],
        "visits": {},
        "returned": True,
        "spawningRestored": True,
    }, separators=(",", ":"))
    inv_json = json.dumps({"BLOCK": [], "ITEM": [], "MOB": []}, separators=(",", ":"))
    lines = [
        f"[12:00:00] [Render thread/INFO]: [ModPorterProbe] init mode=core reload=false world={world}",
        f"[12:00:01] [Render thread/INFO]: [ModPorterProbe] creating isolated flat world {world}",
        "[12:00:02] [Server thread/INFO]: [ModPorterDimensions] BEGIN []",
        f"[12:00:02] [Render thread/INFO]: [ModPorterDimensions] PASS {dim_json}",
        f"[12:00:02] [Server thread/INFO]: [ModPorterContent] BEGIN {target_mod_id} {inv_json}",
        f"[12:00:02] [Render thread/INFO]: [ModPorterContent] RESTORED {target_mod_id} 00000000-0000-3000-8000-000000000001",
        f"[12:00:02] [Render thread/INFO]: [ModPorterContent] PASS {target_mod_id} 0",
        "[12:00:02] [Server thread/INFO]: [ModPorterProbe] SERVER_SET mode=SURVIVAL hand=APPLE",
        "[12:00:03] [Render thread/INFO]: [ModPorterProbe] S2C_SYNC_OK reload=false mode=SURVIVAL",
        "[12:00:03] [Render thread/INFO]: [ModPorterProbe] HUD_RENDER_OK foodBarOffsets=10",
        "[12:00:03] [Render thread/INFO]: [ModPorterProbe] ATLAS_SPRITE_OK count=1/1",
        "[12:00:03] [Render thread/INFO]: [ModPorterProbe] TOOLTIP_OK apple=2",
        "[12:00:03] [Render thread/INFO]: [ModPorterProbe] DEBUG_HUD lines=[hunger: 14]",
        "[12:00:03] [Render thread/INFO]: [ModPorterProbe] MODMENU_CLOTH_OK screen=ClothConfigScreen",
    ]
    for e in include_extra or []:
        lines.append(f"[12:00:03] [Render thread/INFO]: {e}")
    lines.extend([
        "[12:00:04] [Render thread/INFO]: [ModPorterProbe] PASS mode=core reload=false",
        f"[12:00:05] [Server thread/INFO]: Saving chunks for level 'ServerLevel[{world}]'/minecraft:overworld",
    ])
    c_lines = list(lines) + list(console_tail or [])
    g_lines = list(lines) + list(game_tail or [])
    return "\n".join(c_lines) + "\n", "\n".join(g_lines) + "\n", dim_json


def make_fixture(
    root: Path, *, overwrite_latest: bool = False, extra_actions: list[str] | None = None,
    dep_year: int = 2024, target_year: int = 2024, console_tail: list[str] | None = None,
    game_tail: list[str] | None = None, launch_flags: list[str] | None = None,
    control_warns: list[str] | None = None,
    console_preworld_warns: list[str] | None = None,
    game_preworld_warns: list[str] | None = None,
    mc_version: str = "26.1.2",
    asset_index: str = "30",
    asset_index_sha256: str = "a" * 64,
    target_mod_id: str = "appleskin",
) -> dict:
    run_dir = root / "run"
    game_dir = run_dir / "lane2-client-core"
    mods_dir = game_dir / "mods"
    logs_dir = game_dir / "logs"
    logs_dir.mkdir(parents=True, exist_ok=True)
    flags = list(launch_flags if launch_flags is not None else ["--disableMultiplayer", "--disableChat", "--offlineDeveloperMode"])

    fapi = write_mod_jar(mods_dir / "fabric-api.jar", "fabric-api", b"fapi", year=dep_year)
    app = write_mod_jar(mods_dir / f"{target_mod_id}.jar", target_mod_id, target_mod_id.encode("utf-8"), year=target_year)

    c_text, g_text, dim_json = make_core_logs(target_mod_id=target_mod_id, include_extra=extra_actions,
                                              console_tail=console_tail, game_tail=game_tail)
    if console_preworld_warns:
        c_text = "\n".join(console_preworld_warns) + "\n" + c_text
    if game_preworld_warns:
        g_text = "\n".join(game_preworld_warns) + "\n" + g_text
    console_log = run_dir / "lane2a-core.console.log"
    console_log.write_text(c_text, encoding="utf-8")
    live_game_log = logs_dir / "latest.log"
    sibling_game_log = run_dir / "lane2a-core.game.log"
    sibling_game_log.write_text(g_text, encoding="utf-8")
    live_game_log.write_text("OVERWRITTEN BY RELOAD RUN\n" if overwrite_latest else g_text, encoding="utf-8")

    c_diag = vre.collect_diagnostics(c_text, server=False)
    g_diag = vre.collect_diagnostics(g_text, server=False)
    dim_receipt = run_dir / "lane2a-dimension-receipt.json"
    dim_doc = vdg.verify([console_log, sibling_game_log], [app], namespace=target_mod_id)
    dim_receipt.write_text(json.dumps(dim_doc, sort_keys=True, indent=2) + "\n", encoding="utf-8")

    receipt_path = run_dir / "lane2a-core.console.receipt.json"
    receipt = {
        "mc": mc_version,
        "loader": "0.19.5",
        "dataVersion": 4790,
        "assetIndex": asset_index,
        "assetIndexSha256": asset_index_sha256,
        "mode": "core",
        "reload": False,
        "world": "verify",
        "gameDir": str(game_dir),
        "launchFlags": flags,
        "exitCode": 0,
        "mods": [
            {"name": fapi.name, "sha256": sha(fapi), "size": fapi.stat().st_size},
            {"name": app.name, "sha256": sha(app), "size": app.stat().st_size},
        ],
        "consoleLog": str(console_log),
        "consoleLogSha256": sha(console_log),
        "gameLog": str(live_game_log),
        "gameLogSha256": sha(sibling_game_log),
        "errorCount": len(c_diag["errors"]) + len(g_diag["errors"]),
        "fatalCount": len(c_diag["fatals"]) + len(g_diag["fatals"]),
        "warnCount": len(c_diag["warns"]) + len(g_diag["warns"]),
        "consoleErrors": c_diag["errors"],
        "gameErrors": g_diag["errors"],
        "consoleFatals": c_diag["fatals"],
        "gameFatals": g_diag["fatals"],
        "consoleWarns": c_diag["warns"],
        "gameWarns": g_diag["warns"],
    }
    receipt_path.write_text(json.dumps(receipt, indent=2), encoding="utf-8")

    ctrl_dir = run_dir / "vanilla-control"
    ctrl_mods = ctrl_dir / "mods"
    ctrl_logs = ctrl_dir / "logs"
    ctrl_logs.mkdir(parents=True, exist_ok=True)
    ctrl_fapi = write_mod_jar(ctrl_mods / "fabric-api.jar", "fabric-api", b"fapi", year=dep_year)
    ctrl_lines = [
        "[12:00:00] [Render thread/INFO]: [ModPorterProbe] VANILLA_CONTROL_OK mode=control world=verify",
        "[12:00:01] [Render thread/INFO]: [ModPorterProbe] PASS mode=control reload=false",
    ] + list(control_warns or [])
    ctrl_text = "\n".join(ctrl_lines) + "\n"
    ctrl_c_log = run_dir / "vanilla-control.console.log"
    ctrl_g_log = ctrl_logs / "latest.log"
    ctrl_c_log.write_text(ctrl_text, encoding="utf-8")
    ctrl_g_log.write_text(ctrl_text, encoding="utf-8")
    ctrl_diag = vre.collect_diagnostics(ctrl_text, server=False)
    ctrl_receipt_path = run_dir / "vanilla-control.console.receipt.json"
    ctrl_receipt = {
        "mc": mc_version,
        "loader": "0.19.5",
        "dataVersion": 4790,
        "assetIndex": asset_index,
        "assetIndexSha256": asset_index_sha256,
        "gameDir": str(ctrl_dir),
        "launchFlags": flags,
        "exitCode": 0,
        "mods": [{"name": ctrl_fapi.name, "sha256": sha(ctrl_fapi), "size": ctrl_fapi.stat().st_size}],
        "consoleLog": str(ctrl_c_log),
        "consoleLogSha256": sha(ctrl_c_log),
        "gameLog": str(ctrl_g_log),
        "gameLogSha256": sha(ctrl_g_log),
        "errorCount": len(ctrl_diag["errors"]) * 2,
        "fatalCount": len(ctrl_diag["fatals"]) * 2,
        "warnCount": len(ctrl_diag["warns"]) * 2,
        "consoleErrors": ctrl_diag["errors"],
        "gameErrors": ctrl_diag["errors"],
        "consoleFatals": ctrl_diag["fatals"],
        "gameFatals": ctrl_diag["fatals"],
        "consoleWarns": ctrl_diag["warns"],
        "gameWarns": ctrl_diag["warns"],
    }
    ctrl_receipt_path.write_text(json.dumps(ctrl_receipt, indent=2), encoding="utf-8")

    audit_path = run_dir / "audit-v3.json"
    audit = {
        "schema": "modporter.fabric-diagnostic-audit.v3",
        "policy": "verified-upstream-and-vanilla.v2",
        "passed": True,
        "jeiWarnSeenInJeiLane": False,
        "totalFatals": 0,
        "totalErrors": 0,
        "totalVerifiedPreexisting": 0,
        "totalBlockingAttributed": 0,
        "totalBlockingUnknown": 0,
        "lanes": [{
            "lane": "lane2a-core",
            "strictPassed": True,
            "receipt": str(receipt_path),
            "receiptSha256": sha(receipt_path),
            "errorCount": 0,
            "fatalCount": 0,
            "verifiedPreexistingCount": 0,
            "blockingAttributedCount": 0,
            "blockingUnknownCount": 0,
        }],
    }
    audit_path.write_text(json.dumps(audit, indent=2), encoding="utf-8")

    spec = {
        "route": "fabric-1.21.1-to-fabric-26.1.2",
        "caseId": "demo",
        "lane": "lane2a-core",
        "kind": "client",
        "targetModId": target_mod_id,
        "receipt": str(receipt_path),
        "controlReceipt": str(ctrl_receipt_path),
        "dimensionReceipt": str(dim_receipt),
        "dimensionInputs": [str(app)],
        "extraActions": list(extra_actions or []),
    }
    return {
        "spec": spec,
        "receiptPath": receipt_path,
        "ctrlReceiptPath": ctrl_receipt_path,
        "consoleLog": console_log,
        "liveGameLog": live_game_log,
        "siblingGameLog": sibling_game_log,
        "dimReceipt": dim_receipt,
        "auditPath": audit_path,
        "fapi": fapi,
        "app": app,
        "env": {
            "mc": mc_version,
            "loader": "0.19.5",
            "dataVersion": 4790,
            "assetIndex": asset_index,
            "assetIndexSha256": asset_index_sha256,
            "launchFlags": flags,
        },
        "scenario": {
            "kind": "client",
            "mode": "core",
            "reload": False,
            "world": "verify",
            "requiredActions": list(extra_actions or []),
        },
    }


def make_server_fixture(root: Path, *, extra_console: list[str] | None = None,
                        extra_game: list[str] | None = None) -> tuple[dict, Path, Path]:
    run_dir = root / "srv"
    (run_dir / "logs").mkdir(parents=True, exist_ok=True)
    fapi = write_mod_jar(run_dir / "mods" / "fabric-api.jar", "fabric-api", b"fapi")
    app = write_jar(run_dir / "mods" / "appleskin.jar", b"appleskin")
    base = [
        "[12:00:00] [main/INFO]: Loading 2 mods:",
        "\t- fabric-api 0.155.5",
        "\t- appleskin 2.5.2",
        '[12:00:01] [Server thread/INFO]: Done (1.0s)! For help, type "help"',
        "[12:00:02] [Server thread/INFO]: Stopping server",
    ]
    c_text = "\n".join(base + list(extra_console or [])) + "\n"
    g_text = "\n".join(base + list(extra_game or [])) + "\n"
    c_log = run_dir / "console.log"
    g_log = run_dir / "logs" / "latest.log"
    c_log.write_text(c_text, encoding="utf-8")
    g_log.write_text(g_text, encoding="utf-8")
    cd = vre.collect_diagnostics(c_text, server=True)
    gd = vre.collect_diagnostics(g_text, server=True)
    rec = {
        "serverJar": "server.jar",
        "serverJarSha256": "b" * 64,
        "levelType": "minecraft:normal",
        "reachedDone": True,
        "exitCode": 0,
        "mods": [
            {"name": fapi.name, "sha256": sha(fapi), "size": fapi.stat().st_size},
            {"name": app.name, "sha256": sha(app), "size": app.stat().st_size},
        ],
        "consoleLog": str(c_log),
        "consoleLogSha256": sha(c_log),
        "gameLog": str(g_log),
        "gameLogSha256": sha(g_log),
        "errorCount": len(cd["errors"]) + len(gd["errors"]),
        "fatalCount": len(cd["fatals"]) + len(gd["fatals"]),
        "warnCount": len(cd["warns"]) + len(gd["warns"]),
        "consoleErrors": cd["errors"], "gameErrors": gd["errors"],
        "consoleFatals": cd["fatals"], "gameFatals": gd["fatals"],
        "consoleWarns": cd["warns"], "gameWarns": gd["warns"],
    }
    rp = run_dir / "lane1-server.receipt.json"
    rp.write_text(json.dumps(rec, indent=2), encoding="utf-8")

    ctrl_dir = root / "srv-ctrl"
    (ctrl_dir / "logs").mkdir(parents=True, exist_ok=True)
    cc_log = ctrl_dir / "console.log"
    cg_log = ctrl_dir / "logs" / "latest.log"
    ctrl_srv_txt = (
        "[12:00:00] [main/INFO]: ready\n"
        '[12:00:01] [Server thread/INFO]: Done (1.0s)! For help, type "help"\n'
        "[12:00:02] [Server thread/INFO]: Stopping server\n"
    )
    cc_log.write_text(ctrl_srv_txt, encoding="utf-8")
    cg_log.write_text(ctrl_srv_txt, encoding="utf-8")
    ctrl_fapi = write_mod_jar(ctrl_dir / "mods" / "fabric-api.jar", "fabric-api", b"fapi")
    ctrl_rec = {
        "serverJar": "server.jar",
        "serverJarSha256": "b" * 64,
        "levelType": "minecraft:normal",
        "reachedDone": True,
        "exitCode": 0,
        "mods": [{"name": ctrl_fapi.name, "sha256": sha(ctrl_fapi), "size": ctrl_fapi.stat().st_size}],
        "consoleLog": str(cc_log), "consoleLogSha256": sha(cc_log),
        "gameLog": str(cg_log), "gameLogSha256": sha(cg_log),
        "errorCount": 0, "fatalCount": 0, "warnCount": 0,
        "consoleErrors": [], "gameErrors": [],
        "consoleFatals": [], "gameFatals": [],
        "consoleWarns": [], "gameWarns": [],
    }
    ctrl_p = ctrl_dir / "srv-ctrl.receipt.json"
    ctrl_p.write_text(json.dumps(ctrl_rec, indent=2), encoding="utf-8")
    spec = {
        "route": "fabric-1.21.1-to-fabric-26.1.2",
        "caseId": "demo-srv",
        "lane": "lane1-server",
        "kind": "server",
        "receipt": str(rp),
        "controlReceipt": str(ctrl_p),
    }
    return spec, app, ctrl_p


def write_mod_jar(path: Path, mod_id: str, payload: bytes, *, year: int = 2024) -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(path, "w") as zf:
        zf.writestr(zipfile.ZipInfo("pkg/Mod.class", (year, 1, 1, 0, 0, 0)), payload)
        fmj = json.dumps({"schemaVersion": 1, "id": mod_id, "version": "1.0.0"}).encode("utf-8")
        zf.writestr(zipfile.ZipInfo("fabric.mod.json", (year, 1, 1, 0, 0, 0)), fmj)
    return path


def write_producer_jar(path: Path, route_id: str, *, status: str = "EXPERIMENTAL") -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(path, "w") as zf:
        routes = json.dumps([{"id": route_id, "from": "fabric@1.21.1", "to": "fabric@26.1.2", "status": status}])
        zf.writestr(zipfile.ZipInfo("routes/migrations.json", (2024, 1, 1, 0, 0, 0)), routes.encode("utf-8"))
    return path


def make_plan_and_manifest(
    root: Path,
    *,
    route: str = "fabric-1.21.1-to-fabric-26.1.2",
    case_id: str = "real-case",
    target_mod_id: str = "appleskin",
    with_second_case: bool = False,
) -> dict:
    fx = make_fixture(root, overwrite_latest=True)
    # Replace dummy JARs with real fabric.mod.json-bearing mod JARs and rewrite hashes cleanly
    fapi = write_mod_jar(fx["fapi"], "fabric-api", b"fapi-v1")
    app = write_mod_jar(fx["app"], target_mod_id, b"app-v1")
    rec = json.loads(fx["receiptPath"].read_text(encoding="utf-8"))
    rec["mods"] = [
        {"name": fapi.name, "sha256": sha(fapi), "size": fapi.stat().st_size},
        {"name": app.name, "sha256": sha(app), "size": app.stat().st_size},
    ]
    fx["receiptPath"].write_text(json.dumps(rec, indent=2), encoding="utf-8")
    audit = json.loads(fx["auditPath"].read_text(encoding="utf-8"))
    audit["targetModId"] = target_mod_id
    audit["lanes"][0]["receiptSha256"] = sha(fx["receiptPath"])
    fx["auditPath"].write_text(json.dumps(audit, indent=2), encoding="utf-8")

    # Ensure control fixture mod JAR also carries fabric.mod.json for strict control ID check
    ctrl_fapi_path = Path(json.loads(fx["ctrlReceiptPath"].read_text(encoding="utf-8"))["gameDir"]) / "mods" / "fabric-api.jar"
    ctrl_fapi = write_mod_jar(ctrl_fapi_path, "fabric-api", b"fapi-v1")
    ctrl_rec = json.loads(fx["ctrlReceiptPath"].read_text(encoding="utf-8"))
    ctrl_rec["mods"] = [{"name": ctrl_fapi.name, "sha256": sha(ctrl_fapi), "size": ctrl_fapi.stat().st_size}]
    fx["ctrlReceiptPath"].write_text(json.dumps(ctrl_rec, indent=2), encoding="utf-8")

    src_dir = root / "src-mod"
    src_dir.mkdir(parents=True, exist_ok=True)
    (src_dir / "build.gradle").write_text("plugins {}\n", encoding="utf-8")
    ported_dir = root / "ported-mod"
    (ported_dir / "src" / "main" / "java").mkdir(parents=True, exist_ok=True)
    (ported_dir / "src" / "main" / "resources").mkdir(parents=True, exist_ok=True)
    (ported_dir / "build.gradle").write_text("plugins {}\n", encoding="utf-8")
    (ported_dir / "src" / "main" / "java" / "Mod.java").write_text("class Mod {}\n", encoding="utf-8")
    (ported_dir / "src" / "main" / "resources" / "fabric.mod.json").write_text(
        json.dumps({"schemaVersion": 1, "id": target_mod_id, "version": "1.0.0"}), encoding="utf-8"
    )
    prov_doc = {"schema": "modporter.source-provenance.v1", "commit": "abc123", "modId": target_mod_id}
    prov_path = root / "provenance.json"
    prov_path.write_text(json.dumps(prov_doc) + "\n", encoding="utf-8")
    report_path = root / "report.md"
    report_path.write_text(
        f"# Report\n\n- Route: `{route}`\n**Total errors**: 0\n**Total skipped**: 0\n"
        f"- Verified zero issues across 1 Java files.\n",
        encoding="utf-8",
    )
    prod_jar = write_producer_jar(root / "modporter.jar", route)
    non_mod_jar = write_producer_jar(root / "not-a-mod.jar", route)

    src_inv = vre.compute_tree_inventory_sha256(src_dir)
    ported_inv = vre.compute_tree_inventory_sha256(ported_dir)
    prod_sha = sha(prod_jar)
    app_sha, app_payload = sha(app), vre.runtime_payload(app)
    fapi_sha, fapi_payload = sha(fapi), vre.runtime_payload(fapi)
    dim_doc = vdg.verify([fx["consoleLog"], fx["siblingGameLog"]], [src_dir, app], namespace=target_mod_id)
    fx["dimReceipt"].write_text(json.dumps(dim_doc, sort_keys=True, indent=2) + "\n", encoding="utf-8")

    planned_lane = {
        "lane": "lane2a-core",
        "kind": "client",
        "orderedModNames": [fapi.name, app.name],
        "orderedDependencyHashes": [{"name": fapi.name, "sha256": fapi_sha, "payload": fapi_payload}],
        "environment": fx["env"],
        "scenario": fx["scenario"],
        "requiredActions": ["dimension-receipt-match"],
        "requireDimensionReceipt": True,
        "requiredControl": {
            "kind": "client",
            "requireSameNonTargetMods": False,
            "orderedModNames": [ctrl_fapi.name],
            "orderedModHashes": [{"name": ctrl_fapi.name, "sha256": sha(ctrl_fapi), "payload": vre.runtime_payload(ctrl_fapi)}],
            "environment": fx["env"],
        },
    }
    planned_case = {
        "caseId": case_id,
        "inputKind": "native-1.21.1-upstream",
        "targetModId": target_mod_id,
        "sourceInventorySha256": src_inv,
        "provenanceSha256": sha(prov_path),
        "expectedSourceProvenance": prov_doc,
        "previousHop": None,
        "expectedCandidateProducerSha256": prod_sha,
        "allowedTestedProducerSha256s": [prod_sha],
        "expectedConversionReportSha256": sha(report_path),
        "expectedPortedInventorySha256": ported_inv,
        "expectedBuiltJarName": app.name,
        "expectedBuiltJarPayload": app_payload,
        "gametestEvidence": {"applicable": False, "reason": "No GameTest in fixture"},
        "requiredLanes": [planned_lane],
    }
    manifest_case = {
        "caseId": case_id,
        "inputKind": "native-1.21.1-upstream",
        "targetModId": target_mod_id,
        "verification": "fresh",
        "sourceProvenance": prov_doc,
        "sourceDir": str(src_dir),
        "sourceInventorySha256": src_inv,
        "provenancePath": str(prov_path),
        "provenanceSha256": sha(prov_path),
        "candidateProducer": prod_sha,
        "candidateProducerJar": str(prod_jar),
        "testedArtifactProducer": prod_sha,
        "testedArtifactProducerJar": str(prod_jar),
        "conversionReport": str(report_path),
        "conversionReportSha256": sha(report_path),
        "portedDir": str(ported_dir),
        "portedInventorySha256": ported_inv,
        "builtJar": str(app),
        "builtJarSha256": app_sha,
        "builtJarPayload": app_payload,
        "diagnosticAudit": str(fx["auditPath"]),
        "lanes": [{
            "lane": "lane2a-core",
            "kind": "client",
            "receipt": str(fx["receiptPath"]),
            "controlReceipt": str(fx["ctrlReceiptPath"]),
            "dimensionReceipt": str(fx["dimReceipt"]),
        }],
    }
    plan_cases = [planned_case]
    if with_second_case:
        c2 = json.loads(json.dumps(planned_case))
        c2["caseId"] = "second-case"
        plan_cases.append(c2)
    plan = {"schema": "modporter.fabric-acceptance-plan.v2", "route": route, "cases": plan_cases}
    manifest = {"schema": "modporter.fabric-verifiable-manifest.v1", "route": route, "cases": [manifest_case]}
    plan_path = root / "plan.json"
    manifest_path = root / "manifest.json"
    plan_path.write_text(json.dumps(plan, indent=2), encoding="utf-8")
    manifest_path.write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    return {
        "fx": fx, "plan": plan, "manifest": manifest,
        "planPath": plan_path, "manifestPath": manifest_path,
        "srcDir": src_dir, "portedDir": ported_dir, "reportPath": report_path,
        "prodJar": prod_jar, "nonModJar": non_mod_jar, "app": app, "fapi": fapi,
    }


class VerifyRuntimeEvidenceTest(unittest.TestCase):
    def test_positive_direct_and_overwritten_latest_with_sibling(self):
        with tempfile.TemporaryDirectory() as tmp:
            fx = make_fixture(Path(tmp), overwrite_latest=False)
            res = vre.verify_archived_lane(fx["spec"])
            self.assertEqual(res["gameLogResolution"], "direct")
            self.assertTrue(vre.verify_audit_receipt(fx["auditPath"], [res])["passed"])

        with tempfile.TemporaryDirectory() as tmp:
            fx = make_fixture(Path(tmp), overwrite_latest=True)
            before = fx["receiptPath"].read_bytes()
            res = vre.verify_archived_lane(fx["spec"])
            self.assertEqual(res["gameLogResolution"], "archived-sibling-copy")
            self.assertEqual(fx["receiptPath"].read_bytes(), before)

    def test_identical_events_still_need_two_independent_log_files(self):
        for control in (False, True):
            with self.subTest(control=control), tempfile.TemporaryDirectory() as tmp:
                spec, _, ctrl = make_server_fixture(Path(tmp))
                self.assertTrue(vre.verify_archived_lane(spec)["strictPassed"])
                receipt = Path(ctrl if control else spec["receipt"])
                data = json.loads(receipt.read_bytes())
                self.assertFalse(Path(data["consoleLog"]).samefile(data["gameLog"]))
                self.assertEqual(data["consoleLogSha256"], data["gameLogSha256"])
                data["gameLog"] = data["consoleLog"]
                receipt.write_text(json.dumps(data), encoding="utf-8")
                with self.assertRaisesRegex(ValueError, "distinct console and game log files"):
                    vre.verify_archived_lane(spec)

    def test_positive_exact_vanilla_server_overload(self):
        for lag_line in (EXACT_LAG_MC, EXACT_LAG_FQ):
            with tempfile.TemporaryDirectory() as tmp:
                spec, app, ctrl_p = make_server_fixture(Path(tmp), extra_console=[lag_line], extra_game=[lag_line])
                res = vre.verify_archived_lane(spec, strict=True)
                self.assertTrue(res["strictPassed"])
                self.assertEqual(res["allowedNoiseCount"], 2)
                self.assertEqual(res["blockingCount"], 0)
                out_json = Path(tmp) / "audit.json"
                proc = subprocess.run(
                    [sys.executable, "-B", str(AUDIT_SCRIPT), "--hop", "test",
                     "--server-control-receipt", str(ctrl_p),
                     "--server-receipt", f"lane1-server={spec['receipt']}",
                     "--out", str(out_json)],
                    capture_output=True, text=True,
                )
                self.assertEqual(proc.returncode, 0, proc.stdout + proc.stderr)
                doc = json.loads(out_json.read_text(encoding="utf-8"))
                self.assertTrue(doc["passed"])
                self.assertEqual(doc["policy"], "verified-upstream-and-vanilla.v2")
                self.assertEqual(doc["totalAllowedNoise"], 2)
                self.assertEqual(doc["totalBlockingUnknown"], 0)
                ok, reason = vre.evaluate_reuse(
                    route=spec["route"], case_id=spec["caseId"], lane_spec=spec,
                    expected_mod_paths=[app.parent / "fabric-api.jar", app],
                    expected_environment={"serverJar": "server.jar", "serverJarSha256": "b" * 64, "levelType": "minecraft:normal"},
                    expected_scenario={"kind": "server", "restart": False, "requiredActions": []},
                    audit_path=out_json,
                )
                self.assertTrue(ok, reason)

    def test_negative_mutated_server_overload_text(self):
        bad_lines = [
            "[12:00:01] [Worker-Main-1/WARN] [minecraft/MinecraftServer]: Can't keep up! Is the server overloaded? Running 2295ms or 45 ticks behind",
            "[12:00:01] [Server thread/WARN]: Can't keep up! Is the server overloaded? Running 2295ms or 45 ticks behind",
            "[12:00:01] [Server thread/WARN] [example/FakeServer]: Can't keep up! Is the server overloaded? Running 2295ms or 45 ticks behind",
            "[12:00:01] [Server thread/WARN] [minecraft/MinecraftServer]: Can't keep up! Is the server overloaded? Running -1ms or 45 ticks behind",
            "[12:00:01] [Server thread/WARN] [minecraft/MinecraftServer]: Can't keep up! Is the server overloaded! Running 2295ms or 45 ticks behind",
            "[12:00:01] [Server thread/WARN] [minecraft/MinecraftServer]: Can't keep up! Is the server overloaded? Running 2295ms or 45 ticks behind extra",
            "[12:00:01] [Server thread/ERROR] [minecraft/MinecraftServer]: Can't keep up! Is the server overloaded? Running 2295ms or 45 ticks behind",
        ]
        for bad in bad_lines:
            with self.subTest(line=bad):
                with tempfile.TemporaryDirectory() as tmp:
                    spec, app, ctrl_p = make_server_fixture(Path(tmp), extra_console=[bad], extra_game=[bad])
                    with self.assertRaises(ValueError):
                        vre.verify_archived_lane(spec, strict=True)
                    out_json = Path(tmp) / "audit.json"
                    proc = subprocess.run(
                        [sys.executable, "-B", str(AUDIT_SCRIPT), "--hop", "test",
                         "--server-control-receipt", str(ctrl_p),
                         "--server-receipt", f"lane1-server={spec['receipt']}",
                         "--out", str(out_json)],
                        capture_output=True, text=True,
                    )
                    self.assertNotEqual(proc.returncode, 0, bad)

    def test_negative_upstream_same_error_blocks_strict_and_reuse(self):
        warn = "[12:00:03] [Render thread/WARN]: Missing sound for event: minecraft:item.goat_horn.play"
        with tempfile.TemporaryDirectory() as tmp:
            fx = make_fixture(Path(tmp), console_tail=[warn], game_tail=[warn], control_warns=[warn])
            with self.assertRaisesRegex(ValueError, "blocked by"):
                vre.verify_archived_lane(fx["spec"], strict=True)
            ok, reason = vre.evaluate_reuse(
                route=fx["spec"]["route"], case_id=fx["spec"]["caseId"], lane_spec=fx["spec"],
                expected_mod_paths=[fx["fapi"], fx["app"]],
                expected_environment=fx["env"], expected_scenario=fx["scenario"],
            )
            self.assertFalse(ok)
            self.assertIn("blocked", reason)
            out_json = Path(tmp) / "audit.json"
            proc = subprocess.run(
                [sys.executable, "-B", str(AUDIT_SCRIPT), "--hop", "test",
                 "--control-receipt", str(fx["ctrlReceiptPath"]),
                 "--lane", f"lane2a-core={fx['receiptPath']}",
                 "--out", str(out_json)],
                capture_output=True, text=True,
            )
            self.assertNotEqual(proc.returncode, 0)
            doc = json.loads(out_json.read_text(encoding="utf-8"))
            self.assertFalse(doc["passed"])
            self.assertGreater(doc["totalBlockingAttributed"], 0)

    def test_negative_game_log_only_missing_model_blocks_strict(self):
        for bad in (
            "[12:00:03] [Render thread/WARN]: Missing model for location appleskin:item/fake",
            "[12:00:03] [Render thread/WARN]: Missing textures in model appleskin:block/fake",
        ):
            with self.subTest(line=bad):
                with tempfile.TemporaryDirectory() as tmp:
                    fx = make_fixture(Path(tmp), console_tail=[], game_tail=[bad])
                    with self.assertRaisesRegex(ValueError, "Missing"):
                        vre.verify_archived_lane(fx["spec"], strict=True)
                    out_json = Path(tmp) / "audit.json"
                    proc = subprocess.run(
                        [sys.executable, "-B", str(AUDIT_SCRIPT), "--hop", "test",
                         "--control-receipt", str(fx["ctrlReceiptPath"]),
                         "--lane", f"lane2a-core={fx['receiptPath']}",
                         "--out", str(out_json)],
                        capture_output=True, text=True,
                    )
                    self.assertNotEqual(proc.returncode, 0)
                    doc = json.loads(out_json.read_text(encoding="utf-8"))
                    self.assertFalse(doc["passed"])
                    self.assertEqual(doc["totalBlockingUnknown"], 1)

    def test_negative_jei_rei_control_cannot_exempt_missing_interface_or_render_anomaly(self):
        for line in (
            "[12:00:03] [main/WARN]: Error loading class: de/siphalor/amecs/key_modifiers/impl/AmecsKeyModifiersEarlyInit (java.lang.ClassNotFoundException: de/siphalor/amecs/key_modifiers/impl/AmecsKeyModifiersEarlyInit)",
            "[12:00:03] [Render thread/WARN]: Shader rendertype_entity_translucent_emissive could not find sampler named Sampler2 in the specified shader program.",
        ):
            with tempfile.TemporaryDirectory() as tmp:
                fx = make_fixture(Path(tmp), console_tail=[line], game_tail=[line], control_warns=[line])
                with self.assertRaisesRegex(ValueError, "blocked by"):
                    vre.verify_archived_lane(fx["spec"], strict=True)

    def test_positive_reuse_allows_repacked_target_jar_when_all_bindings_match(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            fx = make_fixture(root, overwrite_latest=True, target_year=2024)
            repacked_app = write_mod_jar(root / "repacked" / "appleskin.jar", "appleskin", b"appleskin", year=2026)
            self.assertNotEqual(sha(fx["app"]), sha(repacked_app))
            ok, info = vre.evaluate_reuse(
                route=fx["spec"]["route"], case_id=fx["spec"]["caseId"], lane_spec=fx["spec"],
                expected_mod_paths=[fx["fapi"], repacked_app],
                expected_environment=fx["env"], expected_scenario=fx["scenario"],
                audit_path=fx["auditPath"],
            )
            self.assertTrue(ok, info)

    def test_negative_missing_or_tampered_sibling_and_console_logs(self):
        with tempfile.TemporaryDirectory() as tmp:
            fx = make_fixture(Path(tmp), overwrite_latest=True)
            fx["siblingGameLog"].unlink()
            with self.assertRaisesRegex(ValueError, "missing"):
                vre.verify_archived_lane(fx["spec"])

        with tempfile.TemporaryDirectory() as tmp:
            fx = make_fixture(Path(tmp), overwrite_latest=True)
            fx["siblingGameLog"].write_text("tampered\n", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "SHA-256 mismatch"):
                vre.verify_archived_lane(fx["spec"])

        with tempfile.TemporaryDirectory() as tmp:
            fx = make_fixture(Path(tmp), overwrite_latest=False)
            fx["consoleLog"].write_text("tampered\n", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "Console log SHA-256 mismatch"):
                vre.verify_archived_lane(fx["spec"])

    def test_negative_forged_receipt_and_missing_actions(self):
        with tempfile.TemporaryDirectory() as tmp:
            fx = make_fixture(Path(tmp), overwrite_latest=False)
            bad = fx["consoleLog"].read_text(encoding="utf-8") + "[12:00:06] [main/ERROR]: boom\n"
            fx["consoleLog"].write_text(bad, encoding="utf-8")
            fx["liveGameLog"].write_text(bad, encoding="utf-8")
            rec = json.loads(fx["receiptPath"].read_text(encoding="utf-8"))
            rec["consoleLogSha256"] = sha(fx["consoleLog"])
            rec["gameLogSha256"] = sha(fx["liveGameLog"])
            fx["receiptPath"].write_text(json.dumps(rec), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "disagree with receipt"):
                vre.verify_archived_lane(fx["spec"])

        with tempfile.TemporaryDirectory() as tmp:
            fx = make_fixture(Path(tmp), overwrite_latest=False, extra_actions=["[ModPorterProbe] FOOD_EFFECTS_OK"])
            fx["spec"]["extraActions"] = ["[ModPorterProbe] FOOD_EFFECTS_OK", "[ModPorterProbe] MISSING_MARKER"]
            with self.assertRaisesRegex(ValueError, "MISSING_MARKER"):
                vre.verify_archived_lane(fx["spec"])

    def test_negative_swapped_dep_order_changed_dep_env_scenario(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            fx = make_fixture(root, overwrite_latest=True)
            ok, reason = vre.evaluate_reuse(
                route=fx["spec"]["route"], case_id=fx["spec"]["caseId"], lane_spec=fx["spec"],
                expected_mod_paths=[fx["app"], fx["fapi"]],
                expected_environment=fx["env"], expected_scenario=fx["scenario"],
            )
            self.assertFalse(ok)
            self.assertIn("runtimeKey mismatch", reason)

            new_fapi = write_jar(root / "other" / "fabric-api.jar", b"fapi-v2")
            ok, _ = vre.evaluate_reuse(
                route=fx["spec"]["route"], case_id=fx["spec"]["caseId"], lane_spec=fx["spec"],
                expected_mod_paths=[new_fapi, fx["app"]],
                expected_environment=fx["env"], expected_scenario=fx["scenario"],
            )
            self.assertFalse(ok)

            ok, _ = vre.evaluate_reuse(
                route=fx["spec"]["route"], case_id=fx["spec"]["caseId"], lane_spec=fx["spec"],
                expected_mod_paths=[fx["fapi"], fx["app"]],
                expected_environment={**fx["env"], "loader": "0.19.6"}, expected_scenario=fx["scenario"],
            )
            self.assertFalse(ok)

            ok, _ = vre.evaluate_reuse(
                route=fx["spec"]["route"], case_id=fx["spec"]["caseId"], lane_spec=fx["spec"],
                expected_mod_paths=[fx["fapi"], fx["app"]],
                expected_environment=fx["env"], expected_scenario={**fx["scenario"], "reload": True},
            )
            self.assertFalse(ok)

    def test_negative_rejects_legacy_v2_audit_and_tampered_dimension_receipt(self):
        with tempfile.TemporaryDirectory() as tmp:
            fx = make_fixture(Path(tmp), overwrite_latest=False)
            dim = json.loads(fx["dimReceipt"].read_text(encoding="utf-8"))
            dim["passed"] = False
            fx["dimReceipt"].write_text(json.dumps(dim), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "Dimension receipt"):
                vre.verify_archived_lane(fx["spec"])

        with tempfile.TemporaryDirectory() as tmp:
            fx = make_fixture(Path(tmp), overwrite_latest=False)
            vl = vre.verify_archived_lane(fx["spec"])
            audit = json.loads(fx["auditPath"].read_text(encoding="utf-8"))
            audit["schema"] = "modporter.fabric-diagnostic-audit.v2"
            fx["auditPath"].write_text(json.dumps(audit), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "legacy audit schema"):
                vre.verify_audit_receipt(fx["auditPath"], [vl])

    def test_positive_plan_bound_full_and_partial_manifest(self):
        with tempfile.TemporaryDirectory() as tmp:
            ctx = make_plan_and_manifest(Path(tmp))
            res = vre.verify_manifest(ctx["manifestPath"], ctx["planPath"])
            self.assertTrue(res["passed"])
            self.assertTrue(res["fullRouteAccepted"])
            self.assertEqual(res["scope"], "full-route")
            self.assertTrue(res["bindingsVerified"])

        with tempfile.TemporaryDirectory() as tmp:
            ctx = make_plan_and_manifest(Path(tmp), with_second_case=True)
            with self.assertRaisesRegex(ValueError, "exact planned order"):
                vre.verify_manifest(ctx["manifestPath"], ctx["planPath"])
            res = vre.verify_manifest(
                ctx["manifestPath"], ctx["planPath"], case_ids=["real-case"], allow_partial=True
            )
            self.assertTrue(res["passed"])
            self.assertFalse(res["fullRouteAccepted"])
            self.assertEqual(res["scope"], "partial-case")

    def test_negative_three_former_false_passes(self):
        with tempfile.TemporaryDirectory() as tmp:
            ctx = make_plan_and_manifest(Path(tmp))
            # (1) empty cases=[]
            m1 = Path(tmp) / "m_empty_cases.json"
            m1.write_text(json.dumps({**ctx["manifest"], "cases": []}), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "non-empty cases"):
                vre.verify_manifest(m1, ctx["planPath"])

            # (2) empty lanes=[] with real audit and builtJar
            m2 = Path(tmp) / "m_empty_lanes.json"
            c_empty = {**ctx["manifest"]["cases"][0], "lanes": []}
            m2.write_text(json.dumps({**ctx["manifest"], "cases": [c_empty]}), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "non-empty lanes"):
                vre.verify_manifest(m2, ctx["planPath"])

            # (3a) builtJar substituted with non-mod JAR (e.g. modporter-0.5.10-all.jar)
            m3a = Path(tmp) / "m_spoof_jar.json"
            c_spoof = {
                **ctx["manifest"]["cases"][0],
                "builtJar": str(ctx["nonModJar"]),
                "builtJarSha256": sha(ctx["nonModJar"]),
                "builtJarPayload": vre.runtime_payload(ctx["nonModJar"]),
            }
            m3a.write_text(json.dumps({**ctx["manifest"], "cases": [c_spoof]}), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "filename mismatch|fabric.mod.json"):
                vre.verify_manifest(m3a, ctx["planPath"])

            # (3b) zero testedArtifactProducer
            m3b = Path(tmp) / "m_zero_tested.json"
            c_z1 = {**ctx["manifest"]["cases"][0], "testedArtifactProducer": "0" * 64}
            m3b.write_text(json.dumps({**ctx["manifest"], "cases": [c_z1]}), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "Invalid or zero SHA-256"):
                vre.verify_manifest(m3b, ctx["planPath"])

            # (3c) zero candidateProducer
            m3c = Path(tmp) / "m_zero_cand.json"
            c_z2 = {**ctx["manifest"]["cases"][0], "candidateProducer": "0" * 64}
            m3c.write_text(json.dumps({**ctx["manifest"], "cases": [c_z2]}), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "Invalid or zero SHA-256"):
                vre.verify_manifest(m3c, ctx["planPath"])

    def test_negative_duplicates_reordering_partial_audit_and_tampered_bindings(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            ctx = make_plan_and_manifest(root)
            c0 = ctx["manifest"]["cases"][0]

            # Duplicate case
            m_dup_c = root / "dup_c.json"
            m_dup_c.write_text(json.dumps({**ctx["manifest"], "cases": [c0, c0]}), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "duplicate caseId"):
                vre.verify_manifest(m_dup_c, ctx["planPath"])

            # Duplicate lane
            m_dup_l = root / "dup_l.json"
            m_dup_l.write_text(json.dumps({**ctx["manifest"], "cases": [{**c0, "lanes": [c0["lanes"][0], c0["lanes"][0]]}]}), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "duplicate lanes"):
                vre.verify_manifest(m_dup_l, ctx["planPath"])

            # Wrong route
            m_route = root / "bad_route.json"
            m_route.write_text(json.dumps({**ctx["manifest"], "route": "forge@1.20.1-to-neoforge@1.21.1"}), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "route mismatch"):
                vre.verify_manifest(m_route, ctx["planPath"])

            # Producer JAR missing active route
            bad_prod = write_producer_jar(root / "bad-prod.jar", "other-route")
            m_prod = root / "bad_prod.json"
            m_prod.write_text(json.dumps({**ctx["manifest"], "cases": [{**c0, "candidateProducerJar": str(bad_prod)}]}), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "Producer JAR SHA-256 mismatch"):
                vre.verify_manifest(m_prod, ctx["planPath"])

            # Evaluate_reuse rejects partial audit when required_lane_names has extra lane
            ok, reason = vre.evaluate_reuse(
                route=ctx["plan"]["route"], case_id=c0["caseId"], lane_spec={
                    **c0["lanes"][0], "route": ctx["plan"]["route"], "caseId": c0["caseId"], "targetModId": "appleskin"
                },
                expected_mod_paths=[ctx["fapi"], ctx["app"]],
                expected_environment=ctx["fx"]["env"], expected_scenario=ctx["fx"]["scenario"],
                audit_path=ctx["fx"]["auditPath"], expected_built_jar=ctx["app"], target_mod_id="appleskin",
                required_lane_names=["lane2a-core", "lane3-jei"],
            )
            self.assertFalse(ok)
            self.assertIn("do not match required lane set", reason)

            # Evaluate_reuse rejects swapped target JAR
            swapped = write_mod_jar(root / "swapped" / ctx["app"].name, "other_mod", b"other")
            ok, reason = vre.evaluate_reuse(
                route=ctx["plan"]["route"], case_id=c0["caseId"], lane_spec={
                    **c0["lanes"][0], "route": ctx["plan"]["route"], "caseId": c0["caseId"], "targetModId": "appleskin"
                },
                expected_mod_paths=[ctx["fapi"], swapped],
                expected_environment=ctx["fx"]["env"], expected_scenario=ctx["fx"]["scenario"],
                expected_built_jar=ctx["app"], target_mod_id="appleskin",
            )
            self.assertFalse(ok)
            self.assertIn("does not match expected builtJar", reason)

            # Tampered conversion report (error > 0)
            bad_rep = root / "bad_report.md"
            bad_rep.write_text(f"- Route: `{ctx['plan']['route']}`\n**Total errors**: 1\n**Total skipped**: 0\nacross 1 Java files.\n", encoding="utf-8")
            m_rep = root / "bad_rep.json"
            m_rep.write_text(json.dumps({**ctx["manifest"], "cases": [{**c0, "conversionReport": str(bad_rep), "conversionReportSha256": sha(bad_rep)}]}), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "disagrees with plan|not clean"):
                vre.verify_manifest(m_rep, ctx["planPath"])

            # Tampered source tree
            (ctx["srcDir"] / "extra.java").write_text("// changed\n", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "sourceInventorySha256 mismatch"):
                vre.verify_manifest(ctx["manifestPath"], ctx["planPath"])

    def test_negative_dependency_order_and_env_mismatch_against_plan(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            ctx = make_plan_and_manifest(root)
            plan = json.loads(ctx["planPath"].read_text(encoding="utf-8"))
            pl = plan["cases"][0]["requiredLanes"][0]
            # Swap expected mod order in plan
            pl["orderedModNames"] = list(reversed(pl["orderedModNames"]))
            p_ord = root / "plan_ord.json"
            p_ord.write_text(json.dumps(plan), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "loaded mod order mismatch"):
                vre.verify_manifest(ctx["manifestPath"], p_ord)

            # Change expected loader version in plan
            plan2 = json.loads(ctx["planPath"].read_text(encoding="utf-8"))
            plan2["cases"][0]["requiredLanes"][0]["environment"]["loader"] = "0.19.9"
            p_env = root / "plan_env.json"
            p_env.write_text(json.dumps(plan2), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "environment mismatch"):
                vre.verify_manifest(ctx["manifestPath"], p_env)

            # Audit missing a required lane (strict-clean substitution)
            plan3 = json.loads(ctx["planPath"].read_text(encoding="utf-8"))
            audit = json.loads(ctx["fx"]["auditPath"].read_text(encoding="utf-8"))
            audit["lanes"].append({**audit["lanes"][0], "lane": "lane3-jei"})
            ctx["fx"]["auditPath"].write_text(json.dumps(audit), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "strict-clean audits are forbidden|do not match required lane set"):
                vre.verify_manifest(ctx["manifestPath"], ctx["planPath"])

    def test_negative_reported_threadtweak_stale_receipt_error_and_fatal(self):
        for line in ("[ERROR] Missing model example:orb", "[FATAL] Registry failed"):
            with self.subTest(line=line):
                with tempfile.TemporaryDirectory() as tmp:
                    fx = make_fixture(Path(tmp), overwrite_latest=True)
                    # Stale receipt: append ONLY to game log and update gameLog + gameLogSha256
                    g_text = fx["siblingGameLog"].read_text(encoding="utf-8") + line + "\n"
                    fx["siblingGameLog"].write_text(g_text, encoding="utf-8")
                    rec = json.loads(fx["receiptPath"].read_text(encoding="utf-8"))
                    rec["gameLog"] = str(fx["siblingGameLog"])
                    rec["gameLogSha256"] = sha(fx["siblingGameLog"])
                    fx["receiptPath"].write_text(json.dumps(rec, indent=2), encoding="utf-8")

                    with self.assertRaisesRegex(ValueError, "disagree with receipt"):
                        vre.verify_archived_lane(fx["spec"], strict=True)
                    ok, reason = vre.evaluate_reuse(
                        route=fx["spec"]["route"], case_id=fx["spec"]["caseId"], lane_spec=fx["spec"],
                        expected_mod_paths=[fx["fapi"], fx["app"]],
                        expected_environment=fx["env"], expected_scenario=fx["scenario"],
                    )
                    self.assertFalse(ok)
                    self.assertIn("disagree with receipt", reason)
                    out_json = Path(tmp) / "audit.json"
                    proc = subprocess.run(
                        [sys.executable, "-B", str(AUDIT_SCRIPT), "--hop", "test",
                         "--control-receipt", str(fx["ctrlReceiptPath"]),
                         "--lane", f"lane2a-core={fx['receiptPath']}",
                         "--out", str(out_json)],
                        capture_output=True, text=True,
                    )
                    self.assertNotEqual(proc.returncode, 0, proc.stdout + proc.stderr)

                # Updated receipt: must still block Strict
                with tempfile.TemporaryDirectory() as tmp:
                    fx = make_fixture(Path(tmp), console_tail=[], game_tail=[line])
                    with self.assertRaisesRegex(ValueError, "non-zero errors|fatals"):
                        vre.verify_archived_lane(fx["spec"], strict=True)

    def test_negative_threadless_and_nonstandard_severity_prefixes(self):
        bad_lines = [
            "[WARN] Unexplained warning",
            "[WARNING] Unexplained warning",
            "[ERROR] Missing model example:orb",
            "[FATAL] Registry failed",
            "[SEVERE] Registry failed",
            "[12:00:00] [ERROR] Missing model example:orb",
            "[main] [SEVERE] Crash",
            "WARNING: A terminally deprecated method in sun.misc.Unsafe has been called",
            "ERROR: Missing codec",
            "FATAL: Out of memory",
            "SEVERE: Mixin failed",
            "WARN: Something went wrong",
            "2026-12-23 12:00:00 ERROR: Non-standard error",
            "[12:00:00] [main/INFO] [STDOUT]: ERROR: Wrapped error",
            "\x1b[33m[WARN] ANSI colored warning\x1b[0m",
        ]
        for line in bad_lines:
            for side in ("console", "game"):
                with self.subTest(side=side, line=line):
                    with tempfile.TemporaryDirectory() as tmp:
                        kw = {"console_tail": [line], "game_tail": []} if side == "console" else {"console_tail": [], "game_tail": [line]}
                        fx = make_fixture(Path(tmp), **kw)
                        with self.assertRaises(ValueError):
                            vre.verify_archived_lane(fx["spec"], strict=True)
                        ok, _ = vre.evaluate_reuse(
                            route=fx["spec"]["route"], case_id=fx["spec"]["caseId"], lane_spec=fx["spec"],
                            expected_mod_paths=[fx["fapi"], fx["app"]],
                            expected_environment=fx["env"], expected_scenario=fx["scenario"],
                        )
                        self.assertFalse(ok)
                        out_json = Path(tmp) / "audit.json"
                        proc = subprocess.run(
                            [sys.executable, "-B", str(AUDIT_SCRIPT), "--hop", "test",
                             "--control-receipt", str(fx["ctrlReceiptPath"]),
                             "--lane", f"lane2a-core={fx['receiptPath']}",
                             "--out", str(out_json)],
                            capture_output=True, text=True,
                        )
                        self.assertNotEqual(proc.returncode, 0, f"{side}: {line}")

    def test_negative_threadless_mimics_of_environmental_notices(self):
        client_mimics = [
            "[WARN] Can't keep up! Is the server overloaded? Running 2295ms or 45 ticks behind",
            "[WARN] Ignoring chat session from ModPorterTest due to missing Services public key",
            "[WARN] Unable to play empty soundEvent: minecraft:entity.zombie.ambient",
        ]
        for line in client_mimics:
            with self.subTest(kind="client", line=line):
                with tempfile.TemporaryDirectory() as tmp:
                    fx = make_fixture(Path(tmp), console_tail=[line], game_tail=[line], control_warns=[line])
                    with self.assertRaisesRegex(ValueError, "blocked by"):
                        vre.verify_archived_lane(fx["spec"], strict=True)
        srv_mimics = [
            "[WARN] Can't keep up! Is the server overloaded? Running 2295ms or 45 ticks behind",
            "[WARN] **** SERVER IS RUNNING IN OFFLINE/INSECURE MODE!",
        ]
        for line in srv_mimics:
            with self.subTest(kind="server", line=line):
                with tempfile.TemporaryDirectory() as tmp:
                    spec, _, _ = make_server_fixture(Path(tmp), extra_console=[line], extra_game=[line])
                    with self.assertRaisesRegex(ValueError, "blocked by"):
                        vre.verify_archived_lane(spec, strict=True)

    def test_negative_six_manifest_binding_holes(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            ctx = make_plan_and_manifest(root)
            c0 = ctx["manifest"]["cases"][0]

            # 1) Swapped conversionReport + sha256
            other_rep = root / "other-report.md"
            other_rep.write_text(
                f"# Report\n\n- Route: `{ctx['plan']['route']}`\n**Total errors**: 0\n**Total skipped**: 0\n"
                f"- Verified across 99 Java files.\n",
                encoding="utf-8",
            )
            m1 = root / "hole1.json"
            m1.write_text(json.dumps({**ctx["manifest"], "cases": [{**c0, "conversionReport": str(other_rep), "conversionReportSha256": sha(other_rep)}]}), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "disagrees with plan"):
                vre.verify_manifest(m1, ctx["planPath"])

            # 2) Swapped portedDir + portedInventorySha256 (wrong mod id)
            other_port = root / "other-ported"
            (other_port / "src" / "main" / "resources").mkdir(parents=True, exist_ok=True)
            (other_port / "src" / "main" / "resources" / "fabric.mod.json").write_text(
                json.dumps({"schemaVersion": 1, "id": "other_mod", "version": "1.0.0"}), encoding="utf-8"
            )
            m2 = root / "hole2.json"
            m2.write_text(json.dumps({**ctx["manifest"], "cases": [{**c0, "portedDir": str(other_port), "portedInventorySha256": vre.compute_tree_inventory_sha256(other_port)}]}), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "fabric.mod.json id mismatch|portedInventorySha256 mismatch"):
                vre.verify_manifest(m2, ctx["planPath"])

            # 3) Mutated sourceProvenance.commit
            bad_prov = {**c0["sourceProvenance"], "commit": "deadbeef"}
            m3 = root / "hole3.json"
            m3.write_text(json.dumps({**ctx["manifest"], "cases": [{**c0, "sourceProvenance": bad_prov}]}), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "sourceProvenance mismatch"):
                vre.verify_manifest(m3, ctx["planPath"])

            # 4) Missing controlReceipt
            no_ctrl = {**c0, "lanes": [{k: v for k, v in c0["lanes"][0].items() if k != "controlReceipt"}]}
            m4 = root / "hole4.json"
            m4.write_text(json.dumps({**ctx["manifest"], "cases": [no_ctrl]}), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "missing mandatory independent controlReceipt"):
                vre.verify_manifest(m4, ctx["planPath"])

            # 5) Self-attestation: controlReceipt points to lane receipt itself
            self_ctrl = {**c0, "lanes": [{**c0["lanes"][0], "controlReceipt": c0["lanes"][0]["receipt"]}]}
            m5 = root / "hole5.json"
            m5.write_text(json.dumps({**ctx["manifest"], "cases": [self_ctrl]}), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "cannot be the tested receipt itself"):
                vre.verify_manifest(m5, ctx["planPath"])

            # 6) Previous-hop h1Producer mutation check (on chained case)
            plan_ch = json.loads(ctx["planPath"].read_text(encoding="utf-8"))
            pc = plan_ch["cases"][0]
            pc["inputKind"] = "h1-chained-output"
            pc["provenanceSha256"] = None
            pc["expectedSourceProvenance"] = {"modId": "appleskin", "h1Producer": sha(ctx["prodJar"])}
            pc["previousHop"] = {
                "route": ctx["plan"]["route"],
                "expectedProducerSha256": sha(ctx["prodJar"]),
                "expectedConversionReportSha256": sha(ctx["reportPath"]),
                "expectedPortedInventorySha256": vre.compute_tree_inventory_sha256(ctx["srcDir"]),
                "expectedBuiltJarSha256": sha(ctx["app"]),
                "expectedBuiltJarPayload": vre.runtime_payload(ctx["app"]),
            }
            p_ch = root / "plan_chain.json"
            p_ch.write_text(json.dumps(plan_ch), encoding="utf-8")
            m6 = root / "hole6.json"
            m6.write_text(json.dumps({**ctx["manifest"], "cases": [{
                **c0,
                "inputKind": "h1-chained-output",
                "sourceProvenance": {"modId": "appleskin", "h1Producer": "1" * 64},
                "provenancePath": None,
                "provenanceSha256": None,
                "previousHop": {
                    "route": ctx["plan"]["route"],
                    "producerSha256": sha(ctx["prodJar"]),
                    "producerJar": str(ctx["prodJar"]),
                    "portedDir": str(ctx["srcDir"]),
                    "conversionReport": str(ctx["reportPath"]),
                    "conversionReportSha256": sha(ctx["reportPath"]),
                    "builtJar": str(ctx["app"]),
                },
            }]}), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "sourceProvenance mismatch|h1Producer"):
                vre.verify_manifest(m6, p_ch)

    def test_negative_gametest_mismatch_and_server_restart_continuity(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            ctx = make_plan_and_manifest(root)
            (ctx["srcDir"] / "GameTest.java").write_text("@GameTest class T {}\n", encoding="utf-8")
            plan = json.loads(ctx["planPath"].read_text(encoding="utf-8"))
            plan["cases"][0]["sourceInventorySha256"] = vre.compute_tree_inventory_sha256(ctx["srcDir"])
            p_gt = root / "plan_gt.json"
            p_gt.write_text(json.dumps(plan), encoding="utf-8")
            m_gt = root / "m_gt.json"
            c0 = {**ctx["manifest"]["cases"][0], "sourceInventorySha256": plan["cases"][0]["sourceInventorySha256"]}
            m_gt.write_text(json.dumps({**ctx["manifest"], "cases": [c0]}), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "gametestEvidence.applicable=False"):
                vre.verify_manifest(m_gt, p_gt)

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            # Server boot 1 & boot 2 continuity test
            spec1, app, ctrl_p = make_server_fixture(root / "b1")
            r1 = json.loads(Path(spec1["receipt"]).read_text(encoding="utf-8"))
            r1["runDir"] = str(Path(spec1["receipt"]).parent)
            r1["serverWorldDir"] = str(Path(spec1["receipt"]).parent / "world")
            r1["restart"] = False
            r1["worldExistedBeforeStart"] = False
            r1["worldLevelDatSha256Before"] = ""
            r1["worldLevelDatSha256After"] = "c" * 64
            Path(spec1["receipt"]).write_text(json.dumps(r1, indent=2), encoding="utf-8")
            res1 = vre.verify_archived_lane(spec1, strict=True)
            self.assertEqual(res1["worldLevelDatSha256After"], "c" * 64)

            spec2, _, ctrl_p2 = make_server_fixture(root / "b2")
            r2 = json.loads(Path(spec2["receipt"]).read_text(encoding="utf-8"))
            r2["runDir"] = r1["runDir"]
            r2["serverWorldDir"] = r1["serverWorldDir"]
            r2["restart"] = True
            r2["worldExistedBeforeStart"] = True
            r2["worldLevelDatSha256Before"] = "c" * 64
            r2["worldLevelDatSha256After"] = "d" * 64
            Path(spec2["receipt"]).write_text(json.dumps(r2, indent=2), encoding="utf-8")
            # Control restart mismatch must fail
            with self.assertRaisesRegex(ValueError, "restart mismatch"):
                vre.verify_archived_lane(spec2, strict=True)
            # Align control restart=True -> passes
            cr = json.loads(ctrl_p2.read_text(encoding="utf-8"))
            cr["restart"] = True
            ctrl_p2.write_text(json.dumps(cr, indent=2), encoding="utf-8")
            res2 = vre.verify_archived_lane(spec2, strict=True)
            self.assertTrue(res2["restart"])

    def test_positive_and_negative_mixed_fresh_and_reused_producer_lanes(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            ctx = make_plan_and_manifest(root)
            old_prod = write_producer_jar(root / "old-modporter.jar", ctx["plan"]["route"])
            # Make old_prod bytes distinct from prodJar
            with zipfile.ZipFile(old_prod, "a") as zf:
                zf.writestr("META-INF/old.txt", b"old")
            old_sha = sha(old_prod)
            repacked_app = write_mod_jar(root / "repacked" / ctx["app"].name, "appleskin", b"app-v1", year=2026)
            self.assertNotEqual(sha(repacked_app), sha(ctx["app"]))
            self.assertEqual(vre.runtime_payload(repacked_app), vre.runtime_payload(ctx["app"]))

            plan = json.loads(ctx["planPath"].read_text(encoding="utf-8"))
            plan["cases"][0]["allowedTestedProducerSha256s"] = [sha(ctx["prodJar"]), old_sha]
            p2 = root / "plan_mix.json"
            p2.write_text(json.dumps(plan), encoding="utf-8")

            c0 = json.loads(json.dumps(ctx["manifest"]["cases"][0]))
            c0["lanes"][0]["verification"] = "reused"
            c0["lanes"][0]["testedArtifactProducer"] = old_sha
            c0["lanes"][0]["testedArtifactProducerJar"] = str(old_prod)
            c0["lanes"][0]["testedJar"] = str(ctx["app"])  # matches staged receipt JAR
            m2 = root / "man_mix.json"
            m2.write_text(json.dumps({**ctx["manifest"], "cases": [c0]}), encoding="utf-8")
            res = vre.verify_manifest(m2, p2)
            self.assertTrue(res["fullRouteAccepted"])
            self.assertEqual(res["cases"][0]["lanes"][0]["verification"], "reused")
            self.assertEqual(res["cases"][0]["lanes"][0]["testedArtifactProducer"], old_sha)

            # Fresh lane with mismatched producer must fail
            c0_bad = json.loads(json.dumps(c0))
            c0_bad["lanes"][0]["verification"] = "fresh"
            m_bad = root / "man_bad_mix.json"
            m_bad.write_text(json.dumps({**ctx["manifest"], "cases": [c0_bad]}), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "fresh lane requires testedArtifactProducer == candidateProducer"):
                vre.verify_manifest(m_bad, p2)

    def test_portable_validation_dir_no_hardcoded_machine_paths_or_skips(self):
        import re as _re
        self.assertTrue(AUDIT_SCRIPT.is_file(), f"Missing repo-local audit script: {AUDIT_SCRIPT}")
        drive_rx = _re.compile(r"[A-Za-z]:\\\\")
        files = [AUDIT_SCRIPT, Path(vre.__file__), Path(__file__)]
        for backend in (SCRIPTS_DIR.parent / "backends").glob("fabric-*"):
            files.extend((backend / "validation").iterdir())
        for p in files:
            if not p.is_file() or p.suffix not in {".py", ".json"}:
                continue
            txt = p.read_text(encoding="utf-8")
            if p.name != Path(__file__).name:
                self.assertIsNone(drive_rx.search(txt), f"Hardcoded drive path in {p.name}")
                self.assertNotIn("if AUDIT_SCRIPT.is_file():", txt, f"Silent skip in {p.name}")
        self_txt = Path(__file__).read_text(encoding="utf-8")
        # Exclude this assertion line itself by checking for executable guard pattern
        self.assertNotRegex(self_txt, r"(?m)^\s*if\s+AUDIT_SCRIPT\.is_file\(\)\s*:")
        self.assertNotRegex(self_txt, r'Path\(r"[A-Za-z]:\\')

    def test_negative_dimension_receipt_mutations_rejected_by_verify_manifest(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            ctx = make_plan_and_manifest(root)
            c0 = ctx["manifest"]["cases"][0]
            orig_dim = json.loads(ctx["fx"]["dimReceipt"].read_text(encoding="utf-8"))

            # 1) delete worldContent
            d1 = json.loads(json.dumps(orig_dim))
            d1.pop("worldContent", None)
            p1 = root / "dim_no_wc.json"
            p1.write_text(json.dumps(d1), encoding="utf-8")
            m1 = root / "m_no_wc.json"
            m1.write_text(json.dumps({**ctx["manifest"], "cases": [{**c0, "lanes": [{**c0["lanes"][0], "dimensionReceipt": str(p1)}]}]}), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "missing worldContent"):
                vre.verify_manifest(m1, ctx["planPath"])

            # 2) mutate namespace and restored=False
            d2 = json.loads(json.dumps(orig_dim))
            d2["worldContent"]["namespace"] = "wrongmod"
            d2["worldContent"]["restored"] = False
            p2 = root / "dim_bad_ns.json"
            p2.write_text(json.dumps(d2), encoding="utf-8")
            m2 = root / "m_bad_ns.json"
            m2.write_text(json.dumps({**ctx["manifest"], "cases": [{**c0, "lanes": [{**c0["lanes"][0], "dimensionReceipt": str(p2)}]}]}), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "namespace mismatch"):
                vre.verify_manifest(m2, ctx["planPath"])

            # 3) tamper contract.verifier
            d3 = json.loads(json.dumps(orig_dim))
            d3["contract"]["verifier"] = "f" * 64
            p3 = root / "dim_bad_contract.json"
            p3.write_text(json.dumps(d3), encoding="utf-8")
            m3 = root / "m_bad_contract.json"
            m3.write_text(json.dumps({**ctx["manifest"], "cases": [{**c0, "lanes": [{**c0["lanes"][0], "dimensionReceipt": str(p3)}]}]}), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "contract mismatch"):
                vre.verify_manifest(m3, ctx["planPath"])

            # 4) swap with another mod's valid dimension receipt
            other_fx = make_fixture(root / "other", overwrite_latest=True, target_mod_id="othermod")
            m4 = root / "m_swap_dim.json"
            m4.write_text(json.dumps({**ctx["manifest"], "cases": [{**c0, "lanes": [{**c0["lanes"][0], "dimensionReceipt": str(other_fx["dimReceipt"])}]}]}), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "namespace mismatch"):
                vre.verify_manifest(m4, ctx["planPath"])

            # 5) delete worldContent.inventory
            d5 = json.loads(json.dumps(orig_dim))
            d5["worldContent"].pop("inventory", None)
            p5 = root / "dim_no_inv.json"
            p5.write_text(json.dumps(d5), encoding="utf-8")
            m5 = root / "m_no_inv.json"
            m5.write_text(json.dumps({**ctx["manifest"], "cases": [{**c0, "lanes": [{**c0["lanes"][0], "dimensionReceipt": str(p5)}]}]}), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "inventory"):
                vre.verify_manifest(m5, ctx["planPath"])

            # 6) unvisited dimension declared in built JAR
            with zipfile.ZipFile(ctx["app"], "a") as zf:
                zf.writestr("data/appleskin/dimension/unvisited.json", b"{}")
            plan_d = json.loads(ctx["planPath"].read_text(encoding="utf-8"))
            plan_d["cases"][0]["expectedBuiltJarPayload"] = vre.runtime_payload(ctx["app"])
            p_d = root / "plan_dim.json"
            p_d.write_text(json.dumps(plan_d), encoding="utf-8")
            rec = json.loads(ctx["fx"]["receiptPath"].read_text(encoding="utf-8"))
            rec["mods"][1]["sha256"] = sha(ctx["app"])
            rec["mods"][1]["size"] = ctx["app"].stat().st_size
            ctx["fx"]["receiptPath"].write_text(json.dumps(rec, indent=2), encoding="utf-8")
            aud = json.loads(ctx["fx"]["auditPath"].read_text(encoding="utf-8"))
            aud["lanes"][0]["receiptSha256"] = sha(ctx["fx"]["receiptPath"])
            ctx["fx"]["auditPath"].write_text(json.dumps(aud, indent=2), encoding="utf-8")
            m6 = root / "m_unvisited_dim.json"
            m6.write_text(json.dumps({**ctx["manifest"], "cases": [{**c0, "builtJarSha256": sha(ctx["app"]), "builtJarPayload": vre.runtime_payload(ctx["app"])}]}), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "absent from the running server"):
                vre.verify_manifest(m6, p_d)

    def _build_synthetic_vanilla_1211(
        self,
        root: Path,
        *,
        sounds_doc: dict | None = None,
        fsh_body: str = "uniform sampler2D Sampler0; void main() { gl_FragColor = texture(Sampler0, vec2(0.0)); }",
        include_events_in_jar: bool = True,
    ) -> tuple[Path, Path, dict]:
        assets_dir = root / "assets"
        (assets_dir / "indexes").mkdir(parents=True, exist_ok=True)
        snd_bytes = json.dumps(sounds_doc if sounds_doc is not None else {"entity.cow.ambient": {"sounds": []}}).encode("utf-8")
        snd_sha1 = hashlib.sha1(snd_bytes).hexdigest()
        snd_obj = assets_dir / "objects" / snd_sha1[:2] / snd_sha1
        snd_obj.parent.mkdir(parents=True, exist_ok=True)
        snd_obj.write_bytes(snd_bytes)
        idx_bytes = json.dumps({"objects": {"minecraft/sounds.json": {"hash": snd_sha1, "size": len(snd_bytes)}}}).encode("utf-8")
        idx_p = assets_dir / "indexes" / "17.json"
        idx_p.write_bytes(idx_bytes)
        client_jar = root / "1.21.1.jar"
        with zipfile.ZipFile(client_jar, "w") as zf:
            if include_events_in_jar:
                zf.writestr("avp.class", b"\xca\xfe\xba\xbe item.goat_horn.play entity.goat.screaming.horn_break")
            zf.writestr(
                "assets/minecraft/shaders/core/rendertype_entity_translucent_emissive.json",
                json.dumps({
                    "vertex": "rendertype_entity_translucent_emissive",
                    "fragment": "rendertype_entity_translucent_emissive",
                    "samplers": [{"name": "Sampler0"}, {"name": "Sampler1"}, {"name": "Sampler2"}],
                }),
            )
            zf.writestr(
                "assets/minecraft/shaders/core/rendertype_entity_translucent_emissive.vsh",
                "uniform sampler2D Sampler1; uniform sampler2D Sampler2; void main() { gl_Position = vec4(Sampler1); }",
            )
            zf.writestr(
                "assets/minecraft/shaders/core/rendertype_entity_translucent_emissive.fsh",
                fsh_body,
            )
        tve = {
            "mc": "1.21.1",
            "assetIndex": "17",
            "assetIndexSha256": sha(idx_p),
            "soundsObjectSha1": snd_sha1,
            "soundsSha256": hashlib.sha256(snd_bytes).hexdigest(),
            "clientJarSha256": sha(client_jar),
        }
        return assets_dir, client_jar, tve

    def test_positive_verified_preexisting_vanilla_1211_sounds_and_shader(self):
        warns = [
            "[12:00:00] [Render thread/WARN] [net.minecraft.class_1140]: Missing sound for event: minecraft:item.goat_horn.play",
            "[12:00:00] [Render thread/WARN] [net.minecraft.class_1140]: Missing sound for event: minecraft:entity.goat.screaming.horn_break",
            "[12:00:00] [Render thread/WARN] [net.minecraft.class_5944]: Shader rendertype_entity_translucent_emissive could not find sampler named Sampler2 in the specified shader program.",
        ]
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            assets_dir, client_jar, tve = self._build_synthetic_vanilla_1211(root)
            fx = make_fixture(
                root,
                mc_version="1.21.1",
                asset_index="17",
                asset_index_sha256=tve["assetIndexSha256"],
                console_preworld_warns=warns,
                game_preworld_warns=warns,
                control_warns=warns,
            )
            spec = {**fx["spec"], "assetsDir": str(assets_dir), "clientJar": str(client_jar), "targetVanillaEvidence": tve}
            res = vre.verify_archived_lane(spec, strict=True)
            self.assertTrue(res["strictPassed"])
            self.assertEqual(res["blockingCount"], 0)
            self.assertEqual(res["allowedNoiseCount"], 0)
            self.assertEqual(res["verifiedPreexistingCount"], 6)
            self.assertEqual(len(res["preexistingVerified"]), 6)

            out_json = root / "audit.json"
            proc = subprocess.run(
                [sys.executable, "-B", str(AUDIT_SCRIPT), "--hop", "test",
                 "--control-receipt", str(fx["ctrlReceiptPath"]),
                 "--assets-dir", str(assets_dir),
                 "--client-jar", str(client_jar),
                 "--lane", f"lane2a-core={fx['receiptPath']}",
                 "--out", str(out_json)],
                capture_output=True, text=True,
            )
            self.assertEqual(proc.returncode, 0, proc.stdout + proc.stderr)
            doc = json.loads(out_json.read_text(encoding="utf-8"))
            self.assertTrue(doc["passed"])
            self.assertEqual(doc["policy"], "verified-upstream-and-vanilla.v2")
            self.assertEqual(doc["totalAllowedNoise"], 0)
            self.assertEqual(doc["totalVerifiedPreexisting"], 6)
            self.assertEqual(doc["totalBlockingUnknown"], 0)

    def test_negative_preexisting_vanilla_source_mismatch_blocked(self):
        snd_warn = "[12:00:00] [Render thread/WARN] [net.minecraft.class_1140]: Missing sound for event: minecraft:item.goat_horn.play"
        shd_warn = "[12:00:00] [Render thread/WARN] [net.minecraft.class_5944]: Shader rendertype_entity_translucent_emissive could not find sampler named Sampler2 in the specified shader program."
        # (a) wrong MC version
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            assets_dir, client_jar, tve = self._build_synthetic_vanilla_1211(root)
            fx = make_fixture(root, mc_version="1.20.4", asset_index="17", asset_index_sha256=tve["assetIndexSha256"],
                              console_preworld_warns=[snd_warn], game_preworld_warns=[snd_warn], control_warns=[snd_warn])
            spec = {**fx["spec"], "assetsDir": str(assets_dir), "clientJar": str(client_jar), "targetVanillaEvidence": tve}
            with self.assertRaises(ValueError):
                vre.verify_archived_lane(spec, strict=True)
        # (b) sounds.json actually defines the sound
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            assets_dir, client_jar, tve = self._build_synthetic_vanilla_1211(root, sounds_doc={"item.goat_horn.play": {"sounds": ["a"]}})
            fx = make_fixture(root, mc_version="1.21.1", asset_index="17", asset_index_sha256=tve["assetIndexSha256"],
                              console_preworld_warns=[snd_warn], game_preworld_warns=[snd_warn], control_warns=[snd_warn])
            spec = {**fx["spec"], "assetsDir": str(assets_dir), "clientJar": str(client_jar), "targetVanillaEvidence": tve}
            with self.assertRaises(ValueError):
                vre.verify_archived_lane(spec, strict=True)
        # (c) .fsh actually uses Sampler2
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            assets_dir, client_jar, tve = self._build_synthetic_vanilla_1211(
                root, fsh_body="uniform sampler2D Sampler2; void main() { gl_FragColor = texture(Sampler2, vec2(0.0)); }"
            )
            fx = make_fixture(root, mc_version="1.21.1", asset_index="17", asset_index_sha256=tve["assetIndexSha256"],
                              console_preworld_warns=[shd_warn], game_preworld_warns=[shd_warn], control_warns=[shd_warn])
            spec = {**fx["spec"], "assetsDir": str(assets_dir), "clientJar": str(client_jar), "targetVanillaEvidence": tve}
            with self.assertRaises(ValueError):
                vre.verify_archived_lane(spec, strict=True)
        # (d) loaded mod overrides assets/minecraft/sounds.json
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            assets_dir, client_jar, tve = self._build_synthetic_vanilla_1211(root)
            fx = make_fixture(root, mc_version="1.21.1", asset_index="17", asset_index_sha256=tve["assetIndexSha256"],
                              console_preworld_warns=[snd_warn], game_preworld_warns=[snd_warn], control_warns=[snd_warn])
            with zipfile.ZipFile(fx["app"], "a") as zf:
                zf.writestr("assets/minecraft/sounds.json", json.dumps({"item.goat_horn.play": {"sounds": []}}))
            rec = json.loads(fx["receiptPath"].read_text(encoding="utf-8"))
            rec["mods"][1]["sha256"] = sha(fx["app"])
            rec["mods"][1]["size"] = fx["app"].stat().st_size
            fx["receiptPath"].write_text(json.dumps(rec, indent=2), encoding="utf-8")
            spec = {**fx["spec"], "assetsDir": str(assets_dir), "clientJar": str(client_jar), "targetVanillaEvidence": tve}
            with self.assertRaises(ValueError):
                vre.verify_archived_lane(spec, strict=True)

    def test_negative_preexisting_vanilla_same_named_logger_blocked(self):
        bad_lines = [
            "[12:00:00] [Render thread/WARN] [example/SoundManager]: Missing sound for event: minecraft:item.goat_horn.play",
            "[12:00:00] [Render thread/WARN] [com.fake.class_1140]: Missing sound for event: minecraft:item.goat_horn.play",
            "[12:00:00] [Render thread/WARN] [example/ShaderInstance]: Shader rendertype_entity_translucent_emissive could not find sampler named Sampler2 in the specified shader program.",
            "[12:00:00] [Render thread/WARN] [com.fake.class_5944]: Shader rendertype_entity_translucent_emissive could not find sampler named Sampler2 in the specified shader program.",
            "[12:00:00] [Worker-Main-1/WARN] [net.minecraft.class_1140]: Missing sound for event: minecraft:item.goat_horn.play",
        ]
        for line in bad_lines:
            with self.subTest(line=line):
                with tempfile.TemporaryDirectory() as tmp:
                    root = Path(tmp)
                    assets_dir, client_jar, tve = self._build_synthetic_vanilla_1211(root)
                    fx = make_fixture(root, mc_version="1.21.1", asset_index="17", asset_index_sha256=tve["assetIndexSha256"],
                                      console_preworld_warns=[line], game_preworld_warns=[line], control_warns=[line])
                    spec = {**fx["spec"], "assetsDir": str(assets_dir), "clientJar": str(client_jar), "targetVanillaEvidence": tve}
                    with self.assertRaises(ValueError):
                        vre.verify_archived_lane(spec, strict=True)
                    out_json = root / "audit.json"
                    proc = subprocess.run(
                        [sys.executable, "-B", str(AUDIT_SCRIPT), "--hop", "test",
                         "--control-receipt", str(fx["ctrlReceiptPath"]),
                         "--assets-dir", str(assets_dir),
                         "--client-jar", str(client_jar),
                         "--lane", f"lane2a-core={fx['receiptPath']}",
                         "--out", str(out_json)],
                        capture_output=True, text=True,
                    )
                    self.assertNotEqual(proc.returncode, 0, line)

    def test_negative_preexisting_vanilla_count_increase_blocked(self):
        warn = "[12:00:00] [Render thread/WARN] [net.minecraft.class_1140]: Missing sound for event: minecraft:item.goat_horn.play"
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            assets_dir, client_jar, tve = self._build_synthetic_vanilla_1211(root)
            fx = make_fixture(root, mc_version="1.21.1", asset_index="17", asset_index_sha256=tve["assetIndexSha256"],
                              console_preworld_warns=[warn, warn], game_preworld_warns=[warn, warn], control_warns=[warn])
            spec = {**fx["spec"], "assetsDir": str(assets_dir), "clientJar": str(client_jar), "targetVanillaEvidence": tve}
            with self.assertRaises(ValueError):
                vre.verify_archived_lane(spec, strict=True)
            out_json = root / "audit.json"
            proc = subprocess.run(
                [sys.executable, "-B", str(AUDIT_SCRIPT), "--hop", "test",
                 "--control-receipt", str(fx["ctrlReceiptPath"]),
                 "--assets-dir", str(assets_dir),
                 "--client-jar", str(client_jar),
                 "--lane", f"lane2a-core={fx['receiptPath']}",
                 "--out", str(out_json)],
                capture_output=True, text=True,
            )
            self.assertNotEqual(proc.returncode, 0)

    def test_negative_preexisting_vanilla_game_log_only_new_error_blocked(self):
        warns = [
            "[12:00:00] [Render thread/WARN] [net.minecraft.class_1140]: Missing sound for event: minecraft:item.goat_horn.play",
            "[12:00:00] [Render thread/WARN] [net.minecraft.class_1140]: Missing sound for event: minecraft:entity.goat.screaming.horn_break",
            "[12:00:00] [Render thread/WARN] [net.minecraft.class_5944]: Shader rendertype_entity_translucent_emissive could not find sampler named Sampler2 in the specified shader program.",
        ]
        extra = "[12:00:03] [Render thread/WARN]: Missing model for location appleskin:item/new_defect"
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            assets_dir, client_jar, tve = self._build_synthetic_vanilla_1211(root)
            fx = make_fixture(root, mc_version="1.21.1", asset_index="17", asset_index_sha256=tve["assetIndexSha256"],
                              console_preworld_warns=warns, game_preworld_warns=warns, game_tail=[extra], control_warns=warns)
            spec = {**fx["spec"], "assetsDir": str(assets_dir), "clientJar": str(client_jar), "targetVanillaEvidence": tve}
            with self.assertRaises(ValueError):
                vre.verify_archived_lane(spec, strict=True)
            out_json = root / "audit.json"
            proc = subprocess.run(
                [sys.executable, "-B", str(AUDIT_SCRIPT), "--hop", "test",
                 "--control-receipt", str(fx["ctrlReceiptPath"]),
                 "--assets-dir", str(assets_dir),
                 "--client-jar", str(client_jar),
                 "--lane", f"lane2a-core={fx['receiptPath']}",
                 "--out", str(out_json)],
                capture_output=True, text=True,
            )
            self.assertNotEqual(proc.returncode, 0)


if __name__ == "__main__":
    unittest.main()
