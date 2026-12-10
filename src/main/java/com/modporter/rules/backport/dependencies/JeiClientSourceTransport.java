package com.modporter.rules.backport.dependencies;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter;
import java.io.IOException;
import java.util.*;
import org.objectweb.asm.Opcodes;

/** Exact, project-independent JEI render/selector transport for the reviewed 15→11 ABI. */
public final class JeiClientSourceTransport {
 private static final String MIXIN="org.spongepowered.asm.mixin.Mixin";
 private static final String WRAP="com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation";
 private static final String HANDLER="mezz.jei.gui.events.GuiEventHandler";
 private static final String SRC_GR="net.minecraft.client.gui.GuiGraphics";
 private static final String DST_GR="com.mojang.blaze3d.vertex.PoseStack";
 private static final String SLOTS="mezz.jei.api.gui.ingredient.IRecipeSlotsView";
 private static final String DRAWABLE="mezz.jei.api.gui.drawable.IDrawable";
 private static final String ANIMATED="mezz.jei.api.gui.drawable.IDrawableAnimated";
 private static final String FONT="net.minecraft.client.gui.Font";
 private static final String OLD="(Lnet/minecraft/client/gui/screens/Screen;Lnet/minecraft/client/gui/GuiGraphics;II)V";
 private static final String NEW="(Lnet/minecraft/client/gui/screens/Screen;Lcom/mojang/blaze3d/vertex/PoseStack;II)V";
 private static final String METHOD="onDrawScreenPost";
 private static final String CALL_OWNER="mezz/jei/api/runtime/IScreenHelper";
 private static final String CALL_NAME="getGuiClickableArea";
 private static final String CALL_DESC="(Lnet/minecraft/client/gui/screens/inventory/AbstractContainerScreen;DD)Ljava/util/stream/Stream;";
 private static final String SOURCE_SHA="e3d8f2c4028fa431368d42bde25b92b2210bddd2e1fb59a932d0c2cc62dd3587";
 private static final String TARGET_SHA="dc81ba6506182d27efc46727200458aa284bdaca60ff1dd4976b19d3e818f76a";
 private record Unit(String key,CompilationUnit tree) {}
 private record Method(Unit owner,ClassOrInterfaceDeclaration type,MethodDeclaration decl,Parameter param,boolean entry) {}
 public record Plan(Map<String,String> edits,List<String> errors) {
  public Plan { edits=Map.copyOf(edits); errors=List.copyOf(errors); }
 }
 private JeiClientSourceTransport(){}

 public static Plan inspect(Map<String,String> java,byte[] sourceJei,byte[] targetJei,boolean provedDefaultFontShadow) {
  try {
   var call=new DependencyInvokeWitness.Call(CALL_OWNER,CALL_NAME,CALL_DESC,Opcodes.INVOKEINTERFACE);
   DependencyInvokeWitness.requireUnique(sourceJei,SOURCE_SHA,new DependencyInvokeWitness.Method(HANDLER.replace('.','/'),METHOD,OLD),call);
   DependencyInvokeWitness.requireUnique(targetJei,TARGET_SHA,new DependencyInvokeWitness.Method(HANDLER.replace('.','/'),METHOD,NEW),call);
   var parser=new JavaParser(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17));
   var units=new ArrayList<Unit>();
   var owners=new HashMap<String,Unit>();
   for(var input:new TreeMap<>(java).entrySet()){
    String src=input.getValue();
    if(!src.contains("mezz.jei")&&!src.contains("GuiGraphics"))continue;
    var result=parser.parse(src);
    require(result.isSuccessful()&&result.getResult().isPresent(),"Cannot parse JEI/source render unit "+input.getKey());
    var c=result.getResult().orElseThrow();
    String pkg=c.getPackageDeclaration().map(x->x.getNameAsString()).orElse("");
    Unit u=new Unit(input.getKey(),c);
    units.add(u);
    for(var t:c.getTypes())if(t instanceof ClassOrInterfaceDeclaration)
      require(owners.putIfAbsent(pkg+"."+t.getNameAsString(),u)==null,"Duplicate declaration "+t.getNameAsString());
   }
   var dirty=new LinkedHashMap<String,Unit>();
   var methods=new ArrayList<Method>();
   for(Unit u:units){
    var c=u.tree;
    boolean hasGui=ownImport(c,SRC_GR);
    boolean callsJei=ownImport(c,SLOTS)||ownImport(c,DRAWABLE)||ownImport(c,ANIMATED);
    if(!hasGui&&!ownImport(c,HANDLER))continue;
    if(!callsJei&&!ownImport(c,HANDLER))continue; // unrelated GUI conversions belong to other passes
    LexicalPreservingPrinter.setup(c);
    if(ownImport(c,HANDLER))transportMixin(u,dirty);
    if(!hasGui||!callsJei)continue;
    require(c.getTypes().size()==1 && c.getType(0) instanceof ClassOrInterfaceDeclaration,"Ambiguous JEI Java owner "+u.key);
    var t=(ClassOrInterfaceDeclaration)c.getType(0);
    require(t.getFullyQualifiedName().isPresent(),"JEI source type requires a package");
    for(var m:t.getMethods()){
     var picked=m.getParameters().stream().filter(q->q.getType().asString().equals("GuiGraphics")).toList();
     if(picked.isEmpty())continue;
     require(picked.size()==1&&!m.isStatic()&&m.getType().isVoidType(),"Unexpected GuiGraphics callback shape");
     var p=picked.get(0);
     boolean entry=m.getNameAsString().equals("draw")&&m.getParameters().size()==5
       &&ownImport(c,SLOTS)&&m.getParameter(1).getType().asString().equals("IRecipeSlotsView")
       &&m.getParameter(2)==p&&m.getParameter(3).getType().asString().equals("double")&&m.getParameter(4).getType().asString().equals("double");
     require(entry&&(m.isPublic()&&m.getAnnotationByName("Override").isPresent())
          ||!entry&&m.isProtected()&&ownImport(c,DRAWABLE)
            &&m.getParameter(m.getParameters().size()-1).getType().asString().equals("IDrawable"),
         "Unaudited JEI render callback "+m.getNameAsString());
     methods.add(new Method(u,t,m,p,entry));
    }
    long typed=c.findAll(ClassOrInterfaceType.class).stream().filter(q->q.getNameAsString().equals("GuiGraphics")).count();
    require(typed==methods.stream().filter(m->m.owner==u).count(),"Unreviewed GuiGraphics use in JEI source "+u.key);
   }
   var consumed=Collections.newSetFromMap(new IdentityHashMap<Method,Boolean>());
   for(Method m:methods){
    var graphics=m.param.getNameAsString();
    var refs=m.decl.getBody().orElseThrow().findAll(NameExpr.class).stream()
        .filter(n->n.getNameAsString().equals(graphics)).toList();
    require(!refs.isEmpty(),"Unused JEI render parameter");
    for(var ref:refs){
     require(ref.getParentNode().orElseThrow() instanceof MethodCallExpr,"Graphics value escapes audited call");
     var mv=(MethodCallExpr)ref.getParentNode().orElseThrow();var a=mv.getArguments();
     if(mv.getScope().orElse(null)==ref){
      require(mv.getNameAsString().equals("drawString")&&(a.size()==5||a.size()==6)
          &&mv.getParentNode().orElse(null) instanceof com.github.javaparser.ast.stmt.ExpressionStmt
          &&ownImport(m.owner.tree,FONT)&&a.get(0).isNameExpr(),"Unaudited Graphics drawing operation");
      var fontName=a.get(0).asNameExpr().getNameAsString();
      require(m.decl.findAll(VariableDeclarator.class).stream().filter(v->v.getNameAsString().equals(fontName)&&v.getType().asString().equals("Font")).count()==1,
          "Font receiver type not proved");
      boolean shadow;
      if(a.size()==5){ require(provedDefaultFontShadow,"Source renderer default shadow not authenticated");shadow=true; }
      else { require(a.get(5).isBooleanLiteralExpr(),"Nonliteral renderer shadow argument");shadow=a.get(5).asBooleanLiteralExpr().getValue(); }
      var replacement=new MethodCallExpr(new NameExpr(fontName),shadow?"drawShadow":"draw");
      replacement.addArgument(new NameExpr(graphics));
      for(int i=1;i<=4;i++)replacement.addArgument(a.get(i).clone());
      mv.replace(replacement);
     } else {
      int idx=-1;for(int i=0;i<a.size();i++)if(a.get(i)==ref)idx=i;
      require(idx>=0,"Graphics value escapes audited arguments");
      if(mv.getNameAsString().equals("draw")&&idx==0&&(a.size()==1||a.size()==3)){
       require(mv.getScope().isPresent()&&mv.getScope().get().isFieldAccessExpr(),"JEI drawable owner not typed");
       var fld=mv.getScope().get().asFieldAccessExpr();
       require(fld.getScope().isThisExpr()&&isDrawable(m.type,m.owner,fld.getNameAsString(),owners),"JEI drawable field owner not proved");
      }else{
       require(mv.getScope().isEmpty()||mv.getScope().get().isThisExpr(),"Unknown helper receiver");
       final int argIndex=idx;
       var candidates=methods.stream().filter(h->!h.entry&&h.decl.getNameAsString().equals(mv.getNameAsString())
         &&h.decl.getParameters().size()==a.size()&&h.decl.getParameter(argIndex)==h.param
         &&ancestor(m.type,m.owner,h.type,owners)).toList();
       require(candidates.size()==1,"Unresolved render helper "+mv.getNameAsString());
       consumed.add(candidates.get(0));
      }
     }
    }
   }
   for(Method m:methods){
    require(m.entry||consumed.contains(m),"Unreferenced graphics helper remains");
    m.param.setType("PoseStack");
    var c=m.owner.tree;
    if(!ownImport(c,DST_GR)){
     var expected=c.getImports().stream().filter(x->x.getNameAsString().equals(SRC_GR)).findFirst().orElseThrow();
     expected.setName(DST_GR);
    }
    dirty.put(m.owner.key,m.owner);
   }
   var out=new LinkedHashMap<String,String>();
   for(var e:dirty.values())out.put(e.key,LexicalPreservingPrinter.print(e.tree));
   return new Plan(out,List.of());
  }catch(IOException|RuntimeException e){return new Plan(Map.of(),List.of("JEI source/ABI not proved: "+e.getMessage()));}
 }

 private static void transportMixin(Unit u,Map<String,Unit> dirty){
  var c=u.tree;
  require(ownImport(c,MIXIN)&&ownImport(c,WRAP),"Unreviewed JEI handler call");
  var owners=c.findAll(ClassOrInterfaceDeclaration.class).stream().filter(t->t.getAnnotationByName("Mixin")
    .map(a->a.isSingleMemberAnnotationExpr()&&a.asSingleMemberAnnotationExpr().getMemberValue().toString().equals("GuiEventHandler.class")).orElse(false)).toList();
  require(owners.size()==1,"Expected one typed JEI Mixin owner");
  var wrapped=owners.get(0).getMethods().stream().flatMap(m->m.getAnnotationByName("WrapOperation").stream()).toList();
  require(wrapped.size()==1&&wrapped.get(0).isNormalAnnotationExpr(),"Expected one explicit JEI wrap operation");
  var pairs=wrapped.get(0).asNormalAnnotationExpr().getPairs();
  Expression value=pair(pairs,"method"),at=pair(pairs,"at"),remap=pair(pairs,"remap");
  require(value.isStringLiteralExpr()&&at.isNormalAnnotationExpr()&&at.asNormalAnnotationExpr().getNameAsString().equals("At")&&remap.isBooleanLiteralExpr()&&!remap.asBooleanLiteralExpr().getValue(),"Unreviewed JEI wrap shape");
  var atPairs=at.asNormalAnnotationExpr().getPairs();var kind=pair(atPairs,"value");var target=pair(atPairs,"target");
  require(kind.isStringLiteralExpr()&&kind.asStringLiteralExpr().asString().equals("INVOKE")&&target.isStringLiteralExpr()
     &&target.asStringLiteralExpr().asString().equals("L"+CALL_OWNER+";"+CALL_NAME+CALL_DESC),"Unreviewed wrapped invoke");
  var s=value.asStringLiteralExpr();
  require(s.asString().equals(METHOD+OLD)||s.asString().equals(METHOD+NEW),"Unreviewed JEI selector transport");
  if(s.asString().equals(METHOD+OLD)){
   require(s.replace(new StringLiteralExpr(METHOD+NEW)),"Cannot replace exact JEI selector node");
   dirty.put(u.key,u);
  }
 }
 private static Expression pair(List<MemberValuePair> a,String key){
  var f=a.stream().filter(x->x.getNameAsString().equals(key)).toList();
  require(f.size()==1,"Missing/duplicate annotation key "+key);return f.get(0).getValue();
 }
 private static boolean ownImport(CompilationUnit c,String f){
  return c.getImports().stream().anyMatch(i->!i.isAsterisk()&&!i.isStatic()&&i.getNameAsString().equals(f));
 }
 private static ClassOrInterfaceDeclaration enclosing(Unit u,String f){
   return u.tree.getTypes().stream().filter(t->t.getFullyQualifiedName().orElse("").equals(f)&&t instanceof ClassOrInterfaceDeclaration)
     .map(t->(ClassOrInterfaceDeclaration)t).findFirst().orElseThrow();
 }
 private static String parentName(ClassOrInterfaceDeclaration owner,Unit u){
  if(owner.getExtendedTypes().size()!=1)return "";
  var name=owner.getExtendedTypes().get(0).getNameWithScope();
  if(name.contains("."))return name;
  return u.tree.getImports().stream().filter(x->!x.isAsterisk()&&!x.isStatic()&&x.getName().getIdentifier().equals(name))
    .map(x->x.getNameAsString()).findFirst().orElse(u.tree.getPackageDeclaration().map(x->x.getNameAsString()+".").orElse("")+name);
 }
 private static boolean ancestor(ClassOrInterfaceDeclaration t,Unit u,ClassOrInterfaceDeclaration e,Map<String,Unit> owners){
  var seen=new HashSet<String>();
  while(t!=e){
   String f=parentName(t,u);if(!seen.add(f)||!owners.containsKey(f))return false;
   u=owners.get(f);t=enclosing(u,f);
  }
  return true;
 }
 private static boolean isDrawable(ClassOrInterfaceDeclaration t,Unit u,String name,Map<String,Unit> owners){
  var seen=new HashSet<String>();
  for(;;){
   var fields=t.getFields().stream().flatMap(f->f.getVariables().stream()).filter(x->x.getNameAsString().equals(name)).toList();
   if(!fields.isEmpty())return fields.size()==1&&(fields.get(0).getType().asString().equals("IDrawable")&&ownImport(u.tree,DRAWABLE)
           ||fields.get(0).getType().asString().equals("IDrawableAnimated")&&ownImport(u.tree,ANIMATED));
   String f=parentName(t,u);if(!seen.add(f)||!owners.containsKey(f))return false;
   u=owners.get(f);t=enclosing(u,f);
  }
 }
 private static void require(boolean p,String message){if(!p)throw new IllegalArgumentException(message);}
}
