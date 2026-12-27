"""Check one migrated HEAD injector against a Loom archive and a Mixin class export.

Use the generated build script, the exact jar loaded by the dedicated server,
and the target class exported by that same run with mixin.debug.export enabled.
The expected selector and mapping must come from independent SDK evidence.
"""
from __future__ import annotations

import json
import re
import subprocess
import zipfile
from pathlib import Path


def _one(values, label):
    items = list(values)
    if len(items) != 1:
        raise ValueError(f"Expected one {label}, got {len(items)}")
    return items[0]


def _require(condition, message):
    if not condition:
        raise ValueError(message)


def verify_injection(
    build: Path, jar: Path, exported: Path, javap: Path, *,
    mixin: str, selector: str, target: str, handler: str,
) -> dict:
    """Verify the narrow single-config, defaultRequire=1 integration fixture."""
    refmap = _one(re.findall(
        r"(?m)^\s*defaultRefmapName\.set\('([\w.-]+)'\)\s*$", build.read_text(encoding="utf-8")
    ), "generated refmap binding")
    signature = re.fullmatch(r"L([\w/$]+);(method_\d+)\(\)V", target)
    _require(signature is not None and selector.endswith("()V"), "Invalid SDK expectation")
    owner, method = signature.groups()
    with zipfile.ZipFile(jar) as archive:
        def read(name):
            entry = _one((i for i in archive.infolist() if i.filename == name), name)
            return json.loads(archive.read(entry))

        config_name = _one(read("fabric.mod.json")["mixins"], "main Mixin configuration")
        config = read(config_name)
        _require(config["refmap"] == refmap, "Config and Loom binding disagree")
        _require(config["required"] is True and config["injectors"]["defaultRequire"] == 1,
                 "Expected a required single injection")
        prefix = config["package"].replace(".", "/") + "/"
        _one((m for m in config["mixins"] if prefix + m.replace(".", "/") == mixin), "configured mixin")
        _one((n for n in archive.namelist() if n == mixin + ".class"), "packaged mixin")
        document = read(refmap)
        for mapping in (document["mappings"], document["data"]["named:intermediary"]):
            _require(mapping[mixin][selector] == target, "Wrong intermediary owner, name or descriptor")

    def inspect(*args):
        return subprocess.check_output([str(javap), *args], text=True)

    packaged = inspect("-v", "-p", "-classpath", str(jar), mixin.replace("/", "."))
    annotation = _one(re.findall(
        r"(?ms)^\s*org\.spongepowered\.asm\.mixin\.injection\.Inject\(\n(.*?)^\s*\)\s*$",
        packaged,
    ), "packaged @Inject")
    _require(f'method=["{selector}"]' in annotation and 'value="HEAD"' in annotation,
             "Unexpected packaged injection selector or point")
    _require("require=" not in annotation or re.search(r"(?m)^\s*require=1\s*$", annotation),
             "Handler overrides the required count")
    code = inspect("-p", "-s", "-c", str(exported))
    _require(re.search(r"\bclass " + re.escape(owner.replace("/", ".")) + r"\b", code),
             "Wrong transformed class")
    body = _one(re.findall(
        rf"(?ms)^  [^\n]*\b{re.escape(method)}\(\);\n    descriptor: \(\)V\n    Code:\n(.*?)(?=^  \S|^\}})",
        code,
    ), "transformed target method")
    calls = re.findall(
        r"(?m)^ +\d+: invoke\w+ .*// Method (handler\$[\w$]+\$" + re.escape(handler)
        + r"):\(Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;\)V\s*$", body,
    )
    _one(calls, "injected callback in the transformed method")
    return dict(refmap=refmap, occurrences=1, mixin=mixin, selector=selector, target=target,
                required=1, observed=len(calls), point="HEAD", handler=handler)
