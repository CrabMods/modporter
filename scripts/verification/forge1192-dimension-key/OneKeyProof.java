import com.modporter.core.provenance.VerifiedJavaNativeSpans;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.*;
import com.modporter.rules.backport.Forge1192CertifiedDimensionKey;
import java.nio.file.*;
import java.util.*;

public class OneKeyProof {
 static List<Artifact> cp(Path list) throws Exception {
   return Files.readAllLines(list).stream().map(s->s.split(" ",2)).map(s->new Artifact(Path.of(s[1]),s[0])).toList();
 }
 static Result prove(Path project, List<Artifact> cp, List<Probe> probes)throws Exception {
   var owners=probes.stream().map(Probe::ownerBinaryName).distinct().map(s->new Owner(s,cp.get(0).sha256())).toList();
   return VerifiedJavaNativeSpans.prove(project,List.of(project.resolve("src/main/java")),cp,owners,probes);
 }
 public static void main(String[] a)throws Exception{
   Path p=Path.of(a[0]), before=p.resolve("before"), after=p.resolve("after"); String rel="src/main/java/probe/OneKey.java";
   String source="package probe;\nimport net.minecraft.core.registries.Registries;\nimport net.minecraft.resources.ResourceKey;\nimport net.minecraft.resources.ResourceLocation;\nimport net.minecraft.world.level.Level;\npublic class OneKey { public ResourceKey<Level> key(ResourceLocation id) { return ResourceKey.create(Registries.DIMENSION, id); } }\n";
   var d=Forge1192CertifiedDimensionKey.analyze(Forge1192CertifiedDimensionKey.Profile.PUBLISHER_1201_TO_FORGE_435_DIMENSION_KEY,rel,source).orElseThrow();
   var modern=cp(p.resolve("modern.cp")); var old=cp(p.resolve("old.cp"));
   for(Path dir:List.of(before,after))Files.createDirectories(dir.resolve(rel).getParent());
   Files.writeString(before.resolve(rel),source); Files.writeString(after.resolve(rel),d.stagedSourceForCompilerOnly());
   var from=prove(before,modern,d.originalQueries());
   var to=prove(after,old,d.targetQueries());
   var out=Forge1192CertifiedDimensionKey.releaseEdit(d,source,from,to).orElseThrow();
   if(!out.equals(d.stagedSourceForCompilerOnly()))throw new AssertionError("wrong staged output");
   for(var r:List.of(from,to))for(var x:r.proven())System.out.println("ACTUAL_CERTIFIED_KEY_SPAN "+x);
   if(Forge1192CertifiedDimensionKey.releaseEdit(d,source+"\n",from,to).isPresent())throw new AssertionError("tampered source");
   if(Forge1192CertifiedDimensionKey.releaseEdit(d,source,to,from).isPresent())throw new AssertionError("reversed API profile");
   if(Forge1192CertifiedDimensionKey.releaseEdit(d,source,from,prove(after,old,d.targetQueries().subList(0,1))).isPresent())throw new AssertionError("missing key proof");
   if(Forge1192CertifiedDimensionKey.analyze(Forge1192CertifiedDimensionKey.Profile.PUBLISHER_1201_TO_FORGE_435_DIMENSION_KEY,rel,source.replace("import net.minecraft.core.registries.Registries;","/*\nimport net.minecraft.core.registries.Registries;\n*/")).isPresent())throw new AssertionError("commented import");
   Files.writeString(after.resolve("src/main/java/probe/Unreviewed.java"),"package probe; class Unreviewed {}");
   if(Forge1192CertifiedDimensionKey.releaseEdit(d,source,from,prove(after,old,d.targetQueries())).isPresent())throw new AssertionError("extra staged input");
   var swapped=new ArrayList<>(modern);
   Collections.swap(swapped,1,2);
   if(Forge1192CertifiedDimensionKey.releaseEdit(d,source,prove(before,swapped,d.originalQueries()),to).isPresent())throw new AssertionError("different classpath profile");
   Files.writeString(p.resolve("certified-output.java.txt"),out);
   System.out.println("ACTUAL_CERTIFIED_ONE_KEY_BEFORE_AFTER_AND_SIX_NEGATIVES_PASS");
 }
}