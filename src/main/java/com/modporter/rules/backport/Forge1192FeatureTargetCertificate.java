package com.modporter.rules.backport;

import com.modporter.core.provenance.VerifiedJavaNativeSpans.*;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.tools.*;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;

public final class Forge1192FeatureTargetCertificate {
 private static final String PROVIDER="com.modporter.compat.worldgen.FeaturePatchDataProvider";
 private static final String WRITER="com.modporter.compat.worldgen.FeaturePatchWriter";
 private static final String REGISTRY="net.minecraft.core.Registry";
 private static final String KEY="net.minecraft.resources.ResourceKey";
 private static final String LIFECYCLE="com.mojang.serialization.Lifecycle";
 private Forge1192FeatureTargetCertificate(){}
 public static List<Probe> inspect(String file,String target)throws IOException {
  final String h;
  try{h=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(target.getBytes(StandardCharsets.UTF_8)));}
  catch(java.security.NoSuchAlgorithmException x){throw new AssertionError(x);}
  var compiler=ToolProvider.getSystemJavaCompiler();
  var input=new SimpleJavaFileObject(URI.create("mem:///"+file),JavaFileObject.Kind.SOURCE){
   @Override public CharSequence getCharContent(boolean ignore){return target;}
  };
  try(var fm=compiler.getStandardFileManager(null,Locale.ROOT,StandardCharsets.UTF_8)){
   var task=(JavacTask)compiler.getTask(null,fm,null,List.of("-proc:none","--release","17"),null,List.of(input));
   var unit=task.parse().iterator().next();
   var pos=Trees.instance(task).getSourcePositions();
   var q=new ArrayList<Probe>();
   new TreeScanner<Void,Void>(){
    @Override public Void visitNewClass(NewClassTree n,Void x){
     if(n.getIdentifier().toString().equals(PROVIDER)){
      int a=(int)pos.getStartPosition(unit,n),b=(int)pos.getEndPosition(unit,n);
      q.add(Probe.constructor(file,h,a,target.substring(a,b),PROVIDER,List.of(
        "net.minecraft.data.DataGenerator","java.util.Set",WRITER+".CallbackOrder","java.util.function.Consumer","java.util.function.Consumer")));
     }
     return super.visitNewClass(n,x);
    }
    @Override public Void visitMemberSelect(MemberSelectTree m,Void x){
     var owner=m.getExpression().toString(); String member=m.getIdentifier().toString();
     int a=(int)pos.getStartPosition(unit,m),b=(int)pos.getEndPosition(unit,m);
     if(owner.equals(REGISTRY)&&Set.of("CONFIGURED_FEATURE_REGISTRY","PLACED_FEATURE_REGISTRY").contains(member))
      q.add(Probe.qualifiedStaticField(file,h,a,target.substring(a,b),REGISTRY,member));
     if(owner.equals(LIFECYCLE)&&member.equals("stable"))
      q.add(Probe.qualifiedStatic(file,h,a,target.substring(a,b),LIFECYCLE,member,List.of()));
     return super.visitMemberSelect(m,x);
    }
    @Override public Void visitMethodInvocation(MethodInvocationTree call,Void x){
     if(call.getMethodSelect() instanceof MemberSelectTree m && m.getIdentifier().contentEquals("register")){
      int a=(int)pos.getStartPosition(unit,m),b=(int)pos.getEndPosition(unit,m);
      q.add(new Probe(file,h,a,b,target.substring(a,b),WRITER+"$Context","register",true,false,List.of(KEY,"java.lang.Object",LIFECYCLE)));
     }
     return super.visitMethodInvocation(call,x);
    }
   }.scan(unit,null);
   if(q.size()!=7)throw new IllegalArgumentException("Unexpected target provider, typed key, lifecycle or registration spans: "+q.size());
   return List.copyOf(q);
  }
 }
}
