"""SDK preparation shipped with the component ZIP. No repository or prebuilt game SDK required."""
from __future__ import annotations

import argparse
import contextlib
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
BIN = "java.exe" if os.name == "nt" else "java"
CROSS_LOADER_FORGE_ROUTES = {"forge-1.18.2-to-fabric-1.18.2", "forge-1.19.2-to-fabric-1.19.2"}
CROSS_LOADER_FABRIC_ROUTES = {"fabric-1.18.2-to-forge-1.18.2", "fabric-1.19.2-to-forge-1.19.2"}
CROSS_LOADER = CROSS_LOADER_FORGE_ROUTES | CROSS_LOADER_FABRIC_ROUTES
JDKS = {
    "forge-1.7.10-to-forge-1.8.9": (8,),
    "forge-1.8.9-to-forge-1.12.2": (8,),
    "forge-1.12.2-to-forge-1.16.5": (8, 17),
    "forge-1.16.5-to-forge-1.18.2": (8, 17),
    "forge-1.18.2-to-forge-1.19.2": (17,),
    "forge-1.19.2-to-forge-1.20.1": (17,),
    "forge-1.20.1-to-forge-1.19.2": (17,),
    "fabric-1.18.2-to-fabric-1.19.2": (17,),
    "fabric-1.19.2-to-fabric-1.20.1": (17,),
    "fabric-1.20.1-to-fabric-1.21.1": (17, 25),
    "fabric-1.21.1-to-fabric-26.1.2": (25,),
    "fabric-1.21.1-to-neoforge-1.21.1": (21,),
    # Each feature branch ships independently. Only register installed components.
    **{route: versions for route, versions in {
        "forge-1.18.2-to-fabric-1.18.2": (17,),
        "fabric-1.18.2-to-forge-1.18.2": (17,),
        "forge-1.19.2-to-fabric-1.19.2": (17,),
        "fabric-1.19.2-to-forge-1.19.2": (17,),
    }.items() if (ROOT / "backends" / route / "component.json").is_file()},
}


def require(value, message):
    if not value:
        raise ValueError(message)


def digest(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def jdk(major):
    names = (f"MODPORTER_JAVA_{major}_HOME", f"JAVA_HOME_{major}_X64", f"JDK{major}", "JAVA_HOME")
    choices = [Path(os.environ[k]) for k in names if os.environ.get(k)]
    if java := shutil.which(BIN):
        choices.append(Path(java).resolve().parent.parent)
    for directory in choices:
        home = directory.expanduser().resolve()
        release = home / "release"
        if not (home / "bin" / BIN).is_file() or not release.is_file():
            continue
        if re.search(r'^JAVA_VERSION="(?:1\.)?' + str(major) + r'(?:\.|")', release.read_text(encoding="utf8"), re.M):
            return home
    raise ValueError(f"Install JDK {major} and set {names[0]} to its installation directory.")


def module(path):
    spec = importlib.util.spec_from_file_location("sdk_recipe", path)
    recipe = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(recipe)
    return recipe


def legacy_pair(route, work, java8):
    import legacy_forge_standalone as legacy
    import forge1122_standalone as next_forge
    if route == "forge-1.7.10-to-forge-1.8.9":
        return legacy.prepare_pair(work / "legacy", work / "inputs", java8, os.environ)
    export = work / "export"
    legacy.run_legacy(work / "legacy", work / "inputs", None, java8, None, os.environ,
                      export_189_sdk_dir=export, sdk_only=True)
    return next_forge.prepare_pair(work / "target", export, work / "inputs", java8, os.environ)


def prepare(route, work, mappings=None):
    homes = {major: jdk(major) for major in JDKS[route]}
    java = {v: home / "bin" / BIN for v, home in homes.items()}
    backend = ROOT / "backends" / route / "validation"
    gradle = work / "gradle-home"
    gradle.mkdir()
    # Only the bundled, pinned preparation projects run here, never the user's build scripts.
    (gradle / "gradle.properties").write_text(
        "org.gradle.java.installations.paths=" + ",".join(p.as_posix() for p in homes.values()) +
        "\norg.gradle.daemon=false\n", encoding="utf8")
    os.environ["GRADLE_USER_HOME"] = str(gradle)
    if route.startswith("fabric-") or route in CROSS_LOADER_FORGE_ROUTES:
        recipe = module(backend / "prepare_sdk.py")
        kwargs = {f"jdk{v}_home": p for v, p in homes.items()}
        if route in CROSS_LOADER:
            kwargs["mappings"] = mappings
        if 21 in homes:
            try:
                kwargs["jdk25_home"] = jdk(25)
            except ValueError:
                pass
        data = recipe.prepare_sdks(work / "sdk", ROOT, gradle_home=gradle, **kwargs)
        return Path(data["sdkLock"])
    if route in ("forge-1.7.10-to-forge-1.8.9", "forge-1.8.9-to-forge-1.12.2"):
        return legacy_pair(route, work, java[8])
    if route == "forge-1.12.2-to-forge-1.16.5":
        return module(backend / "smoke_runner.py").bootstrap(work, ROOT, java[8], java[17], dict(os.environ))
    if route == "forge-1.16.5-to-forge-1.18.2":
        return module(backend / "smoke_runner.py")._bootstrap_sdks(work, ROOT, java[17])
    if route == "forge-1.18.2-to-forge-1.19.2":
        from prepare_forge1192_sdk import bootstrap_sdks
        return bootstrap_sdks(work / "bootstrap", work / "sdk/sdk.json", ROOT, java[17], gradle)
    if route == "forge-1.19.2-to-forge-1.20.1":
        from prepare_forge1201_sdk import prepare_sdks
    elif route == "forge-1.20.1-to-forge-1.19.2":
        from prepare_forge1192_backport_sdk import prepare_sdks
    else:
        raise ValueError(f"Unsupported SDK route {route}")
    return Path(prepare_sdks(work, work / "dep-cache", homes[17])["sdkLock"])


# Mapping tables are not libraries. The SDK pair format only lists JARs,
# so retain each pinned non-JAR input alongside its source classpath.
def mapping_files(route):
    if route not in {"fabric-1.21.1-to-neoforge-1.21.1", "fabric-1.21.1-to-fabric-26.1.2"}:
        return {}
    recipe = module(ROOT / "backends" / route / "validation" / "prepare_sdk.py")
    return {Path("jars/mojang-client-mappings-1.21.1.txt"): recipe.MOJANG_MAPPINGS_1211_SHA256}


def validate(lock, route, mappings=None):
    require(lock.is_file() and not lock.is_symlink(), f"Missing or linked SDK metadata in {lock.parent}")
    data = json.loads(lock.read_bytes())
    require(data["schema"] == "modporter.sdk-pair.v1" and data["route"] == route,
            f"Cached SDK does not match {route}")
    require(data["source"]["sha256"] != data["target"]["sha256"], "Identical source and target SDKs")
    base = lock.parent.resolve(strict=True)
    files = {}
    for entry in [data["source"], data["target"], *data["sourceClasspath"], *data["targetClasspath"]]:
        path = Path(entry["path"])
        require(not path.is_absolute() and ".." not in path.parts and path.suffix == ".jar",
                f"Unsafe SDK path {path}")
        actual = (base / path).resolve(strict=True)
        require(actual.is_relative_to(base) and actual == base / path, f"SDK reference outside cache: {path}")
        if path not in files:
            require(actual.is_file() and zipfile.is_zipfile(actual), f"Invalid SDK JAR: {path}")
            files[path] = digest(actual)
        require(files[path] == entry["sha256"], f"SDK checksum mismatch: {path}")
    if route in CROSS_LOADER:
        from cross_loader_sdk import MARKERS, mapping_index, verify_classes
        allowed = mapping_index(base, route.split("-")[1], mappings, files)
        for key, endpoint in zip(("source", "target"), route.split("-to-")):
            namespace = mappings if endpoint.startswith("fabric-") else "official"
            require(namespace in MARKERS, "Explicit Fabric mappings required")
            primary = data[key]["path"]
            require(Path(primary).name == primary, "Cross-loader primaries must be beside sdk.json")
            for artifact in [data[key], *data[key + "Classpath"]]:
                with zipfile.ZipFile(base / artifact["path"]) as archive:
                    if endpoint.startswith("fabric-"):
                        verify_classes(archive, allowed, artifact is data[key])
                    actual = {n for n, marker in MARKERS.items() if marker in archive.namelist()}
                require(actual == ({namespace} if artifact is data[key] else set()), "Wrong SDK namespace")
    for path, expected in mapping_files(route).items():
        actual = base / path
        require(actual.is_file() and actual.resolve() == actual and digest(actual) == expected,
                f"Missing or damaged SDK mapping for {route}: {path}")
        files[path] = expected
    return files


def cold_options(route):
    if route in CROSS_LOADER_FABRIC_ROUTES:
        return (("--mappings", "official"), ("--mappings", "yarn"))
    return ((),)


def cache_root():
    default = Path(os.environ.get("LOCALAPPDATA" if os.name == "nt" else "XDG_CACHE_HOME", Path.home() / ".cache"))
    return Path(os.getenv("MODPORTER_SDK_CACHE", default / "modporter" / "sdk")).expanduser().resolve()


def cached_pair(route, offline, cache, key, mappings=None):
    if route in CROSS_LOADER_FORGE_ROUTES:
        require(mappings in (None, "yarn"), "Forge output uses Yarn")
        mappings = "yarn"
    if route in CROSS_LOADER:
        require(mappings in ("yarn", "official"), "Choose --mappings official or --mappings yarn")
        key += "-" + mappings
    require(route in JDKS, f"No public SDK recipe for {route}")
    target = cache / (route + "-" + key)
    lock = target / "sdk.json"
    if target.exists() or target.is_symlink():
        require(target.is_dir() and not target.is_symlink() and target.resolve() == target, "Unsafe SDK cache")
        validate(lock, route, mappings)
        return lock
    if offline:
        start, end = (x.replace("-", "@", 1) for x in route.split("-to-"))
        raise ValueError(f"No prepared SDK for {route}. Run modporter sdk --from {start} --to {end} online first.")
    cache.mkdir(mode=0o700, parents=True, exist_ok=True)
    print(f"Preparing {route} from public sources. The first run may take several minutes.", file=sys.stderr)
    previous = dict(os.environ)
    try:
        with tempfile.TemporaryDirectory(prefix="mp-", dir=cache) as temp:
            work = Path(temp)
            with contextlib.redirect_stdout(sys.stderr):
                source = (prepare(route, work, mappings) if mappings else prepare(route, work)).resolve(strict=True)
            require(source.is_relative_to(work), "Unexpected SDK output location")
            files = validate(source, route, mappings)
            # Keep only the verified SDK and classpaths. Publish a complete cache in one rename.
            stage = work / "ready"
            stage.mkdir()
            for rel in files:
                dst = stage / rel
                dst.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(source.parent / rel, dst)
            shutil.copyfile(source, stage / "sdk.json")
            validate(stage / "sdk.json", route, mappings)
            try:
                stage.rename(target)
            except OSError:
                if not target.is_dir() or target.is_symlink():
                    raise
                validate(lock, route, mappings)
    finally:
        os.environ.clear()
        os.environ.update(previous)
    return lock


def java_command(base):
    return ["java", "-cp", os.pathsep.join(str(base / d / "*") for d in ("core", "lib", "components")),
            "com.modporter.cli.MainKt"]


def requested(args, cmd):
    if not args or args[0] not in ("port", "analyze", "compose"):
        return []
    options = {x.partition("=")[0] for x in args[1:]}
    if options & {"-h", "--help", "--sdk-lock", "--sdk-lock-map", "--verify-receipt",
                  "--verify-bundle", "--verify-multihop-receipt", "--plan-json", "--explain-plan"}:
        return []
    parser = argparse.ArgumentParser(add_help=False, allow_abbrev=False)
    for name in ("from", "to", "src", "edges", "out"):
        parser.add_argument("--" + name, dest="src_version" if name == "from" else name)
    parser.add_argument("--pipeline", "-p")
    flags, _ = parser.parse_known_args(args[1:])
    if not flags.src or not Path(flags.src).is_dir() or "--experimental" not in options:
        return []
    if flags.pipeline:
        routes = [flags.pipeline] if flags.pipeline in JDKS else []
    elif args[0] != "compose" and flags.src_version not in (None, "auto") and flags.to:
        route = (flags.src_version + "-to-" + flags.to).replace("@", "-")
        routes = [route] if route in JDKS else []
    else:
        # Let the actual engine inspect the source and enforce version adjacency.
        plan = [*cmd, "compose", "--plan-json", "--experimental", "--src", flags.src]
        for option, item in (("--from", flags.src_version), ("--to", flags.to), ("--edges", flags.edges)):
            if item:
                plan.extend([option, item])
        result = subprocess.run(plan, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        try:
            data = json.loads(result.stdout)
        except (ValueError, UnicodeError):
            return []  # The real command reports its own invalid arguments below.
        if any(x["code"] != "MISSING_SDK_LOCK_MAP" for x in data["refusals"]):
            return []
        if args[0] != "compose" and len(data["hops"]) != 1:
            return []
        routes = data["requiredSdkLockKeys"]
    if routes:
        for folder in (flags.src, flags.out):
            if folder:
                require(not cache_root().is_relative_to(Path(folder).resolve()),
                        "Set MODPORTER_SDK_CACHE to a directory outside the source and output projects.")
    return routes


def source_mappings(route, args):
    if route not in CROSS_LOADER_FABRIC_ROUTES:
        return None
    parser = argparse.ArgumentParser(add_help=False, allow_abbrev=False)
    parser.add_argument("--src", required=True, type=Path)
    source = parser.parse_known_args(args[1:])[0].src
    props = source / "gradle.properties"
    require(props.resolve(strict=True) == source.resolve(strict=True) / props.name, "Linked Gradle properties")
    # The backend independently proves both the property and the parsed Loom DSL.
    from cross_loader_sdk import YARN
    version = route.split("-")[1]
    declarations = [line.strip() for line in props.read_text(encoding="utf8").splitlines()
                    if re.match(r"^\s*yarn_mappings\b", line)]
    build = source / "build.gradle"
    require(build.resolve(strict=True) == source.resolve(strict=True) / build.name, "Linked Loom build")
    script = build.read_text(encoding="utf8")
    official = "loom.officialMojangMappings()" in script
    yarn = "net.fabricmc:yarn:" in script
    require(official != yarn, "Missing or ambiguous Loom mappings")
    if official:
        require(not declarations, "Unexpected Yarn mapping pin")
        return "official"
    require(len(declarations) == 1 and re.fullmatch(r"yarn_mappings\s*=\s*" + re.escape(YARN[version]),
                                                    declarations[0]), "Unverified Yarn mapping pin")
    return "yarn"


def launch(args):
    base = ROOT.parent
    cmd = java_command(base)
    lock = json.loads((base / "components.lock.json").read_bytes())
    key = digest(base / "components.lock.json")[:16]
    if args[:1] == ["--version"]:
        print("ModPorter " + lock["version"])
        return 0
    if args[:1] == ["sdk"]:
        parser = argparse.ArgumentParser(prog="modporter sdk", description="Prepare an optional offline SDK cache.")
        parser.add_argument("--from", dest="start", required=True)
        parser.add_argument("--to", required=True)
        parser.add_argument("--mappings", choices=["official", "yarn"], help="Fabric mapping namespace")
        parser.add_argument("--offline", action="store_true", help="Check the cache without using the network")
        opt = parser.parse_args(args[1:])
        route = (opt.start + "-to-" + opt.to).replace("@", "-")
        known = {r for m in lock["components"].values() for r in m["routes"]}
        require(route in known, f"Unknown single step: {route}. Run modporter routes.")
        if route not in JDKS:
            print("This step does not need a separate SDK cache.")
            return 0
        require(opt.mappings is None or route in CROSS_LOADER, "Unexpected mapping option")
        routes = [route]
    else:
        routes = requested(args, cmd)
    if not routes:
        return subprocess.call([*cmd, *args])
    # Validate distribution files before invoking any executable SDK recipes.
    for filename, expected in lock["files"].items():
        if filename.startswith("sdk/"):
            require(digest(base / filename) == expected, f"Damaged SDK helper: {filename}. Extract a clean ZIP.")
    cache = cache_root()
    locks = {}
    for route in routes:
        mappings = opt.mappings if args[0] == "sdk" else source_mappings(route, args)
        locks[route] = str(cached_pair(route, "--offline" in args, cache, key, mappings))
    if args[0] == "sdk":
        print(locks[route])
        return 0
    if args[0] == "compose":
        with tempfile.TemporaryDirectory(dir=cache) as folder:
            sdk_map = Path(folder) / "map.json"
            sdk_map.write_text(json.dumps(locks), encoding="utf8")
            return subprocess.call([*cmd, *args, "--sdk-lock-map", str(sdk_map)])
    return subprocess.call([*cmd, *args, "--sdk-lock", locks[routes[0]]])


if __name__ == "__main__":
    sys.path.insert(0, str(ROOT / "scripts"))
    try:
        if sys.version_info < (3, 11):
            raise ValueError("Install Python 3.11 or newer for SDK preparation.")
        raise SystemExit(launch(sys.argv[1:]))
    except (OSError, ValueError, RuntimeError, KeyError, subprocess.SubprocessError, zipfile.BadZipFile) as error:
        print(f"ModPorter SDK preparation failed: {error}", file=sys.stderr)
        raise SystemExit(1)
