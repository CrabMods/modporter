#!/usr/bin/env python3
"""Reconstruct a single named AABB class from the launcher-installed 47.3 publisher artifacts."""
import hashlib,re,subprocess,sys,zipfile
from pathlib import Path
if len(sys.argv)!=6:
 raise SystemExit("usage: derive-ordered-aabb-closure.py JDK_BIN FORGE473_INSTALL FART STOCK_SRG_TO_OFFICIAL_MAP FRESH_OUT")
jdk,install,fart,mapping,out=map(lambda p:Path(p).resolve(),sys.argv[1:])
def sha(p):
 with p.open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
lib=install/'libraries'
root=lib/'net/minecraftforge/forge/1.20.1-47.3.0'
patch=root/'forge-1.20.1-47.3.0-server.jar'
srg=lib/'net/minecraft/server/1.20.1-20230612.114412/server-1.20.1-20230612.114412-srg.jar'
for path,h in [
 (patch,'729f188c185e1915b4f70c80676ebdd9b4f24c5de6acc2dede21dd0136cbc287'),
 (srg,'cba463381db0c98d6da71ab879c8eee4e66146cb1af5449cf1525f159f56bba2'),
 (fart,'c459a06a0ff995c31335100c84fb018f12b392bb0574b5cf9e448b10f7cb3679'),
 (mapping,'9fde234239f3935d123001562044e0f1af40b9c4812d911b451cf95a96bbca06')
]:
 assert sha(path)==h,path
out.mkdir(mode=0o700)
name='net/minecraft/world/phys/AABB.class'
with zipfile.ZipFile(patch) as p, zipfile.ZipFile(srg) as s, zipfile.ZipFile(out/'source-phys-srg.jar','x',compression=zipfile.ZIP_DEFLATED) as archive:
 info=zipfile.ZipInfo(name,(1980,1,1,0,0,0));info.compress_type=zipfile.ZIP_DEFLATED
 archive.writestr(info,(p if name in p.namelist() else s).read(name))
assert sha(out/'source-phys-srg.jar')=='3b72f17c8db776e400d2d8dbc7f82da84596d4cfc5e655d60b8bb70e50c33925'
libraries=sorted(p for p in lib.rglob('*.jar') if p.is_file() and not re.search(r'(-slim|-unpacked|-extra|-installer|-sources|/server-1\.20\.1\.jar)',p.as_posix()))
assert patch in libraries and srg in libraries
dest=out/'source-phys-named.jar'
with (out/'native-remap.raw').open('xb') as log:
 subprocess.run([str(jdk/'java'),'-Xmx360m','-XX:+PerfDisableSharedMem','-Djava.io.tmpdir='+str(out),'-jar',str(fart),
    '--input',str(out/'source-phys-srg.jar'),'--output',str(dest),'--map',str(mapping),'--threads','1',
    *(v for p in libraries for v in ('--lib',str(p)))],cwd=out,stdout=log,stderr=subprocess.STDOUT,check=True,timeout=70)
assert sha(dest)=='a7f17ba752d4716ea884a061fc7f1b1727c1f04902ae9b810ffd1b04beaf7fc6'
print(sha(dest),dest)
