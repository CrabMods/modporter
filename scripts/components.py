"""Read component declarations without loading the backend implementation."""
import argparse
import json
from pathlib import Path, PurePosixPath
import re

ROUTES = "src/main/resources/routes/migrations.json"
PACKS = "src/main/resources/rules/packs.json"
PROFILES = "src/main/resources/platforms/profiles.json"
SERVICE = "META-INF/services/com.modporter.rules.RulePackProvider"


def require(value, message):
    if not value:
        raise ValueError(message)


def relative(name):
    path = PurePosixPath(name)
    require(name and not path.is_absolute() and ".." not in path.parts
            and "\\" not in name and ":" not in name and str(path) == name, f"Invalid path {name}")
    return name


class Catalog:
    def __init__(self, manifests):
        self.modules, self.owners, self.routes, self.packs = {}, {}, {}, {}
        self.libraries = {}
        self.profiles, self.smoke, self.providers, self.assets = {}, {}, {}, {}
        names, pairs = set(), set()
        for directory, component in sorted(manifests.items(), key=lambda item: (item[1].get("order", 100), item[0])):
            module = component["module"]
            require(re.fullmatch(r"backend-[a-z0-9-]+", module) and module not in self.modules
                    and component["api"] == 1 and re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", component["version"]),
                    f"Duplicate or invalid module, API or version: {module}")
            self.modules[module] = (directory, component)
            for library in component.get("shared", []):
                require(re.fullmatch(r"[a-z0-9-]+", library), "Invalid shared library")
                self.libraries.setdefault(library, set()).add(directory)
            for profile in component["profiles"]:
                key = profile["platform"]
                require(self.profiles.setdefault(key, profile) == profile, f"Conflicting platform {key}")
            local = set()
            for pack in component["packs"]:
                key = pack["id"]
                require(key not in self.packs, f"Duplicate pack {key}")
                self.packs[key] = pack
                local.add(key)
            require(local == set(component["providers"]), f"Missing or unused providers in {module}")
            for key, provider in component["providers"].items():
                require(re.fullmatch(r"(?:[\w$]+\.)+[\w$]+", provider) and provider not in self.providers.values(),
                        f"Invalid provider {provider}")
                self.providers[key] = provider
            require(component["routes"], f"No routes in {module}")
            for edge in component["routes"]:
                key = edge["id"]
                pair = (edge["from"], edge["to"])
                require(pair[0] != pair[1] and pair not in pairs, f"Duplicate endpoints {pair}")
                pairs.add(pair)
                for name in [key, *edge.get("aliases", [])]:
                    require(name not in names, f"Duplicate route or alias {name}")
                    names.add(name)
                require(edge["status"] in {"PLANNED", "EXPERIMENTAL", "AVAILABLE"}, "Unknown status")
                if edge["status"] != "PLANNED":
                    require(edge["rulePacks"] and edge["validationProfile"], f"No validation or rules for {key}")
                    spec = component.get("smoke", {}).get(key, {})
                    require(spec.get("adapter") in {"legacy", "forge1122", "modern", "component"},
                            f"No smoke adapter for {key}")
                    if spec["adapter"] == "component":
                        relative(spec["runner"])
                    self.smoke[key] = spec
                for pack in edge.get("rulePacks", []):
                    require(pack in local and (self.packs[pack]["from"], self.packs[pack]["to"]) == pair,
                            f"Wrong pack {pack} for {key}")
                self.routes[key] = edge
                self.owners[key] = directory
            for src, dest in component.get("resources", {}).items():
                require(relative(dest) not in self.assets, f"Duplicate resource {dest}")
                self.assets[dest] = directory + "/" + relative(src)
        for edge in self.routes.values():
            require({edge["from"], edge["to"]} <= self.profiles.keys(), f"Missing profile for {edge['id']}")
        self.closure(self.smoke)

    def closure(self, ids):
        done, active = [], set()

        def visit(key):
            require(key not in active and key in self.smoke, f"Missing or cyclic smoke prerequisite {key}")
            if key not in done:
                active.add(key)
                for prior in self.smoke[key].get("requires", []):
                    require(prior in self.routes and self.routes[prior]["to"] == self.routes[key]["from"],
                            f"Invalid intermediate {prior} -> {key}")
                    visit(prior)
                active.remove(key)
                done.append(key)
        for key in ids:
            visit(key)
        return done

    def routes_for(self, path):
        parts = path.split("/")
        libraries = self.libraries.get(parts[1], ()) if len(parts) >= 3 and parts[0] == "shared" else ()
        return {key for key, folder in self.owners.items() if path.startswith(folder + "/") or folder in libraries}

    def custom_runners(self, root):
        runners = {}
        for key in self.closure(self.smoke):
            spec = self.smoke[key]
            if spec["adapter"] != "component":
                continue
            edge = self.routes[key]
            directory = (root / self.owners[key]).resolve()
            runner = (directory / relative(spec["runner"])).resolve()
            require(runner.is_relative_to(directory) and runner.is_file() and runner.suffix == ".py",
                    f"Missing component smoke runner for {key}")
            runners[edge["from"], edge["to"]] = (key, runner)
        return runners

    def registry(self):
        return {ROUTES: list(self.routes.values()), PACKS: list(self.packs.values()), PROFILES: list(self.profiles.values())}


def load(root=Path(".")):
    manifests = {file.parent.relative_to(root).as_posix(): json.loads(file.read_bytes())
                 for file in root.glob("backends/*/component.json")}
    require(manifests, "No component declarations")
    return Catalog(manifests)


def at(git, commit):
    files = git("ls-tree", "-r", "--name-only", commit, "--", "backends").splitlines()
    manifests = {name.rsplit("/", 1)[0]: json.loads(git("show", f"{commit}:{name}"))
                 for name in files if re.fullmatch("backends/[^/]+/component[.]json", name)}
    return Catalog(manifests) if manifests else None


def generate(out, module=None):
    catalog = load()
    def write(name, text):
        path = out / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8", newline="\n")
    if module:
        directory, spec = catalog.modules[module]
        write(SERVICE, "".join(name + "\n" for name in spec["providers"].values()))
        for source, dest in spec.get("resources", {}).items():
            target = out / dest
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes((Path(directory) / source).read_bytes())
    else:
        for key, values in catalog.registry().items():
            write(key.removeprefix("src/main/resources/"), json.dumps(values, indent=2, ensure_ascii=False) + "\n")
        write("rules/providers.json", json.dumps(catalog.providers, indent=2) + "\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--module")
    args = parser.parse_args()
    generate(args.output, args.module)
