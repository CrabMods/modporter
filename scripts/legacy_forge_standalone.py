"""Cold Forge-to-Forge verification from publisher archives, without installed SDKs."""
import argparse
import concurrent.futures
import functools
import http.server
import json
import os
from pathlib import Path, PurePosixPath
import shutil
import subprocess
import tempfile
import threading
import zipfile

from prepare_legacy_sdk import pin_sdk
from standalone_release_inputs import sha256

PIN_FILE = Path(__file__).with_name("legacy_forge_inputs.json")
ROUTE = ("forge@1.7.10", "forge@1.8.9")
SOURCE = "1.7.10"
TARGET = "1.8.9"


def check(value, message):
    if not value:
        raise ValueError(message)


def fetch(cache, *, sdk_only=False, include_fixture=True):
    """Cache raw public input bytes by digest. Keep all generated Forge state per run."""
    metadata = json.loads(PIN_FILE.read_bytes())
    check(metadata["schema"] == "modporter.legacy-inputs.v1", "Unknown input manifest")
    if not include_fixture:
        metadata["inputs"].pop("fixture.zip", None)
    if sdk_only:
        # The next route needs only the named 1.8.9 SDK. Skip the 1.7.10 game,
        # ForgeGradle 1.2, the old fixture and its Gradle distribution.
        metadata["inputs"] = {
            name: row for name, row in metadata["inputs"].items()
            if "1.7.10" not in name and "/ForgeGradle/1.2-" not in name
            and name not in {"gradle-2.14-bin.zip", "fixture.zip"}
        }
    cache.mkdir(parents=True, exist_ok=True)
    unique = {}
    for name, record in metadata["inputs"].items():
        check(not PurePosixPath(name).is_absolute() and ".." not in PurePosixPath(name).parts
              and "\\" not in name and ":" not in name, "Unsafe relative artifact")
        unique.setdefault(record["sha256"], record["url"])

    def materialize(pair):
        digest, url = pair
        check(len(digest) == 64 and all(c in "0123456789abcdef" for c in digest), "Bad input digest")
        check(url.startswith("https://"), "Expected an HTTPS archive")
        dest = cache / digest
        if dest.is_file():
            check(sha256(dest) == digest, "Damaged cached input " + url)
            return
        with tempfile.TemporaryDirectory(dir=cache) as tmp:
            part = Path(tmp) / "archive"
            command = ["curl.exe" if os.name == "nt" else "curl", "-fsSL", "--proto", "=https",
                       "--retry", "2", "--max-time", "180", "--output", part, url]
            subprocess.run(command, check=True, timeout=600)
            check(sha256(part) == digest, "Publisher checksum mismatch " + url)
            part.replace(dest)

    with concurrent.futures.ThreadPoolExecutor(max_workers=5) as pool:
        list(pool.map(materialize, unique.items()))
    print("Verified", len(unique), "distinct raw Forge inputs", flush=True)
    return metadata


def extract(source, output):
    with zipfile.ZipFile(source) as jar:
        for member in jar.infolist():
            check((output / member.filename).resolve().is_relative_to(output.resolve()), "Archive path escapes output")
        jar.extractall(output)


def invoke(command, cwd, env, output):
    with output.open("xb") as log:
        subprocess.run(command, cwd=cwd, env=env, check=True, stdout=log, stderr=subprocess.STDOUT, timeout=600)


def prepare(work, cache, *, sdk_only=False, include_fixture=True):
    metadata = fetch(cache, sdk_only=sdk_only, include_fixture=include_fixture)
    for name, record in metadata["inputs"].items():
        target = work / name
        target.parent.mkdir(parents=True, exist_ok=True)
        check(not target.exists(), "Refusing to replace a workspace input")
        shutil.copyfile(cache / record["sha256"], target)
        check(sha256(target) == record["sha256"], "Wrong staged dependency " + name)
    for version in (("2.7",) if sdk_only else ("2.7", "2.14")):
        extract(work / ("gradle-" + version + "-bin.zip"), work)
    return metadata


def gradle(base, version, host, home, project, env, log, *tasks):
    launch = base / ("gradle-" + version) / "lib" / "*"
    invoke([host, "-Duser.home=" + str(base), "-Duser.language=en", "-Djava.awt.headless=true",
            "-Dfile.encoding=UTF-8", "-XX:ActiveProcessorCount=3", "-Xmx1600m", "-cp", launch,
            "org.gradle.launcher.GradleMain", "--offline", "--no-daemon", "--stacktrace", *tasks],
           project, {**env, "JAVA_HOME": str(host.parent.parent), "GRADLE_USER_HOME": str(home)}, log)
    check("BUILD SUCCESSFUL" in log.read_text(encoding="utf8", errors="replace"), "Gradle did not finish")


def bootstrap(base, env, java8, game, port, metadata):
    old = game == SOURCE
    project = base / ("workspace-" + game)
    home = base / ("gradle-" + game)
    cache = home / "caches/minecraft"
    project.mkdir()
    cache.mkdir(parents=True)
    files = base / "downloads"
    shutil.copyfile(files / "McpMappings.json", cache / "McpMappings.json")
    source = cache / "net/minecraft/minecraft/1.7.10" if old else cache / "versionJsons"
    source.mkdir(parents=True)
    filename = game + ".json"
    shutil.copyfile(files / filename, source / filename)
    if old:
        forge, plugin, build, gradle_version = "10.13.4.1614", "forge", "1.2-20211118.175523-305", "2.14"
        setter = "new net.minecraftforge.gradle.delayed.DelayedString(project, uri)"
        mappings = ""
    else:
        forge, plugin, build, gradle_version = "11.15.1.2318", "net.minecraftforge.gradle.forge", "2.1-20211118.174922-42", "2.7"
        setter = "uri"
        mappings = "mappings = 'stable_22'"
        version = json.loads((files / filename).read_bytes())
        entry = {k: version[k] for k in ("id", "time", "releaseTime", "type")}
        entry["url"] = metadata["inputs"]["downloads/" + filename]["url"]
        (cache / "McManifest.json").write_text(json.dumps({"latest": {"release": game, "snapshot": game},
                                                          "versions": [entry]}), encoding="utf8")
    repository = (base / "maven").as_uri()
    # Old download tasks require HTTP even when the game publisher's former hosts
    # no longer serve that version. Serve only verified original inputs on loopback.
    script = f"""buildscript {{
    repositories {{ maven {{ url = '{repository}' }} }}
    dependencies {{ classpath 'net.minecraftforge.gradle:ForgeGradle:{build}' }}
}}
apply plugin: '{plugin}'
repositories {{ maven {{ url = '{repository}' }} }}
minecraft {{
    version = '{game}-{forge}-{game}'
    {mappings}
    runDir = 'run'
}}
afterEvaluate {{
    [downloadClient:'minecraft-{game}.jar',downloadServer:'minecraft_server-{game}.jar'].each {{ taskName, fileName ->
        def uri = 'http://127.0.0.1:{port}/' + fileName
        tasks.getByName(taskName).url = {setter}
    }}
}}
"""
    (project / "build.gradle").write_text(script, encoding="utf8")
    log = base / ("setup-" + game + ".log")
    gradle(base, gradle_version, java8, home, project, env, log, "setupCIWorkspace")
    for stem in ("minecraft", "minecraft_server"):
        name = stem + "-" + game + ".jar"
        check(sha256(cache / "net/minecraft" / stem / game / name) == sha256(files / name), "Game input changed")
    jars = list(cache.rglob("forgeBin-*.jar"))
    check(len(jars) == 1, "Expected exactly one freshly built development SDK")
    return jars[0], home


def _export_189_sdk(export_dir: Path, target_sdk: Path, source_classpath: list[Path]) -> None:
    src_dir = export_dir / "source"
    libs_dir = export_dir / "source-libs"
    src_dir.mkdir(parents=True, exist_ok=True)
    libs_dir.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(target_sdk, src_dir / target_sdk.name)
    for lib in source_classpath:
        shutil.copyfile(lib, libs_dir / lib.name)


def prepare_pair(work, cache, java8, env):
    return run_legacy(work, cache, None, java8, None, env, pair_only=True)


def run_legacy(work, cache, jar, java8, java17, env, export_189_sdk_dir=None, *, sdk_only=False, pair_only=False):
    work = work.resolve()
    check(not work.exists(), "A clean legacy workspace is required")
    work.mkdir(parents=True)
    metadata = prepare(work, cache.resolve(), sdk_only=sdk_only, include_fixture=not pair_only)
    env = {k: v for k, v in env.items() if k not in {"_JAVA_OPTIONS", "JAVA_TOOL_OPTIONS", "JAVA_OPTS", "GRADLE_OPTS",
                                                   "JDK_JAVA_OPTIONS", "CLASSPATH", "GRADLE_RO_DEP_CACHE"}
           and not k.startswith(("MODPORTER_", "SHOWCASE_"))}
    env.update(HOME=str(work), USERPROFILE=str(work), TEMP=str(work), TMP=str(work), TMPDIR=str(work))
    check('JAVA_VERSION="1.8.' in (java8.parent.parent / "release").read_text(), "Expected Java 8 for ForgeGradle")
    handler = functools.partial(http.server.SimpleHTTPRequestHandler, directory=work / "downloads")
    with http.server.ThreadingHTTPServer(("127.0.0.1", 0), handler) as local:
        thread = threading.Thread(target=local.serve_forever, daemon=True)
        thread.start()
        try:
            if not sdk_only:
                source, _ = bootstrap(work, env, java8, SOURCE, local.server_port, metadata)
            target, target_home = bootstrap(work, env, java8, TARGET, local.server_port, metadata)
            if export_189_sdk_dir is not None:
                _export_189_sdk(Path(export_189_sdk_dir), target, [work / p for p in metadata["sourceClasspath"]])
            if sdk_only:
                check(export_189_sdk_dir is not None, "SDK-only bootstrap needs an export destination")
                return None
            if pair_only:
                lock = work / "sdk.json"
                pin_sdk(lock, source, target, [work / p for p in metadata["sourceClasspath"]], [])
                return lock
            return build_fixture(work, jar, source, target, target_home, metadata, env, java8, java17, local.server_port)
        finally:
            local.shutdown()
            thread.join()


def build_fixture(work, jar, source, target, target_home, metadata, env, java8, java17, port):
    import zip_consumer
    sdk = zip_consumer.prepared_lock(jar, "forge-1.7.10-to-forge-1.8.9")
    extract(work / "fixture.zip", work / "upstream")
    original, = (work / "upstream").iterdir()
    check((original / "build.gradle").is_file(), "Empty source fixture")
    candidate = work / "converted"
    report = work / "rules.json"
    digest = sha256(jar)
    invoke([zip_consumer.launcher(jar.parent / "cli"), "port", "--experimental",
            "--from", ROUTE[0], "--to", ROUTE[1], "--src", original, "--out", candidate,
            "--rule-report", report], work, {**os.environ, **env,
            "MODPORTER_SDK_CACHE": os.environ["MODPORTER_SDK_CACHE"],
            "MODPORTER_JAVA_8_HOME": str(java8.parent.parent),
            "JAVA_HOME": str(java17.parent.parent)}, work / "port.log")
    prepared = json.loads(sdk.read_bytes())
    results = json.loads(report.read_bytes())
    check(results["route"] == "forge-1.7.10-to-forge-1.8.9" and not results["dryRun"] and results["passes"]
          and all(p["status"] == "ran" and not p["errors"] and not p["skipped"] and not p["refusals"]
                  for p in results["passes"]), "Incomplete legacy migration")
    init = work / "local.init.gradle"
    repository = (work / "maven").as_uri()
    init.write_text("gradle.beforeProject { p ->\n"
                    f" p.buildscript.repositories.maven {{ url p.uri('{repository}') }}\n"
                    f" p.repositories.maven {{ url p.uri('{repository}') }}\n"
                    " p.afterEvaluate {\n"
                    "   [downloadClient:'minecraft-1.8.9.jar', downloadServer:'minecraft_server-1.8.9.jar'].each { n, f ->\n"
                    f"     p.tasks.getByName(n).url = 'http://127.0.0.1:{port}/' + f\n"
                    "   }\n"
                    " }\n"
                    "}\n", encoding="utf8")
    gradle(work, "2.14", java8, target_home, candidate, env, work / "build.log", "--init-script", init, "build")
    products = [p for p in (candidate / "build/libs").glob("*.jar") if not p.name.endswith(
        ("-dev.jar", "-deobf.jar", "-sources.jar", "-api.jar"))]
    check(len(products) == 1 and sha256(jar) == digest, "Missing unique reobfuscated product or changed producer")
    with zipfile.ZipFile(products[0]) as product:
        check(product.testzip() is None and any(n.endswith(".class") for n in product.namelist()), "Empty product")
    return {"from": ROUTE[0], "to": ROUTE[1], "producer": digest, "inputs": sha256(PIN_FILE),
            "sdkLock": sha256(sdk), "sourceSDK": prepared["source"]["sha256"], "targetSDK": prepared["target"]["sha256"],
            "fixtureSha256": sha256(work / "fixture.zip"), "reportSha256": sha256(report),
            "built": [{"name": p.name, "sha256": sha256(p)} for p in products]}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("jar", "java8", "java17", "work", "cache", "receipt"):
        parser.add_argument("--" + key, type=Path, required=True)
    args = parser.parse_args()
    check(not args.receipt.exists(), "Existing receipt")
    result = run_legacy(args.work, args.cache, args.jar.resolve(strict=True), args.java8.resolve(strict=True),
                        args.java17.resolve(strict=True), os.environ)
    with args.receipt.open("x", encoding="utf8") as stream:
        json.dump(result, stream, indent=2)
