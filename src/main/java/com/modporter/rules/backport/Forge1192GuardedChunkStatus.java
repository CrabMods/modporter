package com.modporter.rules.backport;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.*;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import javax.tools.*;

/** Preserve an exact native null-or-inaccessible check, not generation or ticket scheduling. */
public final class Forge1192GuardedChunkStatus {
 private static final String CHUNK="net.minecraft.world.level.chunk.LevelChunk";
 private static final String NEW="net.minecraft.server.level.FullChunkStatus";
 private static final String OLD="net.minecraft.server.level.ChunkHolder$FullChunkStatus";
 private static final String FIELD="INACCESSIBLE";
 private static final String REPLACEMENT=OLD.replace('$','.')+"."+FIELD;
 private Forge1192GuardedChunkStatus(){}
 private record Site(int callStart,int callEnd,int start,int end){}
 private record Parsed(List<Site> sites,int importBegin,int importEnd){}
 public record Draft(String output,List<Probe> original,List<Probe> target,int line){}
 public static List<Owner> owners(List<Artifact> cp,boolean target){
  return List.of(CHUNK,target?OLD:NEW).stream().map(t->new Owner(t,cp.get(0).sha256())).toList();
 }
 public static Draft draft(String file,String before)throws Exception{
  var parsed=parse(file,before);var sites=parsed.sites;
  demand(!sites.isEmpty()&&sites.size()<=16,"Expected bounded native guarded inaccessible chunk check");
  sites.sort(Comparator.comparingInt(Site::start));
  var first=new StringBuilder();int cursor=0;
  if(parsed.importBegin>=0){first.append(before,0,parsed.importBegin);cursor=parsed.importEnd;}
  String originalSha=sha(before);
  var original=new ArrayList<Probe>();var target=new ArrayList<Probe>();
  record Changed(int callStart,int callEnd,int start){}
  var moved=new ArrayList<Changed>();
  for(var s:sites){
   demand(s.callStart>=cursor&&s.callEnd<s.start,"Overlapping chunk status comparison");
   first.append(before,cursor,s.start);
   int q=first.length(),d=q-s.start;
   first.append(REPLACEMENT);cursor=s.end;
   moved.add(new Changed(s.callStart+d,s.callEnd+d,q));
   original.add(getter(file,originalSha,before,s.callStart,s.callEnd));
   original.add(Probe.qualifiedNativeEnumConstant(file,originalSha,s.start,before.substring(s.start,s.end),NEW,FIELD));
  }
  String projected=first.append(before,cursor,before.length()).toString(),targetSha=sha(projected);
  for(var x:moved){
   target.add(getter(file,targetSha,projected,x.callStart,x.callEnd));
   target.add(Probe.qualifiedNativeEnumConstant(file,targetSha,x.start,REPLACEMENT,OLD,FIELD));
  }
  return new Draft(projected,List.copyOf(original),List.copyOf(target),1+(int)before.substring(0,sites.get(0).start).chars().filter(c->c=='\n').count());
 }
 private static Probe getter(String f,String h,String t,int a,int b){
  return new Probe(f,h,a,b,t.substring(a,b),CHUNK,"getFullStatus",true,false,List.of());
 }
 private static Parsed parse(String f,String t)throws Exception{
  demand(f.matches("src/main/java/[a-zA-Z0-9_/$.-]+[.]java")&&t.length()<1_000_000,"Invalid chunk comparison input");
  var c=ToolProvider.getSystemJavaCompiler();demand(c!=null,"Full JDK required");
  var diagnostics=new DiagnosticCollector<JavaFileObject>();
  var source=new SimpleJavaFileObject(URI.create("string:///"+f),JavaFileObject.Kind.SOURCE){
   @Override public CharSequence getCharContent(boolean ignoreEncodingErrors){return t;}
  };
  try(var m=c.getStandardFileManager(diagnostics,null,StandardCharsets.UTF_8)){
   var task=(JavacTask)c.getTask(null,m,diagnostics,List.of("--release","17","-proc:none"),null,List.of(source));
   var u=task.parse().iterator().next();demand(diagnostics.getDiagnostics().stream().noneMatch(x->x.getKind()==Diagnostic.Kind.ERROR),"Invalid native chunk comparison syntax");
   var pos=Trees.instance(task).getSourcePositions();int start=-1,end=-1;
   for(var imp:u.getImports()){
    String name=imp.getQualifiedIdentifier().toString();
    if(imp.isStatic()&&name.startsWith(NEW+"."))throw new IllegalArgumentException("Static inherited chunk status form is unreviewed");
    if(!imp.isStatic()&&name.equals(NEW)){
     demand(start<0,"Duplicate chunk status import");
     start=Math.toIntExact(pos.getStartPosition(u,imp));end=Math.toIntExact(pos.getEndPosition(u,imp));
     demand(t.substring(start,end).matches("import[ \\t]+"+java.util.regex.Pattern.quote(NEW)+"[ \\t]*;"),"Noncanonical chunk status import");
    }
   }
   var sites=new ArrayList<Site>();var approved=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
   new TreePathScanner<Void,Void>(){
    int a(Tree x){return Math.toIntExact(pos.getStartPosition(u,x));}
    int b(Tree x){return Math.toIntExact(pos.getEndPosition(u,x));}
    String text(Tree x){return t.substring(a(x),b(x));}
    @Override public Void visitImport(ImportTree x,Void v){return null;}
    @Override public Void visitIdentifier(IdentifierTree x,Void v){
     demand(!x.getName().contentEquals("FullChunkStatus")||approved.contains(x),"Escaped or unreviewed chunk status");
     return super.visitIdentifier(x,v);
    }
    @Override public Void visitMemberSelect(MemberSelectTree x,Void v){
     demand(!x.getIdentifier().contentEquals("FullChunkStatus")||approved.contains(x),"Escaped or unreviewed chunk status");
     return super.visitMemberSelect(x,v);
    }
    @Override public Void visitBinary(BinaryTree x,Void v){
     if(x.getKind()!=Tree.Kind.EQUAL_TO||!(x.getRightOperand() instanceof MemberSelectTree constant)||
        !constant.getIdentifier().contentEquals(FIELD)||
        !Set.of("FullChunkStatus",NEW).contains(constant.getExpression().toString()))
       return super.visitBinary(x,v);
     var outer=getCurrentPath().getParentPath();
     demand(outer!=null&&outer.getLeaf() instanceof BinaryTree,"Require same local native chunk null guard");
     var or=(BinaryTree)outer.getLeaf();
     demand(or.getKind()==Tree.Kind.CONDITIONAL_OR&&or.getRightOperand()==x&&or.getLeftOperand() instanceof BinaryTree,
         "Require same local native chunk null guard");
     var g=(BinaryTree)or.getLeftOperand();
     demand(g.getKind()==Tree.Kind.EQUAL_TO&&g.getLeftOperand() instanceof IdentifierTree&&
         g.getRightOperand() instanceof LiteralTree nil&&nil.getValue()==null,
         "Require same local native chunk null guard");
     demand(x.getLeftOperand() instanceof MethodInvocationTree,"Require direct native full-status getter");
     var call=(MethodInvocationTree)x.getLeftOperand();
     demand(call.getArguments().isEmpty()&&call.getTypeArguments().isEmpty()&&call.getMethodSelect() instanceof MemberSelectTree,
         "Require direct native full-status getter");
     var select=(MemberSelectTree)call.getMethodSelect();
     demand(select.getIdentifier().contentEquals("getFullStatus")&&select.getExpression() instanceof IdentifierTree&&
        text(select.getExpression()).equals(text(g.getLeftOperand()))&&
        text(select).equals(text(g.getLeftOperand())+".getFullStatus")&&
        text(constant).equals(text(constant.getExpression())+"."+FIELD)&&!text(or).contains("\\"),
        "Require same local native chunk null guard and explicit native sentinel");
     approved.add(constant.getExpression());
     sites.add(new Site(a(select),b(select),a(constant),b(constant)));
     return super.visitBinary(x,v);
    }
   }.scan(u,null);
   return new Parsed(sites,start,end);
  }
 }
 private static String sha(String t)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(t.getBytes(StandardCharsets.UTF_8)));}
 private static void demand(boolean yes,String note){if(!yes)throw new IllegalArgumentException(note);}
}
