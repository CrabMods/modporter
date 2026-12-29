import contextlib
import io
import hashlib
import zipfile
import json
from pathlib import Path
import re
import shutil
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from update_release_readme import (
    load_context,
    load_strict_receipts,
    main as sync_main,
    ordered_mods,
    readme_for_release,
    render_architecture,
    render_benchmarking,
    render_example_workflow,
    render_readme,
    render_skill,
    sync_repository_docs,
)


REPO_ROOT = Path(__file__).resolve().parents[2]

LEGACY_README = """# ModPorter

**[Download v0.5.4](https://github.com/CrabMods/modporter/releases/tag/v0.5.4)**

## Quick Start

### 1. Download & Verify `v0.5.4`

curl https://github.com/CrabMods/modporter/releases/download/v0.5.4/modporter-0.5.4-all.jar
curl https://github.com/CrabMods/modporter/releases/download/v0.5.4/SHA256SUMS
java -jar modporter-0.5.4-all.jar inspect

## Historical results

See the v0.5.4 benchmark and modporter-0.5.4-all.jar.
"""

FORBIDDEN_DOC_PATTERNS = [
    re.compile(r"\bmanual\b", re.IGNORECASE),
    re.compile(r"follow[- ]ups?", re.IGNORECASE),
    re.compile(r"\bby\s+hand\b", re.IGNORECASE),
    re.compile(r"hand[- ]edit", re.IGNORECASE),
    re.compile(r"requires\s+human", re.IGNORECASE),
    re.compile(r"needs\s+human", re.IGNORECASE),
    re.compile(r"human\s+verification", re.IGNORECASE),
    re.compile(r"human\s+review", re.IGNORECASE),
    re.compile(r"human[- ]in[- ]the[- ]loop", re.IGNORECASE),
    re.compile(r"comment\s+out", re.IGNORECASE),
    re.compile(r"commented\s+out", re.IGNORECASE),
    re.compile(r"\bplaceholder\b", re.IGNORECASE),
]


def _copy_fixture_repo(dest: Path) -> Path:
    from components import load
    registry = load(REPO_ROOT).registry()
    for rel in (
        "README.md",
        "docs/ARCHITECTURE.md",
        "docs/BENCHMARKING.md",
        "skills/modporter/SKILL.md",
        "examples/github-workflows/modporter-port.yml",
        "settings.gradle.kts",
        "docs/migrations.json",
        "docs/profiles.json",
        "docs/packs.json",
        "src/main/resources/routes/migrations.json",
        "src/main/resources/platforms/profiles.json",
        "src/main/resources/rules/packs.json",
        "src/test/resources/benchmarks/real-mods.tsv",
        "docs/tested-mods.json",
    ):
        src = REPO_ROOT / rel
        target = dest / rel
        target.parent.mkdir(parents=True, exist_ok=True)
        if rel == "settings.gradle.kts":
            # Exercise the historical on-disk registry reader with equivalent module bindings.
            target.write_text("".join(f'project(":{name}").projectDir = file("{directory}")\n'
                                      for name, (directory, _) in load(REPO_ROOT).modules.items()), encoding="utf8")
        elif rel in registry:
            target.write_text(json.dumps(registry[rel]), encoding="utf-8")
        else:
            shutil.copyfile(src, target)
    for pattern in ("strict-*.json", "verification-*-forge*.json", "verification-*-fabric.json"):
        for evidence in (REPO_ROOT / "docs").glob(pattern):
            shutil.copyfile(evidence, dest / "docs" / evidence.name)
    return dest


class UpdateReleaseReadmeTests(unittest.TestCase):
    def test_paired_forge_release_is_discovered_without_importing_local_suites(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            suite = dict(schema="modporter.forge-paired-suite.v1", status="strict",
                         cases=[dict(id="one")], totals=dict(blocks=1, items=2, creatures=0, inputs=12),
                         **{"from": "forge@1.18.2", "to": "forge@1.19.2"})
            (root / "strict-forge1192.json").write_text(json.dumps(suite), encoding="utf-8")
            self.assertEqual(load_strict_receipts(root), {})
            (root / "strict-0.5.11-forge1192.json").write_text(json.dumps(suite), encoding="utf-8")
            found = load_strict_receipts(root)[("forge@1.18.2", "forge@1.19.2")]
            self.assertEqual(found["tag"], "v0.5.11")
            self.assertEqual(found["passed"], 1)

    def test_updates_active_examples_and_keeps_historical_results(self):
        updated = readme_for_release(LEGACY_README, "v0.5.10")
        active, historical = updated.split("## Historical results")
        self.assertNotIn("0.5.4", active)
        self.assertIn("/download/v0.5.10/modporter-0.5.10-components.zip.sha256", active)
        self.assertIn("./modporter-cli/modporter inspect", active)
        self.assertNotIn("java -jar", active)
        self.assertIn("the v0.5.4 benchmark and modporter-0.5.4-all.jar", historical)

    def test_tag_only_update_replaces_component_links_without_rewriting_evidence(self):
        original = (REPO_ROOT / "README.md").read_text(encoding="utf-8")
        updated = readme_for_release(original, "v99.1.0")
        self.assertIn("/download/v99.1.0/modporter-99.1.0-components.zip.sha256", updated)
        self.assertIn("$zip = 'modporter-99.1.0-components.zip'", updated)
        self.assertEqual(updated.split("## Tested Mods")[1], original.split("## Tested Mods")[1])

    def test_replays_and_older_releases_do_not_rewrite_the_file(self):
        self.assertEqual(readme_for_release(LEGACY_README, "v0.5.4"), LEGACY_README)
        self.assertEqual(readme_for_release(LEGACY_README, "v0.5.3"), LEGACY_README)
        with self.assertRaises(ValueError):
            readme_for_release(LEGACY_README, "v0.6.0-draft")

    def test_verified_release_manifest_does_not_inherit_new_source_pipelines(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = _copy_fixture_repo(Path(tmp))
            ctx = load_context(root, "v0.6.0")
            available = next(r for r in ctx.routes if r["from"] == "forge@1.20.1")
            archive = root / ctx.archive
            files = {"modporter": b"sh", "modporter.cmd": b"cmd", "components/test.jar": b"component"}
            lock = {
                "format": 1, "version": ctx.version,
                "files": {key: hashlib.sha256(value).hexdigest() for key, value in files.items()},
                "components": {"test": {"jar": "components/test.jar", "routes": [available["id"]]}},
            }
            with zipfile.ZipFile(archive, "w") as z:
                for name, payload in files.items():
                    z.writestr(name, payload)
                z.writestr("components.lock.json", json.dumps(lock))
            checksum = Path(str(archive) + ".sha256")
            checksum.write_text("0" * 64 + "  " + archive.name)
            with self.assertRaisesRegex(ValueError, "SHA-256"):
                sync_repository_docs(root, ctx.tag, published_zip=archive)
            self.assertFalse((root / "docs/distribution.json").exists())
            checksum.write_text(hashlib.sha256(archive.read_bytes()).hexdigest() + "  " + archive.name)
            sync_repository_docs(root, ctx.tag, published_zip=archive)
            record = json.loads((root / "docs/distribution.json").read_bytes())
            self.assertEqual(record["pipelines"], {available["id"]: "test"})
            self.assertEqual(sync_repository_docs(root, check=True), [])
            readme = (root / "README.md").read_text(encoding="utf-8")
            self.assertIn("Experimental (source only)", readme)
            self.assertNotIn("--from forge@1.7.10", readme)
            self.assertNotIn("--from forge@1.7.10", (root / "skills/modporter/SKILL.md").read_text(encoding="utf-8"))
            self.assertIn("./modporter-cli/modporter port", readme)
            with self.assertRaisesRegex(ValueError, "published-zip"):
                sync_repository_docs(root, "v0.7.0")

    def test_readme_order_is_independent_of_download_count(self):
        catalog = {
            "sort": {"field": "downloads", "direction": "desc"},
            "mods": [
                {"slug": "unknown", "downloads": None},
                {"slug": "small", "downloads": 100},
                {"slug": "big", "downloads": 5000},
                {"slug": "also_unknown"},
            ],
        }
        self.assertEqual(
            [m["slug"] for m in ordered_mods(catalog)],
            ["also_unknown", "big", "small", "unknown"],
        )

    def test_sync_repository_docs_for_new_release_and_json_updates(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = _copy_fixture_repo(Path(tmp))

            # Normalize generated blocks before testing changes attributable to a tag alone.
            sync_repository_docs(root, None)
            changed = sync_repository_docs(root, "v0.6.0")
            self.assertEqual(
                {p.relative_to(root).as_posix() for p in changed},
                {
                    "README.md",
                    "skills/modporter/SKILL.md",
                    "examples/github-workflows/modporter-port.yml",
                },
            )
            readme = (root / "README.md").read_text(encoding="utf-8")
            skill = (root / "skills/modporter/SKILL.md").read_text(encoding="utf-8")
            workflow = (root / "examples/github-workflows/modporter-port.yml").read_text(encoding="utf-8")
            self.assertIn("[Download v0.6.0](https://github.com/CrabMods/modporter/releases/tag/v0.6.0)", readme)
            self.assertIn("modporter-0.6.0-components.zip", readme)
            self.assertIn("modporter-0.6.0-components.zip", skill)
            self.assertIn("modporter-0.6.0-components.zip", workflow)

            # Older release tag never downgrades or rewrites.
            self.assertEqual(sync_repository_docs(root, "v0.5.5"), [])
            self.assertEqual(sync_main(["--root", str(root), "--check"]), 0)

            # Mutate JSONs (add a new SDK-locked route + new high-download mod + direct verifiedRun) and sync without tag.
            routes_file = root / "src/main/resources/routes/migrations.json"
            routes = json.loads(routes_file.read_text(encoding="utf-8"))
            routes = [row for row in routes if row["id"] != "forge-1.18.2-to-forge-1.19.2"]
            routes.append({
                "id": "forge-1.18.2-to-forge-1.19.2",
                "from": "forge@1.18.2",
                "to": "forge@1.19.2",
                "rulePacks": ["forge1182-forge1192"],
                "validationProfile": "forge-1.19.2-wip",
                "status": "EXPERIMENTAL",
            })
            routes_file.write_text(json.dumps(routes, indent=2) + "\n", encoding="utf-8")

            packs_file = root / "src/main/resources/rules/packs.json"
            packs = json.loads(packs_file.read_text(encoding="utf-8"))
            packs = [row for row in packs if row["id"] != "forge1182-forge1192"]
            packs.append({
                "id": "forge1182-forge1192",
                "revision": 1,
                "requiresSdkPair": True,
                "from": "forge@1.18.2",
                "to": "forge@1.19.2",
            })
            packs_file.write_text(json.dumps(packs, indent=2) + "\n", encoding="utf-8")

            profiles_file = root / "src/main/resources/platforms/profiles.json"
            profiles = json.loads(profiles_file.read_text(encoding="utf-8"))
            profiles.append({
                "platform": "forge@1.19.2",
                "javaRelease": 17,
                "mappingMode": "official",
                "loaderVersion": "43.4.0",
                "gradleVersion": "8.8",
                "buildPlugin": "net.minecraftforge.gradle",
                "buildPluginVersion": "6.0.+",
            })
            profiles_file.write_text(json.dumps(profiles, indent=2) + "\n", encoding="utf-8")

            catalog_file = root / "docs/tested-mods.json"
            catalog = json.loads(catalog_file.read_text(encoding="utf-8"))
            initial_count = len(catalog["mods"])
            catalog["pageSize"] = 5
            catalog["mods"].append({
                "slug": "megamod",
                "name": {"en": "MegaMod"},
                "firstParty": False,
                "downloads": 500_000_000,
                "downloadsUrl": "https://www.curseforge.com/minecraft/mc-mods/megamod",
                "upstreamUrl": "https://github.com/example/megamod",
                "routes": [],
                "verifiedRuns": [
                    {
                        "schema": "modporter.public-benchmark-acceptance.v1",
                        "modId": "megamod",
                        "status": "strict",
                        "from": "neoforge@1.21.1",
                        "to": "neoforge@26.1.2",
                        "input": {"kind": "upstream", "revision": "a" * 40, "inventorySha256": "b" * 64},
                        "producerVersion": "0.6.0",
                        "producerSha256": "c" * 64,
                        "candidateSha256": "d" * 64,
                        "acceptanceSha256": "e" * 64,
                        "lanes": ["client", "gametest", "server"],
                        "recordedAt": "2026-12-14T00:00:00+00:00",
                    }
                ],
                "codeLicense": "MIT",
                "publicRepo": {
                    "label": "megamod-modporter-port",
                    "href": "https://github.com/CrabMods/megamod-modporter-port",
                    "note": {"en": "26.1.2 default"},
                },
            })
            catalog_file.write_text(json.dumps(catalog, indent=2) + "\n", encoding="utf-8")

            with contextlib.redirect_stderr(io.StringIO()):
                self.assertEqual(sync_main(["--root", str(root), "--check"]), 1)
            self.assertEqual(sync_main(["--root", str(root)]), 0)
            self.assertEqual(sync_main(["--root", str(root), "--check"]), 0)

            exported = json.loads((root / "docs/migrations.json").read_bytes())
            self.assertCountEqual(["forge@1.18.2", "forge@1.20.1"],
                                  [r["from"] for r in exported if r["to"] == "forge@1.19.2"])
            self.assertEqual(json.loads((root / "docs/profiles.json").read_bytes()), profiles)
            self.assertEqual(json.loads((root / "docs/packs.json").read_bytes()), packs)
            synced_readme = (root / "README.md").read_text(encoding="utf-8")
            synced_arch = (root / "docs/ARCHITECTURE.md").read_text(encoding="utf-8")
            synced_bench = (root / "docs/BENCHMARKING.md").read_text(encoding="utf-8")
            synced_skill = (root / "skills/modporter/SKILL.md").read_text(encoding="utf-8")
            synced_workflow = (root / "examples/github-workflows/modporter-port.yml").read_text(encoding="utf-8")

            # Keeps published tag v0.6.0 untouched while refreshing JSON-driven content across all docs.
            expected_count = initial_count + 1
            self.assertIn("[Download v0.6.0]", synced_readme)
            self.assertIn(f"[Tested Mods ({expected_count})](docs/tested-mods.json)", synced_readme)
            self.assertIn("| **Forge `1.18.2` -> Forge `1.19.2`** | Experimental |", synced_readme)
            self.assertIn("--from forge@1.18.2 --to forge@1.19.2 --experimental", synced_readme)
            self.assertIn("1 upstream, 2 two-hop, 9 prepared", synced_readme)
            self.assertIn(f"View all {expected_count} projects in alphabetical order", synced_readme)
            listing = synced_readme.split("| Original project | Routes tested |", 1)[1].split("</details>", 1)[0]
            rows = [line for line in listing.splitlines() if line.startswith("| ") and "---" not in line]
            self.assertEqual(len(rows), expected_count)
            self.assertTrue(any("MegaMod" in row for row in rows))
            self.assertTrue(any("[Sakura Mod](https://github.com/0999312/" in row for row in rows))
            self.assertNotIn("modporter-port", listing)
            self.assertNotIn("upstream popularity", synced_readme)
            self.assertNotIn("Additional public port repositories", synced_readme)
            self.assertNotIn("| Downloads |", synced_readme)
            # ARCHITECTURE.md picks up new backend, profile, route, and SDK-lock requirement automatically.
            self.assertIn("forge-1.12.2-to-forge-1.16.5/", synced_arch)
            self.assertIn("| `forge@1.19.2` | Java `17` | `official` | `43.4.0` |", synced_arch)
            self.assertIn("| `forge@1.18.2` | `forge@1.19.2` | `EXPERIMENTAL` | `forge1182-forge1192` |", synced_arch)
            # BENCHMARKING.md reflects all targets from real-mods.tsv.
            self.assertIn("| StarMeowCraft | `git` |", synced_bench)
            self.assertIn("| Create | `snapshot` |", synced_bench)
            self.assertIn("| WorldEdit | `prepared-worldedit` |", synced_bench)
            # The exact source and target are selectable, including routes using the SDK helper.
            self.assertIn("`forge@1.18.2` | `forge@1.19.2`", synced_skill)
            self.assertIn("forge@1.18.2 -> forge@1.19.2", synced_workflow)
            self.assertIn("- 'forge@1.18.2 -> forge@1.19.2'", synced_workflow)
            self.assertNotIn("--sdk-lock", synced_workflow)

    def test_rendered_live_docs_cover_all_routes_and_respect_doc_wording_policy(self):
        ctx = load_context(REPO_ROOT, "v0.5.8")
        readme_text = (REPO_ROOT / "README.md").read_text(encoding="utf-8")
        arch_text = (REPO_ROOT / "docs/ARCHITECTURE.md").read_text(encoding="utf-8")
        bench_text = (REPO_ROOT / "docs/BENCHMARKING.md").read_text(encoding="utf-8")
        skill_text = (REPO_ROOT / "skills/modporter/SKILL.md").read_text(encoding="utf-8")
        rendered_readme = render_readme(readme_text, ctx)
        rendered_arch = render_architecture(arch_text, ctx)
        rendered_bench = render_benchmarking(bench_text, ctx)
        rendered_skill = render_skill(skill_text, ctx)
        rendered_workflow = render_example_workflow(ctx)

        rows = json.loads((REPO_ROOT / "docs/migrations.json").read_bytes())
        self.assertEqual({r["id"] for r in rows}, {r["id"] for r in ctx.routes})
        versions = [tuple(map(int, re.findall(r"\d+", r["from"]))) for r in rows]
        self.assertEqual(versions, sorted(versions))
        for section in ("routes", "quickstart"):
            block = rendered_readme.split(f"<!-- modporter:auto:{section}:start -->")[1].split("<!--")[0]
            starts = re.findall(r"(?:^\| \*\*|^# 3[a-z]\. )\w+ `?([0-9.]+)`? ->", block, re.M)
            self.assertEqual(starts, [r["from"].split("@")[1] for r in rows])
        self.assertIn("Forge `1.7.10` -> Forge `1.8.9`", rendered_readme)
        self.assertIn("Forge `1.8.9` -> Forge `1.12.2`", rendered_readme)
        self.assertIn("automatic SDK setup", rendered_readme)
        self.assertIn("Python 3.11+", rendered_readme)
        for page in (rendered_readme, rendered_skill, rendered_workflow):
            self.assertNotIn("--sdk-lock ./", page)
            self.assertNotIn("--experimental --offline", page)
        self.assertIn("MODPORTER_JAVA_25_HOME", rendered_readme)
        self.assertIn("docs/strict-0.5.5.json", rendered_readme)
        self.assertIn("docs/strict-0.5.8.json", rendered_readme)
        self.assertIn("docs/strict-0.5.8-forge1182.json", rendered_readme)
        self.assertIn("docs/forge1182-world-validation.md", rendered_readme)
        self.assertIn("World checks · 12 upstream + 1 prepared", rendered_readme)
        self.assertIn("World checks · 12 upstream + 1 prepared", rendered_arch)
        self.assertNotIn("Local benchmark only", rendered_readme)
        self.assertNotIn("| Downloads |", rendered_readme)
        self.assertNotIn("--add-tool-credit", rendered_readme)
        self.assertNotIn("--pipeline forge2neo", rendered_readme)
        self.assertIn("forge-1.7.10-to-forge-1.8.9/", rendered_arch)
        self.assertIn("forge-1.8.9-to-forge-1.12.2/", rendered_arch)
        self.assertIn("| `forge@1.8.9` | Java `8` | `mcp-srg` | `11.15.1.2318-1.8.9` |", rendered_arch)
        self.assertIn("| `forge@1.12.2` | Java `8` | `mcp-srg` | `14.23.5.2860` |", rendered_arch)
        self.assertIn("| `forge@1.7.10` | `forge@1.8.9` | `EXPERIMENTAL` | `forge1710-forge189` |", rendered_arch)
        self.assertIn("| `forge@1.8.9` | `forge@1.12.2` | `EXPERIMENTAL` | `forge189-forge1122` |", rendered_arch)
        self.assertIn("| WorldEdit | `prepared-worldedit` |", rendered_bench)
        self.assertIn("`forge@1.7.10` | `forge@1.8.9`", rendered_skill)
        self.assertIn("`forge@1.8.9` | `forge@1.12.2`", rendered_skill)
        self.assertIn("MODPORTER_JAVA_25_HOME", rendered_skill)
        self.assertIn("./mod-build.ps1 gradle :componentZip", rendered_skill)
        self.assertNotIn("./mod-build.ps1 shadowJar", rendered_skill)
        self.assertNotIn("--add-tool-credit", rendered_skill)
        self.assertNotIn("plan --src ./input-mod --from forge@1.7.10 --to forge@1.8.9 --sdk-lock", rendered_skill)
        self.assertIn("modporter-0.5.8-components.zip", rendered_workflow)
        for guide in (rendered_readme, rendered_skill, rendered_workflow):
            self.assertIn("components.zip.sha256", guide)
            self.assertIn("modporter-cli/modporter", guide)
            self.assertNotIn("java -jar", guide)
            self.assertNotIn("SHA256SUMS", guide)
        self.assertIn("MODPORTER_JAVA_25_HOME", rendered_workflow)
        self.assertIn('"$RUNNER_TEMP/ported-output"', rendered_workflow)
        self.assertNotIn("--add-tool-credit", rendered_workflow)

        for label, content in (
            ("README.md", rendered_readme),
            ("docs/ARCHITECTURE.md", rendered_arch),
            ("docs/BENCHMARKING.md", rendered_bench),
            ("skills/modporter/SKILL.md", rendered_skill),
            ("examples/github-workflows/modporter-port.yml", rendered_workflow),
        ):
            for pattern in FORBIDDEN_DOC_PATTERNS:
                self.assertIsNone(
                    pattern.search(content),
                    f"Forbidden wording matched {pattern.pattern!r} in {label}",
                )


if __name__ == "__main__":
    unittest.main()
