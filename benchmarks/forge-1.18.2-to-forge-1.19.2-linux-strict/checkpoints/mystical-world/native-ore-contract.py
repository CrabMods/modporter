"""Replay a Mystical World benchmark component, not a production migration rule.

Usage: python3 native-ore-contract.py --jdk /path/to/jdk-17 --sdk /path/to/the/pinned/mapped-forge.jar --classpath "$AUTHENTIC_FORGE_1192_LIBRARIES"
The classpath must be the 1.19.2 Forge/Mojang developer library list, not launcher dependencies from other Minecraft versions.
"""
import argparse, hashlib, io, os, pathlib, re, subprocess, tempfile, urllib.request, zipfile
parser = argparse.ArgumentParser()
parser.add_argument("--jdk", type=pathlib.Path, required=True)
parser.add_argument("--sdk", type=pathlib.Path, required=True)
parser.add_argument("--classpath", required=True)
a = parser.parse_args()
with a.sdk.open("rb") as f:
    assert hashlib.file_digest(f, "sha256").hexdigest() == "7a0f1e5fd0ae189c8c725091f7341cc0c954a5667fe2f8a46b81cb9857bf5c53"
url = "https://codeload.github.com/EpicSquid/MysticalWorld/zip/8dea774557babd7e13ba8d8ec519b8cc3c61805c"
with urllib.request.urlopen(url, timeout=20) as f:
    upstream = f.read(7_000_001)
assert len(upstream) <= 7_000_000 and hashlib.sha256(upstream).hexdigest() == "5761797eefccf40f765ae271f4552bced25a4cfec43d4044dc0e141abb324004"
with zipfile.ZipFile(io.BytesIO(upstream)) as z:
   names = [n for n in z.namelist() if n.endswith("/src/main/java/mysticmods/mysticalworld/world/DebugOreFeature.java")]
   assert len(names) == 1
   raw = z.read(names[0])
assert hashlib.sha256(raw).hexdigest() == "6e8a943650bb83dfa6d8bdd1a3f35cf9bc95df12053fd08fe74a24b9858fbf89"
s = raw.decode()
assert len(re.findall(r"\bRandom\b", s)) == 5
source = re.sub(r"\bRandom\b", "RandomSource", s.replace("java.util.Random", "net.minecraft.util.RandomSource"))
assert hashlib.sha256(source.encode()).hexdigest() == "e496e2a98bac5dea1cc57c21be627d508a36029b4960b70a31240dffe990c2e9"
method = source[source.index("  protected static boolean shouldSkipAirCheck"):].rsplit("\n}", 1)[0]
assert method.count("shouldSkipAirCheck") == 1
harness = '''package mysticmods.mysticalworld.world;
import java.util.Random;
import net.minecraft.util.RandomSource;
public class ExactOreChance {
 public static void main(String[] args) {
  int n = 0;
  float[] values = {-1,0,.0625f,.125f,.375f,.5f,.875f,Math.nextDown(1f),1,2};
  for (long seed = -16; seed < 16; seed++) {
   Random old = new Random(seed);
   RandomSource target = RandomSource.create(seed);
   for (int frame=0;frame<4;frame++) {
    for (float p : values) {
     boolean expected = p<=0 || p<1 && old.nextFloat()>=p;
     boolean actual = shouldSkipAirCheck(target,p);
     if (actual!=expected) throw new AssertionError(seed+":"+frame+":"+p);
     n++;
    }
    if (target.nextLong() != old.nextLong()) throw new AssertionError("RNG position "+seed);
   }
  }
  System.out.println("Exact authored DebugOreFeature candidate / real 1.19.2 RandomSource: "+n+" chance assertions + 128 exact RNG-state controls");
 }
'''
cp = str(a.sdk) + os.pathsep + a.classpath
with tempfile.TemporaryDirectory(prefix="mystical-ore-contract-") as folder:
    d = pathlib.Path(folder)
    src, fixture = d / "DebugOreFeature.java", d / "ExactOreChance.java"
    src.write_text(source)
    fixture.write_text(harness + method + "\n}\n")
    subprocess.run([a.jdk/"bin/javac", "-J-Xmx200m", "-J-XX:+UseSerialGC", "--release", "17", "-proc:none", "-d", d, "-classpath", cp, src, fixture], check=True)
    result = subprocess.run([a.jdk/"bin/javap", "-p", "-c", "-classpath", d, "mysticmods.mysticalworld.world.DebugOreFeature"], check=True, capture_output=True, text=True)
    assert "RandomSource.nextFloat:()F" in result.stdout
    subprocess.run([a.jdk/"bin/java", "-Xmx180m", "-XX:+UseSerialGC", "-cp", str(d)+os.pathsep+cp, "mysticmods.mysticalworld.world.ExactOreChance"], check=True)
