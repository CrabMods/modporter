"""Verify the scoped source-to-constructor emission with the paired SDKs."""
import argparse
from hashlib import sha256
from pathlib import Path
import subprocess

parser = argparse.ArgumentParser()
parser.add_argument("jdk_bin", type=Path)
parser.add_argument("modern_tsv", type=Path)
parser.add_argument("target_tsv", type=Path)
parser.add_argument("fresh", type=Path)
args = parser.parse_args()
home = args.fresh.resolve()
home.mkdir()
source = Path(__file__).with_name("Placement.java.in").read_text(encoding="utf-8")
assert source.count("properties.get(), Direction.DOWN") == 1
projected = source.replace(
    "properties.get(), Direction.DOWN",
    "__mpStandingDirection1192(properties.get(), Direction.DOWN)",
)
assert projected.endswith("}\n")
projected = projected[:-2] + """    private static net.minecraft.world.item.Item.Properties __mpStandingDirection1192(
            net.minecraft.world.item.Item.Properties properties,
            net.minecraft.core.Direction originalDirection) {
        return properties;
    }
}
"""

def checked_cp(manifest, expected):
    actual=[]
    for row in manifest.read_text(encoding="utf-8").splitlines():
        digest, path = row.split("\t")
        p = Path(path)
        assert p.is_absolute() and p.is_file()
        with p.open("rb") as f:
            assert __import__("hashlib").file_digest(f, "sha256").hexdigest() == digest
        actual.append((digest,path))
    assert [x[0] for x in actual[:len(expected)]] == expected
    return ":".join(p for _,p in actual)

for label, profile, prefixes, java in (
    ("modern", args.modern_tsv, [
        "1df103854457e2babff912775f3ed8ab6f9a871c87ee5746cafacb14476215f1",
        "729f188c185e1915b4f70c80676ebdd9b4f24c5de6acc2dede21dd0136cbc287",
    ], source),
    ("target", args.target_tsv, [
        "17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b",
    ], projected),
):
    cp=checked_cp(profile,prefixes)
    run=home/label
    run.mkdir()
    fixture=run/"Placement.java"
    fixture.write_text(java, encoding="utf-8")
    cmd=[str(args.jdk_bin/"javac"),"-J-XX:+PerfDisableSharedMem",f"-J-Djava.io.tmpdir={home}",
         "-Xlint:all","-Werror","-proc:none","-cp",cp,"-d",str(run),str(fixture)]
    subprocess.run(cmd,check=True)
    raw=subprocess.check_output([str(args.jdk_bin/"javap"),"-J-XX:+PerfDisableSharedMem",
        "-p","-c","-cp",str(run)+":"+cp,"fixtures.Placement"])
    (run/"javap.raw").write_bytes(raw)
    result=raw.decode()
    blocks=[i for i, line in enumerate(result.splitlines()) if "IntFunction.apply:" in line]
    assert len(blocks)==2 and result.count("Supplier.get:")==1
    get=result.index("Supplier.get:")
    enum=result.index("Field net/minecraft/core/Direction.DOWN:")
    outer=result.index('StandingAndWallBlockItem."<init>":')
    assert result.rindex("IntFunction.apply:") < get < enum < outer
    ctor=result.split('StandingAndWallBlockItem."<init>":',1)[1].splitlines()[0]
    assert ("Lnet/minecraft/core/Direction;" in ctor) == (label == "modern")
    assert "__mpStandingDirection1192:" in result if label=="target" else "__mpStandingDirection1192:" not in result
    print(label,sha256(raw).hexdigest())
