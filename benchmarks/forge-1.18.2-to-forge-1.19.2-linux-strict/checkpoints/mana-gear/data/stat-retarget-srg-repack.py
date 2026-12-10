"""Guarded data-only packaging step; read existing native SRG jar, emit only into a requested fresh file."""
import sys,zipfile,io,hashlib,json,copy
old,output=sys.argv[1:]; src=open(old,'rb').read()
assert hashlib.sha256(src).hexdigest()=='e9af987e63777091ed4b72b3b22c97ff57c51238c4b837483f3dcc83d0f1c343'
z=zipfile.ZipFile(io.BytesIO(src))
mods={f'data/managear/silentgear_materials/{n}.json':v for n,v in [('elementium',20),('manasteel',20),('terrasteel',26)]}
dst=io.BytesIO()
with zipfile.ZipFile(dst,'w') as o:
 for i in z.infolist():
  b=z.read(i)
  if i.filename in mods:
   v=mods[i.filename]; s=b.decode(); before=json.loads(s); d=before['stats']['main']
   assert d['enchantability']==v and 'enchantment_value' not in d and 'silentgems:chargeability' in d
   assert s.count('"enchantability"')==1
   t=s.replace('"enchantability"','"enchantment_value"')
   d['enchantment_value']=d.pop('enchantability')
   assert json.loads(t)==before
   b=t.encode()
  o.writestr(copy.copy(i),b)
out=dst.getvalue()
zz=zipfile.ZipFile(io.BytesIO(out))
assert zz.testzip() is None and z.namelist()==zz.namelist()
assert {name for name in z.namelist() if z.read(name)!=zz.read(name)}==set(mods)
print(hashlib.sha256(out).hexdigest(),len(out),'only data changed',sorted(mods))
if output!='--verify-in-memory':
 with open(output,'xb') as f:f.write(out)
