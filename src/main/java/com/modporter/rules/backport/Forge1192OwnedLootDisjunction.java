package com.modporter.rules.backport;
import com.modporter.core.provenance.VerifiedJavaNativeSpans.*;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import javax.tools.*;

/** Only immediately built native block-state disjunctions; no escaping concrete builders or data-format guesses. */
public final class Forge1192OwnedLootDisjunction {
 private Forge1192OwnedLootDisjunction(){}
 private static final String L="net.minecraft.world.level.storage.loot.predicates.";
 private static final String ORIG=L+"AnyOfCondition",OLD=L+"AlternativeLootItemCondition";
 private static final String CONDITION=L+"LootItemCondition",BLOCK_FACTORY=L+"LootItemBlockStatePropertyCondition";
 private static final String BLOCK="net.minecraft.world.level.block.Block",BLOCKS=BLOCK+"s";
 private static final List<String> PARAMS=List.of(CONDITION+".Builder[]");
 public record Draft(String output,List<Probe> original,List<Probe> target,int line){}
 private record Arg(int start,int end,int fieldStart,int fieldEnd,String field){}
 private record Site(int start,int factoryEnd,int terminalEnd,List<Arg> args){}
 private record Source(List<Site> sites,int importStart,int importEnd){}
 public static List<Owner> owners(List<Artifact> cp,boolean target) {
  return (target?List.of(OLD,OLD+"$Builder",BLOCK_FACTORY,BLOCKS):List.of(ORIG,L+"CompositeLootItemCondition$Builder",BLOCK_FACTORY,BLOCKS))
     .stream().map(s->new Owner(s,cp.get(0).sha256())).toList();
 }
 public static Draft draft(String file,String input)throws Exception{
  var s=parse(file,input);var sites=s.sites;
  need(!sites.isEmpty()&&sites.size()<=16,"Expected bounded immediately built native disjunctions");
  sites.sort(Comparator.comparingInt(Site::start));
  var oldSha=sha(input);var output=new StringBuilder();
  int offset=0;
  if(s.importStart>=0){output.append(input,0,s.importStart);offset=s.importEnd;}
  var a=new ArrayList<Probe>();var b=new ArrayList<Probe>();
  record Shift(int delta,Site before){}
  var shifts=new ArrayList<Shift>();
  String replacement=OLD+".alternative";
  for(var x:sites){
   need(x.start>=offset,"Overlapping or pre-import native disjunction");
   a.add(Probe.qualifiedStatic(file,oldSha,x.start,input.substring(x.start,x.factoryEnd),ORIG,"anyOf",PARAMS));
   a.add(member(file,oldSha,input,x.start,x.terminalEnd,L+"CompositeLootItemCondition$Builder","build",List.of()));
   for(var p:x.args)addArgs(file,oldSha,input,0,p,a);
   output.append(input,offset,x.start);
   int start=output.length();
   output.append(replacement).append(input,x.factoryEnd,x.terminalEnd);
   shifts.add(new Shift(start+replacement.length()-x.factoryEnd,x));
   offset=x.terminalEnd;
  }
  String out=output.append(input,offset,input.length()).toString(),newSha=sha(out);
  for(var y:shifts){
   int delta=y.delta;
   var x=y.before;
   int start=x.factoryEnd+delta-replacement.length();
   b.add(Probe.qualifiedStatic(file,newSha,start,replacement,OLD,"alternative",PARAMS));
   b.add(member(file,newSha,out,start,x.terminalEnd+delta,OLD+"$Builder","build",List.of()));
   for(var p:x.args)addArgs(file,newSha,out,delta,p,b);
  }
  int line=1+(int)input.substring(0,sites.get(0).start).chars().filter(c->c=='\n').count();
  return new Draft(out,List.copyOf(a),List.copyOf(b),line);
 }
 private static Probe member(String file,String h,String txt,int a,int b,String owner,String m,List<String> args){
  return new Probe(file,h,a,b,txt.substring(a,b),owner,m,true,false,args);
 }
 private static void addArgs(String file,String h,String source,int delta,Arg a,List<Probe> list){
  int p=a.start+delta,q=a.end+delta,f=a.fieldStart+delta,g=a.fieldEnd+delta;
  list.add(Probe.qualifiedStatic(file,h,p,source.substring(p,q),BLOCK_FACTORY,"hasBlockStateProperties",List.of(BLOCK)));
  list.add(Probe.qualifiedStaticField(file,h,f,source.substring(f,g),BLOCKS,a.field));
 }
 private static Source parse(String file,String text)throws Exception{
  need(file.matches("src/main/java/[a-zA-Z0-9_/$.-]+[.]java")&&text.length()<1_000_000,
       "Invalid reviewed disjunction source");
  var compiler=ToolProvider.getSystemJavaCompiler();need(compiler!=null,"Full JDK required");
  var diagnostics=new DiagnosticCollector<JavaFileObject>();
  var x=new SimpleJavaFileObject(URI.create("string:///"+file),JavaFileObject.Kind.SOURCE){
   @Override public CharSequence getCharContent(boolean ignoreEncodingErrors){return text;}
  };
  try(var manager=compiler.getStandardFileManager(diagnostics,null,StandardCharsets.UTF_8)){
   var task=(JavacTask)compiler.getTask(null,manager,diagnostics,List.of("--release","17","-proc:none"),null,List.of(x));
   var u=task.parse().iterator().next();
   need(diagnostics.getDiagnostics().stream().noneMatch(e->e.getKind()==Diagnostic.Kind.ERROR),"Unparseable disjunction");
   var pos=Trees.instance(task).getSourcePositions();
   int from=-1,to=-1;
   for(var imp:u.getImports()) {
    String name=imp.getQualifiedIdentifier().toString();
    if(imp.isStatic()&&(name.startsWith(ORIG+".")||name.startsWith(OLD+".")))
     throw new IllegalArgumentException("Static imported disjunction has open receiver role");
    if(!imp.isStatic()&&name.equals(ORIG)){
     need(from<0,"Duplicate disjunction import");
     from=Math.toIntExact(pos.getStartPosition(u,imp));to=Math.toIntExact(pos.getEndPosition(u,imp));
     need(text.substring(from,to).matches("import[ \\t]+"+java.util.regex.Pattern.quote(ORIG)+"[ \\t]*;"),
          "Noncanonical disjunction import");
    }
   }
   var sites=new ArrayList<Site>();var approved=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
   new TreePathScanner<Void,Void>(){
    int a(Tree t){return Math.toIntExact(pos.getStartPosition(u,t));}
    int b(Tree t){return Math.toIntExact(pos.getEndPosition(u,t));}
    String value(Tree t){return text.substring(a(t),b(t));}
    @Override public Void visitImport(ImportTree t,Void v){return null;}
    @Override public Void visitIdentifier(IdentifierTree t,Void v){
     need(!t.getName().contentEquals("AnyOfCondition")||approved.contains(t),"Escaping or unreviewed native disjunction type");
     return super.visitIdentifier(t,v);
    }
    @Override public Void visitMemberSelect(MemberSelectTree t,Void v){
     need(!t.getIdentifier().contentEquals("AnyOfCondition")||approved.contains(t),"Escaping or unreviewed native disjunction type");
     return super.visitMemberSelect(t,v);
    }
    @Override public Void visitMethodInvocation(MethodInvocationTree call,Void v){
     if(!(call.getMethodSelect() instanceof MemberSelectTree select)||!select.getIdentifier().contentEquals("anyOf")||
        !Set.of("AnyOfCondition",ORIG).contains(select.getExpression().toString()))
       return super.visitMethodInvocation(call,v);
     var outer=getCurrentPath().getParentPath();
     need(outer!=null&&outer.getLeaf() instanceof MemberSelectTree&&outer.getParentPath()!=null&&
           outer.getParentPath().getLeaf() instanceof MethodInvocationTree,"Disjunction builder must be immediately built");
     var end=(MemberSelectTree)outer.getLeaf();var build=(MethodInvocationTree)outer.getParentPath().getLeaf();
     need(end.getExpression()==call&&end.getIdentifier().contentEquals("build")&&build.getMethodSelect()==end&&
          build.getArguments().isEmpty()&&build.getTypeArguments().isEmpty()&&call.getTypeArguments().isEmpty()&&
          call.getArguments().size()>=2&&call.getArguments().size()<=8,"Unreviewed disjunction builder lifetime or arity");
     String q=value(select.getExpression());
     need(Set.of("AnyOfCondition",ORIG).contains(q)&&value(select).equals(q+".anyOf")&&
          value(end).endsWith(").build")&&!value(call).contains("\\"),"Noncanonical native disjunction selector");
     var args=new ArrayList<Arg>();
     for(var term:call.getArguments()){
      need(term instanceof MethodInvocationTree,"Disjunction term must use the exact native block-state factory");
      var z=(MethodInvocationTree)term;
      need(z.getMethodSelect() instanceof MemberSelectTree&&z.getTypeArguments().isEmpty()&&z.getArguments().size()==1&&
           z.getArguments().get(0) instanceof MemberSelectTree,"Open native disjunction term or block owner");
      var f=(MemberSelectTree)z.getMethodSelect();var arg=(MemberSelectTree)z.getArguments().get(0);
      String type=value(f.getExpression()), block=value(arg.getExpression()), field=arg.getIdentifier().toString();
      need(Set.of("LootItemBlockStatePropertyCondition",BLOCK_FACTORY).contains(type)&&
           value(f).equals(type+".hasBlockStateProperties")&&Set.of("Blocks",BLOCKS).contains(block)&&
           field.matches("[A-Z][A-Z_0-9]*")&&value(arg).equals(block+"."+field),
           "Require direct authenticated block-state predicate and static native block field");
      args.add(new Arg(a(f),b(f),a(arg),b(arg),field));
     }
     approved.add(select.getExpression());
     sites.add(new Site(a(select),b(select),b(end),List.copyOf(args)));
     return super.visitMethodInvocation(call,v);
    }
   }.scan(u,null);
   return new Source(sites,from,to);
  }
 }
 private static String sha(String input)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8)));}
 private static void need(boolean x,String s){if(!x)throw new IllegalArgumentException(s);}
}
