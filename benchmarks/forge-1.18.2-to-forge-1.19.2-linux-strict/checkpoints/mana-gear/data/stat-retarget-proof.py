import urllib.request,io,zipfile,hashlib,re,concurrent.futures,json,struct,difflib
pins=[('src','https://codeload.github.com/Partonetrain/managear/zip/ea7b1ffa1fe9c2c0f385d69b3aa29110452e8cb5','1d426d567b136df6e55415b078ce00457cc028c3b71df5e927f615a2dccb8ee8'),('old','https://mediafilez.forgecdn.net/files/3863/515/silent-gear-1.18.2-2.10.10.jar','e1cf00833001e3bcb70de9b600e1f418b2a7fbdee4e5abd99d794b60c7377cb5'),('new','https://cdn.modrinth.com/data/73mSSnCf/versions/4T9KJGkB/silent-gear-1.19.2-3.2.6.jar','7e78097245befff184412256721a918563e35c8ea85d4d3d834fd909d54615a1')]
def f(x):
 n,url,h=x; b=urllib.request.urlopen(url,timeout=18).read(15_000_001); assert hashlib.sha256(b).hexdigest()==h
 return n,zipfile.ZipFile(io.BytesIO(b))
with concurrent.futures.ThreadPoolExecutor() as e:z=dict(e.map(f,pins))
def string_literals(b):
 f=io.BytesIO(b); assert f.read(4)==b'\xca\xfe\xba\xbe'; f.read(4)
 u2=lambda:struct.unpack('>H',f.read(2))[0];count=u2();i=1;a=[None]*count;cs=[]
 while i<count:
  t=f.read(1)[0]
  if t==1:a[i]=f.read(u2()).decode('utf-8','replace')
  elif t==8:cs.append(u2())
  elif t in (7,16,19,20):f.read(2)
  elif t in (9,10,11,12,17,18,3,4):f.read(4)
  elif t in (5,6):f.read(8);i+=1
  elif t==15:f.read(3)
  else:raise ValueError(t)
  i+=1
 return {a[i] for i in cs}
on='net/silentchaos512/gear/api/stats/ItemStats.class'
o,n=[string_literals(z[x].read(on)) for x in ('old','new')]
assert {'enchantability','chargeability'}<=o and not {'enchantment_value','charging_value'}&o
assert {'enchantment_value','charging_value'}<=n and not {'enchantability','chargeability'}&n
for m,v in [('gold',22.0),('iron',14.0)]:
 f='data/silentgear/silentgear_materials/'+m+'.json'
 assert json.loads(z['old'].read(f))['stats']['main']['enchantability']==json.loads(z['new'].read(f))['stats']['main']['enchantment_value']==v
assert 'silentgems:chargeability' not in o|n
diff=''
for m,v in [('manasteel',20.0),('elementium',20.0),('terrasteel',26.0)]:
 name='src/main/resources/data/managear/silentgear_materials/'+m+'.json'
 path=next(x for x in z['src'].namelist() if x.endswith('/'+name))
 before=z['src'].read(path).decode()
 j=json.loads(before)
 print('STATS',m,{p:sorted(s) for p,s in j['stats'].items()})
 assert before.count('"enchantability"')==1 and '"enchantment_value"' not in before
 a=before.replace('"enchantability"','"enchantment_value"')
 expected=json.loads(before)
 charge=expected['stats']['main']['silentgems:chargeability']
 value=expected['stats']['main'].pop('enchantability')
 assert value==v and value==int(value)
 expected['stats']['main']['enchantment_value']=value
 assert json.loads(a)==expected and json.loads(a)['stats']['main']['silentgems:chargeability']==charge
 diff+=''.join(difflib.unified_diff(before.splitlines(True),a.splitlines(True),'a/'+name,'b/'+name))
print('PATCH_SHA256',hashlib.sha256(diff.encode()).hexdigest());print(diff,end='')
