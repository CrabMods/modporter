"""Unit tests for Forge 1.16.5 silent desktop isolation agent and paired world verifier."""
from __future__ import annotations

import json
from pathlib import Path
import struct
import sys
import tempfile
import unittest
import zlib

SCRIPTS = Path(__file__).resolve().parents[1]
if str(SCRIPTS) not in sys.path:
    sys.path.insert(0, str(SCRIPTS))

from verify_forge1165_world import verify_non_uniform_png, verify_paired_run


def write_png(path: Path, width: int, height: int, uniform: bool) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    rows = bytearray()
    for y in range(height):
        rows.append(0)
        for x in range(width):
            r = 12 if uniform else (x * 3 + y * 5) % 255
            g = 34 if uniform else (x * 7 + y) % 255
            b = 56 if uniform else (x + y * 9) % 255
            rows.extend((r, g, b, 255))

    def chunk(tag: bytes, data: bytes) -> bytes:
        crc = zlib.crc32(tag + data) & 0xFFFFFFFF
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", crc)

    ihdr = struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0)
    idat = zlib.compress(bytes(rows))
    blob = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", idat) + chunk(b"IEND", b"")
    path.write_bytes(blob)


class Forge1165WorldHarnessTest(unittest.TestCase):
    def test_mapped_coordinates_separate_roles_and_content_across_runs(self) -> None:
        from run_forge1165_world import mapped_coordinate
        with tempfile.TemporaryDirectory() as tmp:
            jar = Path(tmp) / "mod.jar"
            jar.write_bytes(b"first mod")
            first = mapped_coordinate("candidate", jar)
            same = Path(tmp) / "renamed.jar"
            same.write_bytes(jar.read_bytes())
            self.assertEqual(first, mapped_coordinate("candidate", same))
            self.assertNotEqual(first, mapped_coordinate("dep0", same))
            jar.write_bytes(b"other mod")
            self.assertNotEqual(first, mapped_coordinate("candidate", jar))
            self.assertNotEqual(first.split(":")[1], mapped_coordinate("candidate", jar).split(":")[1])

    def setUp(self) -> None:
        self.tmp = tempfile.TemporaryDirectory(prefix="forge1165-world-test-")
        self.root = Path(self.tmp.name)
        self.addCleanup(self.tmp.cleanup)

    def _populate_valid_run(self, run_dir: Path, jar_path: Path) -> None:
        import zipfile
        with zipfile.ZipFile(jar_path, "w") as zf:
            zf.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n")
            zf.writestr("com/example/DemoMod.class", b"\xca\xfe\xba\xbe")
        import hashlib
        sha = hashlib.sha256(jar_path.read_bytes()).hexdigest()

        for sub, extra in (
            ("server-initial", {"role": "server", "phase": "initial", "placedBlocks": [{"id": "demo:b"}], "aliveEntitiesCount": 1}),
            ("server-reopen", {"role": "server", "phase": "reopen", "placedBlocks": [{"id": "demo:b"}], "aliveEntitiesCount": 0}),
        ):
            d = run_dir / sub
            (d / "world").mkdir(parents=True, exist_ok=True)
            (d / "world/level.dat").write_bytes(b"level")
            (d / "logs").mkdir(parents=True, exist_ok=True)
            (d / "logs/latest.log").write_text("[INFO] Server started cleanly\n", encoding="utf-8")
            (d / "session.json").write_text(json.dumps({"passed": True}), encoding="utf-8")
            (d / "server-probe.json").write_text(json.dumps({**extra, "loaded": True, "worldLoaded": True, "passed": True, "failures": []}), encoding="utf-8")

        cli = run_dir / "client"
        (cli / "logs").mkdir(parents=True, exist_ok=True)
        (cli / "logs/latest.log").write_text("[INFO] Client rendered cleanly\n", encoding="utf-8")
        (cli / "session.json").write_text(json.dumps({"passed": True}), encoding="utf-8")
        png = cli / "screenshots/probe-client.png"
        write_png(png, 128, 128, uniform=False)
        (cli / "desktop-isolation.json").write_text(
            json.dumps(
                {
                    "visibleForcedFalse": True,
                    "fullscreenBlocked": True,
                    "cursorCaptureBlocked": True,
                    "clipboardIsolated": True,
                    "audioMuted": True,
                    "createdWindows": 1,
                    "violationCount": 0,
                }
            ),
            encoding="utf-8",
        )
        (cli / "client-probe.json").write_text(
            json.dumps(
                {
                    "loaded": True,
                    "missingBlockModels": [],
                    "missingItemModels": [],
                    "inputsDispatched": ["forward", "jump", "sneak", "inventory", "attack", "use"],
                    "screenshotPath": str(png),
                    "passed": True,
                    "failures": [],
                }
            ),
            encoding="utf-8",
        )
        (run_dir / "paired-summary.json").write_text(
            json.dumps({"targetModId": "demo", "candidateSha256": sha}),
            encoding="utf-8",
        )

    def test_paired_verification_passes_on_complete_valid_run(self) -> None:
        run_dir = self.root / "valid-run"
        jar_path = self.root / "demo.jar"
        self._populate_valid_run(run_dir, jar_path)
        res = verify_paired_run(run_dir, jar_path)
        self.assertTrue(res["verified"])
        self.assertEqual("demo", res["targetModId"])
        self.assertRegex(res["candidatePayloadSha256"], r"^[0-9a-f]{64}$")

    def test_rejects_uniform_screenshot_missing_model_or_desktop_violation(self) -> None:
        blank = self.root / "blank.png"
        write_png(blank, 128, 128, uniform=True)
        with self.assertRaises(ValueError):
            verify_non_uniform_png(blank)

        run_dir = self.root / "bad-iso"
        jar_path = self.root / "demo2.jar"
        self._populate_valid_run(run_dir, jar_path)
        iso_file = run_dir / "client/desktop-isolation.json"
        iso = json.loads(iso_file.read_text(encoding="utf-8"))
        iso["violationCount"] = 1
        iso_file.write_text(json.dumps(iso), encoding="utf-8")
        with self.assertRaises(ValueError):
            verify_paired_run(run_dir, jar_path)

    def test_javaagent_transforms_synthetic_glfw_and_openal(self) -> None:
        import os
        import subprocess
        from build_forge1165_world_probe import build_agent, load_sdk_classpath

        sdk_json = Path(os.getenv("MODPORTER_FORGE1165_SMOKE_SDK", ""))
        if not sdk_json.is_file():
            self.skipTest("SDK bundle not prepared")
        _, target_libs = load_sdk_classpath(sdk_json)
        asm_jar = next(
            (p for p in target_libs if p.name.startswith("asm-") and p.name.endswith(".jar")
             and not any(k in p.name for k in ("tree", "commons", "util", "analysis"))),
            None,
        )
        if asm_jar is None:
            self.skipTest("ASM jar missing")
        java_home = Path(os.environ.get("MODPORTER_JAVA_21_HOME") or os.environ["JAVA_HOME"])
        agent_jar = build_agent(java_home, asm_jar, self.root / "agent.jar")

        src_dir = self.root / "src"
        (src_dir / "org/lwjgl/glfw").mkdir(parents=True)
        (src_dir / "org/lwjgl/openal").mkdir(parents=True)
        (src_dir / "org/lwjgl/glfw/GLFW.java").write_text(
            """package org.lwjgl.glfw;
import java.util.*;
public class GLFW {
    public static final Map<Integer, Integer> HINTS = new HashMap<>();
    public static long lastMonitor = -1;
    public static boolean showed = false;
    public static boolean focused = false;
    public static int lastCursorMode = -1;
    public static String osClip = "ORIGINAL";
    public static void glfwWindowHint(int k, int v) { HINTS.put(k, v); }
    public static long glfwCreateWindow(int w, int h, CharSequence t, long m, long s) { lastMonitor = m; return 1L; }
    public static void glfwShowWindow(long w) { showed = true; }
    public static void glfwFocusWindow(long w) { focused = true; }
    public static void glfwSetWindowMonitor(long w, long m, int x, int y, int wi, int he, int r) { lastMonitor = m; }
    public static void glfwSetInputMode(long w, int mode, int val) { lastCursorMode = val; }
    public static void glfwSetClipboardString(long w, CharSequence s) { osClip = String.valueOf(s); }
    public static String glfwGetClipboardString(long w) { return osClip; }
}
""",
            encoding="utf-8",
        )
        (src_dir / "org/lwjgl/openal/AL10.java").write_text(
            """package org.lwjgl.openal;
public class AL10 {
    public static float lastGain = -1.0f;
    public static void alListenerf(int param, float val) { lastGain = val; }
}
""",
            encoding="utf-8",
        )
        (src_dir / "Driver.java").write_text(
            """import org.lwjgl.glfw.GLFW;
import org.lwjgl.openal.AL10;
public class Driver {
    public static void main(String[] args) {
        GLFW.glfwCreateWindow(800, 600, "Test", 999L, 0L);
        GLFW.glfwShowWindow(1L);
        GLFW.glfwFocusWindow(1L);
        GLFW.glfwSetInputMode(1L, 0x00033001, 0x00034003);
        GLFW.glfwSetClipboardString(1L, "secret");
        String got = GLFW.glfwGetClipboardString(1L);
        AL10.alListenerf(0x100A, 1.0f);
        if (!Integer.valueOf(0).equals(GLFW.HINTS.get(0x00020004))) throw new AssertionError("GLFW_VISIBLE not 0");
        if (!Integer.valueOf(0).equals(GLFW.HINTS.get(0x00020001))) throw new AssertionError("GLFW_FOCUSED not 0");
        if (GLFW.lastMonitor != 0L) throw new AssertionError("monitor not forced 0");
        if (GLFW.showed || GLFW.focused) throw new AssertionError("show/focus not suppressed");
        if (GLFW.lastCursorMode != 0x00034001) throw new AssertionError("cursor not NORMAL");
        if (!"secret".equals(got) || !"ORIGINAL".equals(GLFW.osClip)) throw new AssertionError("clipboard leaked");
        if (AL10.lastGain != 0.0f) throw new AssertionError("AL gain not muted");
    }
}
""",
            encoding="utf-8",
        )
        classes = self.root / "classes"
        classes.mkdir()
        subprocess.run(
            [str(java_home / "bin" / ("javac.exe" if os.name == "nt" else "javac")), "--release", "8", "-d", str(classes),
             str(src_dir / "org/lwjgl/glfw/GLFW.java"),
             str(src_dir / "org/lwjgl/openal/AL10.java"),
             str(src_dir / "Driver.java")],
            check=True, text=True, encoding="utf-8", errors="replace",
        )
        iso_json = self.root / "desktop-isolation.json"
        cp = os.pathsep.join([str(classes), str(asm_jar)])
        subprocess.run(
            [str(java_home / "bin" / ("java.exe" if os.name == "nt" else "java")), f"-javaagent:{agent_jar}={iso_json}", "-cp", cp, "Driver"],
            check=True, text=True, encoding="utf-8", errors="replace",
        )
        data = json.loads(iso_json.read_text(encoding="utf-8"))
        self.assertEqual(0, data["violationCount"])
        self.assertTrue(data["visibleForcedFalse"])
        self.assertEqual(1, data["createdWindows"])


if __name__ == "__main__":
    unittest.main()
