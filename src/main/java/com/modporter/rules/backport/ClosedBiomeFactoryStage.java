package com.modporter.rules.backport;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.tools.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.io.IOException;

/** Private deterministic shape projector; no write, claims, or runtime admission. */
public final class ClosedBiomeFactoryStage {
 static final String NEW="net.minecraft.core.Registry.", OLD="net.minecraft.core.registries.Registries.",
   ADAPTER="com.modporter.compat.forge1192.worldgen.ScopedBiomeLookup1192";
 static final String FEATURE="PLACED_FEATURE", CARVER="CONFIGURED_CARVER";
 record Edit(int start,int end,String target) {}
 public record EditPlan(String projected,List<Edit> edits) {}
 static void require(boolean ok,String message){if(!ok)throw new IllegalArgumentException(message);}
 static String terminal(Tree node){return node instanceof MemberSelectTree s?s.getIdentifier().toString():node.toString();}
 static boolean literal(Tree node,String value){return node instanceof IdentifierTree i && i.getName().contentEquals(value);}
 static boolean role(Tree node,String value){return node instanceof MemberSelectTree s && s.getIdentifier().contentEquals(value) &&
   s.getExpression().toString().equals(OLD.substring(0,OLD.length()-1));}
 static MethodInvocationTree call(Tree node,String name,int argc){
   require(node instanceof MethodInvocationTree,"Expected explicit call "+name);var m=(MethodInvocationTree)node;
   require(m.getTypeArguments().isEmpty()&&m.getArguments().size()==argc&&m.getMethodSelect() instanceof MemberSelectTree && terminal(m.getMethodSelect()).equals(name),"Unexpected call: "+name);
   return m;
 }
 static ExpressionTree recv(MethodInvocationTree m){return ((MemberSelectTree)m.getMethodSelect()).getExpression();}
 static NewClassTree construct(Tree node,String name,int argc){
   require(node instanceof NewClassTree,"Expected direct new "+name);var n=(NewClassTree)node;
   require(n.getClassBody()==null&&n.getEnclosingExpression()==null&&n.getTypeArguments().isEmpty()&&
      n.getArguments().size()==argc&&n.getIdentifier().toString().equals(name),"Not a direct closed ctor: "+name);
   return n;
 }
 public static EditPlan plan(String input)throws IOException{
   require(input.length()<1_000_000,"Closed Java source too large");
   var src=new SimpleJavaFileObject(URI.create("string:///Factory.java"),JavaFileObject.Kind.SOURCE){
     @Override public CharSequence getCharContent(boolean ignoreEncodingErrors){return input;}
   };
   var java=ToolProvider.getSystemJavaCompiler();require(java!=null,"JDK required");
   var diags=new DiagnosticCollector<JavaFileObject>();
   try(var manager=java.getStandardFileManager(diags,null,StandardCharsets.UTF_8)){
    var task=(JavacTask)java.getTask(null,manager,diags,List.of("-proc:none","--release","17"),null,List.of(src));
    var unit=task.parse().iterator().next();
    require(diags.getDiagnostics().stream().noneMatch(x->x.getKind()==Diagnostic.Kind.ERROR),"Unparsed source");
    require(unit.getImports().stream().noneMatch(i->i.isStatic()||i.getQualifiedIdentifier().toString().endsWith(".*")),
      "Foreign import or static import");
    require(unit.getImports().stream().filter(i->i.getQualifiedIdentifier().toString().equals("java.util.Map")).count()==1,
        "No explicit native java.util.Map import");
    require(unit.getImports().stream().filter(i->i.getQualifiedIdentifier().toString().equals(
        "net.minecraft.world.level.levelgen.GenerationStep")).count()==1, "No explicit native GenerationStep import");
    Set<String> guardedNames=Set.of("Map","GenerationStep");
    new TreeScanner<Void,Void>(){
     @Override public Void visitClass(ClassTree n,Void v){
      require(!guardedNames.contains(n.getSimpleName().toString()),"Shadowed reviewed owner");return super.visitClass(n,v);
     }
     @Override public Void visitVariable(VariableTree n,Void v){
      require(!guardedNames.contains(n.getName().toString()),"Shadowed reviewed owner");return super.visitVariable(n,v);
     }
     @Override public Void visitTypeParameter(TypeParameterTree n,Void v){
      require(!guardedNames.contains(n.getName().toString()),"Shadowed reviewed owner");return super.visitTypeParameter(n,v);
     }
    }.scan(unit,null);
    var positions=Trees.instance(task).getSourcePositions();
    var edited=new ArrayList<Edit>();
    class Visitor extends TreeScanner<Void,Void>{
     int start(Tree t){return Math.toIntExact(positions.getStartPosition(unit,t));}
     int end(Tree t){return Math.toIntExact(positions.getEndPosition(unit,t));}
     @Override public Void visitMethod(MethodTree n,Void v){
      var body=n.getBody(); if(body==null||n.getReturnType()==null||!terminal(n.getReturnType()).equals("BiomeGenerationSettings"))return null;
      require(n.getModifiers().getFlags().contains(javax.lang.model.element.Modifier.STATIC)&&n.getTypeParameters().isEmpty(),"Unknown callable scope");
      require(body.getStatements().size()==2&&body.getStatements().get(0) instanceof VariableTree &&
          body.getStatements().get(1) instanceof ReturnTree,"Escaping or delegated biome carrier");
      var closure=(VariableTree)body.getStatements().get(0);String name=closure.getName().toString();
      require(closure.getType()==null||closure.getType().toString().equals("var"),"Unsupported explicit receiver type");
      var access=construct(closure.getInitializer(),"RegistryAccess.ImmutableRegistryAccess",1);
      var map=call(access.getArguments().get(0),"of",4);
      require(recv(map).toString().equals("Map"),"Not reviewed map type qualifier");
      var a=map.getArguments();
      var params=n.getParameters().stream().map(x->x.getName().toString()).toList();
      require(params.size()==4&&n.getParameters().stream().map(x->x.getType().toString()).toList().equals(List.of(
        "Registry<PlacedFeature>","Registry<ConfiguredWorldCarver<?>>",
        "ResourceKey<PlacedFeature>","ResourceKey<ConfiguredWorldCarver<?>>")),
        "Unknown or unclosed public factory ABI");
      require(role(a.get(0),FEATURE)&&role(a.get(2),CARVER)&&a.get(1) instanceof IdentifierTree&&
          a.get(3) instanceof IdentifierTree&&literal(a.get(1),params.get(0))&&literal(a.get(3),params.get(1)),"Undefined, duplicate, or computed owner roles");
      var build=call(((ReturnTree)body.getStatements().get(1)).getExpression(),"build",0);
      ExpressionTree cursor=recv(build);int count=0;
      while (cursor instanceof MethodInvocationTree member && member.getMethodSelect() instanceof MemberSelectTree select) {
       String func=select.getIdentifier().toString();
       require(++count<=32&&Set.of("addFeature","addCarver").contains(func)&&member.getArguments().size()==2&&
         member.getTypeArguments().isEmpty()&&literal(member.getArguments().get(1),params.get(func.equals("addFeature")?2:3)),"Escaping, dynamic or unknown member in biome chain");
       cursor=select.getExpression();
      }
      if(cursor instanceof ParenthesizedTree p)cursor=p.getExpression();
      require(count>0,"No typed holder operations");
      var ctor=construct(cursor,"BiomeGenerationSettings.Builder",2);
      for(int i=0;i<2;i++){
       var getter=call(ctor.getArguments().get(i),"lookupOrThrow",1);
       require(literal(recv(getter),name)&&role(getter.getArguments().get(0),i==0?FEATURE:CARVER),"Foreign, reversed, or dynamic lookup");
      }
      for(Tree segment: List.of(ctor,a.get(0),a.get(2))) {
       var original=input.substring(start(segment),end(segment));
       require(!original.contains("//")&&!original.contains("/*")&&!original.contains("\\u"),"Would discard authored source or Unicode escapes");
      }
      edited.add(new Edit(start(a.get(0)),end(a.get(0)),NEW+FEATURE+"_REGISTRY"));
      edited.add(new Edit(start(a.get(2)),end(a.get(2)),NEW+CARVER+"_REGISTRY"));
      edited.add(new Edit(start(ctor),end(ctor),ADAPTER+".ordered("+name+").builder()"));
      return null;
     }
    }
    new Visitor().scan(unit,null);
    require(!edited.isEmpty()&&edited.size()<=96,"No bounded biome carrier");
    edited.sort(Comparator.comparingInt(Edit::start));
    StringBuilder out=new StringBuilder();int before=0;
    for(var change:edited){require(change.start>=before&&change.end<=input.length(),"Overlapping or malformed spans");
     out.append(input,before,change.start).append(change.target);before=change.end;}
    return new EditPlan(out.append(input,before,input.length()).toString(),List.copyOf(edited));
   }
 }
 public static void main(String[] args)throws Exception {
   var input=java.nio.file.Files.readString(java.nio.file.Path.of(args[0]));
   System.out.print(plan(input).projected());
 }
}
