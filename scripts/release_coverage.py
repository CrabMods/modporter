"""Publish an evidence index for the routes actually bundled in a verified release."""
import json
from pathlib import Path
import re

try:
    from . import release_scope as gate
except ImportError:
    import release_scope as gate


# Display spelling only. An entry here cannot add a project or claim a test.
TITLES = {
    "appleskin": "AppleSkin", "threadtweak": "ThreadTweak", "natures-compass": "Nature’s Compass",
    "geore": "GeOre", "angledparticles": "Angled Particles", "map_album": "Map Album",
    "ultimatechattranslator": "UltimateChatTranslator", "mystcraft": "Mystcraft",
    "lowtechcrafting": "Low Tech Crafting", "mrcrayfish-gun-mod": "MrCrayfish’s Gun Mod",
    "rsgauges": "RSGauges", "jobsplus": "Jobs+", "rpg-gods": "RPG Gods",
    "lazier-ae2": "Lazier AE2", "tklib": "TKLib", "guard-villagers": "Guard Villagers",
    "super-circuit-maker-2": "Super Circuit Maker 2", "goblins-and-dungeons": "Goblins & Dungeons",
    "fog-looks-good-now": "Fog Looks Good Now", "illagers-plus": "Illagers Plus",
    "astikor-carts": "Astikor Carts", "ardinyos-dishes": "Ardinyo’s Dishes",
    "engineers-decor": "Engineer’s Decor",
}
REPORT = re.compile(r"(strict|verification)-(\d+\.\d+\.\d+)(?:-[a-zA-Z0-9_-]+)?\.json")
OBSERVATIONS = {
    "modporter.forge1165-observations.v1": gate.verify_forge1165_publication,
    "modporter.forge1201-observations.v1": gate.verify_forge1201_publication,
    "modporter.neo1211-backport-observations.v1": gate.verify_neo1211_backport_publication,
    "modporter.neo2612-backport-observations.v1": gate.verify_neo2612_backport_publication,
    "modporter.fabric-to-neoforge-1211-observations.v1": gate.verify_fabric_to_neoforge_1211_publication,
    "modporter.neoforge-262-to-2612-observations.v1": gate.verify_neoforge_262_to_2612_publication,
}


def version(tag):
    if not re.fullmatch(r"v\d+\.\d+\.\d+", tag):
        raise ValueError(f"Invalid release tag {tag}")
    return tuple(map(int, tag[1:].split(".")))


def check(ok, message):
    if not ok:
        raise ValueError(message)


def report_rows(path, data, tag):
    """Yield (from, to, project, scope) only for successful, public observations."""
    schema = data.get("schema")
    if data.get("status") == "historical" or data.get("supersededBy"):
        return
    if not schema and data.get("version") and isinstance(data.get("routes"), dict):
        check("v" + data["version"] == tag, f"Version mismatch in {path}")
        for endpoints, suite in data["routes"].items():
            start, end = endpoints.split("->")
            if "gameTests" in suite:
                rows = suite["gameTests"]
                totals = suite["totals"]
                check(totals["passed"] == totals["targets"] == len(rows)
                      and not totals["failed"] and not totals["skipped"]
                      and sum(t["requiredPassed"] for t in rows) == suite["requiredGameTestsPassed"],
                      f"Incomplete GameTest evidence in {path}")
            elif "cases" in suite:
                rows = suite["cases"]
                check(suite["passed"] is True and suite["accepted"] == suite["targets"] == len(rows)
                      and not suite["failed"] and not suite["skipped"], f"Incomplete client evidence in {path}")
            else:
                raise ValueError(f"Unrecognized route summary {endpoints} in {path}")
            check(sorted(t["target"] for t in rows) == sorted(data["targets"]), f"Target mismatch in {path}")
            for row in rows:
                yield start, end, {"id": row["target"]}, "strict"
        return
    if path.name == "strict-0.4.0.json":
        # Pre-route aggregate, no per-route project binding.
        return
    check(data.get("tag") == tag or data.get("release") == tag, f"Unbound version in {path}")
    producer = data["producerSha256"]
    if schema == "modporter.fabric-verification.v1":
        gate.verify_fabric_publication(data, producer, tag, set(gate.FABRIC_PLANS))
        for route in data["routes"]:
            for row in route["cases"]:
                check(row["strictPassed"] and row["strictPassedLanes"] == row["totalRequiredLanes"] > 0,
                      f"Incomplete Fabric verification in {path}")
                yield route["from"], route["to"], {"id": row["targetModId"]}, "strict"
        return
    start, end = data["from"], data["to"]
    scope = "observation"
    if schema == "modporter.forge-world-suite.v1":
        check(data["status"] == "strict", f"Unaccepted world suite {path}")
        if tag == "v0.5.5" and (start, end) == gate.LEGACY:
            # This historical format predates testedJar. Require the original
            # two platform bindings and world receipt instead.
            for row in data["cases"]:
                check(row["windowsNative"] is True and row["linuxServer"] is True and all(
                    re.fullmatch("[a-f0-9]{64}", row[k]) for k in
                    ("windowsJar", "linuxJar", "inventorySha256", "jarContents", "worldReceiptSha256")),
                    f"Missing native evidence in {path}")
        else:
            gate.verify_world_suite(data, producer, (start, end), tag)
        scope = "strict"
    elif schema == "modporter.forge-paired-suite.v1":
        verify = gate.verify_forge1192_paired_suite if (start, end) == gate.FORGE1192 else gate.verify_paired_suite
        verify(data, producer, tag)
        scope = "strict"
    elif schema == "modporter.forge1192-backport-observations.v1":
        previous = data.get("previousHopTag", tag)
        version(previous)
        forward = json.loads(path.with_name(f"verification-{previous[1:]}-forge1201.json").read_bytes())
        gate.verify_forge_backport_publication(data, forward, producer, tag)
    elif schema in OBSERVATIONS:
        OBSERVATIONS[schema](data, producer, tag)
    else:
        raise ValueError(f"Unrecognized published evidence format {schema} in {path}")
    for row in data["cases"]:
        check(row.get("passed", True) is True and row.get("strictPassed", True) is True, f"Failed case in {path}")
        yield start, end, row, scope
    if schema == "modporter.forge1165-observations.v1":
        for row in data.get("preparedInputs", []):
            if all(row.get(k) == "passed" for k in ("buildStatus", "serverInitial", "serverReopen", "client")):
                yield start, end, {"id": row["modId"]}, "prepared"


def build(docs, record, routes, catalog):
    """Count distinct projects within a route, then union identities across routes."""
    tag = record["tag"]
    shipped = set(record["pipelines"])
    route_ids = {(r["from"], r["to"]): r["id"] for r in routes if r["id"] in shipped}
    check(len(route_ids) == len(shipped) and set(route_ids.values()) == shipped, "Route list differs from ZIP")
    profiles = {m["slug"]: m["name"]["en"] for m in catalog["mods"]}
    by_name = {name: slug for slug, name in profiles.items()}
    reports = {rid: {} for rid in sorted(shipped)}
    titles = {}
    paths = [(version("v" + m[2]), p, "v" + m[2]) for p in Path(docs).glob("*.json")
             if (m := REPORT.fullmatch(p.name)) and version("v" + m[2]) <= version(tag)]
    for _, path, release in sorted(paths):
        data = json.loads(path.read_bytes())
        if release == tag and data.get("componentsZipSha256"):
            check(data["componentsZipSha256"] == record["sha256"], f"Wrong release ZIP in {path}")
        for start, end, row, kind in report_rows(path, data, release):
            rid = route_ids.get((start, end))
            if rid is None:
                continue
            slug = row.get("id") or by_name.get(row.get("name"))
            check(slug, f"Missing stable project identity in {path}")
            if row.get("kind") in {"native", "roundtrip", "cached_input_single_hop"}:
                slug = slug.removeprefix("native-").removeprefix("rt-")
            check(re.fullmatch(r"[a-z0-9_-]+", slug), f"Invalid project ID in {path}")
            title = profiles.get(slug) or row.get("name") or TITLES.get(slug) or re.sub("[-_]", " ", slug).title()
            titles.setdefault(slug, title)
            bucket = reports[rid].setdefault(path.name, {"tag": release, "file": path.name, "projects": {}})
            bucket["projects"][slug] = kind
    strict = {slug for group in reports.values() for report in group.values()
              for slug, role in report["projects"].items() if role == "strict"}
    current = set()
    summary = {}
    for rid, files in reports.items():
        evidence = list(reversed(files.values()))
        all_ids = sorted({k for f in evidence for k in f["projects"]})
        new_ids = sorted({k for f in evidence if f["tag"] == tag for k in f["projects"]})
        current.update(new_ids)
        summary[rid] = {"projects": all_ids, "thisRelease": new_ids, "reports": evidence}
    return {
        "schema": "modporter.coverage.v1", "tag": tag, "archiveSha256": record["sha256"],
        "projectCount": len(titles), "strictProjectCount": len(strict), "routeProjectCount": sum(len(r["projects"]) for r in summary.values()),
        "thisReleaseCount": len(current), "names": dict(sorted(titles.items())), "routes": summary,
    }


def release_summary(coverage, *, compact=False):
    n = len(coverage["routes"])
    count = coverage["projectCount"]
    this = coverage["thisReleaseCount"]
    strict = coverage["strictProjectCount"]
    text = (f"**{n} bundled routes** · **{count} distinct projects** with published checks "
            f"· **{this} projects** recorded for {coverage['tag']}.")
    if compact:
        return text
    return (text + "\n\n" +
            f"Across releases, {strict} projects have a Strict or GameTest record. "
            f"The remaining {count - strict} have scoped checks only. "
            "Counts include tested libraries and prepared inputs. Each project counts once overall "
            "and once on each route where it was checked. A recorded check covers the linked scenario "
            "and does not guarantee complete gameplay or compatibility with another build.")


def route_counts(row):
    return f"{len(row['projects'])} total · {len(row['thisRelease'])} this release"


def summarize_route(row, prefix="docs/"):
    links = []
    for report in row["reports"]:
        label = report["tag"] + " (" + str(len(report["projects"])) + ")"
        links.append(f"[{label}]({prefix}{report['file']})")
    return route_counts(row) + (" · " + ", ".join(links) if links else "")


def project_table(coverage, routes, catalog):
    profiles = {m["slug"]: m for m in catalog.get("mods", [])}
    matches = {slug: [] for slug in coverage["names"]}
    for route in routes:
        row = coverage["routes"].get(route["id"])
        if row is None:
            continue
        for slug in row["projects"]:
            latest = next(r for r in row["reports"] if slug in r["projects"])
            kind = latest["projects"][slug]
            label = f"{route['from']} → {route['to']} · {latest['tag']} · {kind}"
            matches[slug].append(f"[{label}](docs/{latest['file']})")
    lines = [
        f"See the [release index](docs/distribution.json) for all {coverage['routeProjectCount']} project and route pairs.",
        "The [project catalog](docs/tested-mods.json) also records attribution and licensing where available.",
        "", "<details>", f"<summary>Browse all {len(matches)} projects</summary>", "",
        "| Original project | Latest published check on each route |", "| --- | --- |"
    ]
    for slug in sorted(matches, key=lambda s: (coverage["names"][s].casefold(), s)):
        title = coverage["names"][slug].replace("|", "&#124;")
        url = profiles.get(slug, {}).get("upstreamUrl")
        label = f"[{title}]({url})" if url else title
        lines.append(f"| {label} | {'<br>'.join(matches[slug])} |")
    return "\n".join([*lines, "", "</details>"])
