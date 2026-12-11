var File=Java.type("java.io.File"), System=Java.type("java.lang.System");
var Zip=Java.type("java.util.zip.ZipFile"), IO=Java.type("org.apache.commons.io.IOUtils");
var Reader=Java.type("org.objectweb.asm.ClassReader"), Writer=Java.type("org.objectweb.asm.ClassWriter");
var Remapper=Java.type("org.objectweb.asm.commons.Remapper"), ClassRemapper=Java.type("org.objectweb.asm.commons.ClassRemapper");
var Patcher=Java.type("net.minecraftforge.fml.common.patcher.ClassPatchManager");
var NativeRemap=Java.type("net.minecraftforge.fml.common.asm.transformers.deobf.FMLDeobfuscatingRemapper");
var Adapter=Java.type("net.minecraftforge.fml.common.asm.transformers.deobf.FMLRemappingAdapter");
var Launch=Java.type("net.minecraft.launchwrapper.LaunchClassLoader");
var side=String(System.getenv("MODPORTER_FORGE1122_NAMED_SIDE") || "SERVER");
if(side!=="SERVER" && side!=="CLIENT") throw new Error("Expected explicit named SDK side SERVER or CLIENT");
var stockKey=side==="CLIENT"?"MODPORTER_MINECRAFT1122_CLIENT":"MODPORTER_MINECRAFT1122_SERVER";
var forgeFile=new File(System.getenv("MODPORTER_FORGE1122_UNIVERSAL")), stockFile=new File(System.getenv(stockKey)), snapshotFile=new File(System.getenv("MODPORTER_MCP1122_SNAPSHOT"));
var forge=new Zip(forgeFile), stock=new Zip(stockFile), snapshot=new Zip(snapshotFile);
var maps=Object.create(null);
for each(var n in ["methods.csv","fields.csv"]){
 var rd=new (Java.type("java.io.BufferedReader"))(new (Java.type("java.io.InputStreamReader"))(snapshot.getInputStream(snapshot.getEntry(n)),"UTF-8"));
 var line;
 while((line=rd.readLine())!==null){
  var arr=String(line).split(",");
  if(arr.length>1 && /^(func_|field_)/.test(arr[0])) maps[arr[0]]=arr[1];
 }
}
if(maps["func_180494_b"]!=="getBiome") throw new Error("MCP parse "+Object.keys(maps).length);
var SrgToMcp=Java.extend(Remapper,{
 mapMethodName:function(owner,name,descriptor){return maps[name]||name;},
 mapFieldName:function(owner,name,descriptor){return maps[name]||name;}
});
var second=new SrgToMcp();
var urls=Java.to([stockFile.toURI().toURL(),forgeFile.toURI().toURL()],"java.net.URL[]");
var loader=new Launch(urls);
Patcher.INSTANCE.setup(Java.type("net.minecraftforge.fml.relauncher.Side").valueOf(side));
NativeRemap.INSTANCE.setup(new File("."),loader,"/deobfuscation_data-1.12.2.lzma");
var map=NativeRemap.INSTANCE, patch=Patcher.INSTANCE;
var index=Object.create(null);
for each(var obf in map.getObfedClasses()){
 var obf=String(obf);
 if(stock.getEntry(obf+".class")!==null){
  var srg=String(map.map(obf));
  index[srg.replace(/\//g,".")]=[stock,obf,true];
 }
}
var names=forge.entries();
while(names.hasMoreElements()){
 var n=String(names.nextElement().getName());
 if(n.endsWith(".class")&&n.indexOf("net/minecraftforge/")===0){
  index[n.slice(0,-6).replace(/\//g,".")]=[forge,n.slice(0,-6),false];
 }
}
var cache=Object.create(null);
function named(name){
 if(cache[name]) return cache[name];
 var entry=index[name];
 if(!entry) return null;
 var source=entry[0].getInputStream(entry[0].getEntry(entry[1]+".class"));
 var input=IO.toByteArray(source);source.close();
 if(entry[2])input=patch.applyPatch(entry[1].replace(/\//g,"."),name,input);
 var firstReader=new Reader(input),firstWriter=new Writer(0);
 firstReader.accept(new Adapter(firstWriter),Reader.EXPAND_FRAMES);
 var srged=firstWriter.toByteArray();
 var c=new Reader(srged),w=new Writer(0);
 c.accept(new ClassRemapper(w,second),0);
 var result=w.toByteArray();
 if(String(new Reader(result).getClassName()).replace(/\//g,".")!==name)throw new Error("Unexpected remap name "+name);
 cache[name]=result;return result;
}
var O=Java.type("org.objectweb.asm.Opcodes");
var VNode=Java.type("org.objectweb.asm.tree.ClassNode");
for each(var test in ["net.minecraft.world.World","net.minecraft.world.biome.Biome","net.minecraftforge.fml.common.IWorldGenerator"]){
 var bytes=named(test);var node=new VNode();
 new Reader(bytes).accept(node,Reader.SKIP_CODE);
 var names=[];
 for each(var method in node.methods)if(/Biome|generate/.test(method.name)||String(method.desc)==='(Lnet/minecraft/util/math/BlockPos;)Lnet/minecraft/world/biome/Biome;') names.push(method.name+method.desc);
 print("STOCK_NAMED_NATIVE "+test+" bytes="+bytes.length+" "+names.join(" "));
}

var exportPath=System.getenv("MODPORTER_FORGE1122_NAMED_EXPORT");
var digestOnly=String(System.getenv("MODPORTER_FORGE1122_NAMED_DIGEST_ONLY") || "false");
if(digestOnly!=="true" && digestOnly!=="false") throw new Error("Expected digest-only true or false");
var exportFile=exportPath!==null && exportPath.length()>0;
if(exportFile && digestOnly==="true") throw new Error("Choose export file or digest-only, not both");
if(exportFile || digestOnly==="true"){
 var Files=Java.type("java.nio.file.Files"), FileOpen=Java.type("java.nio.file.StandardOpenOption");
 var ZipOut=Java.type("java.util.zip.ZipOutputStream"), ZipEntry=Java.type("java.util.zip.ZipEntry");
 var file=null, digest=null, sink;
 if(exportFile){
   file=new File(exportPath);
   if(file.exists()) throw new Error("Refuse to overwrite "+file);
   sink=Files.newOutputStream(file.toPath(),FileOpen.CREATE_NEW,FileOpen.WRITE);
 } else {
   var Output=Java.type("java.io.OutputStream");
   var NullOutput=Java.extend(Output,{write:function(){}});
   digest=Java.type("java.security.MessageDigest").getInstance("SHA-256");
   sink=new (Java.type("java.security.DigestOutputStream"))(new NullOutput(),digest);
 }
 var zout=new ZipOut(sink);
 var count=0;
 try {
  var candidates=Object.keys(index).sort();
  for each(var key in candidates){
   var data=named(key);
   var entry=new ZipEntry(key.replace(/\./g,"/")+".class");
   entry.setTime(0);
   zout.putNextEntry(entry);zout.write(data);zout.closeEntry();count++;
  }
 } finally {zout.close();}
 if(digest===null) print("STOCK_NAMED_EXPORT classes="+count+" "+file);
 else {
   var hex="";
   for each(var oct in digest.digest()) hex+=("0"+(oct&255).toString(16)).slice(-2);
   print("STOCK_NAMED_DIGEST side="+side+" classes="+count+" sha256="+hex);
 }
}
