"""Synchronize living repository docs from release, route, profile, pack, and catalog metadata.

Single source of truth shared with https://crabmods.com/tools/modporter:
- backends/*/component.json (routes, profiles, rule packs and Gradle modules)
- src/test/resources/benchmarks/real-mods.tsv
- settings.gradle.kts
- docs/tested-mods.json
- docs/strict-*.json

The generated docs/{migrations,profiles,packs}.json files supply the public website.
"""

from __future__ import annotations

try:
    from . import release_coverage
except ImportError:
    import release_coverage

import argparse
import hashlib
import zipfile
from dataclasses import dataclass, replace
import json
from pathlib import Path
import re
import sys


TAG_RE = re.compile(r"v(\d+)\.(\d+)\.(\d+)")
DOWNLOAD_RE = re.compile(
    r"\*\*\[Download (v\d+\.\d+\.\d+)\]\(https://github\.com/CrabMods/modporter/releases/tag/\1\)\*\*"
)
STRICT_FILE_RE = re.compile(r"^strict-(\d+)\.(\d+)\.(\d+)(?:-forge(?:1182|1192))?\.json$")
GITHUB_REPO_RE = re.compile(r"^https://github\.com/([\w.-]+/[\w.-]+?)(?:\.git)?/?$")
SETTINGS_PROJECT_DIR_RE = re.compile(
    r'project\("(:[^"]+)"\)\.projectDir\s*=\s*file\("([^"]+)"\)'
)

LOADER_LABELS = {
    "forge": "Forge",
    "neoforge": "NeoForge",
    "fabric": "Fabric",
    "quilt": "Quilt",
}

PLUGIN_LABELS = {
    "net.neoforged.moddev": "ModDevGradle",
    "net.minecraftforge.gradle.forge": "ForgeGradle",
    "net.minecraftforge.gradle": "ForgeGradle",
    "forge": "ForgeGradle",
}

DEFAULT_REPO_URL = "https://github.com/CrabMods/modporter"
DEFAULT_SHOWCASE_URL = "https://crabmods.com/tools/modporter"


@dataclass(frozen=True)
class SyncContext:
    tag: str
    routes: list[dict]
    profiles: dict[str, dict]
    profile_list: list[dict]
    packs: dict[str, dict]
    catalog: dict
    strict_by_route: dict[tuple[str, str], dict]
    backend_modules: dict[str, str]
    benchmark_targets: list[dict]
    route_directories: dict[str, str] | None = None

    published_routes: frozenset[str] | None = None
    coverage: dict | None = None
    world_observations: dict[tuple[str, str], tuple[int, int]] | None = None

    @property
    def version(self) -> str:
        return self.tag[1:]

    @property
    def archive(self) -> str:
        return f"modporter-{self.version}-components.zip"


LAUNCHER = "./modporter-cli/modporter"


def distribution_record(path: Path, tag: str) -> dict:
    """Record the published component set, independently of subsequent changes to main."""
    parse_semver(tag)
    name = f"modporter-{tag[1:]}-components.zip"
    checksum = Path(str(path) + ".sha256").read_text(encoding="ascii").split()
    digest = hashlib.sha256(path.read_bytes()).hexdigest()
    if path.name != name or checksum != [digest, name]:
        raise ValueError(f"Incorrect ZIP name or SHA-256 for {tag}")
    with zipfile.ZipFile(path) as z:
        lock = json.loads(z.read("components.lock.json"))
        if lock["version"] != tag[1:] or lock["format"] != 1:
            raise ValueError("Wrong component lock version")
        files = lock["files"]
        if (not {"modporter", "modporter.cmd"} <= files.keys()
                or sorted(z.namelist()) != sorted([*files, "components.lock.json"])):
            raise ValueError("Missing launcher or unexpected ZIP contents")
        for filename, expected in files.items():
            if hashlib.sha256(z.read(filename)).hexdigest() != expected:
                raise ValueError(f"Component digest mismatch: {filename}")
        owners = {}
        for module, component in lock["components"].items():
            if not component["jar"].startswith("components/") or component["jar"] not in files:
                raise ValueError(f"Missing component: {module}")
            for route in component["routes"]:
                if route in owners:
                    raise ValueError(f"Ambiguous pipeline: {route}")
                owners[route] = module
        if not owners:
            raise ValueError("No migration pipelines in ZIP")
    return {"tag": tag, "archive": name, "sha256": digest, "pipelines": dict(sorted(owners.items()))}


def install_commands(ctx: SyncContext) -> list[str]:
    url = f"{DEFAULT_REPO_URL}/releases/download/{ctx.tag}/{ctx.archive}"
    return [
        f"curl -fsSLO {url} &&",
        f"curl -fsSLO {url}.sha256 &&",
        f"sha256sum -c {ctx.archive}.sha256 &&",
        "test ! -e ./modporter-cli &&",
        f"unzip -q {ctx.archive} -d ./modporter-cli &&",
        f"{LAUNCHER} routes",
    ]


def windows_install(ctx: SyncContext) -> list[str]:
    return [
        "### Windows PowerShell",
        "",
        "```powershell",
        "$ErrorActionPreference = 'Stop'",
        f"$zip = '{ctx.archive}'",
        f"$url = '{DEFAULT_REPO_URL}/releases/download/{ctx.tag}/' + $zip",
        'Invoke-WebRequest $url -OutFile $zip',
        'Invoke-WebRequest "$url.sha256" -OutFile "$zip.sha256"',
        r'$expected = (Get-Content -Raw "$zip.sha256").Split(" ")[0]',
        "if ((Get-FileHash $zip -Algorithm SHA256).Hash -ne $expected) { throw 'ZIP checksum mismatch' }",
        "if (Test-Path .\\modporter-cli) { throw 'Choose a fresh directory' }",
        r"Expand-Archive -LiteralPath $zip -DestinationPath .\modporter-cli",
        r".\modporter-cli\modporter.cmd routes",
        "```",
        "",
        r"Use `.\modporter-cli\modporter.cmd` in place of `./modporter-cli/modporter` in the examples below.",
    ]


def parse_semver(tag: str) -> tuple[int, int, int]:
    match = TAG_RE.fullmatch(tag)
    if match is None:
        raise ValueError(f"Expected a semantic release tag vMAJOR.MINOR.PATCH, got: {tag!r}")
    return int(match[1]), int(match[2]), int(match[3])


def current_readme_tag(readme: str) -> str:
    match = DOWNLOAD_RE.search(readme)
    if match is None:
        raise ValueError("Expected a current README download link")
    return match[1]


def parse_endpoint(value: str) -> tuple[str, str, str]:
    loader_raw, _, version = str(value).partition("@")
    loader = loader_raw.strip().lower()
    label = LOADER_LABELS.get(loader, loader_raw.strip())
    return loader, label, version.strip()


def route_requires_sdk_lock(route: dict, packs: dict[str, dict] | None = None) -> bool:
    if packs:
        for pack_id in route.get("rulePacks") or []:
            if (packs.get(pack_id) or {}).get("requiresSdkPair") is True:
                return True
        return False
    return (route.get("from"), route.get("to")) in {
        ("forge@1.7.10", "forge@1.8.9"),
        ("forge@1.8.9", "forge@1.12.2"),
        ("forge@1.12.2", "forge@1.16.5"),
        ("forge@1.16.5", "forge@1.18.2"),
        ("forge@1.18.2", "forge@1.19.2"),
        ("forge@1.19.2", "forge@1.20.1"),
        ("forge@1.20.1", "forge@1.19.2"),
    }


def cli_flags_for_route(route: dict, packs: dict[str, dict] | None = None) -> list[str]:
    flags: list[str] = []
    if str(route.get("status", "AVAILABLE")).upper() != "AVAILABLE":
        flags.append("--experimental")
    if route_requires_sdk_lock(route, packs):
        flags.extend(["--offline", "--sdk-lock ./sdk.json"])
    return flags


def format_cli_flags(route: dict, packs: dict[str, dict] | None = None) -> str:
    flags = cli_flags_for_route(route, packs)
    return f"`{' '.join(flags)}`" if flags else "*(default)*"


def format_target_stack(profile: dict | None, route: dict | None = None) -> str:
    # This backend outputs a newer wrapper and plugin than the shared source profile.
    if route and route["id"] == "forge-1.12.2-to-forge-1.16.5" and profile:
        profile = {**profile, "gradleVersion": "8.4", "buildPluginVersion": "[6.0,6.2)"}
    if not profile:
        return "*(profile not listed)*"
    _, loader_label, _ = parse_endpoint(profile["platform"])
    parts: list[str] = []
    if profile.get("loaderVersion"):
        parts.append(f"{loader_label} `{profile['loaderVersion']}`")
    if profile.get("javaRelease"):
        parts.append(f"Java `{profile['javaRelease']}`")
    if profile.get("mappingMode") == "unobfuscated":
        parts.append("unobfuscated")
    if profile.get("gradleVersion"):
        parts.append(f"Gradle `{profile['gradleVersion']}`")
    if profile.get("buildPlugin") and profile.get("buildPluginVersion"):
        plugin = PLUGIN_LABELS.get(profile["buildPlugin"], profile["buildPlugin"])
        parts.append(f"{plugin} `{profile['buildPluginVersion']}`")
    return ", ".join(parts)


def mod_name(mod: dict) -> str:
    name = mod.get("name")
    return str((name.get("en") if isinstance(name, dict) else name) or mod["slug"])


def ordered_mods(catalog: dict) -> list[dict]:
    """The README lists every project by name, independently of website pagination."""
    return sorted(catalog.get("mods") or [], key=lambda mod: (mod_name(mod).casefold(), mod["slug"]))


def load_strict_receipts(docs_dir: Path) -> dict[tuple[str, str], dict]:
    """Discover docs/strict-<semver>.json files and keep the newest receipt per route."""
    discovered: list[tuple[tuple[int, int, int], Path]] = []
    if docs_dir.is_dir():
        for path in docs_dir.iterdir():
            match = STRICT_FILE_RE.fullmatch(path.name)
            if match and path.is_file():
                semver = (int(match[1]), int(match[2]), int(match[3]))
                discovered.append((semver, path))
    discovered.sort(key=lambda item: item[0])

    by_route: dict[tuple[str, str], dict] = {}
    for semver, path in discovered:
        data = json.loads(path.read_text(encoding="utf-8-sig"))
        rel_path = f"docs/{path.name}"
        ver_tag = f"v{semver[0]}.{semver[1]}.{semver[2]}"
        if data.get("schema") == "modporter.forge-world-suite.v1" and data.get("status") == "strict":
            key = (data["from"], data["to"])
            cases = list(data.get("cases") or [])
            totals = data.get("totals") or {}
            by_route[key] = {
                "kind": "legacy-world",
                "tag": ver_tag,
                "path": rel_path,
                "passed": len(cases),
                "total": len(cases),
                "blocks": totals.get("blocks", 0),
                "otherItems": totals.get("otherItems", 0),
                "creatures": totals.get("creatures", 0),
                "inputs": totals.get("inputs", 0),
            }
        elif data.get("schema") == "modporter.forge-paired-suite.v1" and data.get("status") == "strict":
            totals = data["totals"]
            count = len(data["cases"])
            by_route[(data["from"], data["to"])] = {
                "kind": "legacy-world", "tag": ver_tag, "path": rel_path,
                "passed": count, "total": count, "blocks": totals["blocks"],
                "otherItems": totals["items"], "creatures": totals["creatures"], "inputs": totals["inputs"],
            }
        elif isinstance(data.get("routes"), dict):
            for route_key, summary in data["routes"].items():
                if "->" not in route_key or not isinstance(summary, dict):
                    continue
                src, dst = (part.strip() for part in route_key.split("->", 1))
                totals = summary.get("totals") or {}
                if "requiredGameTestsPassed" in summary:
                    by_route[(src, dst)] = {
                        "kind": "modern-gametest",
                        "tag": ver_tag,
                        "path": rel_path,
                        "passed": totals.get("passed", 0),
                        "total": totals.get("targets", 0),
                        "gameTests": summary.get("requiredGameTestsPassed", 0),
                        "changes": totals.get("changes", 0),
                        "errors": totals.get("errors", 0),
                    }
                elif summary.get("passed") is True and "totalLaneReceipts" in summary:
                    by_route[(src, dst)] = {
                        "kind": "exact-jar",
                        "tag": ver_tag,
                        "path": rel_path,
                        "passed": summary.get("accepted", 0),
                        "total": summary.get("targets", 0),
                        "lanes": summary.get("totalLaneReceipts", 0),
                        "unknownLogFindings": summary.get("unknownLogFindings", 0),
                    }
    for path in docs_dir.glob("verification-*-fabric.json"):
        match = re.fullmatch(r"verification-(\d+\.\d+\.\d+)-fabric\.json", path.name)
        if not match:
            continue
        version = "v" + match[1]
        receipt = json.loads(path.read_bytes())
        if receipt.get("schema") != "modporter.fabric-verification.v1" or receipt.get("tag") != version:
            continue
        for step in receipt["routes"]:
            key = (step["from"], step["to"])
            if key in by_route and parse_semver(by_route[key]["tag"]) >= parse_semver(version):
                continue
            cases = step["cases"]
            if not cases or not all(c.get("strictPassed") is True
                                    and c["strictPassedLanes"] == c["totalRequiredLanes"] > 0 for c in cases):
                continue
            by_route[key] = dict(kind="fabric-world", tag=version, path=f"docs/{path.name}",
                                 native=sum(c["inputKind"].startswith("native-") for c in cases),
                                 chained=sum(c["inputKind"] == "h1-chained-output" for c in cases),
                                 lanes=sum(c["strictPassedLanes"] for c in cases))
    return by_route


def load_backend_modules(root: Path) -> dict[str, str]:
    """Map relative backend directory paths (e.g. backends/neoforge-1.21.1-to-neoforge-26.1.2) to Gradle subprojects."""
    settings = root / "settings.gradle.kts"
    if not settings.is_file():
        return {}
    text = settings.read_text(encoding="utf-8-sig")
    return {match[2].rstrip("/"): match[1] for match in SETTINGS_PROJECT_DIR_RE.finditer(text)}


def load_benchmark_targets(root: Path) -> list[dict]:
    manifest = root / "src/test/resources/benchmarks/real-mods.tsv"
    if not manifest.is_file():
        return []
    rows: list[dict] = []
    for raw in manifest.read_text(encoding="utf-8-sig").splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        parts = line.split("\t")
        if len(parts) < 8:
            continue
        rows.append({
            "id": parts[0],
            "displayName": parts[1],
            "provider": parts[2],
            "location": parts[3],
            "ref": parts[4],
            "subdir": parts[5],
            "required": parts[6].lower() == "true",
            "dependencies": parts[7],
        })
    return rows


def load_context(root: Path, tag: str) -> SyncContext:
    owners = {}
    if any(root.glob("backends/*/component.json")):
        try:
            from .components import load
        except ImportError:
            from components import load
        declarations = load(root)
        owners = declarations.owners
        routes = list(declarations.routes.values())
        profile_list = list(declarations.profiles.values())
        packs_list = list(declarations.packs.values())
        modules = {folder: ":" + name for name, (folder, _) in declarations.modules.items()}
    else:
        routes = json.loads((root / "src/main/resources/routes/migrations.json").read_text(encoding="utf-8-sig"))
        profile_list = json.loads((root / "src/main/resources/platforms/profiles.json").read_text(encoding="utf-8-sig"))
        packs_file = root / "src/main/resources/rules/packs.json"
        packs_list = json.loads(packs_file.read_bytes()) if packs_file.is_file() else []
        modules = load_backend_modules(root)
    profiles = {entry["platform"]: entry for entry in profile_list}
    packs = {entry["id"]: entry for entry in packs_list}
    catalog = json.loads((root / "docs/tested-mods.json").read_text(encoding="utf-8-sig"))
    strict_by_route = load_strict_receipts(root / "docs")
    observations = {}
    for path in sorted((root / "docs").glob("verification-*-forge1201.json")):
        audit = json.loads(path.read_bytes())
        if audit.get("schema") == "modporter.forge1201-observations.v1" and audit.get("cases"):
            observations[(audit["from"], audit["to"])] = (len(audit["cases"]), 0)
    for path in sorted((root / "docs").glob("verification-*-forge1165.json")):
        audit = json.loads(path.read_bytes())
        if (audit.get("schema") != "modporter.forge1165-observations.v1" or audit.get("excluded")
                or audit.get("unresolved") or not audit.get("cases")):
            continue
        ordinary = {row["id"] for row in audit["cases"]}
        prepared = {row["id"] for row in audit.get("preparedInputs", [])
                    if all(row.get(k) == "passed" for k in ("buildStatus", "serverInitial", "serverReopen", "client"))}
        if ordinary & prepared:
            raise ValueError(f"Duplicate prepared input in {path}")
        observations[(audit["from"], audit["to"])] = (len(ordinary), len(prepared))
    return SyncContext(
        tag=tag,
        routes=routes,
        profiles=profiles,
        profile_list=profile_list,
        packs=packs,
        catalog=catalog,
        strict_by_route=strict_by_route,
        world_observations=observations,
        backend_modules=modules,
        route_directories=owners,
        benchmark_targets=load_benchmark_targets(root),
    )


def _mod_route_endpoint(route: dict) -> tuple[str, str]:
    lf = str(route.get("loaderFrom", "")).strip().lower()
    lt = str(route.get("loaderTo", "")).strip().lower()
    return f"{lf}@{route['from']}", f"{lt}@{route['to']}"


def _resolve_loader_for_version(version: str, profiles: dict[str, dict]) -> str:
    matches = [coord for coord in profiles if coord.endswith(f"@{version}")]
    if len(matches) == 1:
        return matches[0]
    return f"neoforge@{version}"


def route_catalog_stats(route: dict, catalog: dict, profiles: dict[str, dict]) -> dict[str, int]:
    """Count verified mods for a registered route, preserving input provenance distinctions."""
    src, dst = route["from"], route["to"]
    _, _, src_ver = parse_endpoint(src)
    _, _, dst_ver = parse_endpoint(dst)

    upstream: set[str] = set()
    reconstructed: set[str] = set()
    rebuilt_dep: set[str] = set()
    two_hop: set[str] = set()
    prepared: set[str] = set()

    for mod in catalog.get("mods") or []:
        slug = mod["slug"]
        for entry in mod.get("routes") or []:
            if _mod_route_endpoint(entry) == (src, dst):
                origin = (entry.get("inputEvidence") or {}).get("origin", "upstream")
                if origin == "reconstructed":
                    reconstructed.add(slug)
                elif origin == "upstream-with-reconstructed-dependency":
                    rebuilt_dep.add(slug)
                else:
                    upstream.add(slug)

        for run in mod.get("verifiedRuns") or []:
            if run.get("status") != "strict":
                continue
            if (run.get("from"), run.get("to")) != (src, dst):
                continue
            kind = (run.get("input") or {}).get("kind")
            if kind == "upstream":
                upstream.add(slug)
            elif kind == "prepared-benchmark":
                prepared.add(slug)

        chain = mod.get("chainEvidence") or {}
        chain_versions = chain.get("versions") or []
        if len(chain_versions) >= 3 and chain.get("intermediateInput") == "modporter-output":
            for left_ver, right_ver in zip(chain_versions, chain_versions[1:]):
                if (left_ver, right_ver) == (src_ver, dst_ver) and slug not in upstream:
                    if (_resolve_loader_for_version(left_ver, profiles), _resolve_loader_for_version(right_ver, profiles)) == (src, dst):
                        two_hop.add(slug)

        prep = mod.get("preparedInputEvidence") or {}
        if prep.get("inputOrigin") == "prepared-benchmark":
            if (prep.get("from"), prep.get("to")) == (src_ver, dst_ver):
                if (_resolve_loader_for_version(prep["from"], profiles), _resolve_loader_for_version(prep["to"], profiles)) == (src, dst):
                    if slug not in upstream and slug not in two_hop:
                        prepared.add(slug)

    total = len(upstream | reconstructed | rebuilt_dep | two_hop | prepared)
    return {
        "total": total,
        "upstream": len(upstream),
        "reconstructed": len(reconstructed),
        "rebuilt_dep": len(rebuilt_dep),
        "two_hop": len(two_hop),
        "prepared": len(prepared),
    }


def format_breakdown(stats: dict[str, int]) -> str:
    parts: list[str] = []
    if stats["upstream"]:
        parts.append(f"{stats['upstream']} upstream")
    if stats["two_hop"]:
        parts.append(f"{stats['two_hop']} two-hop")
    if stats["prepared"]:
        parts.append(f"{stats['prepared']} prepared")
    if stats["reconstructed"]:
        parts.append(f"{stats['reconstructed']} reconstructed")
    if stats["rebuilt_dep"]:
        parts.append(f"{stats['rebuilt_dep']} rebuilt dep")
    return ", ".join(parts)


def format_route_coverage_cell(route: dict, ctx: SyncContext, *, link_prefix: str = "") -> str:
    key = (route["from"], route["to"])
    if ctx.coverage is not None:
        row = ctx.coverage["routes"].get(route["id"])
        if not row:
            return "Outside this release"
        return release_coverage.summarize_route(row, "" if link_prefix else "docs/")
    stats = route_catalog_stats(route, ctx.catalog, ctx.profiles)
    strict = ctx.strict_by_route.get(key)
    total = stats["total"]
    count_label = f"**{total}** {'mod' if total == 1 else 'mods'}"

    if strict is None:
        if key == ("forge@1.19.2", "forge@1.20.1"):
            guide = "forge1201-world-validation.md" if link_prefix else "docs/forge1201-world-validation.md"
            checks = (ctx.world_observations or {}).get(key)
            label = f"World checks · {checks[0]} projects and limits" if checks else "Verification scope"
            return f"[{label}]({guide}#verification-scope)"
        if key == ("forge@1.20.1", "forge@1.19.2"):
            guide = "forge1192-backport-world-validation.md" if link_prefix else "docs/forge1192-backport-world-validation.md"
            return f"[World checks · scope and limits]({guide}#verification-scope)"
        if key == ("forge@1.12.2", "forge@1.16.5"):
            guide = "forge1165-world-validation.md" if link_prefix else "docs/forge1165-world-validation.md"
            checks = (ctx.world_observations or {}).get(key)
            if checks:
                count = f"{checks[0]} upstream" + (f" + {checks[1]} prepared" if checks[1] else "")
                return f"[World checks · {count}]({guide}#verification-scope)"
            return f"Pending · [Runtime observations and limitations]({guide}#verification-scope)"
        if total == 0:
            return "Pending strict suite"
        breakdown = format_breakdown(stats)
        return f"{count_label} ({breakdown})" if breakdown else count_label

    href = f"{link_prefix}{strict['path']}"
    if link_prefix == "../" and strict["path"].startswith("docs/"):
        href = strict["path"].removeprefix("docs/")
    link = f"[{strict['tag']}]({href})"
    if strict["kind"] == "fabric-world":
        sources = f"{strict['native']} native" + (f" + {strict['chained']} chained" if strict["chained"] else "")
        return f"{sources} ({link}, {strict['lanes']} checks)"
    if strict["kind"] == "modern-gametest":
        return f"{count_label} ({link}: `{strict['passed']}/{strict['total']}`, `{strict['gameTests']}` GameTests)"
    if strict["kind"] == "exact-jar":
        provenance = format_breakdown(stats)
        detail = f"{link}: `{strict['lanes']}` lanes"
        return f"{count_label} ({provenance}; {detail})" if provenance else f"{count_label} ({detail})"
    if strict["kind"] == "legacy-world":
        count = strict["total"]
        count_label = f"**{count}** {'mod' if count == 1 else 'mods'}"
        return (
            f"{count_label} ({link}: `{strict['passed']}/{strict['total']}`, "
            f"`{strict['blocks']}` blocks, `{strict['otherItems']}` items, `{strict['creatures']}` creatures)"
        )
    return count_label


def format_mod_coverage(mod: dict) -> str:
    """Format per-mod verified routes using the same provenance rules as crabmods.com."""
    chain = mod.get("chainEvidence") or {}
    chain_versions = [str(v) for v in (chain.get("versions") or [])]
    chain_first_hop = (chain_versions[0], chain_versions[1]) if len(chain_versions) >= 3 else None
    chain_end = chain_versions[-1] if len(chain_versions) >= 2 else ""

    badges: list[str] = []
    direct_pairs: set[tuple[str, str]] = set()
    direct_targets: set[str] = set()

    for entry in mod.get("routes") or []:
        pair = (str(entry["from"]), str(entry["to"]))
        if pair in direct_pairs:
            continue
        direct_pairs.add(pair)
        direct_targets.add(pair[1])
        origin = (entry.get("inputEvidence") or {}).get("origin", "upstream")
        if pair == chain_first_hop and origin == "upstream":
            continue
        suffix = ""
        if origin == "reconstructed":
            suffix = " *(reconstructed)*"
        elif origin == "upstream-with-reconstructed-dependency":
            suffix = " *(rebuilt dep)*"
        badges.append(f"`{pair[0]} -> {pair[1]}`{suffix}")

    for run in mod.get("verifiedRuns") or []:
        if run.get("status") != "strict":
            continue
        if (run.get("input") or {}).get("kind") != "upstream":
            continue
        _, _, src_ver = parse_endpoint(run["from"])
        _, _, dst_ver = parse_endpoint(run["to"])
        pair = (src_ver, dst_ver)
        if pair not in direct_pairs:
            direct_pairs.add(pair)
            direct_targets.add(dst_ver)
            badges.append(f"`{src_ver} -> {dst_ver}`")

    if len(chain_versions) >= 2:
        badges.append(f"`{' -> '.join(chain_versions)}` *(two-hop)*")
    elif mod.get("chain"):
        chain_text = str(mod["chain"]).replace("→", "->")
        badges.append(f"`{chain_text}` *(two-hop)*")

    prepared_targets: set[str] = set()
    prep = mod.get("preparedInputEvidence") or {}
    if prep.get("inputOrigin") == "prepared-benchmark":
        dst_ver = str(prep["to"])
        if dst_ver not in direct_targets and dst_ver != chain_end:
            prepared_targets.add(dst_ver)
            badges.append(f"`{prep['from']} -> {dst_ver}` *(prepared)*")

    for run in mod.get("verifiedRuns") or []:
        if run.get("status") != "strict":
            continue
        if (run.get("input") or {}).get("kind") != "prepared-benchmark":
            continue
        _, _, src_ver = parse_endpoint(run["from"])
        _, _, dst_ver = parse_endpoint(run["to"])
        if dst_ver not in direct_targets and dst_ver != chain_end and dst_ver not in prepared_targets:
            prepared_targets.add(dst_ver)
            badges.append(f"`{src_ver} -> {dst_ver}` *(prepared)*")

    return " · ".join(badges) if badges else "—"


def route_jdk_exports(route: dict, ctx: SyncContext) -> list[int]:
    """Return JDK major versions that must be exported as MODPORTER_JAVA_<N>_HOME for this route."""
    if route_requires_sdk_lock(route, ctx.packs):
        return []
    src_java = (ctx.profiles.get(route["from"]) or {}).get("javaRelease")
    dst_java = (ctx.profiles.get(route["to"]) or {}).get("javaRelease")
    exports: list[int] = []
    if isinstance(src_java, int) and src_java >= 21 and isinstance(dst_java, int) and dst_java != src_java:
        exports.append(src_java)
    if isinstance(dst_java, int) and dst_java >= 25:
        exports.append(dst_java)
    return exports


def _chained_mods_summary(ctx: SyncContext) -> tuple[list[str], list[str] | None]:
    chained_mods: list[str] = []
    chain_example: list[str] | None = None
    for mod in ordered_mods(ctx.catalog):
        evidence = mod.get("chainEvidence") or {}
        versions = evidence.get("versions") or []
        if len(versions) >= 3 and evidence.get("intermediateInput") == "modporter-output":
            name = mod["name"]["en"] if isinstance(mod.get("name"), dict) else str(mod.get("name") or mod["slug"])
            chained_mods.append(name)
            if chain_example is None:
                chain_example = [str(v) for v in versions]
    return chained_mods, chain_example


def render_header_links(ctx: SyncContext) -> str:
    total_mods = ctx.coverage["projectCount"] if ctx.coverage is not None else len(ctx.catalog.get("mods") or [])
    return "\n".join([
        f"**[Component ZIP]({DEFAULT_REPO_URL}/releases/download/{ctx.tag}/{ctx.archive})** ·",
        f"**[Download {ctx.tag}]({DEFAULT_REPO_URL}/releases/tag/{ctx.tag})** ·",
        f"**[Interactive Showcase]({DEFAULT_SHOWCASE_URL})** ·",
        (f"**[Tested projects ({total_mods})](#tested-mods)** ·" if ctx.coverage is not None else
         f"**[Tested Mods ({total_mods})](docs/tested-mods.json)** ·"),
        "**[Architecture](docs/ARCHITECTURE.md)** ·",
        f"**[Report Issue]({DEFAULT_REPO_URL}/issues)**",
    ])


def display_routes(ctx: SyncContext) -> list[dict]:
    """Sort documentation by numeric Minecraft version without changing CLI defaults."""
    def endpoint(value: str):
        loader, _, version = parse_endpoint(value)
        return tuple(map(int, re.findall(r"\d+", version))), loader, version

    return sorted(ctx.routes, key=lambda edge: (endpoint(edge["from"]), endpoint(edge["to"])))


def bundled_routes(ctx: SyncContext) -> list[dict]:
    return [r for r in display_routes(ctx) if ctx.published_routes is None or r["id"] in ctx.published_routes]


def render_routes_section(ctx: SyncContext) -> str:
    lines = [release_coverage.release_summary(ctx.coverage), ""] if ctx.coverage is not None else []
    lines += [
        "| Route | Status | Target Stack | CLI Flags | Published project checks |",
        "| --- | --- | --- | --- | --- |",
    ]
    for route in display_routes(ctx):
        _, src_loader, src_ver = parse_endpoint(route["from"])
        _, dst_loader, dst_ver = parse_endpoint(route["to"])
        status = str(route.get("status", "AVAILABLE")).capitalize()
        if ctx.published_routes is not None and route["id"] not in ctx.published_routes:
            status += " (source only)"
        target_stack = format_target_stack(ctx.profiles.get(route["to"]), route)
        flags = format_cli_flags(route, ctx.packs)
        if ctx.coverage is not None and route_requires_sdk_lock(route, ctx.packs):
            flags = "`--experimental` · SDK setup required"
        coverage = format_route_coverage_cell(route, ctx)
        lines.append(
            f"| **{src_loader} `{src_ver}` -> {dst_loader} `{dst_ver}`** | {status} | "
            f"{target_stack} | {flags} | {coverage} |"
        )

    chained_mods, chain_example = _chained_mods_summary(ctx)
    if chained_mods and chain_example:
        hops = ", then ".join(f"`{a} -> {b}`" for a, b in zip(chain_example, chain_example[1:]))
        lines.extend([
            "",
            f"*Multi-hop `{chain_example[0]} -> {chain_example[-1]}` runs sequentially "
            f"({hops}); verified end-to-end on {', '.join(chained_mods)}.*",
        ])

    return "\n".join(lines)


SDK_GUIDES = {
    "fabric@1.21.1": "docs/fabric-world-validation.md",
    "fabric@26.1.2": "docs/fabric-world-validation.md",
    "forge@1.8.9": "docs/legacy-world-validation.md",
    "forge@1.12.2": "docs/forge1122-world-validation.md",
    "forge@1.16.5": "docs/forge1165-world-validation.md",
    "forge@1.18.2": "docs/forge1182-world-validation.md",
    "forge@1.19.2": "docs/forge1192-world-validation.md",
    "forge@1.20.1": "docs/forge1201-world-validation.md",
}


def sdk_reference(route: dict) -> str:
    if (route["from"], route["to"]) == ("forge@1.20.1", "forge@1.19.2"):
        return f"[{route['from']} -> {route['to']}](docs/forge1192-backport-world-validation.md)"
    if route["from"].startswith("fabric@"):
        guide = ("backends/fabric-1.21.1-to-neoforge-1.21.1/validation/prepare_sdk.py"
                 if route["to"].startswith("neoforge@") else "docs/fabric-world-validation.md")
    else:
        guide = SDK_GUIDES.get(route["to"])
    label = f"{route['from']} -> {route['to']}"
    return f"[{label}]({guide})" if guide else f"`{label}`"


def render_quickstart_section(ctx: SyncContext) -> str:
    routes = bundled_routes(ctx)
    if not routes:
        raise ValueError("No overlap between registered and published pipelines")
    first_route = next((r for r in routes if r.get('status', 'AVAILABLE') == 'AVAILABLE'), routes[0])
    cmd_lines = [
        f"# 1. Download, verify and extract {ctx.tag} in a fresh directory",
        *install_commands(ctx),
        "",
        "# 2. Inspect the project and preview a pipeline",
        f"{LAUNCHER} inspect --src ./my-mod",
        f"{LAUNCHER} plan --src ./my-mod --from {first_route['from']} --to {first_route['to']}",
        "",
        "# 3. Run ONE of the following pipelines.",
    ]

    sdk_routes: list[str] = []
    extra_java_homes: list[int] = []
    for idx, route in enumerate(routes):
        letter = chr(ord("a") + idx - (len(sdk_routes) if ctx.coverage is not None else 0))
        _, src_loader, src_ver = parse_endpoint(route["from"])
        _, dst_loader, dst_ver = parse_endpoint(route["to"])
        src_profile = ctx.profiles.get(route["from"]) or {}
        dst_profile = ctx.profiles.get(route["to"]) or {}
        src_java = src_profile.get("javaRelease")
        dst_java = dst_profile.get("javaRelease")
        gradle_ver = dst_profile.get("gradleVersion")
        is_exp = str(route.get("status", "AVAILABLE")).upper() != "AVAILABLE"
        needs_sdk = route_requires_sdk_lock(route, ctx.packs)
        out_dir = f"./out-fabric-{dst_ver}" if src_loader == "Fabric" else f"./out-{dst_ver}"
        exports = route_jdk_exports(route, ctx)
        for j in exports:
            if j not in extra_java_homes:
                extra_java_homes.append(j)

        cmd_lines.append("")
        if needs_sdk:
            sdk_routes.append(sdk_reference(route))
            if ctx.coverage is not None:
                cmd_lines.pop()
                continue
            sdk = f"./sdk-{src_ver.replace('.', '')}/sdk-lock.json" if src_loader == "Fabric" else "./sdk.json"
            qual = f"Experimental; Java {dst_java or 8} target; requires {Path(sdk).name}"
            cmd_lines.append(f"# 3{letter}. {src_loader} {src_ver} -> {dst_loader} {dst_ver} ({qual})")
            cmd_lines.append(f"{LAUNCHER} port --src ./my-mod --out {out_dir} \\")
            cmd_lines.append(f"  --from {route['from']} --to {route['to']} --experimental --offline --sdk-lock {sdk}")
        elif exports:
            gradle_note = f" / Gradle {gradle_ver}" if gradle_ver else ""
            qual_parts = ["Experimental"] if is_exp else []
            qual_parts.append(f"JDK {src_java} source -> Java {dst_java}{gradle_note}")
            cmd_lines.append(f"# 3{letter}. {src_loader} {src_ver} -> {dst_loader} {dst_ver} ({'; '.join(qual_parts)})")
            if ctx.coverage is None:
                for j in exports:
                    cmd_lines.append(f"export MODPORTER_JAVA_{j}_HOME=/path/to/jdk-{j}")
            extra = " --experimental" if is_exp else ""
            cmd_lines.append(f"{LAUNCHER} port --src ./my-mod --out {out_dir} \\")
            cmd_lines.append(f"  --from {route['from']} --to {route['to']}{extra}")
        else:
            qual_parts = ["Experimental"] if is_exp else []
            if dst_java:
                qual_parts.append(f"Java {dst_java}")
            if route["from"] == "forge@1.20.1" and route["to"] == "neoforge@1.21.1":
                qual_parts.append("auto-resolves SDKs")
            extra = " --experimental" if is_exp else ""
            cmd_lines.append(f"# 3{letter}. {src_loader} {src_ver} -> {dst_loader} {dst_ver} ({'; '.join(qual_parts)})")
            cmd_lines.append(f"{LAUNCHER} port --src ./my-mod --out {out_dir} \\")
            cmd_lines.append(f"  --from {route['from']} --to {route['to']}{extra}")

    env_names = ["`MODPORTER_JAVA_21_HOME`"] + [
        f"`MODPORTER_JAVA_{j}_HOME`" for j in extra_java_homes if j != 21
    ]
    sdk_note = f" Prepare `sdk.json` for {', '.join(sdk_routes)}." if sdk_routes else ""
    if ctx.coverage is not None and sdk_routes:
        sdk_note = (" This ZIP needs a route-specific SDK on the following steps. "
                    "Use the matching setup guide before running a port. "
                    "The components lock describes the tool itself. It cannot serve as an SDK. "
                    + ", ".join(sdk_routes) + ".")
    notes = [
        f"- Set {' / '.join(env_names)} when those JDKs are not your active `JAVA_HOME`. "
        f"Keep `--out` outside `--src`.{sdk_note}",
        "- Install the agent skill (`npx skills add CrabMods/modporter`, [SKILL.md](skills/modporter/SKILL.md)) "
        "or copy [modporter-port.yml](examples/github-workflows/modporter-port.yml) into `.github/workflows/`.",
    ]

    return "\n".join([
        f"Download one [component ZIP]({DEFAULT_REPO_URL}/releases/download/{ctx.tag}/{ctx.archive}) "
        f"for all **{len(routes)}** bundled migration pipelines. Requires **Java 17+**.",
        "Keep `core/`, `lib/`, `components/` and `components.lock.json` together. "
        "The launcher loads the pipeline selected by `--from` and `--to`.",
        "Extract each release into a new directory to avoid mixing component versions.",
        "",
        *windows_install(ctx),
        "",
        "### Linux and macOS",
        "",
        "On macOS, replace `sha256sum -c` with `shasum -a 256 -c`. Stop if any installation step fails.",
        "",
        "```sh",
        *cmd_lines,
        "```",
        "",
        *notes,
    ])


def render_benchmarks_section(ctx: SyncContext) -> str:
    if ctx.coverage is not None:
        return release_coverage.project_table(ctx.coverage, bundled_routes(ctx), ctx.catalog)
    mods = ordered_mods(ctx.catalog)
    lines = [
        "Thank you to the authors and contributors of the projects listed below.",
        f"Explore the [test results by Minecraft version]({DEFAULT_SHOWCASE_URL}#matrix) "
        "or see the [catalog](docs/tested-mods.json) for source revisions and licenses.",
        "",
        "<details>",
        f"<summary>View all {len(mods)} projects in alphabetical order</summary>",
        "",
        "| Original project | Routes tested |",
        "| --- | --- |",
    ]
    for mod in mods:
        name = mod_name(mod).replace("|", "&#124;")
        url = mod.get("upstreamUrl")
        label = f"[{name}]({url})" if url else name
        lines.append(f"| {label} | {format_mod_coverage(mod)} |")
    lines.extend([
        "",
        "A two-hop test uses the output of the first migration as input to the second. "
        "Prepared inputs are project snapshots assembled for testing. "
        "Reconstructed inputs come from a released JAR.",
        "",
        "</details>",
    ])
    return "\n".join(lines)


def render_arch_layout(ctx: SyncContext) -> str:
    entries = [("src/", "CLI, route registry, planner, executor and provider API")]
    for route in display_routes(ctx):
        rel = (ctx.route_directories or {}).get(route["id"], f"backends/{route['id']}")
        module = ctx.backend_modules.get(rel)
        assembly = f"Gradle subproject {module}" if module else "root Gradle source set"
        extra = ", requires --sdk-lock" if route_requires_sdk_lock(route, ctx.packs) else ""
        desc = f"{route['from']} -> {route['to']} ({route.get('status', 'AVAILABLE')}; {assembly}{extra})"
        entries.append((f"  {rel.removeprefix('backends/')}/", desc))

    width = max(len(label) for label, _ in entries) + 4
    lines = ["```text", f"{entries[0][0].ljust(width)}{entries[0][1]}", "backends/"]
    for label, desc in entries[1:]:
        lines.append(f"{label.ljust(width)}{desc}")
    lines.append("```")
    return "\n".join(lines)


def render_arch_profiles(ctx: SyncContext) -> str:
    lines = [
        "| Platform | Java | Mapping Mode | Loader | Gradle / Build Plugin | Pack Formats |",
        "| --- | --- | --- | --- | --- | --- |",
    ]
    for profile in sorted(ctx.profile_list, key=lambda p: tuple(map(int, re.findall(r"\d+", p["platform"].split("@")[-1])))):
        platform = f"`{profile['platform']}`"
        java_rel = f"Java `{profile['javaRelease']}`"
        mapping = f"`{profile['mappingMode']}`"
        loader = f"`{profile['loaderVersion']}`" if profile.get("loaderVersion") else "—"
        build_parts: list[str] = []
        if profile.get("gradleVersion"):
            build_parts.append(f"Gradle `{profile['gradleVersion']}`")
        if profile.get("buildPlugin") and profile.get("buildPluginVersion"):
            plugin = PLUGIN_LABELS.get(profile["buildPlugin"], profile["buildPlugin"])
            build_parts.append(f"{plugin} `{profile['buildPluginVersion']}`")
        build_cell = ", ".join(build_parts) if build_parts else "—"
        pack_parts: list[str] = []
        if profile.get("dataPackFormat") is not None:
            minor = f".{profile['dataPackMinor']}" if profile.get("dataPackMinor") is not None else ""
            pack_parts.append(f"data `{profile['dataPackFormat']}{minor}`")
        if profile.get("resourcePackFormat") is not None:
            minor = f".{profile['resourcePackMinor']}" if profile.get("resourcePackMinor") is not None else ""
            pack_parts.append(f"res `{profile['resourcePackFormat']}{minor}`")
        pack_cell = ", ".join(pack_parts) if pack_parts else "—"
        lines.append(f"| {platform} | {java_rel} | {mapping} | {loader} | {build_cell} | {pack_cell} |")
    return "\n".join(lines)


def render_arch_routes(ctx: SyncContext) -> str:
    lines = [
        "| Source | Target | Status | Rule Packs | Validation Profile | CLI Flags |",
        "| --- | --- | --- | --- | --- | --- |",
    ]
    for route in display_routes(ctx):
        packs_cell = ", ".join(f"`{p}`" for p in (route.get("rulePacks") or [])) or "—"
        flags = format_cli_flags(route, ctx.packs)
        if ctx.coverage is not None and route_requires_sdk_lock(route, ctx.packs):
            flags = "`--experimental` · SDK setup required"
        lines.append(
            f"| `{route['from']}` | `{route['to']}` | `{route.get('status', 'AVAILABLE')}` | "
            f"{packs_cell} | `{route.get('validationProfile', '—')}` | {flags} |"
        )
    return "\n".join(lines)


def render_arch_validation(ctx: SyncContext) -> str:
    if ctx.coverage is not None:
        lines = [release_coverage.release_summary(ctx.coverage), ""]
        for route in bundled_routes(ctx):
            checks = format_route_coverage_cell(route, ctx, link_prefix="../")
            lines.append(f"- {route['from']} → {route['to']} · {checks}")
        return "\n".join(lines)
    total_mods = len(ctx.catalog.get("mods") or [])
    milestone = ctx.catalog.get("milestone") or ctx.version
    lines = [
        f"Current strict coverage across **{len(ctx.routes)}** registered routes "
        f"(**{total_mods}** mods in [tested-mods.json](tested-mods.json), milestone `v{str(milestone).lstrip('v')}`):",
        "",
    ]
    for route in display_routes(ctx):
        coverage = format_route_coverage_cell(route, ctx, link_prefix="../")
        lines.append(f"- `{route['from']} -> {route['to']}` (`{route.get('status', 'AVAILABLE')}`): {coverage}")

    chained_mods, chain_example = _chained_mods_summary(ctx)
    if chained_mods and chain_example:
        lines.append(
            f"- Sequential multi-hop `{chain_example[0]} -> {chain_example[-1]}`: "
            f"verified end-to-end on {', '.join(chained_mods)}."
        )
    return "\n".join(lines)


def render_benchmark_targets_section(ctx: SyncContext) -> str:
    lines = [
        "| Target | Provider | Source / Pin | Required | Dependencies |",
        "| --- | --- | --- | --- | --- |",
    ]
    for row in ctx.benchmark_targets:
        provider = f"`{row['provider']}`"
        if row["provider"] == "missing":
            source_cell = "Known future target (skipped unless strict mode is enabled)"
        elif row["provider"] == "snapshot":
            source_cell = f"SHA-256 `{row['ref'][:12]}…`"
        else:
            repo_match = GITHUB_REPO_RE.fullmatch(row["location"])
            repo_label = repo_match[1] if repo_match else row["location"]
            ref_short = row["ref"][:8] if re.fullmatch(r"[0-9a-f]{40}", row["ref"]) else row["ref"]
            source_cell = f"`{repo_label}@{ref_short}`"
        req = "yes" if row["required"] else "no"
        deps = f"`{row['dependencies']}`" if row["dependencies"] and row["dependencies"] != "-" else "—"
        lines.append(f"| {row['displayName']} | {provider} | {source_cell} | {req} | {deps} |")
    return "\n".join(lines)


def replace_marker_block(text: str, marker: str, body: str) -> str:
    start_tag = f"<!-- modporter:auto:{marker}:start -->"
    end_tag = f"<!-- modporter:auto:{marker}:end -->"
    start = text.find(start_tag)
    if start < 0:
        raise ValueError(f"Missing start marker: {start_tag}")
    end = text.find(end_tag, start + len(start_tag))
    if end < 0:
        raise ValueError(f"Missing end marker: {end_tag}")
    replacement = f"{start_tag}\n{body.rstrip()}\n{end_tag}"
    return text[:start] + replacement + text[end + len(end_tag):]


def render_readme(readme: str, ctx: SyncContext) -> str:
    updated = replace_marker_block(readme, "header-links", render_header_links(ctx))
    updated = replace_marker_block(updated, "routes", render_routes_section(ctx))
    updated = replace_marker_block(updated, "quickstart", render_quickstart_section(ctx))
    updated = replace_marker_block(updated, "benchmarks", render_benchmarks_section(ctx))
    return updated


def render_architecture(text: str, ctx: SyncContext) -> str:
    updated = replace_marker_block(text, "arch-layout", render_arch_layout(ctx))
    updated = replace_marker_block(updated, "arch-profiles", render_arch_profiles(ctx))
    updated = replace_marker_block(updated, "arch-routes", render_arch_routes(ctx))
    updated = replace_marker_block(updated, "arch-validation", render_arch_validation(ctx))
    return updated


def render_benchmarking(text: str, ctx: SyncContext) -> str:
    return replace_marker_block(text, "benchmark-targets", render_benchmark_targets_section(ctx))


def render_skill_routes(ctx: SyncContext) -> str:
    lines = [
        "| From | To | Status | Target Stack | CLI Flags |",
        "| --- | --- | --- | --- | --- |",
    ]
    for route in bundled_routes(ctx):
        status = "Available" if str(route.get("status", "AVAILABLE")).upper() == "AVAILABLE" else "Experimental"
        stack = format_target_stack(ctx.profiles.get(route["to"]), route)
        flags = format_cli_flags(route, ctx.packs)
        if ctx.coverage is not None and route_requires_sdk_lock(route, ctx.packs):
            flags = "`--experimental` · SDK setup required"
        lines.append(f"| `{route['from']}` | `{route['to']}` | {status} | {stack} | {flags} |")

    if any(r["from"] == "forge@1.20.1" and r["to"] == "neoforge@1.21.1" for r in bundled_routes(ctx)) and any(
        r["from"] == "neoforge@1.21.1" and r["to"] == "neoforge@26.1.2" for r in bundled_routes(ctx)
    ):
        lines.extend([
            "",
            "For `forge@1.20.1` -> `neoforge@26.1.2`, run the two single-edge hops sequentially "
            "and inspect/build the `1.21.1` intermediate output before hopping to `26.1.2`.",
        ])
    if ctx.coverage is not None:
        lines[:0] = [release_coverage.release_summary(ctx.coverage, compact=True), ""]
    return "\n".join(lines)


def render_skill_workflow(ctx: SyncContext) -> str:
    toolchain_lines = ["- **Running ModPorter CLI**: Java 17+."]
    for route in bundled_routes(ctx):
        src_profile = ctx.profiles.get(route["from"]) or {}
        dst_profile = ctx.profiles.get(route["to"]) or {}
        src_java = src_profile.get("javaRelease")
        dst_java = dst_profile.get("javaRelease")
        gradle_ver = dst_profile.get("gradleVersion")
        exports = route_jdk_exports(route, ctx)
        if route_requires_sdk_lock(route, ctx.packs):
            guide = "README.md#quick-start" if route["from"].startswith("fabric@") else SDK_GUIDES.get(route["to"], "README.md#quick-start")
            toolchain_lines.append(
                f"- **`{route['from']}` -> `{route['to']}`**: Java {dst_java or 8} to compile/test the generated legacy Gradle project; "
                f"prepare matching source and target SDKs ([SDK guide]({DEFAULT_REPO_URL}/blob/main/{guide}))."
            )
        elif exports:
            env_list = " and ".join(f"`MODPORTER_JAVA_{j}_HOME`" for j in exports)
            gradle_text = f" / Gradle {gradle_ver}" if gradle_ver else ""
            toolchain_lines.append(
                f"- **`{route['from']}` -> `{route['to']}`**: Set {env_list} "
                f"(source Java {src_java} classpath resolution and target Java {dst_java}{gradle_text} compile gate)."
            )
        else:
            toolchain_lines.append(
                f"- **`{route['from']}` -> `{route['to']}`**: Java {dst_java or 21} (`MODPORTER_JAVA_{dst_java or 21}_HOME` if not active `JAVA_HOME`) to resolve SDKs and build the generated project."
            )

    plan_lines = []
    port_blocks = []
    for route in bundled_routes(ctx):
        _, src_loader, src_ver = parse_endpoint(route["from"])
        _, dst_loader, dst_ver = parse_endpoint(route["to"])
        is_exp = str(route.get("status", "AVAILABLE")).upper() != "AVAILABLE"
        plan_lines.append(
            f"{LAUNCHER} plan --src ./input-mod --from {route['from']} --to {route['to']}"
        )
        if ctx.coverage is not None and route_requires_sdk_lock(route, ctx.packs):
            continue
        elif route_requires_sdk_lock(route, ctx.packs):
            port_blocks.append("\n".join([
                f"# Route: {src_loader} {src_ver} -> {dst_loader} {dst_ver} (Experimental)",
                f"{LAUNCHER} port \\",
                "  --src ./input-mod \\",
                f"  --out ./out-{dst_loader.lower()}-{dst_ver} \\",
                f"  --from {route['from']} \\",
                f"  --to {route['to']} \\",
                "  --experimental \\",
                "  --offline \\",
                "  --sdk-lock ./sdk.json \\",
                "  --rule-report ./rules.json",
            ]))
        else:
            block_lines = [
                f"# Route: {src_loader} {src_ver} -> {dst_loader} {dst_ver}" + (" (Experimental)" if is_exp else ""),
                f"{LAUNCHER} port \\",
                "  --src ./input-mod \\",
                f"  --out ./out-{dst_loader.lower()}-{dst_ver} \\",
                f"  --from {route['from']} \\",
                f"  --to {route['to']}" + (" \\" if is_exp else ""),
            ]
            if is_exp:
                block_lines.append("  --experimental")
            port_blocks.append("\n".join(block_lines))

    return "\n".join([
        "## 1. Verify and extract the component ZIP",
        "",
        f"Use the [published ZIP]({DEFAULT_REPO_URL}/releases/download/{ctx.tag}/{ctx.archive}) with Java 17+. "
        "Verify its companion `.zip.sha256`. Stop on failure. Use a fresh extraction directory for each version.",
        "",
        "```sh",
        *install_commands(ctx),
        "```",
        "",
        "On macOS, use `shasum -a 256 -c` for the checksum.",
        "",
        *windows_install(ctx),
        "",
        "Keep the bundled components together. Use `routes` to check the installed pipelines before selecting "
        "`--from` and `--to`. Build a local ZIP with `./mod-build.ps1 gradle :componentZip`.",
        "",
        "## 2. Prepare JDK Toolchains",
        "",
        *toolchain_lines,
        "",
        "## 3. Standard Migration Workflow",
        "",
        "1. **Inspect source facts and available routes** (read-only):",
        "",
        "```sh",
        f"{LAUNCHER} inspect --src ./input-mod",
        f"{LAUNCHER} routes",
        "```",
        "",
        "2. **Preview migration plan** (no writes):",
        "",
        "```sh",
        *plan_lines,
        "```",
        "",
        "3. **Run migration into a fresh output directory** (never overwrite the original source tree):",
        "",
        "```sh",
        "\n\n".join(port_blocks),
        "```",
        "",
        "Use `--port-catalog <catalog.json>` when migrating mods that depend on another generated port whose official upstream artifact is not yet published.",
    ])


def render_skill(skill: str, ctx: SyncContext) -> str:
    route_names = []
    for route in bundled_routes(ctx):
        _, src_loader, src_ver = parse_endpoint(route["from"])
        _, dst_loader, dst_ver = parse_endpoint(route["to"])
        label = f"{src_loader} {src_ver} -> {dst_loader} {dst_ver}"
        if str(route.get("status", "AVAILABLE")).upper() != "AVAILABLE":
            label += " (experimental)"
        route_names.append(label)
    desc = (
        f"Migrate Minecraft Java Edition mods across {', '.join(route_names)} "
        "using ModPorter's deterministic CLI. Use when a user asks to inspect, plan, port, "
        "or automate a mod migration between these routes."
    )
    updated = re.sub(r"(?m)^description:.*$", f"description: {desc}", skill, count=1)
    updated = replace_marker_block(updated, "skill-routes", render_skill_routes(ctx))
    updated = replace_marker_block(updated, "skill-workflow", render_skill_workflow(ctx))
    return updated


def render_example_workflow(ctx: SyncContext) -> str:
    auto_routes = [route for route in bundled_routes(ctx) if not route_requires_sdk_lock(route, ctx.packs)]
    sdk_routes = [route for route in bundled_routes(ctx) if route_requires_sdk_lock(route, ctx.packs)]
    if not auto_routes:
        raise ValueError("Expected at least one zero-install route for the example workflow")

    target_options = [route["to"] for route in auto_routes]
    default_target = next((r["to"] for r in auto_routes if r.get("status", "AVAILABLE") == "AVAILABLE"), target_options[0])
    experimental_targets = [
        route["to"]
        for route in auto_routes
        if str(route.get("status", "AVAILABLE")).upper() != "AVAILABLE"
    ]
    java25_targets = [
        route["to"]
        for route in auto_routes
        if (ctx.profiles.get(route["to"]) or {}).get("javaRelease") == 25
    ]

    header_lines = [
        f"# Synced by scripts/update_release_readme.py for ModPorter {ctx.tag}.",
        "# Zero-install cloud routes: " + ", ".join(f"{r['from']} -> {r['to']}" for r in auto_routes) + ".",
    ]
    if sdk_routes:
        sdk_list = ", ".join(f"{r['from']} -> {r['to']}" for r in sdk_routes)
        header_lines.append(
            f"# SDK-locked experimental routes ({sdk_list}) require prepared Forge development SDKs; "
            "see the SDK guides in README.md."
        )

    option_lines = [f"          - {opt}" for opt in target_options]
    java25_block: list[str] = []
    if java25_targets:
        cond = " || ".join(f"inputs.target_route == '{t}'" for t in java25_targets)
        java25_block = [
            "",
            "      - name: Set up Java 25 (unobfuscated target build)",
            f"        if: {cond}",
            "        uses: actions/setup-java@v4",
            "        with:",
            "          distribution: temurin",
            '          java-version: "25"',
            "",
            "      - name: Record Java 25 home",
            f"        if: {cond}",
            '        run: echo "MODPORTER_JAVA_25_HOME=${JAVA_HOME}" >> "$GITHUB_ENV"',
        ]

    exp_check_lines: list[str] = []
    if experimental_targets:
        case_pattern = "|".join(experimental_targets)
        exp_check_lines = [
            '          case "$TARGET_ROUTE" in',
            f'            {case_pattern}) EXTRA_ARGS="--experimental" ;;',
            "          esac",
        ]

    lines = [
        *header_lines,
        "name: ModPorter Source Migration",
        "",
        "on:",
        "  workflow_dispatch:",
        "    inputs:",
        "      target_route:",
        "        description: Target pipeline without an SDK lock",
        "        required: true",
        "        type: choice",
        f"        default: {default_target}",
        "        options:",
        *option_lines,
        "      source_subdir:",
        "        description: Relative path to the mod project inside this repository",
        "        required: false",
        "        type: string",
        "        default: .",
        "",
        "permissions:",
        "  contents: read",
        "",
        "jobs:",
        "  port:",
        "    runs-on: ubuntu-latest",
        "    timeout-minutes: 30",
        "    steps:",
        "      - name: Check out mod repository",
        "        uses: actions/checkout@v4",
        "",
        "      - name: Set up Java 21 (CLI & 1.21.1 classpath resolution)",
        "        uses: actions/setup-java@v4",
        "        with:",
        "          distribution: temurin",
        '          java-version: "21"',
        "",
        "      - name: Record Java 21 home",
        '        run: echo "MODPORTER_JAVA_21_HOME=${JAVA_HOME}" >> "$GITHUB_ENV"',
        *java25_block,
        "",
        f"      - name: Download and verify ModPorter {ctx.tag}",
        "        run: |",
        '          cd "$RUNNER_TEMP"',
        *[f"          {line}" for line in install_commands(ctx)],
        "",
        "      - name: Inspect and port mod source",
        "        env:",
        "          TARGET_ROUTE: ${{ inputs.target_route }}",
        "          SOURCE_DIR: ${{ inputs.source_subdir }}",
        "        run: |",
        '          "$RUNNER_TEMP/modporter-cli/modporter" inspect --src "$SOURCE_DIR"',
        '          EXTRA_ARGS=""',
        *exp_check_lines,
        '          "$RUNNER_TEMP/modporter-cli/modporter" port \\',
        '            --src "$SOURCE_DIR" \\',
        '            --out "$RUNNER_TEMP/ported-output" \\',
        "            --from auto \\",
        '            --to "$TARGET_ROUTE" \\',
        '            --report "$RUNNER_TEMP/ported-output-report.md" \\',
        "            $EXTRA_ARGS",
        "",
        "      - name: Upload migrated project and report",
        "        uses: actions/upload-artifact@v4",
        "        with:",
        "          name: modporter-${{ inputs.target_route }}-candidate",
        "          path: |",
        "            ${{ runner.temp }}/ported-output",
        "            ${{ runner.temp }}/ported-output-report.md",
        "          retention-days: 14",
        "",
    ]
    return "\n".join(lines)


def resolve_target_tag(readme: str, requested_tag: str | None) -> tuple[str, bool]:
    """Return (effective_tag, should_sync). Older semantic tags never rewrite docs."""
    current_tag = current_readme_tag(readme)
    if requested_tag is None:
        return current_tag, True
    next_ver = parse_semver(requested_tag)
    curr_ver = parse_semver(current_tag)
    if next_ver < curr_ver:
        return current_tag, False
    return requested_tag, True


def readme_for_release(readme: str, tag: str | None, root: Path | None = None) -> str:
    """Update README for a release tag (or sync metadata when tag is None)."""
    effective_tag, should_sync = resolve_target_tag(readme, tag)
    if not should_sync:
        return readme
    if root is not None:
        ctx = load_context(root, effective_tag)
        return render_readme(readme, ctx)
    current_tag = current_readme_tag(readme)
    if effective_tag == current_tag:
        return readme
    if "<!-- modporter:auto:quickstart:start -->" in readme:
        # A tag-only rewrite must leave all historical test receipts intact.
        for marker in ("header-links", "quickstart"):
            start = readme.index(f"<!-- modporter:auto:{marker}:start -->")
            end = readme.index(f"<!-- modporter:auto:{marker}:end -->", start)
            block = readme[start:end].replace(current_tag, effective_tag)
            block = block.replace(f"modporter-{current_tag[1:]}-components.zip",
                                  f"modporter-{effective_tag[1:]}-components.zip")
            readme = readme[:start] + block + readme[end:]
        return readme
    quick_start = readme.index("## Quick Start")
    end = readme.index("\n## ", quick_start + len("## Quick Start"))
    header = readme[:quick_start]
    examples = readme[quick_start:end]
    old_jar = f"modporter-{current_tag[1:]}-all.jar"
    new_jar = f"modporter-{effective_tag[1:]}-all.jar"
    heading = f"### 1. Download & Verify `{current_tag}`"
    release_path = f"/releases/download/{current_tag}/"
    if DOWNLOAD_RE.search(header) is None or heading not in examples or old_jar not in examples or release_path not in examples:
        raise ValueError("Current README download and examples disagree")
    header = DOWNLOAD_RE.sub(lambda match: match[0].replace(current_tag, effective_tag), header, count=1)
    examples = examples.replace(heading, f"### 1. Download & Verify `{effective_tag}`")
    examples = examples.replace(release_path, f"/releases/download/{effective_tag}/").replace(old_jar, new_jar)
    return header + examples + readme[end:]


def _read_text_with_eol(path: Path) -> tuple[str, str]:
    raw = path.read_bytes().decode("utf-8")
    eol = "\r\n" if "\r\n" in raw else "\n"
    return raw.replace("\r\n", "\n"), eol


def _write_if_changed(path: Path, normalized_text: str, eol: str, check: bool) -> bool:
    desired = normalized_text.replace("\n", eol).encode("utf-8")
    original = path.read_bytes() if path.exists() else b""
    if desired == original:
        return False
    if not check:
        path.write_bytes(desired)
    return True


def sync_repository_docs(
    root: Path,
    tag: str | None = None,
    *,
    readme_path: Path | None = None,
    architecture_path: Path | None = None,
    benchmarking_path: Path | None = None,
    skill_path: Path | None = None,
    workflow_path: Path | None = None,
    check: bool = False,
    published_zip: Path | None = None,
) -> list[Path]:
    readme_file = readme_path or (root / "README.md")
    arch_file = architecture_path or (root / "docs/ARCHITECTURE.md")
    bench_file = benchmarking_path or (root / "docs/BENCHMARKING.md")
    skill_file = skill_path or (root / "skills/modporter/SKILL.md")
    workflow_file = workflow_path or (root / "examples/github-workflows/modporter-port.yml")

    readme_text, readme_eol = _read_text_with_eol(readme_file)
    effective_tag, should_sync = resolve_target_tag(readme_text, tag)
    if not should_sync:
        return []

    ctx = load_context(root, effective_tag)
    changed: list[Path] = []
    record_path = root / "docs/distribution.json"
    record = distribution_record(published_zip, effective_tag) if published_zip else (
        json.loads(record_path.read_bytes()) if record_path.is_file() else None
    )
    if record:
        if record["tag"] != effective_tag or record["archive"] != ctx.archive:
            raise ValueError(f"Supply --published-zip for {effective_tag} to advance the published pipelines")
        record["coverage"] = release_coverage.build(root / "docs", record, ctx.routes, ctx.catalog)
        ctx = replace(ctx, published_routes=frozenset(record["pipelines"]), coverage=record["coverage"])
        if _write_if_changed(record_path, json.dumps(record, indent=2) + "\n", "\n", check):
            changed.append(record_path)

    # Publish the component registry and the README in the same docs update.
    # Keep these out of the runtime resources, which Gradle assembles itself.
    for filename, rows in (
        ("migrations.json", display_routes(ctx)),
        ("profiles.json", ctx.profile_list),
        ("packs.json", list(ctx.packs.values())),
    ):
        target = root / "docs" / filename
        eol = _read_text_with_eol(target)[1] if target.exists() else "\n"
        if _write_if_changed(target, json.dumps(rows, ensure_ascii=False, indent=2) + "\n", eol, check):
            changed.append(target)

    updated_readme = render_readme(readme_text, ctx)
    if _write_if_changed(readme_file, updated_readme, readme_eol, check):
        changed.append(readme_file)

    if arch_file.exists():
        arch_text, arch_eol = _read_text_with_eol(arch_file)
        if "<!-- modporter:auto:arch-layout:start -->" in arch_text:
            updated_arch = render_architecture(arch_text, ctx)
            if _write_if_changed(arch_file, updated_arch, arch_eol, check):
                changed.append(arch_file)

    if bench_file.exists():
        bench_text, bench_eol = _read_text_with_eol(bench_file)
        if "<!-- modporter:auto:benchmark-targets:start -->" in bench_text:
            updated_bench = render_benchmarking(bench_text, ctx)
            if _write_if_changed(bench_file, updated_bench, bench_eol, check):
                changed.append(bench_file)

    if skill_file.exists():
        skill_text, skill_eol = _read_text_with_eol(skill_file)
        updated_skill = render_skill(skill_text, ctx)
        if _write_if_changed(skill_file, updated_skill, skill_eol, check):
            changed.append(skill_file)

    if workflow_file.exists():
        _, workflow_eol = _read_text_with_eol(workflow_file)
        updated_workflow = render_example_workflow(ctx)
        if _write_if_changed(workflow_file, updated_workflow, workflow_eol, check):
            changed.append(workflow_file)

    return changed


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("tag", nargs="?", default=None, help="Optional published release tag (vMAJOR.MINOR.PATCH)")
    parser.add_argument("--published-zip", type=Path, help="Verified release ZIP with adjacent .sha256 file")
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--readme", type=Path, default=None)
    parser.add_argument("--architecture", type=Path, default=None)
    parser.add_argument("--benchmarking", type=Path, default=None)
    parser.add_argument("--skill", type=Path, default=None)
    parser.add_argument("--workflow", type=Path, default=None)
    parser.add_argument("--check", action="store_true", help="Exit non-zero if any synced doc is out of date")
    args = parser.parse_args(argv)

    changed = sync_repository_docs(
        args.root.resolve(),
        args.tag,
        readme_path=args.readme,
        architecture_path=args.architecture,
        benchmarking_path=args.benchmarking,
        skill_path=args.skill,
        workflow_path=args.workflow,
        check=args.check,
        published_zip=args.published_zip,
    )
    if args.check and changed:
        for path in changed:
            print(f"Out of date: {path}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
