"""Managed offline stock Forge 43.5 acceptance. Not a general Gradle, client, or Strict cache."""
from __future__ import annotations

import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import signal
import stat
import subprocess
import sys

from managed_exact_native_evidence import (
    ManagedNativeEvidence, MeasuredRun, Outcome, OwnerAdmission,
    _digest_file, _owned_directory, _read_regular,
)

PROFILE_ENV = "MODPORTER_FORGE_TEST_PROFILE"
KIND = "forge1192-count-codec-v1"
ROUTE = "forge1192-stock-test"
LANE = "count-codec-preworld"
ARG = "libraries/net/minecraftforge/forge/1.19.2-43.5.0/unix_args.txt"
NATIVE = {
    ARG: "6eba42de11a8eb4050c8c2997f0f870d6a7491e7fd0b165f0ec5017902b49853",
    "libraries/net/minecraftforge/forge/1.19.2-43.5.0/forge-1.19.2-43.5.0-server.jar":
        "6b9bd8f6e6b7e5871d7e35d1d0516a15a76347c2399523826d63551a5d809db2",
    "libraries/net/minecraftforge/forge/1.19.2-43.5.0/forge-1.19.2-43.5.0-universal.jar":
        "a414bf748159d4793cfc7f4bc7f7f1458024f65ca84236dc9e7d43a289251f75",
    "libraries/net/minecraft/server/1.19.2-20220805.130853/server-1.19.2-20220805.130853-srg.jar":
        "18c6084b06a112d1480dfd6c37d5ed92c9f8feaba3d8159719e0197813fef97a",
}
SEED = {
    "eula.txt": b"eula=true\n",
    "server.properties": b"online-mode=true\nserver-ip=127.0.0.1\nserver-port=0\nenable-query=false\nenable-rcon=false\n",
    "config/fml.toml": b'versionCheck=false\nsplashscreen=true\ndefaultConfigPath="defaultconfigs"\ndisableOptimizedDFU=true\nmaxThreads=-1\n',
}
INPUT_KEYS = {"schema", "jdk", "stock", "fixture", "fixtureSha256", "store", "count", "acceptedEula"}
SHA = re.compile(r"[0-9a-f]{64}\Z")


class ForgeAcceptanceError(RuntimeError):
    pass


class ForgeNativeExit(ForgeAcceptanceError):
    def __init__(self, status):
        self.status = status if status > 0 else 128 - status
        super().__init__(f"Actual stock Forge test exited {status}; no result was cached")


class ForgeNativeInterrupted(ForgeAcceptanceError):
    def __init__(self, signum):
        self.status = 128 + signum
        super().__init__(f"Forge test interrupted by signal {signum}; no result was cached")


def interrupted(signum, _frame):
    raise ForgeNativeInterrupted(signum)


def need(condition, reason):
    if not condition:
        raise ForgeAcceptanceError(reason)


def hash_bytes(data):
    return hashlib.sha256(data).hexdigest()


def encoded(value):
    return json.dumps(value, ensure_ascii=True, sort_keys=True, separators=(",", ":")).encode("ascii")


def plain_path(value):
    need(isinstance(value, str), "Expected a physical native input path")
    p = Path(value)
    need(p.is_absolute() and p.resolve(strict=True) == p, "Native input must be physical and absolute")
    return p


def read_profile(project, environment):
    need(sys.platform == "linux", "The managed stock Forge lane is Linux-only")
    need(PROFILE_ENV in environment, "The Forge native acceptance profile must be supplied by its local owner")
    path = plain_path(environment[PROFILE_ENV])
    need(not path.is_relative_to(project), "Do not select acceptance policy from the build checkout")
    _owned_directory(path.parent)
    mode = path.lstat()
    need(stat.S_ISREG(mode.st_mode) and mode.st_uid == os.geteuid() and not (mode.st_mode & 0o077),
         "The Forge acceptance profile must be an owner-private regular file")
    data = json.loads(_read_regular(path, 8192))
    need(isinstance(data, dict) and set(data) == INPUT_KEYS and data["schema"] == KIND,
         "Unknown approved Forge acceptance profile")
    need(data["acceptedEula"] is True, "This stock Forge acceptance fixture requires an accepted Minecraft EULA")
    need(type(data["count"]) is int and 1 <= data["count"] <= 32, "Out-of-scope native CountPlacement input")
    need(isinstance(data["fixtureSha256"], str) and SHA.fullmatch(data["fixtureSha256"]), "Missing exact approved fixture bytes")
    jdk, stock, fixture, store = (plain_path(data[key]) for key in ("jdk", "stock", "fixture", "store"))
    _owned_directory(store)
    need(not store.is_relative_to(project) and not stock.is_relative_to(store) and not fixture.is_relative_to(store),
         "Managed observations and approved input roots must be separate")
    return path, data, jdk, stock, fixture, store


def digest_tree(root):
    """Bind path spelling, bytes, symlink destinations, and thus every module/legacy classpath member."""
    rows = []
    for p in sorted(root.rglob("*")):
        need(not p.is_symlink(), "Unexpected linked stock library member")
        if p.is_dir():
            continue
        need(p.is_file(), "Non-regular stock library member")
        rows.append((p.relative_to(root).as_posix(), _digest_file(p)))
    need(rows and len(rows) <= 4096, "Unreviewable official launcher libraries")
    return hash_bytes(encoded(rows))


def execute(project, environment):
    path, cfg, jdk, stock, fixture, store = read_profile(project, environment)
    java = jdk / "bin" / "java"
    libraries = stock / "libraries"
    count = cfg["count"]
    # No shell, project-provided argv, inherited Java injection, mutable user home, or credential-bearing env.
    env = {"LANG": "C.UTF-8", "LC_ALL": "C.UTF-8", "TZ": "UTC",
           "PATH": "/usr/bin:/bin", "HOME": ".", "JAVA_HOME": str(jdk)}
    cmd = [str(java), "-Xmx640m", "-XX:+UseSerialGC", "-XX:ActiveProcessorCount=2",
           "-Duser.home=.", f"-Dmodporter.native.count={count}", "@" + str(stock / ARG), "nogui"]
    approved_profile_sha = _digest_file(path)

    def measure():
        need(_digest_file(path) == approved_profile_sha, "Owner profile changed during acceptance")
        for file, expected in NATIVE.items():
            need(_digest_file(stock / file) == expected, "Incompatible official stock Forge acceptance role")
        fixture_sha = _digest_file(fixture)
        need(fixture_sha == cfg["fixtureSha256"], "Approved Forge fixture bytes changed")
        need(java.is_file() and os.access(java, os.X_OK), "The approved Java launcher is not executable")
        java_sha = hash_bytes(encoded([_digest_file(jdk / "release"), digest_tree(jdk / "bin"),
                                      digest_tree(jdk / "lib"), digest_tree(jdk / "conf")]))
        stock_sha = digest_tree(libraries)
        empty_home = "new-directory-relative-to-owned-observation"
        return MeasuredRun(ROUTE, LANE, fixture_sha, fixture_sha, stock_sha, java_sha,
                           (("fixture-jar", fixture_sha),),
                           (("runner", _digest_file(Path(__file__).resolve())),
                            ("evidence-engine", _digest_file(Path(sys.modules[ManagedNativeEvidence.__module__].__file__).resolve())),
                            ("profile", approved_profile_sha),
                            ("seed-files", hash_bytes(encoded([(k, hash_bytes(v)) for k, v in SEED.items()])))),
                           hash_bytes(encoded({"executableArguments": cmd, "effectiveEnvironment": env,
                                               "workingDirectory": empty_home, "testPredicate": KIND,
                                               "host": [os.uname().sysname, os.uname().release, os.uname().machine]})))

    def launch(observation, measured):
        work = observation / "work"
        work.mkdir(mode=0o700)
        (work / "libraries").symlink_to(libraries, target_is_directory=True)
        (work / "mods").mkdir(mode=0o700)
        installed = work / "mods" / "approved-native-probe.jar"
        shutil.copyfile(fixture, installed)
        need(_digest_file(installed) == cfg["fixtureSha256"], "Fixture changed during staging")
        for name, data in SEED.items():
            p = work / name
            p.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
            p.write_bytes(data)
        with (observation / "native.stdout").open("xb") as log:
            previous = signal.signal(signal.SIGTERM, interrupted)
            proc = None
            try:
                proc = subprocess.Popen(cmd, cwd=work, env=env, stdin=subprocess.DEVNULL,
                                        stdout=log, stderr=subprocess.STDOUT, start_new_session=True)
                status = proc.wait(timeout=150)
            except (ForgeNativeInterrupted, KeyboardInterrupt, subprocess.TimeoutExpired):
                if proc is not None:
                    try:
                        os.killpg(proc.pid, signal.SIGTERM)
                    except ProcessLookupError:
                        pass
                    try:
                        proc.wait(timeout=8)
                    except subprocess.TimeoutExpired:
                        try:
                            os.killpg(proc.pid, signal.SIGKILL)
                        except ProcessLookupError:
                            pass
                        proc.wait()
                raise
            finally:
                signal.signal(signal.SIGTERM, previous)
        (observation / "native.receipt.json").write_bytes(encoded({"schema": KIND, "exit": status}) + b"\n")
        if status != 0:
            raise ForgeNativeExit(status)

    def verify(observation, measured):
        try:
            log = _read_regular(observation / "native.stdout", 4 * 1024 * 1024)
            work = observation / "work"
            data = _read_regular(work / "native-count.json", 8192)
            native_receipt = observation / "native.receipt.json"
            receipt = json.loads(_read_regular(native_receipt, 8192))
            need(receipt == {"schema": KIND, "exit": 0}, "Forge exited unsuccessfully or receipt was altered")
            need(log.count(b"MinecraftForge v43.5.0 Initialized") == 1,
                 "Missing real stock Forge loader evidence")
            need(b"Global Forge version check system disabled" in log,
                 "The explicit offline startup configuration was not honored")
            token = f"ACTUAL_FORGE_STOCK_COUNT_CODEC {count}".encode("ascii")
            need(sum(line == token for line in log.splitlines()) == 1, "Missing exact native CountPlacement encode/decode proof")
            need(not re.search(br"/(?:ERROR|FATAL)\]|Preparing level|Done \([0-9.]+s\)!", log),
                 "The stock pre-world verifier observed a game error or a different stage")
            need(not list(work.glob("*/region/*.mca")), "Unexpected saved world in the managed scope")
            need(json.loads(data) == {"type": "minecraft:count", "count": count}, "Actual native encoded CountPlacement differs")
            need(_digest_file(work / "mods/approved-native-probe.jar") == cfg["fixtureSha256"], "Staged fixture identity changed")
            return Outcome(native_receipt, hash_bytes(log), hash_bytes(data))
        except ForgeAcceptanceError as error:
            # The generic cache treats invalid historical evidence as a miss, never as a pass.
            raise ValueError(str(error)) from error

    handle = os.open(store / ".forge-acceptance.lock", os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW, 0o600)
    try:
        st = os.fstat(handle)
        need(stat.S_ISREG(st.st_mode) and st.st_uid == os.geteuid() and not (st.st_mode & 0o077),
             "Invalid managed Forge lease")
        fcntl.flock(handle, fcntl.LOCK_EX)
        admission = OwnerAdmission(store, ROUTE, LANE, measure, verify, launch)
        lease = ManagedNativeEvidence(admission)
        hit = lease.find()
        result = hit or lease.run_and_remember()
        print(f"modporter_forge_test={'reused' if hit else 'executed'} "
              f"fingerprint={result.fingerprint} rawSha256={result.raw_stdout_sha} "
              f"outputsSha256={result.output_manifest_sha}")
        return 0
    finally:
        os.close(handle)
