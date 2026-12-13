"""Synchronize README, skill, and example workflow from release and catalog metadata.

Single source of truth shared with https://crabmods.com/tools/modporter:
- src/main/resources/routes/migrations.json
- src/main/resources/platforms/profiles.json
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

LOADER_LABELS = {
    "forge": "Forge",
    "neoforge": "NeoForge",
    "fabric": "Fabric",
    "quilt": "Quilt",
}

PLUGIN_LABELS = {
    "net.neoforged.moddev": "ModDevGradle",
    "net.minecraftforge.gradle.forge": "ForgeGradle",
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
    catalog: dict
    strict_by_route: dict[tuple[str, str], dict]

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


def needs_legacy_sdk(start: str, end: str) -> bool:
    return start == "forge@1.7.10" and end == "forge@1.8.9"


def cli_flags_for_route(route: dict) -> list[str]:
    flags: list[str] = []
    if str(route.get("status", "AVAILABLE")).upper() != "AVAILABLE":
        flags.append("--experimental")
    if needs_legacy_sdk(route["from"], route["to"]):
        flags.append("--sdk-lock ./sdk.json")
    return flags


def format_cli_flags(route: dict) -> str:
    flags = cli_flags_for_route(route)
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
        parts.append("unobfuscated Minecraft")
    if profile.get("gradleVersion"):
        parts.append(f"Gradle `{profile['gradleVersion']}`")
    if profile.get("buildPlugin") and profile.get("buildPluginVersion"):
        plugin = PLUGIN_LABELS.get(profile["buildPlugin"], profile["buildPlugin"])
        parts.append(f"{plugin} `{profile['buildPluginVersion']}`")
    return ", ".join(parts)


def format_downloads(count: object) -> str:
    if not isinstance(count, (int, float)) or isinstance(count, bool) or not math.isfinite(count) or count < 0:
        return "—"
    value = float(count)
    if value >= 1_000_000_000:
        return f"{value / 1_000_000_000:.1f}B"
    if value >= 1_000_000:
        return f"{value / 1_000_000:.1f}M"
    if value >= 1_000:
        if value >= 100_000:
            return f"{round(value / 1_000)}K"
        return f"{value / 1_000:.1f}K"
    return f"{int(round(value)):,}"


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


def load_context(root: Path, tag: str) -> SyncContext:
    routes = json.loads((root / "src/main/resources/routes/migrations.json").read_text(encoding="utf-8-sig"))
    profiles_list = json.loads((root / "src/main/resources/platforms/profiles.json").read_text(encoding="utf-8-sig"))
    profiles = {entry["platform"]: entry for entry in profiles_list}
    catalog = json.loads((root / "docs/tested-mods.json").read_text(encoding="utf-8-sig"))
    strict_by_route = load_strict_receipts(root / "docs")
    return SyncContext(
        tag=tag,
        routes=routes,
        profiles=profiles,
        catalog=catalog,
        strict_by_route=strict_by_route,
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


def format_route_coverage_cell(route: dict, ctx: SyncContext) -> str:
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

    link = f"[{strict['tag']} Strict]({strict['path']})"
    if strict["kind"] == "modern-gametest":
        detail = f"{link}: `{strict['passed']} / {strict['total']}`, `{strict['gameTests']}` GameTests"
        return f"{count_label} ({detail})"
    if strict["kind"] == "exact-jar":
        provenance = format_breakdown(stats)
        detail = f"{link}: `{strict['lanes']}` exact-JAR lanes"
        if provenance:
            return f"{count_label} ({provenance}; {detail})"
        return f"{count_label} ({detail})"
    if strict["kind"] == "legacy-world":
        detail = (
            f"{link}: `{strict['passed']} / {strict['total']}`, "
            f"`{strict['blocks']}` blocks, `{strict['otherItems']}` items, `{strict['creatures']}` creatures"
        )
        return f"{count_label} ({detail})"
    return count_label


def format_strict_highlights(strict: dict | None) -> tuple[str, str]:
    if strict is None:
        return "Pending strict receipt", "—"
    receipt = f"[{strict['path']}]({strict['path']})"
    if strict["kind"] == "modern-gametest":
        summary = (
            f"`{strict['passed']} / {strict['total']}` passed · `{strict['gameTests']}` GameTests · "
            f"`{strict['errors']}` errors across `{strict['changes']:,}` transforms"
        )
        return summary, receipt
    if strict["kind"] == "exact-jar":
        summary = (
            f"`{strict['passed']} / {strict['total']}` passed · `{strict['lanes']}` exact-JAR lanes · "
            f"`{strict['unknownLogFindings']}` unexplained log findings"
        )
        return summary, receipt
    if strict["kind"] == "legacy-world":
        summary = (
            f"`{strict['passed']} / {strict['total']}` Strict cases · `{strict['blocks']}` blocks · "
            f"`{strict['otherItems']}` items × 6 inputs · `{strict['creatures']}` creatures "
            "(Windows client + Windows/Linux servers)"
        )
        return summary, receipt
    return "Verified", receipt


def format_mod_coverage(mod: dict) -> str:
    """Format per-mod verified routes using the same provenance rules as crabmods.com."""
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

    chain_end = ""
    chain = mod.get("chainEvidence") or {}
    chain_versions = chain.get("versions") or []
    if len(chain_versions) >= 2:
        chain_end = str(chain_versions[-1])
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


def _version_sort_key(raw: str) -> tuple[int, int, int, str]:
    match = re.match(r"v?(\d+)\.(\d+)\.(\d+)", str(raw))
    if match:
        return (int(match[1]), int(match[2]), int(match[3]), str(raw))
    return (999999, 999999, 999999, str(raw))


def format_mod_min_version(mod: dict) -> str:
    if mod.get("minVersion"):
        return f"`{mod['minVersion']}`"
    versions = [
        str(run["producerVersion"])
        for run in (mod.get("verifiedRuns") or [])
        if run.get("status") == "strict" and run.get("producerVersion")
    ]
    if versions:
        lowest = min(versions, key=_version_sort_key)
        return f"`>= v{lowest.lstrip('v')}`"
    return "—"


def render_header_links(ctx: SyncContext) -> str:
    total_mods = len(ctx.catalog.get("mods") or [])
    return "\n".join([
        f"**[Download {ctx.tag}]({DEFAULT_REPO_URL}/releases/tag/{ctx.tag})** ·",
        f"**[Interactive Showcase]({DEFAULT_SHOWCASE_URL})** ·",
        f"**[Tested Mods Catalog ({total_mods})](docs/tested-mods.json)** ·",
        "**[Architecture](docs/ARCHITECTURE.md)** ·",
        f"**[Report Rule Issue]({DEFAULT_REPO_URL}/issues)**",
    ])


def render_routes_section(ctx: SyncContext) -> str:
    lines = [
        "| Route | Status | Source | Target Stack | CLI Flags | Verified Coverage |",
        "| --- | --- | --- | --- | --- | --- |",
    ]
    for route in ctx.routes:
        _, src_loader, src_ver = parse_endpoint(route["from"])
        _, _, dst_ver = parse_endpoint(route["to"])
        status = "Available" if str(route.get("status", "AVAILABLE")).upper() == "AVAILABLE" else "Experimental"
        target_stack = format_target_stack(ctx.profiles.get(route["to"]))
        flags = format_cli_flags(route)
        coverage = format_route_coverage_cell(route, ctx)
        lines.append(
            f"| **`{src_ver} -> {dst_ver}`** | {status} | {src_loader} `{src_ver}` | "
            f"{target_stack} | {flags} | {coverage} |"
        )

    notes: list[str] = []
    if any(needs_legacy_sdk(route["from"], route["to"]) for route in ctx.routes):
        notes.append(
            "The experimental [Forge 1.7.10 to Forge 1.8.9 route](docs/legacy-world-validation.md) "
            "requires a lock file pointing to verified source and target Forge development SDKs. "
            "Run ModPorter on JDK 17+ and build the migrated Gradle project on JDK 8. Some benchmark "
            "cases use reconstructed inputs or rebuilt dependencies."
        )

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
    if chained_mods and chain_example:
        hops = ", then ".join(f"`{a} -> {b}`" for a, b in zip(chain_example, chain_example[1:]))
        mod_list = ", ".join(chained_mods)
        notes.append(
            f"*For multi-hop upgrades such as `{chain_example[0]} -> {chain_example[-1]}`, "
            f"run the single-edge routes sequentially ({hops}), verified end-to-end on {mod_list}.*"
        )

    if notes:
        lines.append("")
        lines.append("\n\n".join(notes))
    return "\n".join(lines)


def render_quickstart_route_step(step_num: int, route: dict, ctx: SyncContext) -> str:
    _, src_loader, src_ver = parse_endpoint(route["from"])
    _, dst_loader, dst_ver = parse_endpoint(route["to"])
    target_profile = ctx.profiles.get(route["to"]) or {}
    java_release = target_profile.get("javaRelease")
    gradle_version = target_profile.get("gradleVersion")
    unobfuscated = target_profile.get("mappingMode") == "unobfuscated"
    is_exp = str(route.get("status", "AVAILABLE")).upper() != "AVAILABLE"
    jar = ctx.jar_name

    qualifier_parts: list[str] = []
    if java_release:
        qualifier_parts.append(f"Java {java_release}")
    if unobfuscated:
        qualifier_parts.append("Unobfuscated")
    if is_exp:
        qualifier_parts.append("Experimental")
    qualifier = f" ({', '.join(qualifier_parts)})" if qualifier_parts else ""
    heading = f"### {step_num}. Migrate `{src_loader} {src_ver} -> {dst_loader} {dst_ver}`{qualifier}"

    if route["from"] == "forge@1.20.1" and route["to"] == "neoforge@1.21.1":
        aliases = route.get("aliases") or []
        alias_sentence = (
            f" `--pipeline {aliases[0]}` remains a deprecated CLI alias for `{route['from']} -> {route['to']}`."
            if aliases
            else ""
        )
        return "\n".join([
            heading,
            "",
            "On this route the packaged CLI uses a checksum-pinned Gradle bootstrap and an",
            "embedded dependency resolver. It resolves the Minecraft and loader SDKs from",
            "the upstream Gradle repositories. A ModPorter checkout and pre-existing Gradle",
            "cache are optional. Network access is needed for dependencies that are missing",
            "locally. Set `MODPORTER_JAVA_21_HOME` if the Java 21 installation is not the Java",
            "used to launch the CLI. Keep any additional Java toolchains required by the",
            f"input project's build available to Gradle.{alias_sentence}",
            "",
            "```sh",
            f"java -jar {jar} inspect --src ./my-forge-mod",
            f"java -jar {jar} plan --src ./my-forge-mod --from {route['from']} --to {route['to']}",
            f"java -jar {jar} port \\",
            "  --src ./my-forge-mod \\",
            "  --out ./my-neoforge-1.21.1 \\",
            f"  --from {route['from']} \\",
            f"  --to {route['to']} \\",
            "  --add-tool-credit",
            "```",
        ])

    if route["from"] == "neoforge@1.21.1" and route["to"] == "neoforge@26.1.2":
        gradle_text = f"Gradle {gradle_version}" if gradle_version else "the target Gradle version"
        return "\n".join([
            heading,
            "",
            "```sh",
            "export MODPORTER_JAVA_21_HOME=/path/to/jdk-21",
            f"java -jar {jar} port \\",
            "  --src ./my-neoforge-1.21.1 \\",
            "  --out ./my-neoforge-26.1.2 \\",
            f"  --from {route['from']} \\",
            f"  --to {route['to']} \\",
            "  --experimental \\",
            "  --add-tool-credit",
            "```",
            "",
            "ModPorter resolves and hashes the original `1.21.1` Gradle classpath with",
            f"JDK 21 before rewriting the build to Java {java_release or 25} and {gradle_text}.",
            "`--add-tool-credit` appends a concise ModPorter credit while preserving original",
            "authors and existing licenses.",
        ])

    if needs_legacy_sdk(route["from"], route["to"]):
        return "\n".join([
            heading,
            "",
            "Prepare the source and target Forge development SDKs and generate `sdk.json`",
            "first (see the [Forge 1.7.10 -> 1.8.9 SDK guide](docs/legacy-world-validation.md)).",
            "Run ModPorter on Java 17+ and build the converted project on Java 8.",
            "",
            "```sh",
            f"java -jar {jar} port \\",
            "  --src ./my-forge-1.7.10 \\",
            "  --out ./my-forge-1.8.9 \\",
            f"  --from {route['from']} \\",
            f"  --to {route['to']} \\",
            "  --experimental \\",
            "  --offline \\",
            "  --sdk-lock ./sdk.json \\",
            "  --rule-report ./rules.json",
            "```",
        ])

    extra_lines = ["  --experimental \\"] if is_exp else []
    cmd_lines = [
        f"java -jar {jar} inspect --src ./my-mod",
        f"java -jar {jar} plan --src ./my-mod --from {route['from']} --to {route['to']}",
        f"java -jar {jar} port \\",
        "  --src ./my-mod \\",
        f"  --out ./my-{dst_loader.lower()}-{dst_ver} \\",
        f"  --from {route['from']} \\",
        f"  --to {route['to']} \\",
        *extra_lines,
        "  --add-tool-credit",
    ]
    return "\n".join([heading, "", "```sh", *cmd_lines, "```"])


def render_quickstart_section(ctx: SyncContext) -> str:
    blocks = [
        "\n".join([
            f"### 1. Download & Verify `{ctx.tag}`",
            "",
            "*(Running the ModPorter CLI requires Java 17+.)*",
            "",
            "```sh",
            f"curl -fsSLO {DEFAULT_REPO_URL}/releases/download/{ctx.tag}/{ctx.jar_name}",
            f"curl -fsSLO {DEFAULT_REPO_URL}/releases/download/{ctx.tag}/SHA256SUMS",
            "sha256sum -c SHA256SUMS",
            "```",
        ])
    ]
    step = 2
    for route in ctx.routes:
        blocks.append(render_quickstart_route_step(step, route, ctx))
        step += 1

    blocks.append("\n".join([
        f"### {step}. AI Agent Skill & GitHub Actions",
        "",
        "- **AI Agent Skill** ([skills/modporter/SKILL.md](skills/modporter/SKILL.md)) for",
        "  Antigravity, Codex, Claude Code, and Cursor:",
        "",
        "```sh",
        "npx skills add CrabMods/modporter",
        "```",
        "",
        "- **GitHub Actions** ([examples/github-workflows/modporter-port.yml](examples/github-workflows/modporter-port.yml)):",
        "  Copy into `.github/workflows/` to run zero-local-install cloud migrations and",
        "  download the converted project artifact.",
    ]))
    return "\n\n".join(blocks)


def render_benchmarks_section(ctx: SyncContext) -> str:
    mods = ordered_mods(ctx.catalog)
    total_mods = len(mods)
    milestone = ctx.catalog.get("milestone") or ctx.version
    updated_on = ctx.catalog.get("updatedOn") or ""
    page_size = ctx.catalog.get("pageSize")
    limit = page_size if isinstance(page_size, int) and page_size > 0 else DEFAULT_TOP_MODS_LIMIT
    shown_mods = mods[:limit]
    sort_cfg = ctx.catalog.get("sort") or {}
    sort_source = sort_cfg.get("source") or "CurseForge"
    sort_checked = sort_cfg.get("checkedOn") or updated_on

    meta_parts = [f"**{total_mods}** verified mods across **{len(ctx.routes)}** registered routes"]
    if milestone:
        meta_parts.append(f"catalog milestone `v{str(milestone).lstrip('v')}`")
    if updated_on:
        meta_parts.append(f"updated `{updated_on}`")

    lines = [
        f"Synced from [docs/tested-mods.json](docs/tested-mods.json) ({'; '.join(meta_parts)}). "
        f"Browse the interactive matrix, per-mod details, licenses, and hashes on "
        f"[crabmods.com/tools/modporter]({DEFAULT_SHOWCASE_URL}#matrix).",
        "",
        "### Route Summary",
        "",
        "| Route | Verified Mods | Strict Gate Highlights | Receipt |",
        "| --- | --- | --- | --- |",
    ]
    for route in ctx.routes:
        _, _, src_ver = parse_endpoint(route["from"])
        _, _, dst_ver = parse_endpoint(route["to"])
        stats = route_catalog_stats(route, ctx.catalog, ctx.profiles)
        breakdown = format_breakdown(stats)
        mod_cell = f"**{stats['total']}** ({breakdown})" if breakdown else f"**{stats['total']}**"
        highlights, receipt = format_strict_highlights(ctx.strict_by_route.get((route["from"], route["to"])))
        lines.append(f"| **`{src_ver} -> {dst_ver}`** | {mod_cell} | {highlights} | {receipt} |")

    lines.extend([
        "",
        f"### Top {len(shown_mods)} Tested Mods (by {sort_source} Downloads)",
        "",
        "| Mod | Downloads | Verified Coverage | Min ModPorter |",
        "| --- | --- | --- | --- |",
    ])
    for mod in shown_mods:
        name = mod["name"]["en"] if isinstance(mod.get("name"), dict) else str(mod.get("name") or mod["slug"])
        upstream_url = mod.get("upstreamUrl")
        mod_cell = f"**[{name}]({upstream_url})**" if upstream_url else f"**{name}**"
        dl_text = format_downloads(mod.get("downloads"))
        dl_url = mod.get("downloadsUrl")
        dl_cell = f"[{dl_text}]({dl_url})" if dl_url and dl_text != "—" else dl_text
        coverage = format_mod_coverage(mod)
        min_ver = format_mod_min_version(mod)
        lines.append(f"| {mod_cell} | {dl_cell} | {coverage} | {min_ver} |")

    count_note = (
        f"Showing all {total_mods} tested mods"
        if total_mods <= len(shown_mods)
        else f"Showing top {len(shown_mods)} of {total_mods} tested mods"
    )
    checked_note = f" (checked `{sort_checked}`)" if sort_checked else ""
    lines.extend([
        "",
        f"*{count_note} ranked by {sort_source} downloads{checked_note}. "
        f"See all {total_mods} entries in [docs/tested-mods.json](docs/tested-mods.json) "
        f"or on [crabmods.com/tools/modporter/mods]({DEFAULT_SHOWCASE_URL}/mods), "
        f"and full gate criteria in [docs/BENCHMARKING.md](docs/BENCHMARKING.md) and "
        f"[docs/legacy-world-validation.md](docs/legacy-world-validation.md).*",
    ])
    return "\n".join(lines)


def render_public_ports_section(ctx: SyncContext) -> str:
    rows: list[str] = []
    for mod in ordered_mods(ctx.catalog):
        if mod.get("firstParty"):
            continue
        repo = mod.get("publicRepo")
        if not isinstance(repo, dict) or not repo.get("href"):
            continue
        name = mod["name"]["en"] if isinstance(mod.get("name"), dict) else str(mod.get("name") or mod["slug"])
        lic = mod.get("codeLicense") or "—"
        href = str(repo["href"])
        match = GITHUB_REPO_RE.fullmatch(href)
        repo_label = match[1] if match else str(repo.get("label") or href)
        note_obj = repo.get("note")
        scope = note_obj["en"] if isinstance(note_obj, dict) else str(note_obj or "—")
        releases_href = next(
            (
                str(link["href"])
                for link in (mod.get("communityLinks") or [])
                if isinstance(link, dict) and str(link.get("href", "")).endswith("/releases")
            ),
            f"{href.rstrip('/')}/releases",
        )
        rows.append(
            f"| **{name}** | {lic} | [{repo_label}]({href}) | {scope} | [Releases]({releases_href}) |"
        )

    if not rows:
        return "*(No third-party public port repositories are currently listed in `docs/tested-mods.json`.)*"

    lines = [
        "| Mod | License | Repository | Scope / Branches | Releases |",
        "| --- | --- | --- | --- | --- |",
        *rows,
    ]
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
    updated = replace_marker_block(updated, "public-ports", render_public_ports_section(ctx))
    return updated


def render_skill_routes(ctx: SyncContext) -> str:
    lines = [
        "| From | To | Status | Target Stack | CLI Flags |",
        "| --- | --- | --- | --- | --- |",
    ]
    for route in ctx.routes:
        status = "Available" if str(route.get("status", "AVAILABLE")).upper() == "AVAILABLE" else "Experimental"
        stack = format_target_stack(ctx.profiles.get(route["to"]))
        flags = format_cli_flags(route)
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
        target = ctx.profiles.get(route["to"]) or {}
        java_rel = target.get("javaRelease")
        gradle_ver = target.get("gradleVersion")
        if route["from"] == "neoforge@1.21.1" and route["to"] == "neoforge@26.1.2":
            toolchain_lines.append(
                f"- **`{route['from']}` -> `{route['to']}`**: Set `MODPORTER_JAVA_21_HOME` to a JDK 21 installation "
                f"so ModPorter can resolve and hash the original `1.21.1` Gradle classpath before rewriting the build "
                f"to Java {java_rel or 25} / Gradle {gradle_ver or '9.2.1'}. Keep JDK {java_rel or 25} available to build the output."
            )
        elif needs_legacy_sdk(route["from"], route["to"]):
            toolchain_lines.append(
                f"- **`{route['from']}` -> `{route['to']}`**: Java {java_rel or 8} to compile/test the generated legacy Gradle project; "
                "prepare verified source and target Forge development SDKs in `sdk.json` (see `docs/legacy-world-validation.md`)."
            )
        else:
            toolchain_lines.append(
                f"- **`{route['from']}` -> `{route['to']}`**: Java {java_rel or 21} to compile/test the generated project."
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
        if needs_legacy_sdk(route["from"], route["to"]):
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
            extra = ["  --experimental \\"] if is_exp else []
            port_blocks.append("\n".join([
                f"# Route: {src_loader} {src_ver} -> {dst_loader} {dst_ver}" + (" (Experimental)" if is_exp else ""),
                f"java -jar {jar} port \\",
                "  --src ./input-mod \\",
                f"  --out ./out-{dst_loader.lower()}-{dst_ver} \\",
                f"  --from {route['from']} \\",
                f"  --to {route['to']} \\",
                *extra,
                "  --add-tool-credit",
            ]))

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
        "Or build from a local checkout with Java 21: `./mod-build.ps1 shadowJar`.",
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
    auto_routes = [route for route in ctx.routes if not needs_legacy_sdk(route["from"], route["to"])]
    legacy_routes = [route for route in ctx.routes if needs_legacy_sdk(route["from"], route["to"])]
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
    if legacy_routes:
        legacy_list = ", ".join(f"{r['from']} -> {r['to']}" for r in legacy_routes)
        header_lines.append(
            f"# SDK-locked experimental routes ({legacy_list}) require prepared Forge development SDKs; "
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
        ]

    exp_check_lines: list[str] = []
    if experimental_targets:
        case_pattern = "|".join(experimental_targets)
        exp_check_lines = [
            '          case "$TARGET_ROUTE" in',
            f"            {case_pattern}) EXTRA_ARGS=\"--experimental\" ;;",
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
        "          mkdir -p .modporter-ci",
        f"          curl -fsSL {DEFAULT_REPO_URL}/releases/download/{ctx.tag}/{jar} \\",
        f"            -o .modporter-ci/{jar}",
        f"          curl -fsSL {DEFAULT_REPO_URL}/releases/download/{ctx.tag}/SHA256SUMS \\",
        "            -o .modporter-ci/SHA256SUMS",
        "          (cd .modporter-ci && sha256sum -c SHA256SUMS)",
        "",
        "      - name: Inspect and port mod source",
        "        env:",
        "          TARGET_ROUTE: ${{ inputs.target_route }}",
        "          SOURCE_DIR: ${{ inputs.source_subdir }}",
        "        run: |",
        f'          java -jar .modporter-ci/{jar} inspect --src "$SOURCE_DIR"',
        '          EXTRA_ARGS=""',
        *exp_check_lines,
        f"          java -jar .modporter-ci/{jar} port \\",
        '            --src "$SOURCE_DIR" \\',
        "            --out ported-output \\",
        "            --from auto \\",
        '            --to "$TARGET_ROUTE" \\',
        "            $EXTRA_ARGS \\",
        "            --add-tool-credit",
        "",
        "      - name: Upload migrated project and report",
        "        uses: actions/upload-artifact@v4",
        "        with:",
        "          name: modporter-${{ inputs.target_route }}-candidate",
        "          path: ported-output",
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
    # Fallback minimal tag bump when called without repository metadata context.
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
    skill_path: Path | None = None,
    workflow_path: Path | None = None,
    check: bool = False,
) -> list[Path]:
    readme_file = readme_path or (root / "README.md")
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
    parser.add_argument("--skill", type=Path, default=None)
    parser.add_argument("--workflow", type=Path, default=None)
    parser.add_argument("--check", action="store_true", help="Exit non-zero if any synced doc is out of date")
    args = parser.parse_args(argv)

    changed = sync_repository_docs(
        args.root.resolve(),
        args.tag,
        readme_path=args.readme,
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
