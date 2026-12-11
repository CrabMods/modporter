"""Test ordinary selected CLI. Usage: test_named_chest_ordinary.py JAVA CP_FILE ORIGINAL_BUILD NEW_DIR [cases...]"""
import hashlib,json,os,shutil,subprocess,sys
from pathlib import Path

java,classpath_file,build,work=map(Path,sys.argv[1:5])
work.mkdir(mode=0o700)
def dig(b):return hashlib.sha256(b).hexdigest()
def scan(p):return {f.relative_to(p).as_posix():dig(f.read_bytes()) for f in p.rglob("*") if f.is_file()}
cp=classpath_file.read_text().strip()
assert cp and "\n" not in cp
env={k:v for k,v in os.environ.items() if not k.startswith("MODPORTER_") and k not in {"JAVA_TOOL_OPTIONS","JDK_JAVA_OPTIONS","_JAVA_OPTIONS","CLASSPATH"}}
# Test-only static scopes. These do not ship, activate or certify a game runtime.
def encoded(value):return json.dumps(value,sort_keys=True,separators=(",",":")).encode()
root=encoded(dict(type="minecraft:chest",random_sequence="probe:main",pools=[
    dict(name="main",rolls=3,entries=[dict(type="minecraft:loot_table",name="probe:chests/leaf")])]))
leaf=encoded(dict(type="minecraft:chest",random_sequence="probe:nested",pools=[
    dict(name="leaf",rolls=1,entries=[dict(type="minecraft:item",name="minecraft:apple",functions=[
        dict(function="minecraft:set_count",count=dict(type="minecraft:uniform",min=1,max=6))])])]))

def run(label,ns,one,two,fail=None,manifest=True,port=False,digest_override=None,missing_leaf=False,dry=False,shadow=False,unknown=False):
    if len(sys.argv)>5 and label not in sys.argv[5:]:return
    source=work/label
    asset=source/f"src/main/resources/data/{ns}/loot_tables/chests"
    asset.mkdir(parents=True)
    for name in ("build.gradle","gradle.properties"):shutil.copyfile(build/name,source/name)
    shutil.copytree(build/"gradle",source/"gradle")
    (asset/"main.json").write_bytes(one);(asset/"leaf.json").write_bytes(two)
    if shadow:
        actual=work/(label+"-external-leaf.json");actual.write_bytes(two)
        (asset/"leaf.json").unlink()
        (asset/"leaf.json").symlink_to(actual)
    before=scan(source)
    mp=work/(label+".tsv")
    records=["profile\tPUBLISHER_1201_TO_FORGE_435_NAMED_CHEST_ANALYSIS_ONLY",
      "table\t"+(digest_override or dig(one))+"\t"+ns+":chests/main",
      "root\t"+ns+":chests/main"]
    if not missing_leaf:records.append("table\t"+dig(two)+"\t"+ns+":chests/leaf")
    if unknown:records.append("evidence\tunknown")
    mp.write_text("\n".join(records)+"\n")
    option=["port" if port else "analyze","--src",str(source),"--experimental","--from","forge@1.20.1","--to","forge@1.19.2"]
    report=work/(label+".rules.json"); dst=work/(label+"-MUST_NOT_BE_COPIED")
    if port:option+=["--out",str(dst),"--offline","--no-resolve-deps"]
    if dry:option+=["--dry-run"]
    if manifest:option+=["--route-rule-inputs",str(mp)]
    command=[str(java),"-cp",cp,"com.modporter.cli.MainKt",*option,"--rule-report",str(report)]
    proc=subprocess.run(command,capture_output=True,env=env,timeout=55)
    raw=proc.stdout+proc.stderr; (work/(label+".raw")).write_bytes(raw)
    assert scan(source)==before and not dst.exists()
    summary="No writes"
    if fail:
        assert proc.returncode==1 and fail.encode() in raw and not report.exists(),raw.decode()
    else:
        assert proc.returncode==0 and report.is_file(),raw.decode()
        tree=json.loads(report.read_text())
        def walk(node):
            if isinstance(node,dict):
                if node.get("ruleId")=="forge1192-reviewed-named-chest-intake":yield node
                for n in node.values():yield from walk(n)
            if isinstance(node,list):
                for n in node:yield from walk(n)
        hits=list(walk(tree))
        if manifest:
            assert len(hits)==1 and hits[0]["accepted"]==2 and hits[0]["changes"]==0,hits
        else:assert not hits,hits
        summary=str(hits)
    print(label,proc.returncode,dig(raw),summary)

run("static-named-chest-form","probe",root,leaf)
run("same-shape-independent-namespace","amber",root.replace(b"probe:",b"amber:"),leaf.replace(b"probe:",b"amber:"))
run("same-source-default","probe",root,leaf,manifest=False)
run("same-source-dry","probe",root,leaf,port=True,dry=True)
run("apply-before-copy","probe",root,leaf,port=True,fail="analysis-only and cannot Port")
run("stale","probe",root,leaf,digest_override="0"*64,fail="Reviewed loot bytes changed")
run("nested-omission","probe",root,leaf,missing_leaf=True,fail="Missing reviewed nested loot")
run("cycle","probe",root.replace(b"probe:chests/leaf",b"probe:chests/main"),leaf,fail="Cycles are not in")
run("duplicate-json","probe",root.replace(b'"random_sequence":',b'"random_sequence":"probe:alien","random_sequence":'),leaf,fail="Duplicate or excessive reviewed JSON key")
run("foreign-role","probe",root.replace(b'"minecraft:chest"',b'"minecraft:block"'),leaf,fail="Unexpected non-chest loot role")
run("noncanonical-named","probe",root.replace(b'"probe:main"',b'"main"'),leaf,fail="Noncanonical reviewed resource ID")

run("unknown-record","probe",root,leaf,unknown=True,fail="Unsupported analysis record")
run("shadowed-leaf","probe",root,leaf,shadow=True,fail="Not a physical bounded reviewed loot")
