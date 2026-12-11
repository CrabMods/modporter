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

/** Read-only front end for the strictly bounded feature bootstrap graph. No authored rewrites. */
public final class Forge1192FeatureBootstrapIntake {
 private static final String BUILDER="net.minecraft.core.RegistrySetBuilder", REGISTRIES="net.minecraft.core.registries.Registries",
  BOOTSTRAP="net.minecraft.data.worldgen.BootstapContext", HOLDER="net.minecraft.core.HolderGetter",
  KEY="net.minecraft.resources.ResourceKey", LOCATION="net.minecraft.resources.ResourceLocation", LIFECYCLE="com.mojang.serialization.Lifecycle";
 private static final Set<String> ROLES=Set.of("CONFIGURED_FEATURE","PLACED_FEATURE");
 private static final String EXACT_SDK="2c763707941873803b8b672d3d2bcef2e17ea8e3035cf13c43fa27d72ac4138a";
 private Forge1192FeatureBootstrapIntake(){}
 public record TypedEntry(String role,String namespace,String path) {}
 public record Draft(String relativeFile,String hash,List<String> orderedRoles,List<Probe> original, int callbackSites,List<TypedEntry> registrations) {}
 public static List<Owner> owners(){return owners(EXACT_SDK);}
 static List<Owner> owners(String authentic){
  if(!Set.of(EXACT_SDK,"7605b037b261dd01dd20a6a3d1ce03f9ae6a9b8acf232f3c455fd70b803f2d04",
      "a80e9ef499ed1ab9796ff02ff1d5b1ef1b6be7508bd2b96151e296bfe129cf12").contains(authentic))
   throw refused("Unknown exact original feature SDK");
  return List.of(BUILDER,REGISTRIES,BOOTSTRAP,HOLDER,KEY,LOCATION,
  "net.minecraft.core.Registry","net.minecraft.world.level.levelgen.feature.ConfiguredFeature",
  "net.minecraft.world.level.levelgen.placement.PlacedFeature").stream().map(n->new Owner(n,authentic)).toList();}
 private static String sha(String s){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));}catch(java.security.NoSuchAlgorithmException x){throw new AssertionError(x);}}
 private static IllegalArgumentException refused(String msg){return new IllegalArgumentException(msg);}
 private static final class Snapshot extends SimpleJavaFileObject {
  final String code;
  Snapshot(String f,String code){super(URI.create("mem:///"+f),Kind.SOURCE);this.code=code;}
  @Override public CharSequence getCharContent(boolean ignore){return code;}
 }
 public static Draft scan(String relative,String source)throws IOException {
  if(!relative.matches("src/main/java/[a-zA-Z0-9_/$]+\\.java") || source.contains("\\u"))throw refused("Unreviewed Java path or Unicode escape");
  var jc=ToolProvider.getSystemJavaCompiler(); var errors=new DiagnosticCollector<JavaFileObject>();
  try(var fm=jc.getStandardFileManager(errors,Locale.ROOT,StandardCharsets.UTF_8)){
   var task=(JavacTask)jc.getTask(null,fm,errors,List.of("-proc:none","--release","17"),null,List.of(new Snapshot(relative,source)));
   var unit=task.parse().iterator().next(); var sp=Trees.instance(task).getSourcePositions();
   if(errors.getDiagnostics().stream().anyMatch(d->d.getKind()==Diagnostic.Kind.ERROR))throw refused("Malformed feature bootstrap source");
   var h=sha(source);
   if(unit.getTypeDecls().size()!=1 || !(unit.getTypeDecls().get(0) instanceof ClassTree cl))throw refused("Closed top-level declaration required");
   require(cl.getKind()==Tree.Kind.CLASS && cl.getExtendsClause()==null && cl.getImplementsClause().isEmpty(),
        "Only a closed class can own the reviewed feature callbacks");
   var methods=new HashMap<String,MethodTree>();
   var declarations=new HashMap<String,VariableTree>();
   var registered=new LinkedHashSet<TypedEntry>();
   var referenced=new LinkedHashSet<TypedEntry>();
   var scannedKeys=new HashMap<String,TypedEntry>();
   for(var m:cl.getMembers())if(m instanceof VariableTree v && declarations.putIfAbsent(v.getName().toString(),v)!=null)
    throw refused("Ambiguous key declaration");
   for(var m:cl.getMembers())if(m instanceof MethodTree mt && methods.putIfAbsent(mt.getName().toString(),mt)!=null)throw refused("Overloaded graph callback/member");
   var chains=new ArrayList<MethodInvocationTree>();
   new TreeScanner<Void,Void>(){
    @Override public Void visitMethodInvocation(MethodInvocationTree t,Void a){
     if(t.getMethodSelect() instanceof MemberSelectTree m && m.getIdentifier().contentEquals("add") &&
        (m.getExpression() instanceof MethodInvocationTree || m.getExpression() instanceof NewClassTree)) chains.add(t);
     return super.visitMethodInvocation(t,a);
    }
   }.scan(cl,null);
   if(chains.size()!=2)throw refused("Require one closed two-role builder chain");
   require(!declarations.containsKey(cl.getSimpleName().toString()),"A value shadows the declared callback class qualifier");
   var outer=chains.get(0);
   long declarationsWithChain=declarations.values().stream()
      .filter(v->v.getInitializer()==outer && v.getModifiers().getFlags().containsAll(Set.of(
         javax.lang.model.element.Modifier.PRIVATE,javax.lang.model.element.Modifier.STATIC,javax.lang.model.element.Modifier.FINAL)))
      .count();
   require(declarationsWithChain==1,"Builder is not a private directly initialized static-final field");
   var rev=new ArrayList<MethodInvocationTree>(); ExpressionTree current=chains.get(0);
   while(current instanceof MethodInvocationTree call && call.getMethodSelect() instanceof MemberSelectTree sel && sel.getIdentifier().contentEquals("add")){
    rev.add(call);current=sel.getExpression();
   }
   if(rev.size()!=2 || !(current instanceof NewClassTree init) || init.getClassBody()!=null || !init.getArguments().isEmpty())
    throw refused("Require direct two-role standard builder constructor");
   var initName=init.getIdentifier().toString();
   if(!(initName.equals("RegistrySetBuilder")||initName.equals(BUILDER)))throw refused("Noncanonical builder syntax");
   Collections.reverse(rev);
   var q=new ArrayList<Probe>();
   q.add(Probe.constructor(relative,h,(int)sp.getStartPosition(unit,init),source.substring((int)sp.getStartPosition(unit,init),(int)sp.getEndPosition(unit,init)),BUILDER,List.of()));
   var roles=new ArrayList<String>();var callbacks=new HashSet<String>(); int callbackSites=0;
   for(var a:rev){
    if(a.getArguments().size()!=2 || !(a.getArguments().get(0) instanceof MemberSelectTree role) ||
       !(a.getArguments().get(1) instanceof MemberReferenceTree callback) ||
       !callback.getQualifierExpression().toString().contentEquals(cl.getSimpleName()))throw refused("Noncanonical closed callback reference");
    var id=role.getIdentifier().toString();
    if(!ROLES.contains(id)||roles.contains(id))throw refused("Unsupported or duplicate role "+id);
    roles.add(id);
    var own=role.getExpression().toString();
    if(!(own.equals("Registries")||own.equals(REGISTRIES)))throw refused("Noncanonical registry qualifier");
    int begin=(int)sp.getStartPosition(unit,role),end=(int)sp.getEndPosition(unit,role);
    q.add(Probe.qualifiedStaticField(relative,h,begin,source.substring(begin,end),REGISTRIES,id));
    var name=callback.getName().toString();var body=methods.get(name);
    if(body==null||!callbacks.add(name)||body.getBody()==null||body.getParameters().size()!=1 ||
       !body.getModifiers().getFlags().containsAll(Set.of(javax.lang.model.element.Modifier.STATIC,javax.lang.model.element.Modifier.PRIVATE))||
       !body.getReturnType().toString().equals("void"))throw refused("Unproved callback binding");
    var param=body.getParameters().get(0);
    if(!(param.getType() instanceof ParameterizedTypeTree pt)||
       !(pt.getType().toString().equals("BootstapContext")||pt.getType().toString().equals(BOOTSTRAP)))throw refused("Unexpected callback declaration");
    var select=a.getMethodSelect();begin=(int)sp.getStartPosition(unit,select);end=(int)sp.getEndPosition(unit,select);
    q.add(new Probe(relative,h,begin,end,source.substring(begin,end),BUILDER,"add",true,false,
      List.of(KEY,"net.minecraft.core.RegistrySetBuilder.RegistryBootstrap")));
    callbackSites+=proveCallback(relative,h,source,unit,sp,body,id,declarations,scannedKeys,registered,referenced,q);
   }
   require(registered.containsAll(referenced),"Unresolved or external holder key is outside the closed writer graph");
   return new Draft(relative,h,List.copyOf(roles),List.copyOf(q),callbackSites,List.copyOf(registered));
  }
 }
 private static int proveCallback(String file,String h,String src,CompilationUnitTree unit,SourcePositions pos,
                     MethodTree method,String callbackRole,Map<String,VariableTree> declarations,Map<String,TypedEntry> scannedKeys,
                     Set<TypedEntry> registered,Set<TypedEntry> referenced,List<Probe> q) {
  var ctx=method.getParameters().get(0).getName().toString();
  var bindings=new LinkedHashMap<String,String>();
  int before=q.size();
  for(var statement:method.getBody().getStatements()){
   if(statement instanceof VariableTree def &&
      def.getInitializer() instanceof MethodInvocationTree n &&
      n.getMethodSelect() instanceof MemberSelectTree m && identifier(m.getExpression(),ctx) &&
      m.getIdentifier().contentEquals("lookup")){
    require(n.getArguments().size()==1 && n.getArguments().get(0) instanceof MemberSelectTree,"Only canonical typed registry lookup is admitted");
    var role=(MemberSelectTree)n.getArguments().get(0);
    String choice=role.getIdentifier().toString();
    require(ROLES.contains(choice) && nativeRegistrySpelling(role.getExpression().toString()),"Unknown or noncanonical lookup role");
    String declared=def.getType().toString();
    require(declared.startsWith("HolderGetter<") || declared.startsWith(HOLDER+"<"),"Lookup binding requires an explicit HolderGetter type");
    require(bindings.putIfAbsent(def.getName().toString(),choice)==null && !def.getName().contentEquals(ctx),"Ambiguous local lookup binding");
    q.add(member(file,h,src,unit,pos,m,BOOTSTRAP,"lookup",List.of(KEY)));
    int f=(int)pos.getStartPosition(unit,role), e=(int)pos.getEndPosition(unit,role);
    q.add(Probe.qualifiedStaticField(file,h,f,src.substring(f,e),REGISTRIES,choice));
    continue;
   }
   if(!(statement instanceof ExpressionStatementTree expression &&
     expression.getExpression() instanceof MethodInvocationTree call &&
     call.getMethodSelect() instanceof MemberSelectTree select &&
     select.getIdentifier().contentEquals("register") && identifier(select.getExpression(),ctx))) {
    throw refused("Unproved statement/control flow or context escape");
   }
   var args=call.getArguments();
   require(args.size()==2 || args.size()==3, "Unsupported register form");
   var keyArg=args.get(0);
   require(keyArg instanceof IdentifierTree,"Registration key is not a closed static field");
   var keyName=((IdentifierTree)keyArg).getName().toString();
   require(!ctx.equals(keyName) && !bindings.containsKey(keyName),"Registration key shadows a lookup binding");
   var key=scannedKeys.computeIfAbsent(keyName,n->certifiedKey(file,h,src,unit,pos,declarations.get(n),q));
   require(key.role().equals(callbackRole),"Registration used the wrong native typed registry");
   require(registered.add(key),"Duplicate canonical registration "+key.role()+" "+key.namespace()+":"+key.path());
   q.add(member(file,h,src,unit,pos,select,BOOTSTRAP,"register",
      args.size()==2?List.of(KEY,"java.lang.Object"):List.of(KEY,"java.lang.Object",LIFECYCLE)));
   for(var arg:args){
    new TreeScanner<Void,Void>(){
     @Override public Void visitMethodInvocation(MethodInvocationTree call,Void v){
      if(call.getMethodSelect() instanceof MemberSelectTree m && m.getExpression() instanceof IdentifierTree id
           && bindings.containsKey(id.getName().toString())){
       require(m.getIdentifier().contentEquals("getOrThrow") && call.getArguments().size()==1,"Unsupported holder lookup use");
       var lookupKey=call.getArguments().get(0);
       require(lookupKey instanceof IdentifierTree,"Holder lookup key is not a closed static field");
       var lookupName=((IdentifierTree)lookupKey).getName().toString();
       require(!ctx.equals(lookupName) && !bindings.containsKey(lookupName),"Holder lookup key shadows a binding");
       var lookedUp=scannedKeys.computeIfAbsent(lookupName,n->certifiedKey(file,h,src,unit,pos,declarations.get(n),q));
       require(lookedUp.role().equals(bindings.get(id.getName().toString())),"Holder lookup used the wrong native typed registry");
       referenced.add(lookedUp);
       q.add(member(file,h,src,unit,pos,m,HOLDER,"getOrThrow",List.of(KEY)));
       scan(call.getArguments().get(0),v);
       return null;
      }
      return super.visitMethodInvocation(call,v);
     }
     @Override public Void visitIdentifier(IdentifierTree id,Void v){
      require(!id.getName().contentEquals(ctx) && !bindings.containsKey(id.getName().toString()),"Callback or holder lookup escaped");
      return null;
     }
     @Override public Void visitLambdaExpression(LambdaExpressionTree t,Void v){throw refused("Lambda not admitted in feature bootstrap proof");}
     @Override public Void visitMemberReference(MemberReferenceTree t,Void v){throw refused("Member reference not admitted in feature bootstrap proof");}
     @Override public Void visitClass(ClassTree t,Void v){throw refused("Nested class not admitted in feature bootstrap proof");}
     @Override public Void visitAssignment(AssignmentTree t,Void v){throw refused("Assignment not admitted in feature bootstrap proof");}
    }.scan(arg,null);
   }
  }
  return q.size()-before;
 }

 private static TypedEntry certifiedKey(String file,String h,String s,CompilationUnitTree unit,SourcePositions pos,
                                      VariableTree v,List<Probe> q) {
  require(v!=null && v.getModifiers().getFlags().containsAll(Set.of(javax.lang.model.element.Modifier.STATIC,javax.lang.model.element.Modifier.FINAL)),
      "Registration requires a physically declared static final key");
  require(v.getInitializer() instanceof MethodInvocationTree,"Registration key initializer is not canonical");
  var make=(MethodInvocationTree)v.getInitializer();
  require(make.getArguments().size()==2 && make.getMethodSelect() instanceof MemberSelectTree,"Registration key factory is not canonical");
  var select=(MemberSelectTree)make.getMethodSelect();
  require(select.getIdentifier().contentEquals("create") && (select.getExpression().toString().equals("ResourceKey")||select.getExpression().toString().equals(KEY)),
      "Registration key is not a canonical ResourceKey.create");
  require(make.getArguments().get(0) instanceof MemberSelectTree,"Registration key role is dynamic");
  var role=(MemberSelectTree)make.getArguments().get(0);var label=role.getIdentifier().toString();
  require(ROLES.contains(label) && nativeRegistrySpelling(role.getExpression().toString()),"Registration key role is not known and native");
  require(make.getArguments().get(1) instanceof NewClassTree,"Registration ResourceLocation is dynamic");
  var loc=(NewClassTree)make.getArguments().get(1);
  var spelling=loc.getIdentifier().toString();
  require(loc.getClassBody()==null && (spelling.equals("ResourceLocation")||spelling.equals(LOCATION)),"Registration location constructor is not canonical");
  var args=loc.getArguments();
  require(args.size()==1||args.size()==2,"Unsupported ResourceLocation constructor");
  var first=stringLiteral(args.get(0));var rest=args.size()==2?stringLiteral(args.get(1)):null;
  String ns,path;
  if(rest!=null){ns=first;path=rest;}
  else {int cut=first.indexOf(':'); ns=cut<0?"minecraft":first.substring(0,cut);path=cut<0?first:first.substring(cut+1);}
  require(ns.matches("[a-z0-9_.-]+") && !ns.equals(".")&&!ns.equals(".."),"Invalid or dynamic normalized registry namespace");
  require(!path.isEmpty(),"Missing concrete registration path");
  for(var part:path.split("/",-1)) require(part.matches("[a-z0-9_.-]+")&&!part.equals(".")&&!part.equals(".."),"Noncanonical native registry path");
  int a=(int)pos.getStartPosition(unit,select),b=(int)pos.getEndPosition(unit,select);
  q.add(Probe.qualifiedStatic(file,h,a,s.substring(a,b),KEY,"create",List.of(KEY,LOCATION)));
  a=(int)pos.getStartPosition(unit,role); b=(int)pos.getEndPosition(unit,role);
  q.add(Probe.qualifiedStaticField(file,h,a,s.substring(a,b),REGISTRIES,label));
  a=(int)pos.getStartPosition(unit,loc);b=(int)pos.getEndPosition(unit,loc);
  q.add(Probe.constructor(file,h,a,s.substring(a,b),LOCATION,args.stream().map(x->"java.lang.String").toList()));
  return new TypedEntry(label,ns,path);
 }
 private static String stringLiteral(ExpressionTree expr) {
  require(expr instanceof LiteralTree l && l.getValue() instanceof String,"Registration ResourceLocation is not a static string");
  return (String)((LiteralTree)expr).getValue();
 }
 private static boolean identifier(ExpressionTree t,String s){return t instanceof IdentifierTree id && id.getName().contentEquals(s);}
 private static boolean nativeRegistrySpelling(String s){return s.equals("Registries")||s.equals(REGISTRIES);}
 private static void require(boolean b,String m){if(!b)throw refused(m);}
 private static Probe member(String f,String h,String s,CompilationUnitTree unit,SourcePositions source,
                             MemberSelectTree node,String owner,String id,List<String> params) {
    int a=(int)source.getStartPosition(unit,node),b=(int)source.getEndPosition(unit,node);
    return new Probe(f,h,a,b,s.substring(a,b),owner,id,true,false,params);
 }

}
