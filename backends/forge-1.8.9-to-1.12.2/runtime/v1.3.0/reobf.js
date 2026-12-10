var Files=Java.type("java.nio.file.Files"), Paths=Java.type("java.nio.file.Paths"), ZIP=Java.type("java.util.zip.ZipFile"), JAR=Java.type("java.util.jar.JarOutputStream"), JE=Java.type("java.util.jar.JarEntry"), CR=Java.type("org.objectweb.asm.ClassReader"), CW=Java.type("org.objectweb.asm.ClassWriter"), REM=Java.type("org.objectweb.asm.commons.Remapper"), CV=Java.type("org.objectweb.asm.commons.ClassRemapper");
var mapF=Object.create(null),mapM=Object.create(null),src=Paths.get($ARG[0]), sdk=new ZIP($ARG[1]), mappings=Paths.get($ARG[2]), dst=Paths.get($ARG[3]), hierarchy=Object.create(null);
function key(o,n,d){return o+" "+n+" "+d;}
var current;
var ls=Files.readAllLines(mappings);
for each(var L0 in ls){var L=String(L0), a=L.trim().split(/\s+/), o,n,i;
 if (a[0]==="MD:"){i=a[1].lastIndexOf("/");mapM[key(a[1].slice(0,i),a[1].slice(i+1),a[2])]=a[3].slice(a[3].lastIndexOf("/")+1);}
 else if(a[0]==="FD:"){i=a[1].lastIndexOf("/");mapF[key(a[1].slice(0,i),a[1].slice(i+1),"")]=a[2].slice(a[2].lastIndexOf("/")+1);}
 else if(!/^\s/.test(L) && a.length===2 && a[0].indexOf("/")>=0)current=a[0];
 else if(/^\s/.test(L) && current && a.length===2) mapF[key(current,a[0],"")]=a[1];
 else if(/^\s/.test(L) && current && a.length===3 && a[1].charAt(0)==="(")mapM[key(current,a[0],a[1])]=a[2];
}
function parents(o){
 if(hierarchy[o]!==undefined)return hierarchy[o];
 var b=src.resolve(o+".class"), e=sdk.getEntry(o+".class"), r=null;
 if(Files.isRegularFile(b))r=new CR(Files.readAllBytes(b));
 else if(e!==null){var ist=sdk.getInputStream(e);try{r=new CR(ist);}finally{ist.close();}}
 var q=[];if(r!==null){if(r.getSuperName()!=null)q.push(String(r.getSuperName())); for each(var x in r.getInterfaces())q.push(String(x));}
 return hierarchy[o]=q;
}
function actual(map,o,n,d){
 var q=[String(o)],seen=Object.create(null);
 while(q.length){var p=q.shift();if(seen[p])continue;seen[p]=true;var r=map[key(p,n,d)];if(r!==undefined)return r;q=q.concat(parents(p));}
 return n;
}
var Mapper=Java.extend(REM,{mapMethodName:function(o,n,d){return actual(mapM,o,n,d);},mapFieldName:function(o,n,d){return actual(mapF,o,n,"");}});
var remap=new Mapper(), out=new JAR(Files.newOutputStream(dst)), paths=Files.walk(src);
try{var it=paths.iterator();while(it.hasNext()){var p=it.next(), n=String(src.relativize(p));if(!n.endsWith(".class"))continue;var cr=new CR(Files.readAllBytes(p)), cw=new CW(0);cr.accept(new CV(cw,remap),0);var e=new JE(n);e.setTime(315532800000);out.putNextEntry(e);out.write(cw.toByteArray());out.closeEntry();}}
finally{paths.close();out.close();sdk.close();}
