import urllib.request, concurrent.futures, io, zipfile, hashlib,re,struct,collections
urls={'src':('https://codeload.github.com/illusivesoulworks/constructsarmory/zip/509d429fa367eee2bdcf288cf68e6f4726dfde31','43185fa72bb7a78744ccdae490c0bf1739a61eeff178a32b67a712c58c35f28b'),'tcon':('https://edge.forgecdn.net/files/5748/362/TConstruct-1.18.2-3.7.2.167.jar','f3ee9421fc214dcfd863b304fd09e9ad09b21e12f75a80b2133063972e23e6bd'),'mantle':('https://edge.forgecdn.net/files/5979/027/Mantle-1.18.2-1.9.54.jar','6d3845b4a835c19552ea7052ea26570c8c92d70b29451c35978b2f48cca156e2'),'original':('https://edge.forgecdn.net/files/3861/380/constructsarmory-forge-2.0.0-alpha.2%2B1.16.5.jar','172dc1d22b6833187339ae6c431200c482fa7ea8c658be8b52eb1ba5d9f17969')}
def pin(args):
 k,(url,h)=args
 with urllib.request.urlopen(url,timeout=20) as f:b=f.read(30_000_000)
 assert hashlib.sha256(b).hexdigest()==h,(k,hashlib.sha256(b).hexdigest())
 return k,zipfile.ZipFile(io.BytesIO(b))
def classinfo(data):
 f=io.BytesIO(data); assert f.read(4)==b'\xca\xfe\xba\xbe'
 u1=lambda:f.read(1)[0]
 u2=lambda:struct.unpack('>H',f.read(2))[0]
 u4=lambda:struct.unpack('>I',f.read(4))[0]
 minor,major=u2(),u2(); c=[None]*u2(); i=1
 while i<len(c):
  t=u1()
  if t==1:c[i]=f.read(u2()).decode('utf8','replace')
  elif t in (7,8,16,19,20):c[i]=u2()
  elif t in (9,10,11,12,17,18):c[i]=(t,u2(),u2())
  elif t in (3,4):f.read(4)
  elif t in (5,6):f.read(8);i+=1
  elif t==15:f.read(3)
  else:raise ValueError(t)
  i+=1
 flags,this,parent=u2(),u2(),u2()
 hierarchy=[c[c[p]] for p in [parent]+[u2() for _ in range(u2())] if p]
 def fields():
  a=[]
  for _ in range(u2()):
   acc,name,desc=u2(),c[u2()],c[u2()]; a.append((acc,name,desc))
   for __ in range(u2()): u2();f.seek(u4(),1)
  return a
 attrs=fields();methods=fields()
 refs={(tag,c[c[o]],c[c[p][1]],c[c[p][2]]) for e in c if isinstance(e,tuple) and len(e)==3 for tag,o,p in [e] if tag in (9,10,11)}
 return major,hierarchy,attrs,methods,refs
with concurrent.futures.ThreadPoolExecutor() as ex:z=dict(ex.map(pin,urls.items()))
orig=z['original']; t=z['tcon']

def code_methods(raw):
 f=io.BytesIO(raw); assert f.read(4)==b'\xca\xfe\xba\xbe'; f.read(4)
 u1=lambda:f.read(1)[0]
 u2=lambda:struct.unpack('>H',f.read(2))[0]
 u4=lambda:struct.unpack('>I',f.read(4))[0]
 c=[None]*u2()
 i=1
 while i<len(c):
  t=u1()
  if t==1:c[i]=f.read(u2()).decode('utf8','replace')
  elif t in (7,8,16,19,20):c[i]=u2()
  elif t in (9,10,11,12,17,18):c[i]=(t,u2(),u2())
  elif t in (3,4):f.read(4)
  elif t in (5,6):f.read(8);i+=1
  elif t==15:f.read(3)
  else:raise ValueError(t)
  i+=1
 def ref(i):
  if not isinstance(c[i],tuple):return c[c[i]] if isinstance(c[i],int) else c[i]
  _,o,p=c[i]; return (c[c[o]],c[c[p][1]],c[c[p][2]])
 f.read(6); f.read(2*u2())
 def members(want):
  out={}
  for _ in range(u2()):
   access,name,desc=u2(),c[u2()],c[u2()]
   for __ in range(u2()):
    attr,n=c[u2()],u4()
    b=f.read(n)
    if want and attr=='Code':
     ln=struct.unpack('>I',b[4:8])[0]
     out[name,desc]=list(trace(b[8:8+ln],ref))
  return out
 members(False);return members(True)
lengths={**dict.fromkeys([16,18,*range(21,26),*range(54,59),169,188],2),**dict.fromkeys([17,19,20,132,*range(153,169),*range(178,185),187,189,192,193,198,199],3),185:5,186:5,197:4,200:5,201:5}
def trace(code,ref):
 i=0
 while i<len(code):
  op=code[i]
  if 2<=op<=8:yield(i,hex(op),op-3)
  if op in (18,19):
   j=code[i+1] if op==18 else int.from_bytes(code[i+1:i+3],'big')
   try: v=ref(j); yield (i,hex(op),v)
   except (IndexError,TypeError,ValueError): pass
  if op in range(178,186):
   yield (i,hex(op),ref(int.from_bytes(code[i+1:i+3],'big')))
  if op in range(153,168) or op in (198,199):
   yield (i,hex(op),i+int.from_bytes(code[i+1:i+3],'big',signed=True))
  if op in (170,171):
   b=(i+4)&~3
   if op==170:
    lo,hi=struct.unpack_from('>ii',code,b+4);i=b+12+4*(hi-lo+1)
   else:i=b+8+8*struct.unpack_from('>i',code,b+4)[0]
  elif op==196:i+=6 if code[i+1]==132 else 4
  else:i+=lengths.get(op,1)
 assert i==len(code)
def sample(jar,suffix,method,marker=None):
 path=next(x for x in jar.namelist() if x.endswith('/'+suffix+'.class'))
 all=code_methods(jar.read(path))
 selected={(n,d):[v for v in ops if isinstance(v[-1],int) or v[0] in (138,139,140,141) or any(q in v[-1][1] for q in ('Iterator','get','has','next','size','add','is','onUpdate','Tag'))] for (n,d),ops in all.items() if n==method and (marker is None or marker in d)}
 for d,seq in selected.items():
  print('METHOD',suffix,d)
  for op in seq:print(op)
 assert len(selected)==1,(suffix,len(selected))
 return next(iter(selected.values()))
def decoder(suff):
 path=next(p for p in t.namelist() if p.endswith('/'+suff+'.class'))
 return next(ops for (n,d),ops in code_methods(t.read(path)).items() if n=='fromJson')
part=decoder('PartRecipe$Serializer')
tool=decoder('ToolBuildingRecipeSerializer')
a={i:v for i,_,v in part}; b={i:v for i,_,v in tool}
assert a[25]=='pattern_item'
assert a[30]==47
assert a[47]==('slimeknights/tconstruct/common/TinkerTags$Items','DEFAULT_PATTERNS','Lnet/minecraft/tags/TagKey;')
assert b[28]=='result_count' and b[30]==1 and b[31][0]=='net/minecraft/util/GsonHelper' and b[31][-1]=='(Lcom/google/gson/JsonObject;Ljava/lang/String;I)I'
assert b[70][1]=='isMultipart' and b[73]==96
import json
for p in t.namelist():
 if p.startswith('data/tconstruct/tags/items/') and 'pattern' in p and p.endswith('.json'):print('TARGET_PATTERN_TAG',p,json.loads(t.read(p)))
print('PASS actual compiler bytecode defaults: missing pattern_item uses DEFAULT_PATTERNS; missing result_count uses 1; native multipart guard stays active')
