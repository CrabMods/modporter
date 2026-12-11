package com.modporter.rules.backport;

import com.modporter.core.provenance.VerifiedJavaNativeSpans.*;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.nio.charset.StandardCharsets;
import java.net.URI;
import java.util.*;
import javax.tools.*;

/** Certifies a narrow original producer ingress shape; this class never authorizes target writes. */
public final class Forge1192FeatureProviderIntake {
 private static final String PROVIDER="net.minecraftforge.common.data.DatapackBuiltinEntriesProvider";
 private static final String GEN="net.minecraft.data.DataGenerator";
 private static final String PACK="net.minecraft.data.PackOutput";
 private static final String VANILLA="net.minecraft.data.registries.VanillaRegistries";
 private static final String BUILD="net.minecraft.core.RegistrySetBuilder";
 private static final String FUTURE="java.util.concurrent.CompletableFuture";
 private static final String SET="java.util.Set";
 private Forge1192FeatureProviderIntake(){}
 public record Draft(List<Probe> sourceSpans,List<String> namespaces) {}
 public static Draft inspect(String source, Forge1192FeatureBootstrapIntake.Draft reviewed)throws java.io.IOException {
  var file=reviewed.relativeFile(); var hash=reviewed.hash();
  if(!sha(source).equals(hash)) throw fail("Feature provider source differs from the original intake snapshot");
  var helper=ToolProvider.getSystemJavaCompiler();
  var diagnostics=new DiagnosticCollector<JavaFileObject>();
  var memory=new SimpleJavaFileObject(URI.create("mem:///"+file),JavaFileObject.Kind.SOURCE){
   @Override public CharSequence getCharContent(boolean ignore){return source;}
  };
  try(var fm=helper.getStandardFileManager(diagnostics,Locale.ROOT,StandardCharsets.UTF_8)){
   var task=(JavacTask)helper.getTask(null,fm,diagnostics,List.of("-proc:none","--release","17"),null,List.of(memory));
   var unit=task.parse().iterator().next();
   var locations=Trees.instance(task).getSourcePositions();
   var top=(ClassTree)unit.getTypeDecls().get(0);
   var fields=top.getMembers().stream().filter(x->x instanceof VariableTree).map(x->(VariableTree)x).toList();
   require(fields.stream().noneMatch(x->x.getName().contentEquals("java")),"Source value can shadow a platform qualifier");
   var declared=fields.stream().filter(v->sameSpelling(v.getType().toString(),BUILD) &&
      v.getModifiers().getFlags().containsAll(Set.of(javax.lang.model.element.Modifier.PRIVATE,javax.lang.model.element.Modifier.STATIC,javax.lang.model.element.Modifier.FINAL))).toList();
   require(declared.size()==1,"Expected exactly one private native builder field");
   var builders=declared.get(0).getName().toString();
   long[] uses={0};
   new TreeScanner<Void,Void>(){
    @Override public Void visitIdentifier(IdentifierTree id,Void unused){if(id.getName().contentEquals(builders))uses[0]++;return null;}
   }.scan(unit,null);
   require(uses[0]==1,"The reviewed builder escapes or is reused");
   var methods=top.getMembers().stream().filter(x->x instanceof MethodTree).map(x->(MethodTree)x).filter(m->m.getBody()!=null &&
      m.getBody().getStatements().size()==1 && m.getBody().getStatements().get(0) instanceof ReturnTree r &&
      r.getExpression() instanceof NewClassTree n && sameSpelling(n.getIdentifier().toString(),PROVIDER)).toList();
   require(methods.size()==1,"One direct original Forge datapack provider return is required");
   var method=methods.get(0);
   require(method.getParameters().size()==1 && method.getModifiers().getFlags().containsAll(
     Set.of(javax.lang.model.element.Modifier.PRIVATE,javax.lang.model.element.Modifier.STATIC)) &&
     sameSpelling(method.getParameters().get(0).getType().toString(),GEN),"Producer data generator lifetime is not closed");
   var n=(NewClassTree)((ReturnTree)method.getBody().getStatements().get(0)).getExpression();
   var args=n.getArguments();
   require(n.getClassBody()==null&&args.size()==4,"Unrecognized original Forge provider overload");
   require(args.get(0) instanceof MethodInvocationTree a && a.getArguments().isEmpty() &&
      a.getMethodSelect() instanceof MemberSelectTree pack && pack.getIdentifier().contentEquals("getPackOutput") &&
      pack.getExpression() instanceof IdentifierTree owner && owner.getName().contentEquals(method.getParameters().get(0).getName()),
      "Original PackOutput is not the caller's exact DataGenerator output");
   var opened=(MethodInvocationTree)args.get(0);
   var pack=(MemberSelectTree)opened.getMethodSelect();
   require(args.get(1) instanceof MethodInvocationTree, "Original lookup future is unknown");
   var outer=(MethodInvocationTree)args.get(1);
   require(outer.getMethodSelect().toString().equals(FUTURE+".completedFuture") && outer.getArguments().size()==1 &&
      outer.getArguments().get(0) instanceof MethodInvocationTree, "Noncanonical datapack lookup future");
   var vanilla=(MethodInvocationTree)outer.getArguments().get(0);
   require(vanilla.getArguments().isEmpty() && vanilla.getMethodSelect() instanceof MemberSelectTree v &&
      sameSpelling(v.getExpression().toString(),VANILLA) && v.getIdentifier().contentEquals("createLookup"),"Original provider uses a custom/shared lookup future");
   require(args.get(2) instanceof IdentifierTree id && id.getName().contentEquals(builders),"Original provider receives a different builder");
   require(args.get(3) instanceof MethodInvocationTree f && f.getMethodSelect().toString().equals(SET+".of") &&
      !f.getArguments().isEmpty(),"Unreviewed output namespace expression");
   var supplied=(MethodInvocationTree)args.get(3);
   var names=new LinkedHashSet<String>();
   for(var from:supplied.getArguments()){
    require(from instanceof LiteralTree l && l.getValue() instanceof String,"Output namespace must be a static String");
    var name=(String)((LiteralTree)from).getValue();
    require(name.matches("[a-z0-9_.-]+")&&!name.equals(".")&&!name.equals("..")&&names.add(name),"Invalid/duplicate output namespace");
   }
   var srcProbes=new ArrayList<Probe>();
   int a=(int)locations.getStartPosition(unit,n),b=(int)locations.getEndPosition(unit,n);
   srcProbes.add(Probe.constructor(file,hash,a,source.substring(a,b),PROVIDER,List.of(PACK,FUTURE,BUILD,SET)));
   a=(int)locations.getStartPosition(unit,pack);b=(int)locations.getEndPosition(unit,pack);
   srcProbes.add(new Probe(file,hash,a,b,source.substring(a,b),GEN,"getPackOutput",true,false,List.of()));
   var select=vanilla.getMethodSelect();
   a=(int)locations.getStartPosition(unit,select);b=(int)locations.getEndPosition(unit,select);
   srcProbes.add(Probe.qualifiedStatic(file,hash,a,source.substring(a,b),VANILLA,"createLookup",List.of()));
   return new Draft(List.copyOf(srcProbes),List.copyOf(names));
  }
 }
 private static boolean sameSpelling(String code,String qualified){
  return code.equals(qualified)||code.equals(qualified.substring(qualified.lastIndexOf('.')+1));
 }
 private static String sha(String s){try{return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));}catch(java.security.NoSuchAlgorithmException x){throw new AssertionError(x);}}
 private static IllegalArgumentException fail(String m){return new IllegalArgumentException(m);}
 private static void require(boolean b,String message){if(!b)throw fail(message);}
}
