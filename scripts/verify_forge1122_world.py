"""Read native 1.12.2 placement evidence without turning a server-only control into client acceptance."""
import base64
import hashlib
import json
from pathlib import Path
import re
import uuid
import zipfile
from strict_runtime_diagnostics import forge_findings

ACTION = "[ModPorterServerPlacement] "
ID = re.compile(r"[a-z0-9_.-]+:[a-z0-9_./-]+")
ALARM = re.compile(
    r"(?:/(?:ERROR|FATAL|SEVERE)\]|Exception in thread|Caused by:|Ticking entity|Encountered an unexpected exception"
    r"|/WARN\][^\n]*(?:Patching Class [\w.$/]+ FAILED\b|java\.lang\.NoSuchMethodException: "
    r"net\.minecraftforge\.client\.model\.ModelLoader\$VanillaModelWrapper\b|Encountered issue while trying (?:model loading fallback|to load model)))"
)
TEXTURE_REL_RE = re.compile(r"textures/[a-z0-9_./-]+\.png")
LOG_TIMESTAMP_RE = re.compile(r"^\[\d{2}:\d{2}:\d{2}\]\s+")
def require(yes, why):
    if not yes:
        raise ValueError(why)

def sha(path):
    with Path(path).open("rb") as stream:
        return hashlib.file_digest(stream,"sha256").hexdigest()

def encode_block_item_nbt(mapping):
    return ",".join(
        f"{k}={base64.b64encode(v.encode('utf-8')).decode('ascii')}"
        for k, v in sorted((mapping or {}).items())
    )

def validate_support_blocks(raw, namespace, expected_items=None):
    require(isinstance(raw, dict), "Bad expectedSupportBlocks mapping")
    cleaned = {}
    for key, value in sorted(raw.items()):
        require(isinstance(key, str) and ID.fullmatch(key) and key.partition(":")[0] == namespace,
                "Bad expectedSupportBlocks key: " + str(key))
        if expected_items is not None:
            require(key in expected_items, "expectedSupportBlocks key not in inventory: " + key)
        require(isinstance(value, str) and ID.fullmatch(value) and value.partition(":")[0] == "minecraft"
                and value not in ("minecraft:air", "minecraft:stone"),
                "Bad expectedSupportBlocks support id: " + str(value))
        cleaned[key] = value
    return cleaned

def validate_block_item_nbt(raw, namespace, expected_items=None):
    return _validate_nbt_map(raw, namespace, "expectedBlockItemNbt", expected_items=expected_items)


def validate_mob_nbt(raw, namespace):
    return _validate_nbt_map(raw, namespace, "expectedMobNbt")


def _validate_nbt_map(raw, namespace, label, expected_items=None):
    require(isinstance(raw, dict), f"Bad {label} mapping")
    cleaned = {}
    for key, value in sorted(raw.items()):
        require(isinstance(key, str) and ID.fullmatch(key) and key.partition(":")[0] == namespace,
                f"Bad {label} key: " + str(key))
        if expected_items is not None:
            require(key in expected_items, f"{label} key not in inventory: " + key)
        require(isinstance(value, str) and value == value.strip() and value.startswith("{")
                and value.endswith("}") and value != "{}",
                f"Bad {label} SNBT for " + key)
        cleaned[key] = value
    return cleaned


def _load_lenient_json(text):
    """Parse Forge 1.8.9/1.12.2 lenient JSON (comments, trailing commas, unquoted integer/id keys)."""
    out = []
    i = 0
    n = len(text)
    while i < n:
        ch = text[i]
        if ch == '"':
            start = i
            i += 1
            while i < n:
                if text[i] == "\\" and i + 1 < n:
                    i += 2
                elif text[i] == '"':
                    i += 1
                    break
                else:
                    i += 1
            out.append(text[start:i])
        elif ch == "/" and i + 1 < n and text[i + 1] == "/":
            i += 2
            while i < n and text[i] not in ("\r", "\n"):
                i += 1
        elif ch == "/" and i + 1 < n and text[i + 1] == "*":
            i += 2
            while i + 1 < n and not (text[i] == "*" and text[i + 1] == "/"):
                i += 1
            i += 2
        else:
            out.append(ch)
            i += 1
    cleaned = "".join(out)
    # Quote bare alphanumeric/identifier object keys outside strings and strip trailing commas.
    tokens = []
    i = 0
    n = len(cleaned)
    bare_key = re.compile(r"([A-Za-z0-9_.-]+)(\s*:)")
    while i < n:
        ch = cleaned[i]
        if ch == '"':
            start = i
            i += 1
            while i < n:
                if cleaned[i] == "\\" and i + 1 < n:
                    i += 2
                elif cleaned[i] == '"':
                    i += 1
                    break
                else:
                    i += 1
            tokens.append(cleaned[start:i])
        else:
            start = i
            while i < n and cleaned[i] != '"':
                i += 1
            seg = cleaned[start:i]
            seg = re.sub(r"(?<=[{,])(\s*)" + bare_key.pattern, lambda m: f'{m.group(1)}"{m.group(2)}"{m.group(3)}', seg)
            seg = re.sub(
                r"(?<=:)(\s*)([A-Za-z_][A-Za-z0-9_.:/-]*)(\s*(?=[,}\]]))",
                lambda m: m.group(0) if m.group(2) in ("true", "false", "null") else f'{m.group(1)}"{m.group(2)}"{m.group(3)}',
                seg,
            )
            seg = re.sub(r",(\s*[}\]])", r"\1", seg)
            tokens.append(seg)
    return json.loads("".join(tokens))


def source_assets_digest(source_resources_dir, namespace):
    """Hash all source assets under `<source_resources_dir>/assets/<namespace>` (case-insensitive on disk)."""
    root = Path(source_resources_dir).resolve(strict=True)
    require(root.is_dir(), "Missing sourceResourcesDir: " + str(root))
    assets_candidates = [p for p in root.iterdir() if p.is_dir() and p.name.lower() == "assets"]
    require(len(assets_candidates) == 1, f"Missing or ambiguous assets/ dir in {root}")
    ns_candidates = [p for p in assets_candidates[0].iterdir() if p.is_dir() and p.name.lower() == namespace]
    require(len(ns_candidates) == 1, f"Missing or ambiguous assets/{namespace} dir in {root}")
    src_ns_dir = ns_candidates[0]
    src_files_lower = {}
    for path in sorted(src_ns_dir.rglob("*")):
        if not path.is_file():
            continue
        rel = path.relative_to(src_ns_dir).as_posix().lower()
        require(rel not in src_files_lower, f"Case collision in source assets/{namespace}: {rel}")
        src_files_lower[rel] = path
    manifest_lines = [f"{rel} {sha(path)}" for rel, path in sorted(src_files_lower.items())]
    digest = hashlib.sha256("\n".join(manifest_lines).encode("utf-8")).hexdigest()
    return digest, src_ns_dir, src_files_lower


def _collect_texture_refs(doc, refs):
    if isinstance(doc, dict):
        tex = doc.get("textures")
        if isinstance(tex, dict):
            for val in tex.values():
                if isinstance(val, str) and not val.startswith("#"):
                    low = val.strip().lower()
                    if low:
                        refs.add(low if ":" in low else "minecraft:" + low)
        for v in doc.values():
            _collect_texture_refs(v, refs)
    elif isinstance(doc, list):
        for item in doc:
            _collect_texture_refs(item, refs)


def _sanitize_state_token(raw):
    return re.sub(r"[^a-z0-9_]", "_", str(raw).strip().lower())


def _canonical_variant_key(raw):
    text = str(raw).strip().lower()
    if text in ("", "normal"):
        return text
    parts = []
    for part in text.split(","):
        if "=" in part:
            k, v = part.split("=", 1)
            parts.append(f"{_sanitize_state_token(k)}={_sanitize_state_token(v)}")
        else:
            parts.append(_sanitize_state_token(part))
    return ",".join(sorted(parts))


def _variant_missing_in_doc(doc, variant):
    variants = doc.get("variants")
    if not isinstance(variants, dict):
        return True
    canon_target = _canonical_variant_key(variant)
    canon_keys = {_canonical_variant_key(k) for k in variants}
    if canon_target in canon_keys:
        return False
    if doc.get("forge_marker") == 1 and "=" in variant:
        pairs = [part.split("=", 1) for part in variant.split(",") if "=" in part]
        variants_lower = {_sanitize_state_token(k): v for k, v in variants.items()}
        for prop, val in pairs:
            prop_key = _sanitize_state_token(prop)
            if prop_key not in variants_lower:
                return True
            sub = variants_lower[prop_key]
            if isinstance(sub, dict):
                sub_keys = {_sanitize_state_token(sk) for sk in sub}
                if _sanitize_state_token(val) not in sub_keys:
                    return True
            else:
                return True
        return False
    return True


def validate_inherited_asset_diagnostics(raw, namespace, candidate, runtime_jars=None):
    """Bind missing pre-world model/texture diagnostics strictly to unmodified 1.8.9 source resources."""
    require(isinstance(raw, dict), "Bad expectedInheritedAssetDiagnostics mapping")
    require(set(raw) <= {"sourceResourcesDir", "missingTextures", "missingVariants"},
            "Unsupported keys in expectedInheritedAssetDiagnostics")
    src_dir = raw.get("sourceResourcesDir")
    require(isinstance(src_dir, str) and src_dir.strip(),
            "Missing sourceResourcesDir in expectedInheritedAssetDiagnostics")
    missing_textures = raw.get("missingTextures", [])
    missing_variants = raw.get("missingVariants", [])
    require(isinstance(missing_textures, list) and isinstance(missing_variants, list),
            "Bad missingTextures/missingVariants lists")
    require(bool(missing_textures or missing_variants),
            "expectedInheritedAssetDiagnostics must declare at least one missing texture or variant")
    require(all(isinstance(s, str) and TEXTURE_REL_RE.fullmatch(s) for s in missing_textures)
            and missing_textures == sorted(set(missing_textures)),
            "Bad missingTextures inventory")
    variant_re = re.compile(rf"{re.escape(namespace)}:([a-z0-9_./-]+)#([a-z0-9_=,-]+)")
    require(all(isinstance(s, str) and variant_re.fullmatch(s) for s in missing_variants)
            and missing_variants == sorted(set(missing_variants)),
            "Bad missingVariants inventory")

    digest, _src_ns_dir, src_files_lower = source_assets_digest(src_dir, namespace)
    cand_path = Path(candidate).resolve(strict=True)
    with zipfile.ZipFile(cand_path) as cand_zip:
        cand_lower = {
            info.filename.lower(): info.filename
            for info in cand_zip.infolist()
            if not info.is_dir()
        }
        other_entries_lower = set()
        for jar in (runtime_jars or ()):
            jar_p = Path(jar).resolve(strict=True)
            if jar_p == cand_path:
                continue
            with zipfile.ZipFile(jar_p) as other_zip:
                for info in other_zip.infolist():
                    if not info.is_dir():
                        other_entries_lower.add(info.filename.lower())

        src_json_tex = {}
        for rel, path in src_files_lower.items():
            if (rel.startswith("models/") or rel.startswith("blockstates/")) and rel.endswith(".json"):
                refs = set()
                _collect_texture_refs(_load_lenient_json(path.read_text(encoding="utf-8-sig")), refs)
                src_json_tex[rel] = refs

        for tex_rel in missing_textures:
            require(tex_rel not in src_files_lower,
                    f"Inherited missing texture exists in 1.8.9 source resources: {tex_rel}")
            cand_entry = f"assets/{namespace}/{tex_rel}"
            require(cand_entry not in cand_lower,
                    f"Candidate JAR provides allegedly missing texture: {cand_entry}")
            require(cand_entry not in other_entries_lower,
                    f"Runtime dependency JAR provides allegedly missing texture: {cand_entry}")
            tex_ref = f"{namespace}:{tex_rel[len('textures/'):-len('.png')]}"
            ref_files = [rel for rel, refs in src_json_tex.items() if tex_ref in refs]
            require(bool(ref_files),
                    f"Missing texture {tex_rel} is not referenced by any 1.8.9 model/blockstate JSON")
            matched_in_cand = False
            for ref_rel in ref_files:
                cand_ref_entry = f"assets/{namespace}/{ref_rel}"
                if cand_ref_entry in cand_lower:
                    cand_refs = set()
                    cand_doc = _load_lenient_json(cand_zip.read(cand_lower[cand_ref_entry]).decode("utf-8-sig"))
                    _collect_texture_refs(cand_doc, cand_refs)
                    if tex_ref in cand_refs:
                        matched_in_cand = True
                        break
            require(matched_in_cand,
                    f"Missing texture {tex_rel} is no longer referenced identically in candidate JAR")

        missing_files = []
        for variant_spec in missing_variants:
            m = variant_re.fullmatch(variant_spec)
            path, variant = m.groups()
            relative = f"blockstates/{path}.json"
            entry = f"assets/{namespace}/{relative}"
            if relative not in src_files_lower and entry not in cand_lower and entry not in other_entries_lower:
                missing_files.append(variant_spec)
            if variant == "inventory":
                item_rel = f"models/item/{path}.json"
                require(item_rel not in src_files_lower,
                        f"Item model exists in 1.8.9 source resources: {item_rel}")
                require(f"assets/{namespace}/{item_rel}" not in cand_lower,
                        f"Item model exists in candidate JAR: {item_rel}")
                bs_rel = f"blockstates/{path}.json"
                if bs_rel in src_files_lower:
                    src_bs = _load_lenient_json(src_files_lower[bs_rel].read_text(encoding="utf-8-sig"))
                    require("inventory" not in {str(k).lower() for k in (src_bs.get("variants") or {})},
                            f"Inventory variant exists in 1.8.9 source blockstate: {bs_rel}")
                if f"assets/{namespace}/{bs_rel}" in cand_lower:
                    cand_bs = _load_lenient_json(
                        cand_zip.read(cand_lower[f"assets/{namespace}/{bs_rel}"]).decode("utf-8-sig")
                    )
                    require("inventory" not in {str(k).lower() for k in (cand_bs.get("variants") or {})},
                            f"Inventory variant exists in candidate blockstate: {bs_rel}")
            else:
                bs_rel = f"blockstates/{path}.json"
                cand_bs_entry = f"assets/{namespace}/{bs_rel}"
                if bs_rel not in src_files_lower:
                    require(cand_bs_entry not in cand_lower,
                            f"Candidate defines blockstate absent from 1.8.9 source: {bs_rel}")
                else:
                    require(cand_bs_entry in cand_lower,
                            f"Candidate omitted blockstate present in 1.8.9 source: {bs_rel}")
                    src_bs = _load_lenient_json(src_files_lower[bs_rel].read_text(encoding="utf-8-sig"))
                    cand_bs = _load_lenient_json(cand_zip.read(cand_lower[cand_bs_entry]).decode("utf-8-sig"))
                    require(_variant_missing_in_doc(src_bs, variant),
                            f"Variant {variant_spec} exists in 1.8.9 source blockstate: {bs_rel}")
                    require(_variant_missing_in_doc(cand_bs, variant),
                            f"Variant {variant_spec} exists in candidate blockstate: {bs_rel}")

    return {
        "sourceResourcesDir": str(Path(src_dir).resolve()),
        "sourceAssetsDigest": digest,
        "missingTextures": list(missing_textures),
        "missingVariants": list(missing_variants),
        "missingBlockstates": missing_files,
    }


def validate_dependency_inherited_asset_diagnostics(raw, namespace, candidate, runtime_jars=None):
    """Bind missing pre-world dependency model/texture diagnostics to pinned 1.8.9 source resources and runtime JARs."""
    require(isinstance(raw, dict) and bool(raw), "Bad expectedDependencyInheritedAssetDiagnostics mapping")
    cand_path = Path(candidate).resolve(strict=True)
    jars_resolved = [Path(p).resolve(strict=True) for p in (runtime_jars or ())]
    out = {}
    for dep_ns, dep_spec in sorted(raw.items()):
        require(isinstance(dep_ns, str) and re.fullmatch(r"[a-z0-9_.-]+", dep_ns) is not None,
                "Bad dependency namespace in expectedDependencyInheritedAssetDiagnostics: " + str(dep_ns))
        require(dep_ns != namespace,
                "expectedDependencyInheritedAssetDiagnostics cannot repeat candidate namespace: " + dep_ns)
        require(isinstance(dep_spec, dict), f"Bad expectedDependencyInheritedAssetDiagnostics spec for {dep_ns}")
        require(set(dep_spec) <= {"jarName", "sourceResourcesDir", "missingTextures", "missingVariants"},
                f"Unsupported keys in expectedDependencyInheritedAssetDiagnostics.{dep_ns}")
        jar_name = dep_spec.get("jarName")
        require(
            isinstance(jar_name, str)
            and "/" not in jar_name
            and "\\" not in jar_name
            and jar_name not in ("", ".", "..")
            and jar_name == Path(jar_name).name
            and jar_name.endswith(".jar"),
            f"Bad jarName in expectedDependencyInheritedAssetDiagnostics.{dep_ns}: {jar_name}",
        )
        matches = [p for p in jars_resolved if p.name == jar_name and p != cand_path]
        require(len(matches) == 1, f"Missing or ambiguous dependency JAR in runtime libraries: {jar_name}")
        dep_jar = matches[0]
        validated = validate_inherited_asset_diagnostics(
            {k: v for k, v in dep_spec.items() if k != "jarName"},
            dep_ns,
            dep_jar,
            runtime_jars=[cand_path, *jars_resolved],
        )
        out[dep_ns] = {**validated, "jarName": jar_name, "jarSha256": sha(dep_jar)}
    return out


def verify_client_log_alarms(text, namespace, candidate_name, inherited=None, dep_inherited=None):
    attribution = classify_client_log_alarms(text, namespace, candidate_name, inherited, dep_inherited)
    diagnostics = list(forge_findings(text, "client"))
    require(not diagnostics and not attribution,
            f"Functional client diagnostics: {diagnostics[:3]} (origin: {attribution})")


def classify_client_log_alarms(text, namespace, candidate_name, inherited=None, dep_inherited=None):
    """Fail immediately on any in-world error or any unverified pre-world error/warning."""
    lines = text.splitlines()
    boot_idx = None
    for idx, line in enumerate(lines):
        if "MODPORTER1122_CLIENT_TARGET_OK " in line:
            boot_idx = idx
            break
    if boot_idx is None:
        require(not ALARM.search(text), "Failed or mixed client log")
        return None
    before_lines = lines[:boot_idx]
    after_text = "\n".join(lines[boot_idx:])
    require(not ALARM.search(after_text), "Failed or mixed client log")
    if inherited is None and not dep_inherited:
        require(not ALARM.search("\n".join(before_lines)), "Failed or mixed client log")
        return None

    domain_specs = {}
    if inherited is not None:
        domain_specs[namespace] = {
            "jarName": candidate_name,
            "sourceAssetsDigest": inherited["sourceAssetsDigest"],
            "expectedVariants": set(inherited["missingVariants"]),
            "missingBlockstates": set(inherited.get("missingBlockstates", [])),
            "expectedTextures": list(inherited["missingTextures"]),
        }
    for dep_ns, dep_val in sorted((dep_inherited or {}).items()):
        domain_specs[dep_ns] = {
            "jarName": dep_val["jarName"],
            "jarSha256": dep_val["jarSha256"],
            "sourceAssetsDigest": dep_val["sourceAssetsDigest"],
            "expectedVariants": set(dep_val["missingVariants"]),
            "missingBlockstates": set(dep_val.get("missingBlockstates", [])),
            "expectedTextures": list(dep_val["missingTextures"]),
        }

    variant_err_re = re.compile(
        r"^\[\d{2}:\d{2}:\d{2}\] \[Client thread/ERROR\] \[FML\]: Exception loading model for variant "
        r"(([a-z0-9_.-]+):[a-z0-9_./-]+#[a-z0-9_=,-]+)(?:, (?:normal|blockstate) location exception:)?\s*$"
    )
    blockstate_err_re = re.compile(
        r"^\[\d{2}:\d{2}:\d{2}\] \[Client thread/ERROR\] \[FML\]: Exception loading blockstate for the variant "
        r"(([a-z0-9_.-]+):([a-z0-9_./-]+)#[a-z0-9_=,-]+):\s*$"
    )
    suppressed_re = re.compile(
        r"^\[\d{2}:\d{2}:\d{2}\] \[Client thread/FATAL\] \[FML\]: Suppressed additional (\d+) model loading errors for domain "
        r"([a-z0-9_.-]+)\s*$"
    )
    tex_hdr_re = re.compile(r"^\[\d{2}:\d{2}:\d{2}\] \[Client thread/ERROR\] \[FML\.TEXTURE_ERRORS\]: (.*)$")
    domain_banner_re = re.compile(r"^DOMAIN ([a-z0-9_.-]+)$")
    caused_re = re.compile(
        r"^Caused by: (?:java\.io\.FileNotFoundException|net\.minecraft\.client\.renderer\.block\.model\.ModelBlockDefinition\$MissingVariantException)(?:: .*)?$"
    )

    state = {
        dom: {
            "printed": set(),
            "details": set(),
            "suppressed": 0,
            "seen_suppressed": False,
            "textures": [],
            "seen_banner": False,
        }
        for dom in domain_specs
    }
    i = 0
    n = len(before_lines)
    while i < n:
        line = before_lines[i]
        m_var = variant_err_re.fullmatch(line)
        if m_var:
            variant, dom = m_var.group(1), m_var.group(2)
            require(dom in domain_specs, "Unverified pre-world client error: " + line[:240])
            spec = domain_specs[dom]
            st = state[dom]
            require(variant in spec["expectedVariants"], f"Unverified missing variant error: {variant}")
            st["printed"].add(variant)
            i += 1
            require(i < n and before_lines[i].startswith("net.minecraftforge.client.model.ModelLoaderRegistry$LoaderException: "),
                    "Malformed ModelLoader exception block")
            i += 1
            while i < n and (before_lines[i].startswith("\tat ") or re.fullmatch(r"\t\.\.\. \d+ more", before_lines[i])):
                i += 1
            require(i < n and caused_re.fullmatch(before_lines[i]) is not None,
                    "Unexpected cause in ModelLoader exception block: " + (before_lines[i] if i < n else "<eof>"))
            i += 1
            while i < n and (before_lines[i].startswith("\tat ") or re.fullmatch(r"\t\.\.\. \d+ more", before_lines[i])):
                i += 1
            continue

        # Forge may follow the model error with the underlying blockstate
        # lookup. Require the exact same variant and missing file at every level.
        extra = blockstate_err_re.fullmatch(line)
        if extra:
            variant, dom, path = extra.groups()
            require(dom in domain_specs and variant in domain_specs[dom]["missingBlockstates"]
                    and variant in state[dom]["printed"] and variant not in state[dom]["details"],
                    "Unbound blockstate error: " + variant)
            state[dom]["details"].add(variant)
            resource = f"{dom}:blockstates/{path}.json"
            i += 1
            for detail in (
                f"java.lang.Exception: Could not load model definition for variant {dom}:{path}",
                "Caused by: java.lang.RuntimeException: Encountered an exception when loading model definition of model " + resource,
                "Caused by: java.io.FileNotFoundException: " + resource,
            ):
                require(i < n and before_lines[i].rstrip() == detail, "Unexpected blockstate cause for " + variant)
                i += 1
                while i < n and (before_lines[i].startswith("\tat ") or re.fullmatch(r"\t\.\.\. \d+ more", before_lines[i])):
                    i += 1
            continue

        m_sup = suppressed_re.fullmatch(line)
        if m_sup:
            sup_count, dom = int(m_sup.group(1)), m_sup.group(2)
            require(dom in domain_specs, "Unexpected or repeated Suppressed model line")
            st = state[dom]
            require(not st["seen_suppressed"] and bool(domain_specs[dom]["expectedVariants"]),
                    "Unexpected or repeated Suppressed model line")
            st["seen_suppressed"] = True
            st["suppressed"] = sup_count
            i += 1
            continue

        m_tex = tex_hdr_re.fullmatch(line)
        if m_tex and m_tex.group(1).strip().startswith("+=+"):
            banner_msgs = []
            while i < n:
                tm = tex_hdr_re.fullmatch(before_lines[i])
                if not tm:
                    break
                msg = tm.group(1)
                banner_msgs.append(msg.strip())
                i += 1
                if len(banner_msgs) > 1 and msg.strip().startswith("+=+"):
                    break
            require(len(banner_msgs) >= 12 and banner_msgs[0].startswith("+=+") and banner_msgs[-1].startswith("+=+"),
                    "Malformed FML.TEXTURE_ERRORS banner")
            dom_m = domain_banner_re.fullmatch(banner_msgs[3])
            require(banner_msgs[1] == "The following texture errors were found."
                    and dom_m is not None
                    and dom_m.group(1) in domain_specs,
                    "Unexpected domain in FML.TEXTURE_ERRORS banner")
            dom = dom_m.group(1)
            spec = domain_specs[dom]
            st = state[dom]
            require(not st["seen_banner"] and bool(spec["expectedTextures"]),
                    "Unexpected or repeated FML.TEXTURE_ERRORS banner")
            st["seen_banner"] = True
            miss_m = re.fullmatch(rf"domain {re.escape(dom)} is missing (\d+) textures?", banner_msgs[5])
            require(miss_m is not None, "Malformed missing texture count in FML.TEXTURE_ERRORS banner")
            declared_missing = int(miss_m.group(1))
            require(re.fullmatch(rf"domain {re.escape(dom)} has 1 locations?:", banner_msgs[6]) is not None
                    and banner_msgs[7].startswith(f"mod {dom} resources at ")
                    and banner_msgs[7].endswith(spec["jarName"])
                    and banner_msgs[9] == f"The missing resources for domain {dom} are:"
                    and banner_msgs[-3] == f"No other errors exist for domain {dom}",
                    "Unexpected resource provider or extra error in FML.TEXTURE_ERRORS banner")
            before_count = len(st["textures"])
            for tex_line in banner_msgs[10:-4]:
                require(TEXTURE_REL_RE.fullmatch(tex_line) is not None,
                        "Unexpected texture line in FML.TEXTURE_ERRORS banner: " + tex_line)
                st["textures"].append(tex_line)
            require(len(st["textures"]) - before_count == declared_missing,
                    "Declared missing texture count disagrees with listed textures")
            continue

        require(not ALARM.search(line), "Unverified pre-world client error: " + line[:240])
        i += 1

    def _dom_summary(dom):
        spec = domain_specs[dom]
        st = state[dom]
        expected_variants = spec["expectedVariants"]
        expected_textures = spec["expectedTextures"]
        if expected_variants:
            require(bool(st["printed"]) and len(st["printed"]) + st["suppressed"] == len(expected_variants),
                    f"Missing variant count mismatch: printed={len(st['printed'])} suppressed={st['suppressed']} expected={len(expected_variants)}")
        else:
            require(not st["printed"] and st["suppressed"] == 0, "Unexpected missing variant errors")
        require(sorted(st["textures"]) == expected_textures,
                f"Missing texture mismatch: {sorted(st['textures'])} != {expected_textures}")
        return {
            "sourceAssetsDigest": spec["sourceAssetsDigest"],
            "missingTextures": expected_textures,
            "printedVariants": sorted(st["printed"]),
            "suppressedVariantCount": st["suppressed"],
            "totalMissingVariants": len(expected_variants),
        }

    result = _dom_summary(namespace) if inherited is not None else {}
    if dep_inherited:
        result["dependencies"] = {
            dep_ns: {
                **_dom_summary(dep_ns),
                "jarName": domain_specs[dep_ns]["jarName"],
                "jarSha256": domain_specs[dep_ns]["jarSha256"],
            }
            for dep_ns in sorted(dep_inherited)
        }
    return result

def validate(key, sample, native_client, sneak_placed=None, support_blocks=None, block_item_nbt=None, unplaceable_blocks=None):
    require(isinstance(sample, dict), "Missing placement object")
    unplaceable_set = set(unplaceable_blocks or ())
    if key in unplaceable_set:
        require(sample.get("unplaceable") is True and sample.get("item") == key and sample.get("expected") == key,
                "Invalid unplaceable block observation for " + key)
        require(not any(field in sample for field in ("placed", "serverState", "clientState", "sneaking", "support", "itemNbt")),
                "Unplaceable block cannot claim physical placement for " + key)
        require(type(sample.get("serverTicks")) is int and sample["serverTicks"] >= 10,
                "Missing sustained unplaceable observation for " + key)
        uuid.UUID(sample["actor"])
        if native_client:
            require(sample.get("clientLoaded") is True and sample.get("actorKind") == "IntegratedPlayer",
                    "Invalid client unplaceable observation for " + key)
        else:
            require("clientLoaded" not in sample and sample.get("actorKind") == "ForgeFakePlayer",
                    "Invalid server unplaceable observation for " + key)
        return
    require("unplaceable" not in sample, "Unexpected unplaceable block without manifest binding: " + key)
    sneak_set = set(sneak_placed or ())
    if key in sneak_set:
        require(sample.get("sneaking") is True, "Expected sneak placement for " + key)
    else:
        require("sneaking" not in sample, "Unexpected sneak placement without manifest binding: " + key)
    support_map = dict(support_blocks or {})
    if key in support_map:
        require(sample.get("support") == support_map[key], "Expected support block mismatch for " + key)
    else:
        require("support" not in sample, "Unexpected support block without manifest binding: " + key)
    nbt_map = dict(block_item_nbt or {})
    if key in nbt_map:
        require(sample.get("itemNbt") == nbt_map[key], "Expected block item NBT mismatch for " + key)
    else:
        require("itemNbt" not in sample, "Unexpected block item NBT without manifest binding: " + key)
    require(sample["item"] == key and sample["expected"] == sample["placed"] != "minecraft:air",
            "Wrong registered block for " + key)
    require(re.fullmatch("[a-z0-9_.-]+:[a-z0-9_./-]+",sample["placed"]) is not None, "Bad registered id")
    state = sample["serverState"]
    require(state.split("[",1)[0] == sample["placed"] and sample["before"] == "minecraft:air", "Missing physical state transition")
    require(type(sample["serverTicks"]) is int and sample["serverTicks"] >= 10 and
            type(sample["useEvents"]) is int and sample["useEvents"] == 1 and
            type(sample["placeEvents"]) is int and sample["placeEvents"] == 1, "Missing native event or server persistence")
    require(sample["hand"] == "MAIN_HAND" and sample["face"] == "UP" and
            isinstance(sample["position"], list) and len(sample["position"]) == 3 and
            all(type(value) is int for value in sample["position"]), "Bad placement target")
    uuid.UUID(sample["actor"])
    if native_client:
        require(sample["clientLoaded"] is True and sample["clientState"] == state and
                sample["clientBefore"] == "minecraft:air" and sample["dispatch"] == "KeyBinding.rightClickMouse" and
                sample["actorKind"] == "IntegratedPlayer" and sample["hit"] == "BLOCK", "Unconfirmed placement on both peers")
    else:
        require(not any(field in sample for field in ("clientLoaded","clientState","clientBefore","hit")) and
                sample["actorKind"] == "ForgeFakePlayer" and sample["dispatch"] == "PlayerInteractionManager.processRightClickBlock"
                and sample["result"] == "SUCCESS" and sample["consumed"] is True, "Invalid server-only control")

def _server(path, namespace, pin, session, allow_empty_blocks=False, sneak_placed=None, support_blocks=None, block_item_nbt=None, unplaceable_blocks=None):
    content = Path(path).read_text(encoding="utf-8-sig",errors="strict")
    require(not any(forge_findings(content, "server")), "Server logged a runtime diagnostic")
    require("[ModPorterContent]" not in content and not ALARM.search(content), "Server claimed client evidence or logged an error")
    checks = {}
    inventory = None
    restored = False
    actor = None
    unplaceable_set = set(unplaceable_blocks or ())
    for line in content.splitlines():
        if ACTION not in line:
            continue
        require(not restored, "Extra placement record after cleanup")
        op, data = line.partition(ACTION)[2].split(" ",1)
        if op == "BEGIN":
            mod, sha256, nonce, encoded = data.split(" ",3)
            require(inventory is None and (mod,sha256,nonce)==(namespace,pin,session), "Foreign or repeated server inventory")
            inventory = json.loads(encoded)
            from verify_world_content import validate_inventory
            validate_inventory(inventory,namespace)
            if not allow_empty_blocks:
                require(inventory["BLOCK"], "No placed control blocks")
        elif op in ("PLACED", "UNPLACEABLE"):
            key, encoded = data.split(" ",1)
            require(inventory is not None and key in inventory["BLOCK"] and key not in checks, "Unregistered or repeated block")
            require((op == "UNPLACEABLE") == (key in unplaceable_set), "Unplaceable block binding mismatch for " + key)
            sample=json.loads(encoded)
            validate(key,sample,False,sneak_placed=sneak_placed,support_blocks=support_blocks,block_item_nbt=block_item_nbt,unplaceable_blocks=unplaceable_set)
            if actor is None:
                actor=sample["actor"]
            require(sample["actor"]==actor, "Server actor changed")
            checks[key]=sample
        elif op == "RESTORED":
            require(inventory is not None and list(checks)==inventory["BLOCK"] and data==f"{session} {len(checks)}", "Missing placed item or cleanup")
            require({k for k, s in checks.items() if s.get("sneaking") is True} == set(sneak_placed or ()),
                    "Expected sneak-placed blocks mismatch")
            require({k: s["support"] for k, s in checks.items() if "support" in s} == dict(support_blocks or {}),
                    "Expected support blocks mismatch")
            require({k: s["itemNbt"] for k, s in checks.items() if "itemNbt" in s} == dict(block_item_nbt or {}),
                    "Expected block item NBT mismatch")
            require({k for k, s in checks.items() if s.get("unplaceable") is True} == unplaceable_set,
                    "Expected unplaceable blocks mismatch")
            restored=True
        else:
            raise ValueError("Unknown server event")
    require(restored and "Stopping server" in content and "Saving worlds" in content, "No completed placement and save")
    return dict(schema="modporter.forge1122.server-placement.v1",namespace=namespace,artifact=pin,session=session,
                inventory=inventory,observations=checks,serverRestored=True,client="NOT_RUN")

def verify_server(root,candidate,probe,namespace,session,allow_empty_blocks=False,sneak_placed=None,support_blocks=None,block_item_nbt=None,unplaceable_blocks=None):
    root=Path(root)
    require(re.fullmatch("[0-9a-f]{32}", session) and (root/".modporter-disposable").read_text().splitlines()==[session], "Unbound disposable run")
    pin = sha(candidate)
    installed=[sha(file) for file in (root/"mods").rglob("*.jar")]
    require(installed.count(pin)==1 and installed.count(sha(probe))==1 and sha(probe)!=pin, "Wrong installed control")
    require((root/("qa1122-"+session)/"level.dat").stat().st_size>0, "World was not saved")
    result=json.loads((root/"process.json").read_bytes())
    require(type(result["exit"]) is int and result["exit"]==0 and result["artifactSha256"]==pin
            and result["probeSha256"]==sha(probe) and result["session"]==session, "Failed or foreign launch")
    logs=[root/"console.log",root/"logs/latest.log"]
    require(not logs[0].samefile(logs[1]) and [sha(p) for p in logs]==result["logs"],"Logs changed or duplicated")
    one,two=(_server(p,namespace,pin,session,allow_empty_blocks=allow_empty_blocks,sneak_placed=sneak_placed,support_blocks=support_blocks,block_item_nbt=block_item_nbt,unplaceable_blocks=unplaceable_blocks) for p in logs)
    require(one==two, "Server logs disagree")
    return one


def check_plan(root, process, namespace, role, session, allow_empty=None, allow_empty_blocks=None):
    path = root / "launch-plan.json"
    require(process["role"] == role and sha(path) == process["launchPlanSha256"],
            "Launch plan changed or is for the wrong lane")
    plan = json.loads(path.read_bytes())
    jars = {f.relative_to(root / "mods").as_posix(): sha(f)
            for f in (root / "mods").rglob("*") if f.is_file() and f.suffix.lower() == ".jar"}
    require(plan["gameDir"] == str(root.resolve()) and plan["session"] == session
            and plan["role"] == role and jars == plan["mods"], "Wrong game directory or runtime set")
    settings = {"target": namespace, "root": str(root.resolve()), "sha256": process["artifactSha256"],
                "session": session, "role": role}
    inputs_file = root / "inputs.json"
    inputs_meta = json.loads(inputs_file.read_bytes())
    if allow_empty is None:
        allow_empty = bool(inputs_meta.get("allowEmpty", False))
    if allow_empty_blocks is None:
        allow_empty_blocks = bool(inputs_meta.get("allowEmptyBlocks", False))
    if allow_empty:
        settings["allowEmpty"] = "true"
    if role == "dedicated" and allow_empty_blocks:
        settings["allowEmptyBlocks"] = "true"
    sneak_placed = inputs_meta.get("sneakPlacedBlocks") or []
    if sneak_placed:
        settings["sneakPlacedBlocks"] = ",".join(sneak_placed)
    support_blocks = inputs_meta.get("supportBlocks") or {}
    if support_blocks:
        settings["supportBlocks"] = ",".join(f"{k}={v}" for k, v in sorted(support_blocks.items()))
    block_item_nbt = inputs_meta.get("blockItemNbt") or {}
    if block_item_nbt:
        settings["blockItemNbt"] = encode_block_item_nbt(block_item_nbt)
    unplaceable_blocks = inputs_meta.get("unplaceableBlocks") or []
    if unplaceable_blocks:
        settings["unplaceableBlocks"] = ",".join(unplaceable_blocks)
    if role == "integrated":
        canceled_drops = inputs_meta.get("canceledDrops") or []
        if canceled_drops:
            settings["canceledDrops"] = ",".join(canceled_drops)
        self_clearing = inputs_meta.get("selfClearingItems") or []
        if self_clearing:
            settings["selfClearingItems"] = ",".join(self_clearing)
        self_despawning = inputs_meta.get("selfDespawningMobs") or []
        if self_despawning:
            settings["selfDespawningMobs"] = ",".join(self_despawning)
        mob_nbt = inputs_meta.get("mobNbt") or {}
        if mob_nbt:
            settings["mobNbt"] = encode_block_item_nbt(mob_nbt)
    require(plan["jvmArgs"] == ["-Dmodporter.probe." + k + "=" + v for k, v in settings.items()],
            "Unbound probe settings")
    require(re.fullmatch(r"[0-9a-f]{64}", process["adapterSha256"]), "Missing launch adapter")
    require(sha(inputs_file) == process["inputsSha256"], "Runner input lock changed")
    world = root / ("qa1122-" + session) / "level.dat"
    if role == "dedicated":
        require(world.stat().st_size > 0 and sha(world) == process["worldSha256"], "Dedicated world changed")
    return sha(path)

def verify_client(root,candidate,probe,namespace,session,manifest):
    import verify_dimension_gate as dimensions
    import verify_world_content as content
    require(dimensions.content is content,"Inconsistent shared world reader")
    pin=sha(candidate)
    require(re.fullmatch("[0-9a-f]{32}", session) and (root/".modporter-disposable").read_text().splitlines()==[session],
            "Missing controlled session")
    installed=[sha(file) for file in (root/"mods").rglob("*.jar")]
    require(installed.count(pin)==1 and installed.count(sha(probe))==1 and pin!=sha(probe),"Wrong client artifact")
    process=json.loads((root/"process.json").read_bytes())
    require(type(process["exit"]) is int and process["exit"]==0 and process["artifactSha256"]==pin
            and process["probeSha256"]==sha(probe) and process["session"]==session, "Failed or foreign launch")
    plan_sha = check_plan(root, process, namespace, "integrated", session)
    require(manifest.get("targetModId")==namespace and manifest.get("candidateSha256")==pin
            and isinstance(manifest.get("expectedRegisteredItemIds"),list), "Missing independent item inventory binding")
    expected=manifest["expectedRegisteredItemIds"]
    require(all(isinstance(s,str) and content.ID.fullmatch(s) and s.partition(":")[0]==namespace for s in expected)
            and expected==sorted(set(expected)), "Bad independent item inventory")
    expected_canceled=manifest.get("expectedCanceledDrops",[])
    require(isinstance(expected_canceled,list) and
            all(isinstance(s,str) and content.ID.fullmatch(s) and s.partition(":")[0]==namespace for s in expected_canceled)
            and expected_canceled==sorted(set(expected_canceled)) and set(expected_canceled)<=set(expected),
            "Bad expectedCanceledDrops inventory")
    expected_self_clearing=manifest.get("expectedSelfClearingItems",[])
    require(isinstance(expected_self_clearing,list) and
            all(isinstance(s,str) and content.ID.fullmatch(s) and s.partition(":")[0]==namespace for s in expected_self_clearing)
            and expected_self_clearing==sorted(set(expected_self_clearing)) and set(expected_self_clearing)<=set(expected),
            "Bad expectedSelfClearingItems inventory")
    expected_self_despawning=manifest.get("expectedSelfDespawningMobs",[])
    require(isinstance(expected_self_despawning,list) and
            all(isinstance(s,str) and content.ID.fullmatch(s) and s.partition(":")[0]==namespace for s in expected_self_despawning)
            and expected_self_despawning==sorted(set(expected_self_despawning)),
            "Bad expectedSelfDespawningMobs inventory")
    expected_sneak=manifest.get("expectedSneakPlacedBlocks",[])
    require(isinstance(expected_sneak,list) and
            all(isinstance(s,str) and content.ID.fullmatch(s) and s.partition(":")[0]==namespace for s in expected_sneak)
            and expected_sneak==sorted(set(expected_sneak)) and set(expected_sneak)<=set(expected),
            "Bad expectedSneakPlacedBlocks inventory")
    expected_support=validate_support_blocks(manifest.get("expectedSupportBlocks",{}),namespace,set(expected))
    expected_nbt=validate_block_item_nbt(manifest.get("expectedBlockItemNbt",{}),namespace,set(expected))
    expected_mob_nbt=validate_mob_nbt(manifest.get("expectedMobNbt",{}),namespace)
    expected_unplaceable=manifest.get("expectedUnplaceableBlocks",[])
    require(isinstance(expected_unplaceable,list) and
            all(isinstance(s,str) and content.ID.fullmatch(s) and s.partition(":")[0]==namespace for s in expected_unplaceable)
            and expected_unplaceable==sorted(set(expected_unplaceable)) and set(expected_unplaceable)<=set(expected),
            "Bad expectedUnplaceableBlocks inventory")
    require(not (set(expected_unplaceable) & (set(expected_sneak) | set(expected_support) | set(expected_nbt))),
            "expectedUnplaceableBlocks cannot overlap placed block bindings")
    require(not manifest.get("sourceDropTrials"), "No original replacement adapter for this probe")
    runtime_jars = sorted((root / "mods").rglob("*.jar"))
    inherited_assets = None
    inputs_meta = json.loads((root / "inputs.json").read_bytes())
    if manifest.get("expectedInheritedAssetDiagnostics") is not None:
        inherited_assets = validate_inherited_asset_diagnostics(
            manifest["expectedInheritedAssetDiagnostics"], namespace, candidate, runtime_jars=runtime_jars
        )
        if "inheritedAssetsDigest" in inputs_meta:
            require(inputs_meta["inheritedAssetsDigest"] == inherited_assets["sourceAssetsDigest"],
                    "Source assets digest mismatch")
    else:
        require("inheritedAssetsDigest" not in inputs_meta,
                "Unexpected inheritedAssetsDigest without manifest binding")
    dep_inherited_assets = None
    if manifest.get("expectedDependencyInheritedAssetDiagnostics") is not None:
        dep_inherited_assets = validate_dependency_inherited_asset_diagnostics(
            manifest["expectedDependencyInheritedAssetDiagnostics"], namespace, candidate, runtime_jars=runtime_jars
        )
        expected_dep_digests = {
            dep_ns: {"jarSha256": v["jarSha256"], "sourceAssetsDigest": v["sourceAssetsDigest"]}
            for dep_ns, v in dep_inherited_assets.items()
        }
        if "dependencyInheritedAssetsDigests" in inputs_meta:
            require(inputs_meta["dependencyInheritedAssetsDigests"] == expected_dep_digests,
                    "Dependency source assets digest mismatch")
    else:
        require("dependencyInheritedAssetsDigests" not in inputs_meta,
                "Unexpected dependencyInheritedAssetsDigests without manifest binding")
    logs=[root/"console.log",root/"logs/latest.log"]
    require(not logs[0].samefile(logs[1]) and [sha(p) for p in logs]==process["logs"],"Logs changed or duplicated")
    state=root/"saves"/("qa1122-"+session)/"level.dat"
    preview=root/"screenshots/windows-client.png"
    require(state.stat().st_size>0 and sha(state)==process["worldSha256"],"World save changed")
    require(preview.read_bytes().startswith(b"\x89PNG\r\n\x1a\n") and sha(preview)==process["imageSha256"],"Missing inventory frame")
    result=dimensions.verify(logs,[candidate],namespace=namespace,manifest=manifest)
    world=result["worldContent"]
    inventory=world["inventory"]
    if not manifest.get("allowEmptyContent"):
        require(any(inventory.values()),"No live subjects")
    expected_inputs={}
    for key,sample in world["observations"].items():
        name=key.split("/",1)[1]
        if key.startswith("BLOCK/"):
            validate(name,sample,True,sneak_placed=expected_sneak,support_blocks=expected_support,block_item_nbt=expected_nbt,unplaceable_blocks=expected_unplaceable)
            require(sample["actor"]==world["player"],"Foreign placement player")
            if sample.get("unplaceable") is not True:
                expected_inputs[key]=["USE_BLOCK"]
        elif key.startswith("ITEM/"):
            if sample.get("dropCancelled") is True and "replacement" not in sample:
                require(name in expected_canceled and sample.get("networkId") == -1 and sample["serverTicks"] >= 10,
                        "Unbound canceled drop item")
            else:
                require(type(sample["networkId"]) is int and sample["networkId"] >= 0 and sample["serverTicks"] >= 10,
                        "No tracked item entity")
            if sample.get("selfCleared") is True:
                require(name in expected_self_clearing, "Unbound self-clearing item")
            else:
                expected_inputs[key] = content.INPUTS
        else:
            require(type(sample["networkId"]) is int and sample["networkId"]>=0 and sample["serverTicks"]>=10,"No tracked living entity")
            if sample.get("selfDespawned") is True:
                require(name in expected_self_despawning, "Unbound self-despawning mob")
    if expected_sneak:
        observed_sneak = {
            k.split("/", 1)[1] for k, s in world["observations"].items()
            if k.startswith("BLOCK/") and s.get("sneaking") is True
        }
        require(observed_sneak == set(expected_sneak),
                f"Expected sneak-placed blocks mismatch: {sorted(observed_sneak ^ set(expected_sneak))}")
    observed_support = {
        k.split("/", 1)[1]: s["support"] for k, s in world["observations"].items()
        if k.startswith("BLOCK/") and "support" in s
    }
    require(observed_support == expected_support,
            f"Expected support blocks mismatch: {sorted(observed_support.items())} != {sorted(expected_support.items())}")
    observed_nbt = {
        k.split("/", 1)[1]: s["itemNbt"] for k, s in world["observations"].items()
        if k.startswith("BLOCK/") and "itemNbt" in s
    }
    require(observed_nbt == expected_nbt,
            f"Expected block item NBT mismatch: {sorted(observed_nbt.items())} != {sorted(expected_nbt.items())}")
    observed_mob_nbt = {
        k.split("/", 1)[1]: s["mobNbt"] for k, s in world["observations"].items()
        if k.startswith("MOB/") and "mobNbt" in s
    }
    require(observed_mob_nbt == expected_mob_nbt,
            f"Expected mob NBT mismatch: {sorted(observed_mob_nbt.items())} != {sorted(expected_mob_nbt.items())}")
    observed_unplaceable = {
        k.split("/", 1)[1] for k, s in world["observations"].items()
        if k.startswith("BLOCK/") and s.get("unplaceable") is True
    }
    require(observed_unplaceable == set(expected_unplaceable),
            f"Expected unplaceable blocks mismatch: {sorted(observed_unplaceable ^ set(expected_unplaceable))}")
    trace=None
    asset_audit=None
    preview_count=min(36,len([s for s in expected if s not in set(expected_self_clearing) and s not in set(expected_unplaceable)]))
    for path in logs:
        text=path.read_text(encoding="utf-8-sig")
        require("MODPORTER1122_CLIENT_FAIL" not in text and "[ModPorterServerPlacement]" not in text,
                "Failed or mixed client log")
        log_assets=verify_client_log_alarms(text, namespace, candidate.name, inherited=inherited_assets, dep_inherited=dep_inherited_assets)
        require(asset_audit is None or log_assets == asset_audit, "Inherited asset diagnostics differ across logs")
        asset_audit=log_assets
        for marker in ("CLIENT_TARGET_OK "+namespace+" "+pin+" "+session,
                       "CLIENT_RENDER_OK "+namespace+" "+str(preview_count),
                       "INTEGRATED_SERVER_STOPPED "+namespace):
            require(sum(line.rstrip().endswith("MODPORTER1122_"+marker) for line in text.splitlines())==1,
                    "Missing or repeated client receipt: "+marker)
        obs=[]
        for line in text.splitlines():
            if "MODPORTER1122_NATIVE_INPUT " not in line:
                continue
            payload=line.partition("MODPORTER1122_NATIVE_INPUT ")[2].strip()
            hit=re.fullmatch(r"(\S+) (\w+) hit=(\w+) held=(\S+) actor=(\S+) target=(\S+)",payload)
            require(hit is not None,"Malformed click")
            key,action,kind,held,actor,target=hit.groups()
            require(key in expected_inputs and action in content.INPUTS and held==key.split("/",1)[1]
                    and actor==world["player"],"Unbound native click")
            subject=action.split("_",1)[1]
            require(kind==("MISS" if subject=="AIR" else subject),"Hit does not match action")
            require((target.isdigit() and int(target)>0) if kind=="ENTITY" else target=="-", "No matching entity hit")
            obs.append((key,action,kind,held,actor,target))
        require([(row[0],row[1]) for row in obs]==[(k,a) for k,seq in expected_inputs.items() for a in seq],
                "Missing or reordered native clicks")
        require(trace is None or obs==trace,"Native inputs differ across logs")
        trace=obs
    out=dict(schema="modporter.forge1122.integrated-placement.v1",session=session,namespace=namespace,
             artifact=pin,probe=sha(probe),checks=result,nativeInputs=trace,inventoryFrame=sha(preview),
             worldSave=sha(state),logs=process["logs"],launchPlanSha256=plan_sha)
    if asset_audit is not None:
        out["inheritedAssetDiagnostics"] = asset_audit
    return out

def verify_pair(root, candidate, probe, namespace, session, manifest, server_root, server_probe):
    """A client readback alone or an isolated dedicated placement cannot satisfy the combined gate."""
    root = root.resolve(strict=True)
    server_root = server_root.resolve(strict=True)
    require(root != server_root and root not in server_root.parents and server_root not in root.parents,
            "The server and the client must run in independent roots")
    require(sha(probe) != sha(server_probe), "Dedicated and integrated probes must be separate")
    server_session = (server_root / ".modporter-disposable").read_text(encoding="ascii").strip()
    require(server_session != session, "A session cannot be reused across roles")
    record = json.loads((server_root / "process.json").read_bytes())
    check_plan(server_root, record, namespace, "dedicated", server_session)
    server_inputs = json.loads((server_root / "inputs.json").read_bytes())
    expected_sneak = manifest.get("expectedSneakPlacedBlocks", [])
    require((server_inputs.get("sneakPlacedBlocks") or []) == expected_sneak, "Cross-role sneakPlacedBlocks mismatch")
    expected_support = validate_support_blocks(manifest.get("expectedSupportBlocks", {}), namespace, set(manifest["expectedRegisteredItemIds"]))
    require((server_inputs.get("supportBlocks") or {}) == expected_support, "Cross-role supportBlocks mismatch")
    expected_nbt = validate_block_item_nbt(manifest.get("expectedBlockItemNbt", {}), namespace, set(manifest["expectedRegisteredItemIds"]))
    require((server_inputs.get("blockItemNbt") or {}) == expected_nbt, "Cross-role blockItemNbt mismatch")
    expected_unplaceable = manifest.get("expectedUnplaceableBlocks", [])
    require((server_inputs.get("unplaceableBlocks") or []) == expected_unplaceable, "Cross-role unplaceableBlocks mismatch")
    allow_empty_blocks = bool(manifest.get("allowEmptyContent")) or (
        bool(manifest.get("expectedRegisteredItemIds")) and bool(server_inputs.get("allowEmptyBlocks"))
    )
    dedicated = verify_server(server_root, candidate, server_probe, namespace, server_session,
                              allow_empty_blocks=allow_empty_blocks, sneak_placed=expected_sneak,
                              support_blocks=expected_support, block_item_nbt=expected_nbt,
                              unplaceable_blocks=expected_unplaceable)
    integrated = verify_client(root, candidate, probe, namespace, session, manifest)
    world = integrated["checks"]["worldContent"]
    require(dedicated["inventory"] == world["inventory"] and
            dedicated["artifact"] == integrated["artifact"] == sha(candidate), "Cross-role registry or artifact mismatch")
    for name, observation in dedicated["observations"].items():
        same = world["observations"]["BLOCK/" + name]
        require(same.get("unplaceable", False) == observation.get("unplaceable", False),
                "Unplaceable block state changed across client and dedicated tests")
        fields = ("item", "expected") if observation.get("unplaceable") is True else ("item", "expected", "placed")
        require(all(same[field] == observation[field] for field in fields),
                "Placement registry changed across client and dedicated tests")
        require(same.get("sneaking", False) == observation.get("sneaking", False),
                "Sneak placement state changed across client and dedicated tests")
        require(same.get("support") == observation.get("support"),
                "Support block changed across client and dedicated tests")
        require(same.get("itemNbt") == observation.get("itemNbt"),
                "Item NBT changed across client and dedicated tests")
    return dict(schema="modporter.forge1122.content-pair.v1", namespace=namespace, artifact=sha(candidate),
                dedicated=dedicated, integrated=integrated)

def main():
    import argparse
    cli=argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--role",required=True,choices=("dedicated","integrated","paired"))
    for key in ("root","candidate","probe","output"):
        cli.add_argument("--"+key,type=Path,required=True)
    cli.add_argument("--manifest",type=Path)
    cli.add_argument("--dedicated-root",type=Path)
    cli.add_argument("--dedicated-probe",type=Path)
    cli.add_argument("--namespace",required=True)
    cli.add_argument("--session",required=True)
    cli.add_argument("--allow-empty-blocks",action="store_true")
    cli.add_argument("--allow-empty",action="store_true")
    args=cli.parse_args()
    if args.role in ("integrated","paired"):
        require(args.manifest is not None,"Independent registry expectation required")
        process = json.loads((args.root / "process.json").read_bytes())
        require(sha(args.manifest) == process["manifestSha256"], "Different registry expectation")
        inputs=(args.root,args.candidate,args.probe,args.namespace,args.session,json.loads(args.manifest.read_bytes()))
        if args.role == "paired":
            require(args.dedicated_root and args.dedicated_probe, "Missing independent dedicated evidence")
            result=verify_pair(*inputs,args.dedicated_root,args.dedicated_probe)
        else:
            result=verify_client(*inputs)
        result["manifestSha256"]=sha(args.manifest)
    else:
        process = json.loads((args.root / "process.json").read_bytes())
        check_plan(args.root, process, args.namespace, "dedicated", args.session)
        inputs_meta = json.loads((args.root / "inputs.json").read_bytes())
        sneak_placed = inputs_meta.get("sneakPlacedBlocks") or []
        support_blocks = inputs_meta.get("supportBlocks") or {}
        block_item_nbt = inputs_meta.get("blockItemNbt") or {}
        unplaceable_blocks = inputs_meta.get("unplaceableBlocks") or []
        result=verify_server(args.root,args.candidate,args.probe,args.namespace,args.session,
                             allow_empty_blocks=args.allow_empty_blocks or args.allow_empty,
                             sneak_placed=sneak_placed,support_blocks=support_blocks,block_item_nbt=block_item_nbt,
                             unplaceable_blocks=unplaceable_blocks)
    with args.output.open("x",encoding="utf-8") as output:
        json.dump(result,output,indent=2,sort_keys=True)
        output.write("\n")
    print(result["schema"],args.namespace,result["artifact"])

if __name__=="__main__":
    main()
