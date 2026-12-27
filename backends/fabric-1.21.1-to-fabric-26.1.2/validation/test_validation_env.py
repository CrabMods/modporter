"""Unit tests for cold-gate JAVA_TOOL_OPTIONS locale propagation in Fabric 26.1.2 validation scripts."""

from __future__ import annotations

import importlib.util
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest import mock
import zipfile

VALIDATION_DIR = Path(__file__).resolve().parent


def _load(name: str, filename: str):
    spec = importlib.util.spec_from_file_location(name, VALIDATION_DIR / filename)
    assert spec is not None and spec.loader is not None
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def _make_fake_jdk(root: Path) -> Path:
    exe = "java.exe" if os.name == "nt" else "java"
    (root / "bin").mkdir(parents=True, exist_ok=True)
    (root / "bin" / exe).write_text("fake", encoding="utf-8")
    return root


def _make_jar(path: Path, entries: dict[str, bytes]) -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(path, "w") as zf:
        for name, data in entries.items():
            zf.writestr(name, data)
    return path


class Fabric2612ValidationEnvTest(unittest.TestCase):
    def test_merge_java_tool_options_preserves_existing_and_is_idempotent(self) -> None:
        smoke = _load("fabric2612_smoke_runner", "smoke_runner.py")
        prep = _load("fabric2612_prepare_sdk", "prepare_sdk.py")
        for mod in (smoke, prep):
            self.assertEqual(mod.merge_java_tool_options(None), "-Duser.language=en -Duser.country=US")
            self.assertEqual(mod.merge_java_tool_options(""), "-Duser.language=en -Duser.country=US")
            merged = mod.merge_java_tool_options('"-Duser.home=/tmp/isolated home"')
            self.assertIn('"-Duser.home=/tmp/isolated home"', merged)
            self.assertIn("-Duser.language=en", merged)
            self.assertIn("-Duser.country=US", merged)
            self.assertEqual(mod.merge_java_tool_options(merged), merged)
            partial = mod.merge_java_tool_options("-Duser.language=en -Xmx1G")
            self.assertEqual(partial, "-Duser.language=en -Xmx1G -Duser.country=US")

    def test_prepare_sdk_export_propagates_locale_and_preserves_java_tool_options(self) -> None:
        prep = _load("fabric2612_prepare_sdk_exec", "prepare_sdk.py")
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            repo = root / "repo"
            (repo / "gradle" / "wrapper").mkdir(parents=True)
            (repo / "gradle" / "wrapper" / "gradle-wrapper.jar").write_bytes(b"wrap")
            (repo / "gradlew").write_text("#!/bin/sh\n", encoding="utf-8")
            jdk = _make_fake_jdk(root / "jdk25")
            gradle_home = root / "gradle-home"
            gradle_home.mkdir()
            ws_dir = root / "ws"
            out_jar = root / "out" / "mc.jar"
            fake_mc = _make_jar(root / "cache" / "minecraft-merged.jar", {"net/minecraft/world/level/Level.class": b"c"})
            recorded: dict[str, dict[str, str]] = {}

            def _fake_run(cmd, cwd=None, env=None, check=False):
                recorded["env"] = dict(env or {})
                (Path(cwd) / "classpath-spec.json").write_text(
                    json.dumps({"compileClasspath": [str(fake_mc)]}), encoding="utf-8"
                )
                return mock.Mock(returncode=0)

            with (
                mock.patch.dict(os.environ, {"JAVA_TOOL_OPTIONS": "-Duser.home=/isolated/home"}, clear=True),
                mock.patch.object(prep.subprocess, "run", side_effect=_fake_run),
            ):
                res = prep._export_loom_mc_jar(
                    ws_dir=ws_dir,
                    repo_root=repo,
                    jdk_home=jdk,
                    gradle_home=gradle_home,
                    dist_url=prep.GRADLE_950_URL,
                    dist_sha256=prep.GRADLE_950_SHA256,
                    plugin_id="net.fabricmc.fabric-loom",
                    plugin_version="1.17.21",
                    mc_version="26.1.2",
                    mappings_line="",
                    dep_config="implementation",
                    loader_version="0.19.5",
                    fabric_version="0.146.1+26.1.2",
                    java_release=25,
                    marker_entries=("net/minecraft/world/level/Level.class",),
                    out_jar=out_jar,
                )
            self.assertEqual(res, out_jar)
            self.assertTrue(out_jar.is_file())
            jto = recorded["env"]["JAVA_TOOL_OPTIONS"]
            self.assertIn("-Duser.home=/isolated/home", jto)
            self.assertIn("-Duser.language=en", jto)
            self.assertIn("-Duser.country=US", jto)

    def test_smoke_runner_port_and_gradle_propagate_locale_preserving_java_tool_options(self) -> None:
        smoke = _load("fabric2612_smoke_runner_exec", "smoke_runner.py")
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            jdk21 = _make_fake_jdk(root / "jdk21")
            jdk25 = _make_fake_jdk(root / "jdk25")
            gradle_home = root / "gradle-home"
            gradle_home.mkdir()
            jar_path = _make_jar(root / "modporter.jar", {"META-INF/MANIFEST.MF": b"Manifest-Version: 1.0\n"})
            src_sdk = _make_jar(root / "sdks" / "src.jar", {"a.class": b"1"})
            tgt_sdk = _make_jar(root / "sdks" / "tgt.jar", {"b.class": b"2"})
            lock_path = root / "sdk-lock.json"
            lock_path.write_text(
                json.dumps({
                    "route": smoke.ROUTE_ID,
                    "source": {"minecraft": str(src_sdk)},
                    "target": {"minecraft": str(tgt_sdk)},
                }),
                encoding="utf-8",
            )
            work = root / "work"
            result_path = work / "result.json"
            recorded: dict[str, dict[str, str]] = {}

            def _fake_run(cmd, cwd=None, env=None, check=False):
                cmd_list = [str(c) for c in cmd]
                if "port" in cmd_list:
                    recorded["port_env"] = dict(env or {})
                    out_dir = Path(cmd_list[cmd_list.index("--out") + 1])
                    report_path = Path(cmd_list[cmd_list.index("--report") + 1])
                    (out_dir / "gradle" / "wrapper").mkdir(parents=True, exist_ok=True)
                    (out_dir / "gradle" / "wrapper" / "gradle-wrapper.jar").write_bytes(b"wrap")
                    guard = out_dir / "src/main/java/com/example/smokefabric1211/UnrelatedSymbolsGuard.java"
                    guard.parent.mkdir(parents=True, exist_ok=True)
                    guard.write_text(
                        'import net.minecraft.resources.Identifier;\n'
                        'Identifier.fromNamespaceAndPath("smokefabric1211", "guard");\n'
                        '// getText()\n'
                        'public String getWorld() { return "getWorld("; }\n'
                        'labels.getOrDefault("key", "getText()");\n',
                        encoding="utf-8",
                    )
                    report_path.write_text("**Total errors**: 0\n**Total skipped**: 0\n", encoding="utf-8")
                    return mock.Mock(returncode=0)
                if "org.gradle.wrapper.GradleWrapperMain" in cmd_list:
                    if "compileJava" in cmd_list:
                        recorded["src_build_env"] = dict(env or {})
                    else:
                        recorded["tgt_build_env"] = dict(env or {})
                        libs = Path(cwd) / "build" / "libs"
                        _make_jar(
                            libs / "smokefabric1211-1.0.0.jar",
                            {
                                "fabric.mod.json": b'{"id":"smokefabric1211"}',
                                "com/example/smokefabric1211/SmokeFabric1211Mod.class": b"cls",
                                "com/example/smokefabric1211/UnrelatedSymbolsGuard.class": b"cls",
                                "controls/QualifiedYarnControl.class": b"cls",
                                "controls/ShadowedTextControl.class": b"cls",
                                "controls/ShadowedTextControl$Text.class": b"cls",
                            },
                        )
                    return mock.Mock(returncode=0)
                raise AssertionError(f"Unexpected command: {cmd_list}")

            with (
                mock.patch.dict(os.environ, {"JAVA_TOOL_OPTIONS": "-Duser.home=/cold/gate"}, clear=True),
                mock.patch.object(smoke, "_verify_controls_preserved", return_value=None),
                mock.patch.object(smoke.subprocess, "run", side_effect=_fake_run),
            ):
                rc = smoke.main([
                    "--jar", str(jar_path),
                    "--route", smoke.ROUTE_ID,
                    "--work", str(work),
                    "--result", str(result_path),
                    "--sdk-lock", str(lock_path),
                    "--gradle-home", str(gradle_home),
                    "--java-21", str(jdk21),
                    "--java-25", str(jdk25),
                ])
            self.assertEqual(rc, 0)
            for key in ("port_env", "src_build_env", "tgt_build_env"):
                jto = recorded[key]["JAVA_TOOL_OPTIONS"]
                self.assertIn("-Duser.home=/cold/gate", jto, key)
                self.assertIn("-Duser.language=en", jto, key)
                self.assertIn("-Duser.country=US", jto, key)


if __name__ == "__main__":
    unittest.main()
