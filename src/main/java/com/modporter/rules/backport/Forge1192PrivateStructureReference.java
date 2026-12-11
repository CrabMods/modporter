package com.modporter.rules.backport;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.*;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.DeclaredType;
import javax.tools.*;

/** Restore the modern native structure lookup reference cast at an exact unchanged private argument. */
public final class Forge1192PrivateStructureReference {
 private static final String OWNER="net.minecraft.commands.arguments.ResourceKeyArgument";
 private static final String REF="net.minecraft.core.Holder$Reference";
 private static final String STRUCTURE="net.minecraft.world.level.levelgen.structure.Structure";
 private static final String CAST="("+REF.replace('$','.')+"<"+STRUCTURE+">) ";
 private static final List<String> TYPES=List.of("com.mojang.brigadier.context.CommandContext","java.lang.String");
 private Forge1192PrivateStructureReference(){}
 public record Argument(int start,int end,String text){}
 public record Draft(String output,List<Probe> original,List<Probe> target,List<Argument> helpersBefore,List<Argument> helpersAfter,int line){}
 private record Site(int callStart,int methodEnd,int helperStart,int helperEnd){}
 public static List<Owner> owners(List<Artifact> cp){return List.of(new Owner(OWNER,cp.get(0).sha256()));}
 public static Draft draft(String file,String before)throws Exception{
  var sites=read(file,before);
  need(!sites.isEmpty()&&sites.size()<=8,"Expected bounded native structure lookup passed directly to a private helper");
  sites.sort(Comparator.comparingInt(Site::callStart));
  String sha=hash(before);var output=new StringBuilder();int cursor=0;
  var a=new ArrayList<Probe>();var g=new ArrayList<Argument>();
  record To(int offset,int methodLength,int helperStart,int helperEnd){}
  var outputSites=new ArrayList<To>();
  for(var x:sites){
   need(x.helperStart>=cursor&&x.callStart>=x.helperEnd,"Overlapping structure-reference scopes");
   output.append(before,cursor,x.callStart);
   int begin=output.length();output.append(CAST);cursor=x.callStart;
   int width=x.methodEnd-x.callStart;
   a.add(Probe.qualifiedStatic(file,sha,x.callStart,before.substring(x.callStart,x.methodEnd),OWNER,"getStructure",TYPES));
   g.add(new Argument(x.helperStart,x.helperEnd,before.substring(x.helperStart,x.helperEnd)));
   int delta=begin-x.callStart;
   outputSites.add(new To(begin+CAST.length(),width,x.helperStart+delta,x.helperEnd+delta));
  }
  String projected=output.append(before,cursor,before.length()).toString(),next=hash(projected);
  var b=new ArrayList<Probe>();var h=new ArrayList<Argument>();
  for(var x:outputSites){
   b.add(Probe.qualifiedStatic(file,next,x.offset,projected.substring(x.offset,x.offset+x.methodLength),OWNER,"getStructure",TYPES));
   h.add(new Argument(x.helperStart,x.helperEnd,projected.substring(x.helperStart,x.helperEnd)));
  }
  return new Draft(projected,List.copyOf(a),List.copyOf(b),List.copyOf(g),List.copyOf(h),
      1+(int)before.substring(0,sites.get(0).callStart).chars().filter(c->c=='\n').count());
 }
 private static List<Site> read(String file,String t)throws Exception{
  need(file.matches("src/main/java/[a-zA-Z0-9_/$.-]+[.]java")&&t.length()<1_000_000,"Invalid structure-reference Java source");
  var compiler=ToolProvider.getSystemJavaCompiler();need(compiler!=null,"Full JDK required");
  var d=new DiagnosticCollector<JavaFileObject>();var src=new FileInput(file,t);
  try(var mgr=compiler.getStandardFileManager(d,null,StandardCharsets.UTF_8)){
   var task=(JavacTask)compiler.getTask(null,mgr,d,List.of("--release","17","-proc:none"),null,List.of(src));
   var u=task.parse().iterator().next();
   need(d.getDiagnostics().stream().noneMatch(x->x.getKind()==Diagnostic.Kind.ERROR),"Unparseable structure-reference scope");
   var pos=Trees.instance(task).getSourcePositions();var found=new ArrayList<Site>();
   new TreePathScanner<Void,Void>(){
    int a(Tree x){return Math.toIntExact(pos.getStartPosition(u,x));}
    int b(Tree x){return Math.toIntExact(pos.getEndPosition(u,x));}
    String text(Tree x){return t.substring(a(x),b(x));}
    @Override public Void visitMethodInvocation(MethodInvocationTree call,Void v){
     if(!(call.getMethodSelect() instanceof MemberSelectTree s)||!s.getIdentifier().contentEquals("getStructure")||
        !Set.of("ResourceKeyArgument",OWNER).contains(s.getExpression().toString()))return super.visitMethodInvocation(call,v);
     var p=getCurrentPath().getParentPath();
     need(p!=null&&p.getLeaf() instanceof MethodInvocationTree&&call.getArguments().size()==2&&call.getTypeArguments().isEmpty()&&
           call.getArguments().get(0) instanceof IdentifierTree&&call.getArguments().get(1) instanceof LiteralTree l&&l.getValue() instanceof String id&&
           id.matches("[a-zA-Z0-9_.-]{1,128}")&&text(s).equals(text(s.getExpression())+".getStructure")&&!text(call).contains("\\"),
          "Require an explicit native getStructure direct argument and a literal Brigadier argument name");
     var f=(MethodInvocationTree)p.getLeaf();
     need(f.getMethodSelect() instanceof IdentifierTree&&f.getArguments().size()==2&&f.getArguments().get(1)==call&&f.getTypeArguments().isEmpty(),
          "Structure result must flow as the second argument to one unchanged private static helper");
     found.add(new Site(a(s),b(s),a(f.getMethodSelect()),b(f.getMethodSelect())));
     return super.visitMethodInvocation(call,v);
    }
   }.scan(u,null);
   return found;
  }
 }
 public static List<String> verifyHelpers(Map<String,byte[]> input,List<Artifact> cp,String file,List<Argument> plan)throws Exception{
  var files=new ArrayList<FileInput>();
  input.forEach((p,b)->{if(p.startsWith("src/main/java/")&&p.endsWith(".java"))files.add(new FileInput(p,new String(b,StandardCharsets.UTF_8)));});
  var original=files.stream().filter(f->f.relative.equals(file)).findFirst().orElseThrow();
  var c=ToolProvider.getSystemJavaCompiler();need(c!=null,"Full JDK required");
  var d=new DiagnosticCollector<JavaFileObject>();
  var found=new LinkedHashMap<Argument,String>();
  try(var mgr=c.getStandardFileManager(d,null,StandardCharsets.UTF_8)){
   mgr.setLocationFromPaths(StandardLocation.CLASS_PATH,cp.stream().map(Artifact::path).toList());
   var task=(JavacTask)c.getTask(null,mgr,d,List.of("--release","17","-proc:none"),null,files);
   var units=new ArrayList<CompilationUnitTree>();task.parse().forEach(units::add);task.analyze();
   need(d.getDiagnostics().stream().noneMatch(x->x.getKind()==Diagnostic.Kind.ERROR),"Incomplete reviewed private structure helper source graph");
   var trees=Trees.instance(task);var p=trees.getSourcePositions();
   for(var u:units)if(u.getSourceFile().toUri().equals(original.toUri())){
    new TreePathScanner<Void,Void>(){
     @Override public Void visitMethodInvocation(MethodInvocationTree node,Void v){
      var s=node.getMethodSelect();
      int a=Math.toIntExact(p.getStartPosition(u,s)),b=Math.toIntExact(p.getEndPosition(u,s));
      if(a<0||b<a)return super.visitMethodInvocation(node,v);
      var span=new Argument(a,b,original.text.substring(a,b));
      if(plan.contains(span)){
       Element e=trees.getElement(new TreePath(getCurrentPath(),s));
       need(e instanceof ExecutableElement&&e.getModifiers().containsAll(Set.of(Modifier.PRIVATE,Modifier.STATIC)),
           "Structure reference consumer is not the private static compiler-resolved helper");
       var callee=(ExecutableElement)e;var here=trees.getPath(callee);
       need(here!=null&&here.getCompilationUnit().getSourceFile().toUri().equals(original.toUri())&&callee.getParameters().size()==2&&callee.getTypeParameters().isEmpty(),
           "Structure reference helper is outside the unchanged owned source file or has open generics");
       var type=callee.getParameters().get(1).asType();
       need(type instanceof DeclaredType,"Expected native owned holder reference parameter");
       var norm=(DeclaredType)type;
       need(norm.asElement() instanceof TypeElement t&&task.getElements().getBinaryName(t).contentEquals(REF)&&trees.getPath(t)==null&&
         norm.getTypeArguments().size()==1&&norm.getTypeArguments().get(0) instanceof DeclaredType d&&d.asElement() instanceof TypeElement k&&
         k.getQualifiedName().contentEquals(STRUCTURE)&&trees.getPath(k)==null,
          "Helper must consume the exact native Holder.Reference<Structure> role");
       var owner=(TypeElement)callee.getEnclosingElement();
       String signature=task.getElements().getBinaryName(owner)+"#"+callee.toString();
       need(found.put(span,signature)==null,"Ambiguous private structure-reference consumer");
      }
      return super.visitMethodInvocation(node,v);
     }
    }.scan(u,null);
   }
  }
  need(found.size()==plan.size(),"Unproved private structure-reference consumer");
  return plan.stream().map(found::get).toList();
 }
 private static final class FileInput extends SimpleJavaFileObject {
  final String relative,text;
  FileInput(String p,String s){super(URI.create("mem:///"+p),Kind.SOURCE);relative=p;text=s;}
  @Override public CharSequence getCharContent(boolean ignored){return text;}
 }
 private static String hash(String t)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(t.getBytes(StandardCharsets.UTF_8)));}
 private static void need(boolean x,String m){if(!x)throw new IllegalArgumentException(m);}
}
