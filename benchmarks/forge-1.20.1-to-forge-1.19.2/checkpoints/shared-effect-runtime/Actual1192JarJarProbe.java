import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.io.*;
import java.util.*;
import java.util.zip.*;
import net.minecraftforge.jarjar.selection.JarSelector;
class Actual1192JarJarProbe {
 record Jar(String identity, byte[] zip) {}
 static byte[] pack(Map<String,byte[]> rows)throws Exception{
  var out=new ByteArrayOutputStream();try(var z=new ZipOutputStream(out)){
   for(var q:new TreeMap<>(rows).entrySet()){var e=new ZipEntry(q.getKey());e.setTime(315532800000L);z.putNextEntry(e);z.write(q.getValue());z.closeEntry();}
  }return out.toByteArray();
 }
 static Optional<byte[]> get(Jar j,Path child){
  try(var z=new ZipInputStream(new ByteArrayInputStream(j.zip))){
   for(ZipEntry e;(e=z.getNextEntry())!=null;)if(e.getName().equals(child.toString()))return Optional.of(z.readAllBytes());
   return Optional.empty();
  }catch(IOException ex){throw new UncheckedIOException(ex);}
 }
 static final String nested="META-INF/jarjar/modporter-effect-runtime-forge1192.jar";
 static Jar consumer(String name,String ver,byte[] canonical)throws Exception{
  var meta="{\"jars\":[{\"identifier\":{\"group\":\"com.modporter.compat\",\"artifact\":\"effect-runtime-forge1192\"},\"version\":{\"range\":\"["+ver+"]\",\"artifactVersion\":\""+ver+"\"},\"path\":\""+nested+"\"}]}";
  return new Jar(name,pack(Map.of("META-INF/jarjar/metadata.json",meta.getBytes(StandardCharsets.UTF_8),nested,canonical)));
 }
 static List<Jar> select(Jar... input){
  return JarSelector.detectAndSelect(List.of(input),
   (jar, path)->get(jar,path).map(ByteArrayInputStream::new),
   (jar, path)->get(jar,path).map(child->new Jar(path.toString(),child)),
   Jar::identity,
   failure->new IllegalStateException(failure.toString()));
 }
 static void one(byte[] runtime,Jar... sources){
  var all=select(sources);
  if(all.size()!=1 || !Arrays.equals(all.get(0).zip,runtime))throw new AssertionError(all);
 }
 public static void main(String[] args)throws Exception{
  var first=pack(Map.of("fixture-release.txt",new byte[]{1,0,0}));
  var second=pack(Map.of("fixture-release.txt",new byte[]{2,0,0}));
  var aa=consumer("consumer-amber","1.0.0",first);
  var bb=consumer("consumer-cobalt","1.0.0",first);
  one(first,aa);one(first,bb);one(first,aa,bb);one(first,bb,aa);
  System.out.println("NATIVE_FORGE_1192_JARJAR_SELECT_A_B_AND_BOTH_CANONICAL_ONCE");
  var cc=consumer("consumer-cobalt-incompatible","2.0.0",second);
  try { select(aa,cc); throw new AssertionError("incompatible selected"); }
  catch(IllegalStateException ex) {
   if(!ex.getMessage().contains("VERSION_RESOLUTION_FAILED")||!ex.getMessage().contains("effect-runtime-forge1192"))throw ex;
   System.out.println("NATIVE_FORGE_1192_JARJAR_INCOMPATIBLE_EXPLICIT "+ex.getMessage());
  }
  var bad=consumer("consumer-cobalt-same-version-different-bytes","1.0.0",second);
  var high=select(aa,bad);
  if(high.size()!=1)throw new AssertionError(high);
  System.out.println("NATIVE_FORGE_1192_JARJAR_SAME_VERSION_CONFLICT_REQUIRES_PRODUCER_DIGEST_GATE");
 }
}
