// Repair the two javac-facing inner-name entries in a temporary copy of the verified named SDK.
var Files=Java.type("java.nio.file.Files"), Paths=Java.type("java.nio.file.Paths");
var ZipFile=Java.type("java.util.zip.ZipFile"), ZipOut=Java.type("java.util.zip.ZipOutputStream");
var Entry=Java.type("java.util.zip.ZipEntry"), Reader=Java.type("org.objectweb.asm.ClassReader");
var Writer=Java.type("org.objectweb.asm.ClassWriter"), ClassNode=Java.type("org.objectweb.asm.tree.ClassNode");
var Opcodes=Java.type("org.objectweb.asm.Opcodes");
var owner="net/minecraft/util/math/RayTraceResult", nested=owner+"$Type";
var sdk=new ZipFile($ARG[0]), output=new ZipOut(Files.newOutputStream(Paths.get($ARG[1])));
try{
 for each(var classname in [owner,nested]){
   var name=classname+".class", entry=sdk.getEntry(name);
   if(entry===null)throw new Error("Missing verified ray class "+name);
   var input=sdk.getInputStream(entry), reader;
   try {reader=new Reader(input);} finally {input.close();}
   var node=new ClassNode(Opcodes.ASM5);
   reader.accept(node,0);
   for each(var member in node.innerClasses){
     if(String(member.name)===nested && String(member.outerName)===owner)member.innerName="Type";
   }
   var writer=new Writer(0);
   node.accept(writer);
   output.putNextEntry(new Entry(name));output.write(writer.toByteArray());output.closeEntry();
 }
} finally {output.close();sdk.close();}
