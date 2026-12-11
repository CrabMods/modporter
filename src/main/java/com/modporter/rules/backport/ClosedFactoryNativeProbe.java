package com.modporter.rules.backport;

import com.modporter.core.provenance.VerifiedJavaNativeSpans;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.*;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import javax.tools.*;

/** Measure only the closed projector's exact source and target, not all Java using the same names. */
public final class ClosedFactoryNativeProbe {
 private static final String RG="net.minecraft.core.Registry", ACCESS="net.minecraft.core.RegistryAccess",
  CON=ACCESS+"$ImmutableRegistryAccess", OWNER="net.minecraft.core.registries.Registries",
  HOLDER="net.minecraft.core.HolderLookup$Provider", SETTINGS="net.minecraft.world.level.biome.BiomeGenerationSettings",
  RUN="com.modporter.compat.forge1192.worldgen.ScopedBiomeLookup1192",
  ADAPTER="com.modporter.compat.forge1192.worldgen.ScopedBiomeSettings1192",
  KEY="net.minecraft.resources.ResourceKey", FEATURE="net.minecraft.world.level.levelgen.placement.PlacedFeature",
  CARVER="net.minecraft.world.level.levelgen.carver.ConfiguredWorldCarver",
  STAGE="net.minecraft.world.level.levelgen.GenerationStep";
 private ClosedFactoryNativeProbe(){}
 private static String hash(byte[] bytes)throws Exception {
  return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
 }
 private static void demand(boolean flag,String reason){if(!flag)throw new IllegalArgumentException(reason);}

 public static int certify(Path root, String path, List<Artifact> libs, Path bridge, boolean target)throws Exception{
  var raw=Files.readAllBytes(root.resolve(path));String content=new String(raw,StandardCharsets.UTF_8),digest=hash(raw);
  var owners=new ArrayList<Owner>();var cp=new ArrayList<>(libs);
  var names=new ArrayList<>(List.of(CON,RG,ACCESS,KEY,SETTINGS,SETTINGS+"$Builder",FEATURE,CARVER,
      STAGE+"$Decoration",STAGE+"$Carving"));
  if(!target)names.addAll(List.of(OWNER,HOLDER,SETTINGS+"$PlainBuilder"));
  names.forEach(x->owners.add(new Owner(x,cp.get(0).sha256())));
  if(target) {
    String pin=hash(Files.readAllBytes(bridge));cp.add(new Artifact(bridge,pin));
    for(String name:List.of(RUN,RUN+"$Inputs",ADAPTER))owners.add(new Owner(name,pin));
  }

  var tools=ToolProvider.getSystemJavaCompiler();
  demand(tools!=null,"JDK required for reviewed biome proof");
  var source=new SimpleJavaFileObject(URI.create("string:///"+path),JavaFileObject.Kind.SOURCE){
    @Override public CharSequence getCharContent(boolean ignoreEncodingErrors){return content;}
  };
  var errors=new DiagnosticCollector<JavaFileObject>();
  var requested=new ArrayList<Probe>();
  var nominal=new HashMap<Probe,String>();
  try(var manager=tools.getStandardFileManager(errors,null,StandardCharsets.UTF_8)){
    var task=(JavacTask)tools.getTask(null,manager,errors,List.of("-proc:none","--release","17"),null,List.of(source));
    var unit=task.parse().iterator().next();
    demand(errors.getDiagnostics().stream().noneMatch(d->d.getKind()==Diagnostic.Kind.ERROR),"Unparsed biome source");
    var positions=Trees.instance(task).getSourcePositions();
    new TreeScanner<Void,Void>() {
      int begin(Tree t){return Math.toIntExact(positions.getStartPosition(unit,t));}
      int end(Tree t){return Math.toIntExact(positions.getEndPosition(unit,t));}
      String text(Tree t){return content.substring(begin(t),end(t));}
      void method(MemberSelectTree name,String owner,List<String> params,boolean stat){
        var member=name.getIdentifier().toString();
        requested.add(stat?Probe.qualifiedStatic(path,digest,begin(name),text(name),owner,member,params):
          new Probe(path,digest,begin(name),end(name),text(name),owner,member,true,false,params));
      }
      Probe field(MemberSelectTree name,String owner) {
        var p=Probe.qualifiedStaticField(path,digest,begin(name),text(name),owner,name.getIdentifier().toString());
        requested.add(p);return p;
      }
      @Override public Void visitNewClass(NewClassTree node,Void unused) {
        String s=node.getIdentifier().toString();
        if(s.equals("RegistryAccess.ImmutableRegistryAccess"))
          requested.add(Probe.constructor(path,digest,begin(node),text(node),CON,List.of("java.util.Map")));
        if(!target && s.equals("BiomeGenerationSettings.Builder"))
          requested.add(Probe.constructor(path,digest,begin(node),text(node),SETTINGS+"$Builder",
              List.of("net.minecraft.core.HolderGetter","net.minecraft.core.HolderGetter")));
        return super.visitNewClass(node,unused);
      }
      @Override public Void visitMemberSelect(MemberSelectTree node,Void unused) {
        String owner=target?RG:OWNER,suffix=target?"_REGISTRY":"";
        String member=node.getIdentifier().toString();
        if(node.getExpression().toString().equals(owner)&&
           (member.equals("PLACED_FEATURE"+suffix)||member.equals("CONFIGURED_CARVER"+suffix))){
          String element=member.startsWith("PLACED")?FEATURE:CARVER+"<?>";
          nominal.put(field(node,owner),KEY+"<"+RG+"<"+element+">>");
        }
        return super.visitMemberSelect(node,unused);
      }
      @Override public Void visitMethodInvocation(MethodInvocationTree node,Void unused) {
        if(node.getMethodSelect() instanceof MemberSelectTree select) {
          var called=select.getIdentifier().toString();
          switch(called) {
            case "lookupOrThrow" -> {
              if(!target)method(select,HOLDER,List.of(KEY),false);
            }
            case "ordered" -> {
              if(target)method(select,RUN,List.of(ACCESS),true);
            }
            case "builder" -> {
              if(target)method(select,RUN+"$Inputs",List.of(),false);
            }
            case "addFeature","addCarver" -> {
              boolean feature=called.equals("addFeature");
              String kind=feature?"Decoration":"Carving";
              demand(node.getArguments().size()==2 && node.getArguments().get(0) instanceof MemberSelectTree,
                 "Biome adapter requires explicit native enum phase");
              var phase=((MemberSelectTree)node.getArguments().get(0)).getExpression().toString();
              demand(phase.equals("GenerationStep."+kind) || phase.equals(STAGE+"."+kind),
                "Biome adapter requires native enum type qualification");
              method(select,target?ADAPTER:SETTINGS+"$Builder",List.of(STAGE+"."+kind,KEY),false);
            }
            case "build" -> method(select,SETTINGS+(target?"$Builder":"$PlainBuilder"),List.of(),false);
            default -> { }
          }
        }
        return super.visitMethodInvocation(node,unused);
      }
    }.scan(unit,null);
  }
  demand(requested.size()==(target?8:11),"Unexpected closed native member inventory");
  var result=VerifiedJavaNativeSpans.prove(root,List.of(root.resolve("src/main/java")),cp,owners,requested);
  demand(result.proven().size()==requested.size(),"Incomplete paired typed validation");
  for (var site:result.proven()){
    var expected=nominal.get(site.site());
    if(expected!=null)demand(site.fullyPinnedNominalType().filter(expected::equals).isPresent(),"Different native biome generic registry role");
  }
  return result.proven().size();
 }
}
