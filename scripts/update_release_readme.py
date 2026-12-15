"""Synchronize living repository docs from release, route, profile, pack, and catalog metadata.

Single source of truth shared with https://crabmods.com/tools/modporter:
- src/main/resources/routes/migrations.json
- src/main/resources/platforms/profiles.json
- src/main/resources/rules/packs.json
- src/test/resources/benchmarks/real-mods.tsv
- settings.gradle.kts
- docs/tested-mods.json
- docs/strict-*.json
"""

from __future__ import annotations

import argparse
from dataclasses import dataclass
import json
import math
from pathlib import Path
import re
import sys


TAG_RE = re.compile(r"v(\d+)\.(\d+)\.(\d+)")
DOWNLOAD_RE = re.compile(
    r"\*\*\[Download (v\d+\.\d+\.\d+)\]\(https://github\.com/CrabMods/modporter/releases/tag/\1\)\*\*"
)
STRICT_FILE_RE = re.compile(r"^strict-(\d+)\.(\d+)\.(\d+)\.json$")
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
DEFAULT_TOP_MODS_LIMIT = 10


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

    @property
    def version(self) -> str:
        return self.tag[1:]

    @property
    def jar_name(self) -> str:
        return f"modporter-{self.version}-all.jar"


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
    return route.get("from") == "forge@1.7.10" and route.get("to") == "forge@1.8.9"


def cli_flags_for_route(route: dict, packs: dict[str, dict] | None = None) -> list[str]:
    flags: list[str] = []
    if str(route.get("status", "AVAILABLE")).upper() != "AVAILABLE":
        flags.append("--experimental")
    if route_requires_sdk_lock(route, packs):
        flags.append("--sdk-lock ./sdk.json")
    return flags


def format_cli_flags(route: dict, packs: dict[str, dict] | None = None) -> str:
    flags = cli_flags_for_route(route, packs)
    return f"`{' '.join(flags)}`" if flags else "*(default)*"


def format_target_stack(profile: dict | None) -> str:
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


def ordered_mods(catalog: dict) -> list[dict]:
    """Match crabmods-live.js orderedMods(catalog) sorting semantics."""
    mods = list(catalog.get("mods") or [])
    sort_cfg = catalog.get("sort") or {}
    field = sort_cfg.get("field")
    direction = sort_cfg.get("direction")
    if not field or direction not in {"asc", "desc"}:
        return mods
    sign = -1 if direction == "desc" else 1

    def sort_key(mod: dict) -> tuple[int, float, str]:
        raw = mod.get(field)
        has_num = isinstance(raw, (int, float)) and not isinstance(raw, bool) and math.isfinite(raw)
        return (0 if has_num else 1, sign * float(raw) if has_num else 0.0, str(mod.get("slug") or "").lower())

    return sorted(mods, key=sort_key)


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
    routes = json.loads((root / "src/main/resources/routes/migrations.json").read_text(encoding="utf-8-sig"))
    profile_list = json.loads((root / "src/main/resources/platforms/profiles.json").read_text(encoding="utf-8-sig"))
    profiles = {entry["platform"]: entry for entry in profile_list}
    packs_file = root / "src/main/resources/rules/packs.json"
    packs_list = json.loads(packs_file.read_text(encoding="utf-8-sig")) if packs_file.is_file() else []
    packs = {entry["id"]: entry for entry in packs_list}
    catalog = json.loads((root / "docs/tested-mods.json").read_text(encoding="utf-8-sig"))
    strict_by_route = load_strict_receipts(root / "docs")
    return SyncContext(
        tag=tag,
        routes=routes,
        profiles=profiles,
        profile_list=profile_list,
        packs=packs,
        catalog=catalog,
        strict_by_route=strict_by_route,
        backend_modules=load_backend_modules(root),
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
    stats = route_catalog_stats(route, ctx.catalog, ctx.profiles)
    strict = ctx.strict_by_route.get(key)
    total = stats["total"]
    count_label = f"**{total}** {'mod' if total == 1 else 'mods'}"

    if strict is None:
        if total == 0:
            return "Pending strict suite"
        breakdown = format_breakdown(stats)
        return f"{count_label} ({breakdown})" if breakdown else count_label

    href = f"{link_prefix}{strict['path']}"
    if link_prefix == "../" and strict["path"].startswith("docs/"):
        href = strict["path"].removeprefix("docs/")
    link = f"[{strict['tag']}]({href})"
    if strict["kind"] == "modern-gametest":
        return f"{count_label} ({link}: `{strict['passed']}/{strict['total']}`, `{strict['gameTests']}` GameTests)"
    if strict["kind"] == "exact-jar":
        provenance = format_breakdown(stats)
        detail = f"{link}: `{strict['lanes']}` lanes"
        return f"{count_label} ({provenance}; {detail})" if provenance else f"{count_label} ({detail})"
    if strict["kind"] == "legacy-world":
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


def format_public_port_cell(mod: dict) -> str:
    """Explicitly distinguish public candidate repositories from local-only benchmark mods."""
    repo = mod.get("publicRepo")
    if isinstance(repo, dict) and repo.get("href"):
        href = str(repo["href"])
        match = GITHUB_REPO_RE.fullmatch(href)
        label = match[1] if match else str(repo.get("label") or href)
        if mod.get("firstParty"):
            return f"[{label}]({href}) *(first-party)*"
        lic = mod.get("codeLicense")
        suffix = f" (`{lic}`)" if lic else ""
        return f"[{label}]({href}){suffix}"
    if mod.get("assetRestricted"):
        return "Local benchmark only *(restricted assets)*"
    return "Local benchmark only"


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
    total_mods = len(ctx.catalog.get("mods") or [])
    return "\n".join([
        f"**[Download {ctx.tag}]({DEFAULT_REPO_URL}/releases/tag/{ctx.tag})** ·",
        f"**[Interactive Showcase]({DEFAULT_SHOWCASE_URL})** ·",
        f"**[Tested Mods ({total_mods})](docs/tested-mods.json)** ·",
        "**[Architecture](docs/ARCHITECTURE.md)** ·",
        f"**[Report Issue]({DEFAULT_REPO_URL}/issues)**",
    ])


def render_routes_section(ctx: SyncContext) -> str:
    lines = [
        "| Route | Status | Target Stack | CLI Flags | Strict Result |",
        "| --- | --- | --- | --- | --- |",
    ]
    for route in ctx.routes:
        _, src_loader, src_ver = parse_endpoint(route["from"])
        _, dst_loader, dst_ver = parse_endpoint(route["to"])
        status = "Available" if str(route.get("status", "AVAILABLE")).upper() == "AVAILABLE" else "Experimental"
        target_stack = format_target_stack(ctx.profiles.get(route["to"]))
        flags = format_cli_flags(route, ctx.packs)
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


def render_quickstart_section(ctx: SyncContext) -> str:
    jar = ctx.jar_name
    first_route = ctx.routes[0] if ctx.routes else {"from": "forge@1.20.1", "to": "neoforge@1.21.1"}
    cmd_lines = [
        f"# 1. Download & verify {ctx.tag}",
        f"curl -fsSLO {DEFAULT_REPO_URL}/releases/download/{ctx.tag}/{jar}",
        f"curl -fsSLO {DEFAULT_REPO_URL}/releases/download/{ctx.tag}/SHA256SUMS",
        "sha256sum -c SHA256SUMS",
        "",
        "# 2. Inspect & plan (read-only)",
        f"java -jar {jar} inspect --src ./my-mod",
        f"java -jar {jar} plan --src ./my-mod --from {first_route['from']} --to {first_route['to']}",
    ]

    sdk_routes: list[str] = []
    extra_java_homes: list[int] = []
    for idx, route in enumerate(ctx.routes):
        letter = chr(ord("a") + idx)
        _, src_loader, src_ver = parse_endpoint(route["from"])
        _, dst_loader, dst_ver = parse_endpoint(route["to"])
        src_profile = ctx.profiles.get(route["from"]) or {}
        dst_profile = ctx.profiles.get(route["to"]) or {}
        src_java = src_profile.get("javaRelease")
        dst_java = dst_profile.get("javaRelease")
        gradle_ver = dst_profile.get("gradleVersion")
        is_exp = str(route.get("status", "AVAILABLE")).upper() != "AVAILABLE"
        needs_sdk = route_requires_sdk_lock(route, ctx.packs)
        out_dir = f"./out-{dst_ver}"
        exports = route_jdk_exports(route, ctx)
        for j in exports:
            if j not in extra_java_homes:
                extra_java_homes.append(j)

        cmd_lines.append("")
        if needs_sdk:
            sdk_routes.append(f"`{src_ver} -> {dst_ver}`")
            qual = f"Experimental; Java {dst_java or 8} target; requires sdk.json"
            cmd_lines.append(f"# 3{letter}. {src_loader} {src_ver} -> {dst_loader} {dst_ver} ({qual})")
            cmd_lines.append(f"java -jar {jar} port --src ./my-mod --out {out_dir} \\")
            cmd_lines.append(f"  --from {route['from']} --to {route['to']} --experimental --offline --sdk-lock ./sdk.json")
        elif exports:
            gradle_note = f" / Gradle {gradle_ver}" if gradle_ver else ""
            qual_parts = ["Experimental"] if is_exp else []
            qual_parts.append(f"JDK {src_java} source -> Java {dst_java}{gradle_note}")
            cmd_lines.append(f"# 3{letter}. {src_loader} {src_ver} -> {dst_loader} {dst_ver} ({'; '.join(qual_parts)})")
            for j in exports:
                cmd_lines.append(f"export MODPORTER_JAVA_{j}_HOME=/path/to/jdk-{j}")
            extra = " --experimental" if is_exp else ""
            cmd_lines.append(f"java -jar {jar} port --src ./my-mod --out {out_dir} \\")
            cmd_lines.append(f"  --from {route['from']} --to {route['to']}{extra}")
        else:
            qual_parts = ["Experimental"] if is_exp else []
            if dst_java:
                qual_parts.append(f"Java {dst_java}")
            if route["from"] == "forge@1.20.1" and route["to"] == "neoforge@1.21.1":
                qual_parts.append("auto-resolves SDKs")
            extra = " --experimental" if is_exp else ""
            cmd_lines.append(f"# 3{letter}. {src_loader} {src_ver} -> {dst_loader} {dst_ver} ({'; '.join(qual_parts)})")
            cmd_lines.append(f"java -jar {jar} port --src ./my-mod --out {out_dir} \\")
            cmd_lines.append(f"  --from {route['from']} --to {route['to']}{extra}")

    env_names = ["`MODPORTER_JAVA_21_HOME`"] + [
        f"`MODPORTER_JAVA_{j}_HOME`" for j in extra_java_homes if j != 21
    ]
    sdk_note = (
        f" For {', '.join(sdk_routes)}, prepare `sdk.json` first ([1.8.9 SDK guide](docs/legacy-world-validation.md)"
        + (", [1.12.2 SDK guide](docs/forge1122-world-validation.md)" if "`1.8.9 -> 1.12.2`" in sdk_routes else "")
        + ")."
        if sdk_routes
        else ""
    )
    notes = [
        f"- **Toolchains & SDKs**: Set {' / '.join(env_names)} when those JDKs are not your active `JAVA_HOME`; "
        f"`--out` must be outside `--src`.{sdk_note}",
        "- **Skill & CI**: Install the agent skill (`npx skills add CrabMods/modporter`, [SKILL.md](skills/modporter/SKILL.md)) "
        "or copy [modporter-port.yml](examples/github-workflows/modporter-port.yml) into `.github/workflows/`.",
    ]

    return "\n".join([
        "Requires **Java 17+** to run the CLI.",
        "",
        "```sh",
        *cmd_lines,
        "```",
        "",
        *notes,
    ])


def render_benchmarks_section(ctx: SyncContext) -> str:
    mods = ordered_mods(ctx.catalog)
    total_mods = len(mods)
    milestone = ctx.catalog.get("milestone") or ctx.version
    updated_on = ctx.catalog.get("updatedOn") or ""
    page_size = ctx.catalog.get("pageSize")
    limit = page_size if isinstance(page_size, int) and page_size > 0 else DEFAULT_TOP_MODS_LIMIT
    shown_mods = mods[:limit]
    shown_slugs = {mod["slug"] for mod in shown_mods}

    meta_parts = [f"**{total_mods}** mods verified across **{len(ctx.routes)}** routes"]
    if milestone:
        meta_parts.append(f"milestone `v{str(milestone).lstrip('v')}`")
    if updated_on:
        meta_parts.append(f"updated `{updated_on}`")

    lines = [
        f"Synced from [docs/tested-mods.json](docs/tested-mods.json) ({'; '.join(meta_parts)}). "
        "Public port repositories are published only when a mod's code and assets permit redistribution; "
        "no third-party binaries are redistributed here.",
        "",
        "| Mod | Verified Routes | Public Port |",
        "| --- | --- | --- |",
    ]
    for mod in shown_mods:
        name = mod["name"]["en"] if isinstance(mod.get("name"), dict) else str(mod.get("name") or mod["slug"])
        coverage = format_mod_coverage(mod)
        port_cell = format_public_port_cell(mod)
        lines.append(f"| **{name}** | {coverage} | {port_cell} |")

    extra_public_ports: list[str] = []
    for mod in mods:
        if mod["slug"] in shown_slugs or mod.get("firstParty"):
            continue
        repo = mod.get("publicRepo")
        if isinstance(repo, dict) and repo.get("href"):
            name = mod["name"]["en"] if isinstance(mod.get("name"), dict) else str(mod.get("name") or mod["slug"])
            extra_public_ports.append(f"[{name}]({repo['href']})")

    if extra_public_ports:
        lines.extend(["", f"Additional public port repositories: {', '.join(extra_public_ports)}."])

    count_note = (
        f"Showing all {total_mods} tested mods"
        if total_mods <= len(shown_mods)
        else f"Showing {len(shown_mods)} representative entries of {total_mods} tested mods"
    )
    lines.extend([
        "",
        f"*{count_note} (ordered by upstream popularity). Browse all {total_mods} mods, upstream links, "
        f"licenses, and receipts on [crabmods.com/tools/modporter]({DEFAULT_SHOWCASE_URL}#matrix) "
        f"or in [docs/tested-mods.json](docs/tested-mods.json).*",
    ])
    return "\n".join(lines)


def render_arch_layout(ctx: SyncContext) -> str:
    entries = [("src/", "CLI, route registry, planner, executor and provider API")]
    for route in ctx.routes:
        rel = f"backends/{route['id']}"
        module = ctx.backend_modules.get(rel)
        assembly = f"Gradle subproject {module}" if module else "root Gradle source set"
        extra = ", requires --sdk-lock" if route_requires_sdk_lock(route, ctx.packs) else ""
        desc = f"{route['from']} -> {route['to']} ({route.get('status', 'AVAILABLE')}; {assembly}{extra})"
        entries.append((f"  {route['id']}/", desc))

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
    for profile in ctx.profile_list:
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
    for route in ctx.routes:
        packs_cell = ", ".join(f"`{p}`" for p in (route.get("rulePacks") or [])) or "—"
        flags = format_cli_flags(route, ctx.packs)
        lines.append(
            f"| `{route['from']}` | `{route['to']}` | `{route.get('status', 'AVAILABLE')}` | "
            f"{packs_cell} | `{route.get('validationProfile', '—')}` | {flags} |"
        )
    return "\n".join(lines)


def render_arch_validation(ctx: SyncContext) -> str:
    total_mods = len(ctx.catalog.get("mods") or [])
    milestone = ctx.catalog.get("milestone") or ctx.version
    lines = [
        f"Current strict coverage across **{len(ctx.routes)}** registered routes "
        f"(**{total_mods}** mods in [tested-mods.json](tested-mods.json), milestone `v{str(milestone).lstrip('v')}`):",
        "",
    ]
    for route in ctx.routes:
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
    for route in ctx.routes:
        status = "Available" if str(route.get("status", "AVAILABLE")).upper() == "AVAILABLE" else "Experimental"
        stack = format_target_stack(ctx.profiles.get(route["to"]))
        flags = format_cli_flags(route, ctx.packs)
        lines.append(f"| `{route['from']}` | `{route['to']}` | {status} | {stack} | {flags} |")

    if any(r["from"] == "forge@1.20.1" and r["to"] == "neoforge@1.21.1" for r in ctx.routes) and any(
        r["from"] == "neoforge@1.21.1" and r["to"] == "neoforge@26.1.2" for r in ctx.routes
    ):
        lines.extend([
            "",
            "For `forge@1.20.1` -> `neoforge@26.1.2`, run the two single-edge hops sequentially "
            "and inspect/build the `1.21.1` intermediate output before hopping to `26.1.2`.",
        ])
    return "\n".join(lines)


def render_skill_workflow(ctx: SyncContext) -> str:
    jar = ctx.jar_name
    toolchain_lines = ["- **Running ModPorter CLI**: Java 17+."]
    for route in ctx.routes:
        src_profile = ctx.profiles.get(route["from"]) or {}
        dst_profile = ctx.profiles.get(route["to"]) or {}
        src_java = src_profile.get("javaRelease")
        dst_java = dst_profile.get("javaRelease")
        gradle_ver = dst_profile.get("gradleVersion")
        exports = route_jdk_exports(route, ctx)
        if route_requires_sdk_lock(route, ctx.packs):
            guide = (
                "docs/forge1122-world-validation.md"
                if route["from"] == "forge@1.8.9" and route["to"] == "forge@1.12.2"
                else "docs/legacy-world-validation.md"
            )
            toolchain_lines.append(
                f"- **`{route['from']}` -> `{route['to']}`**: Java {dst_java or 8} to compile/test the generated legacy Gradle project; "
                f"prepare verified source and target Forge development SDKs in `sdk.json` (see `{guide}`)."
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
    for route in ctx.routes:
        _, src_loader, src_ver = parse_endpoint(route["from"])
        _, dst_loader, dst_ver = parse_endpoint(route["to"])
        is_exp = str(route.get("status", "AVAILABLE")).upper() != "AVAILABLE"
        plan_lines.append(
            f"java -jar {jar} plan --src ./input-mod --from {route['from']} --to {route['to']}"
        )
        if route_requires_sdk_lock(route, ctx.packs):
            port_blocks.append("\n".join([
                f"# Route: {src_loader} {src_ver} -> {dst_loader} {dst_ver} (Experimental)",
                f"java -jar {jar} port \\",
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
                f"java -jar {jar} port \\",
                "  --src ./input-mod \\",
                f"  --out ./out-{dst_loader.lower()}-{dst_ver} \\",
                f"  --from {route['from']} \\",
                f"  --to {route['to']}" + (" \\" if is_exp else ""),
            ]
            if is_exp:
                block_lines.append("  --experimental")
            port_blocks.append("\n".join(block_lines))

    return "\n".join([
        "## 1. Acquire and Verify the Release JAR",
        "",
        f"Download `{jar}` and `SHA256SUMS` from {DEFAULT_REPO_URL}/releases/tag/{ctx.tag} and verify the checksum before executing:",
        "",
        "```sh",
        f"curl -fsSLO {DEFAULT_REPO_URL}/releases/download/{ctx.tag}/{jar}",
        f"curl -fsSLO {DEFAULT_REPO_URL}/releases/download/{ctx.tag}/SHA256SUMS",
        "sha256sum -c SHA256SUMS",
        "```",
        "",
        "Or build from a local checkout (JDK 17 & 21, Python): `./mod-build.ps1 gradle shadowJar`.",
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
        f"java -jar {jar} inspect --src ./input-mod",
        f"java -jar {jar} routes",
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
    for route in ctx.routes:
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
    auto_routes = [route for route in ctx.routes if not route_requires_sdk_lock(route, ctx.packs)]
    sdk_routes = [route for route in ctx.routes if route_requires_sdk_lock(route, ctx.packs)]
    if not auto_routes:
        raise ValueError("Expected at least one zero-install route for the example workflow")

    target_options = [route["to"] for route in auto_routes]
    default_target = target_options[-1]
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
            "see docs/legacy-world-validation.md."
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

    jar = ctx.jar_name
    lines = [
        *header_lines,
        "name: ModPorter Source Migration",
        "",
        "on:",
        "  workflow_dispatch:",
        "    inputs:",
        "      target_route:",
        "        description: Target Minecraft/NeoForge route",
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
        '          mkdir -p "$RUNNER_TEMP/modporter-ci"',
        f'          curl -fsSL {DEFAULT_REPO_URL}/releases/download/{ctx.tag}/{jar} \\',
        f'            -o "$RUNNER_TEMP/modporter-ci/{jar}"',
        f'          curl -fsSL {DEFAULT_REPO_URL}/releases/download/{ctx.tag}/SHA256SUMS \\',
        '            -o "$RUNNER_TEMP/modporter-ci/SHA256SUMS"',
        '          (cd "$RUNNER_TEMP/modporter-ci" && sha256sum -c SHA256SUMS)',
        "",
        "      - name: Inspect and port mod source",
        "        env:",
        "          TARGET_ROUTE: ${{ inputs.target_route }}",
        "          SOURCE_DIR: ${{ inputs.source_subdir }}",
        "        run: |",
        f'          java -jar "$RUNNER_TEMP/modporter-ci/{jar}" inspect --src "$SOURCE_DIR"',
        '          EXTRA_ARGS=""',
        *exp_check_lines,
        f'          java -jar "$RUNNER_TEMP/modporter-ci/{jar}" port \\',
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
    )
    if args.check and changed:
        for path in changed:
            print(f"Out of date: {path}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
