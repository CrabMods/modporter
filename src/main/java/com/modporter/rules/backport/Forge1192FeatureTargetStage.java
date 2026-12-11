package com.modporter.rules.backport;

import com.modporter.core.provenance.VerifiedJavaNativeSpans.*;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.tools.*;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Produces only Java text for the independent target compiler. No filesystem write or release. */
public final class Forge1192FeatureTargetStage {
 private static final String WRITER="com.modporter.compat.worldgen.FeaturePatchWriter";
 private static final String PROVIDER="com.modporter.compat.worldgen.FeaturePatchDataProvider";
 private static final String REGISTRY="net.minecraft.core.Registry";
 private static final Set<String> OLD_IMPORTS=Set.of("net.minecraft.core.RegistrySetBuilder","net.minecraft.core.registries.Registries",
        "net.minecraft.core.HolderGetter","net.minecraft.data.worldgen.BootstapContext","net.minecraftforge.common.data.DatapackBuiltinEntriesProvider",
        "net.minecraft.data.registries.VanillaRegistries","net.minecraft.data.PackOutput");
 private record Replacement(int from,int to,String value) {}
 private Forge1192FeatureTargetStage(){}
 public static String stageForCompilerOnly(String code,Forge1192FeatureBootstrapIntake.Draft graph,
       Forge1192FeatureProviderIntake.Draft producer,Result original)throws IOException {
  require(original.exactJavaSourceHashes().equals(Map.of(graph.relativeFile(),graph.hash())) && sha(code).equals(graph.hash()),"Original compiler snapshot does not cover the staged graph");
  var all=new LinkedHashSet<>(graph.original());all.addAll(producer.sourceSpans());
  require(original.proven().stream().map(SpanProof::site).collect(java.util.stream.Collectors.toSet()).equals(all),"Original compiler certificate lacks an exact role/callsite span");
  var compiler=ToolProvider.getSystemJavaCompiler();
  var file=new SimpleJavaFileObject(URI.create("mem:///"+graph.relativeFile()),JavaFileObject.Kind.SOURCE) {
    @Override public CharSequence getCharContent(boolean ignore){return code;}
  };
  try(var fm=compiler.getStandardFileManager(null,Locale.ROOT,StandardCharsets.UTF_8)){
   var task=(JavacTask)compiler.getTask(null,fm,null,List.of("-proc:none","--release","17"),null,List.of(file));
   var unit=task.parse().iterator().next();
   var pos=Trees.instance(task).getSourcePositions();
   var root=(ClassTree)unit.getTypeDecls().get(0);
   var set=new ArrayList<Replacement>();
   var imported=unit.getImports();
   for(var i:imported)if(!i.isStatic()&&OLD_IMPORTS.contains(i.getQualifiedIdentifier().toString()))replace(unit,pos,set,i,"");
   VariableTree graphField=null; MethodTree producerMethod=null; NewClassTree producerNode=null;
   var roleOrder=new LinkedHashMap<String,MemberReferenceTree>();
   for(var member:root.getMembers()){
    if(member instanceof VariableTree v && v.getInitializer() instanceof MethodInvocationTree m &&
      m.getMethodSelect() instanceof MemberSelectTree s && s.getIdentifier().contentEquals("add")) {
     require(graphField==null,"More than one builder candidate");graphField=v;
     var cursor=v.getInitializer();
     while(cursor instanceof MethodInvocationTree a && a.getMethodSelect() instanceof MemberSelectTree call){
      var role=(MemberSelectTree)a.getArguments().get(0);var ref=(MemberReferenceTree)a.getArguments().get(1);
      roleOrder.put(role.getIdentifier().toString(),ref);cursor=call.getExpression();
     }
    }
    if(member instanceof MethodTree m && m.getBody()!=null && m.getBody().getStatements().size()==1 &&
        m.getBody().getStatements().get(0) instanceof ReturnTree r && r.getExpression() instanceof NewClassTree n &&
       (n.getIdentifier().toString().equals("DatapackBuiltinEntriesProvider")||n.getIdentifier().toString().equals("net.minecraftforge.common.data.DatapackBuiltinEntriesProvider"))){
      require(producerMethod==null,"More than one original producer candidate");producerMethod=m;producerNode=n;
    }
   }
   require(graphField!=null && producerMethod!=null && roleOrder.size()==2,"Original certified producer shape was not found");
   final var prov=producerNode;
   replace(unit,pos,set,graphField,"");
   var cbConfigured=roleOrder.get("CONFIGURED_FEATURE"); var cbPlaced=roleOrder.get("PLACED_FEATURE");
   require(cbConfigured!=null&&cbPlaced!=null,"Incomplete feature callbacks");
   String order=graph.orderedRoles().get(0).equals("CONFIGURED_FEATURE")?"CONFIGURED_THEN_PLACED":"PLACED_THEN_CONFIGURED";
   int start=(int)pos.getStartPosition(unit,prov.getArguments().get(3)),end=(int)pos.getEndPosition(unit,prov.getArguments().get(3));
   String filter=code.substring(start,end);
   String gen=producerMethod.getParameters().get(0).getName().toString();
   replace(unit,pos,set,prov,"new "+PROVIDER+"("+gen+", "+filter+", "+WRITER+".CallbackOrder."+order+", "+cbConfigured+", "+cbPlaced+")");
   var keyFields=new HashSet<VariableTree>();
   for(var member:root.getMembers())if(member instanceof VariableTree v && v!=graphField && v.getInitializer() instanceof MethodInvocationTree maker &&
     maker.getArguments().size()==2 && maker.getArguments().get(0) instanceof MemberSelectTree p &&
     graph.original().stream().anyMatch(q->q.begin()==pos.getStartPosition(unit,p)&&q.end()==pos.getEndPosition(unit,p)&&
                    q.ownerBinaryName().equals("net.minecraft.core.registries.Registries"))){
    keyFields.add(v);replace(unit,pos,set,p,REGISTRY+"."+p.getIdentifier()+"_REGISTRY");
   }
   require(keyFields.size()==graph.registrations().size(),"Additional key declarations are outside the closed graph");
   for(var member:root.getMembers())if(member instanceof MethodTree m && Set.of(cbConfigured.getName().toString(),cbPlaced.getName().toString()).contains(m.getName().toString())){
    var type=(ParameterizedTypeTree)m.getParameters().get(0).getType();
    replace(unit,pos,set,type.getType(),WRITER+".Context");
    for(var statement:m.getBody().getStatements()){
     if(statement instanceof VariableTree v && v.getInitializer() instanceof MethodInvocationTree call &&
       call.getMethodSelect() instanceof MemberSelectTree selection && selection.getIdentifier().contentEquals("lookup")){
      var role=(MemberSelectTree)call.getArguments().get(0);
      var nominal=((ParameterizedTypeTree)v.getType()).getTypeArguments().get(0);
      String lookupType=code.substring((int)pos.getStartPosition(unit,nominal),(int)pos.getEndPosition(unit,nominal));
      String key="net.minecraft.resources.ResourceKey<"+lookupType+">";
      String ref="net.minecraft.core.Holder.Reference<"+lookupType+">";
      replace(unit,pos,set,v.getType(),"java.util.function.Function<"+key+","+ref+">");
      replace(unit,pos,set,v.getInitializer(),selection.getExpression()+"::"+(role.getIdentifier().contentEquals("CONFIGURED_FEATURE")?"configured":"placed"));
     }else if(statement instanceof ExpressionStatementTree x && x.getExpression() instanceof MethodInvocationTree call &&
               call.getArguments().size()==2){
      int closing=(int)pos.getEndPosition(unit,call)-1;
      require(code.charAt(closing)==')',"Could not preserve the registration argument order");
      set.add(new Replacement(closing,closing,", com.mojang.serialization.Lifecycle.stable()"));
     }
    }
   }
   for(var p:graph.original())if(p.ownerBinaryName().equals("net.minecraft.core.HolderGetter")&&p.memberName().equals("getOrThrow")) {
    int at=p.end()-p.memberName().length();
    require(code.substring(at,p.end()).equals(p.memberName()),"Original lookup token changed");
    set.add(new Replacement(at,p.end(),"apply"));
   }
   set.sort(Comparator.comparingInt(Replacement::from).reversed().thenComparing(Comparator.comparingInt(Replacement::to).reversed()));
   var out=new StringBuilder(code);int prior=code.length();
   for(var change:set){
    require(change.from()>=0&&change.from()<=change.to()&&change.to()<=prior,"Overlapping or unstable staged Java changes");
    out.replace(change.from(),change.to(),change.value());prior=change.from();
   }
   return out.toString();
  }
 }
 private static void replace(CompilationUnitTree unit,SourcePositions pos,List<Replacement> set,Tree target,String value){
  set.add(new Replacement((int)pos.getStartPosition(unit,target),(int)pos.getEndPosition(unit,target),value));
 }
 private static void require(boolean b,String s){if(!b)throw new IllegalArgumentException(s);}
 private static String sha(String s){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));}catch(java.security.NoSuchAlgorithmException x){throw new AssertionError(x);}}
}
