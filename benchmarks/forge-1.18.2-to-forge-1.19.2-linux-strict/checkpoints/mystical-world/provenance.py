"""Verify upstream Mystical World baselines. Downloaded binaries stay in memory."""
import concurrent.futures, hashlib, io, json, urllib.request, zipfile
AUTHOR = "https://codeload.github.com/EpicSquid/MysticalWorld/zip/"
PINS = {
    "old": (AUTHOR + "8ca03f2a922ab42ee90b63bf918dc92571c11841", "6f01b49463cfc797cf039ea20e6066d558028f2ce9ce32d3e6dcbe0a87829a48"),
    "target": (AUTHOR + "8dea774557babd7e13ba8d8ec519b8cc3c61805c", "5761797eefccf40f765ae271f4552bced25a4cfec43d4044dc0e141abb324004"),
    "release": ("https://mediafilez.forgecdn.net/files/4402/343/mysticalworld-1.18.2-0.4.8.29.jar", "073e496a29bda9cde1d9e574441dc996f6918b53a76a31a2c30fc6bae14b6c2f"),
}
def fetch(key):
    url, expected = PINS[key]
    with urllib.request.urlopen(url, timeout=20) as src:
        data = src.read(10_000_001)
    assert len(data) <= 10_000_000 and hashlib.sha256(data).hexdigest() == expected, key
    return key, zipfile.ZipFile(io.BytesIO(data))
with concurrent.futures.ThreadPoolExecutor() as pool:
    packs = dict(pool.map(fetch, PINS))
old, target, release = (packs[x] for x in ("old", "target", "release"))
def source_entries(archive):
    return {name.split("/", 1)[1]: name for name in archive.namelist() if not name.endswith("/")}
a, b = map(source_entries, (old, target))
def java(entries):
    return {n for n in entries if n.startswith("src/main/java/") and n.endswith(".java")}
def resource(entries, pref):
    out = {}
    for path, name in entries.items():
        if "/resources/" + pref in path:
            rel = path.split("/resources/", 1)[1]
            assert rel not in out, rel
            out[rel] = name
    return out
j = java(a)
assert len(j) == 177 and j == java(b)
assert all(old.read(a[n]) == target.read(b[n]) for n in j)
assert all(n.removeprefix("src/main/java/").removesuffix(".java") + ".class" in release.NameToInfo for n in j)
print("177 exact author Java paths match across refs and all are represented in the published 1.18.2 JAR.")
for pref, count in (("assets/", 1361), ("data/", 1593)):
    aa, bb = resource(a, pref), resource(b, pref)
    assert len(aa) == count and aa.keys() == bb.keys()
    exact = semantic = 0
    for name in sorted(aa):
        x, y, c = old.read(aa[name]), target.read(bb[name]), release.read(name)
        assert x == y, name
        if x == c:
            exact += 1
        else:
            assert name.endswith(".json") and json.loads(x) == json.loads(c), name
            semantic += 1
    print(f"{pref}: {exact} exact binaries and {semantic} semantic JSON matches, {count} total.")
print("This confirms source/resource provenance, not a byte-for-byte original Java build or target native acceptance.")
