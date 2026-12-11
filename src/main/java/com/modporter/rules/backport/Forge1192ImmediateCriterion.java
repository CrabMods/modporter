package com.modporter.rules.backport;

import com.modporter.core.provenance.VerifiedJavaNativeSpans.*;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import javax.tools.*;

/** Scoped composition of an immediately consumed native criterion, not a migration of public types or trigger codecs. */
public final class Forge1192ImmediateCriterion {
    private static final String PKG="net.minecraft.advancements.critereon.";
    private static final String CONTEXT=PKG+"ContextAwarePredicate";
    private static final String ENTITY=PKG+"EntityPredicate";
    private static final String COMPOSITE=ENTITY+"$Composite";
    private static final String TARGET=ENTITY+".Composite";
    private static final String CONDITION="net.minecraft.world.level.storage.loot.predicates.LootItemCondition";
    private static final String LOOT="net.minecraft.world.level.storage.loot.LootContext";
    private static final String SERIAL=PKG+"SerializationContext";
    private static final String BUILDER=ENTITY+"$Builder";
    private static final String ENTITY_TYPE="net.minecraft.world.entity.EntityType";
    private record Role(int start,int end,String owner,String name,boolean isMethod,boolean stat,List<String> args){}
    private record Site(int start,int nameEnd,int terminalEnd,String terminal,String oldOwner,String method,int anyBegin,String anyText,List<Role> roles) {}
    public record Draft(String target,List<Probe> original,List<Probe> legacy,int firstLine){}
    private Forge1192ImmediateCriterion(){}
    public static List<Owner> owners(List<Artifact> cp,boolean legacy) {
        return List.of(legacy?COMPOSITE:CONTEXT,ENTITY,CONDITION,LOOT,SERIAL,BUILDER,ENTITY_TYPE).stream()
            .map(x->new Owner(x,cp.get(0).sha256())).toList();
    }
    public static Draft stage(String file,String input,boolean typed)throws Exception {
        var parsed=sites(file,input,typed);var plans=parsed.sites;require(!plans.isEmpty()&&plans.size()<=16,"No bounded immediately consumed native criterion");
        plans.sort(Comparator.comparingInt(Site::start));
        var result=new StringBuilder();int pending=0;
        if(parsed.importStart>=0){result.append(input,0,parsed.importStart);pending=parsed.importEnd;}
        record Target(int start,int factoryEnd,int terminalEnd,int any,String method,String terminal,String anyText,List<Role> roles){}
        var aimed=new ArrayList<Target>();var src=new ArrayList<Probe>();
        String beforeSha=sha(input);
        for(var s:plans) {
            require(s.start>=pending,"Overlapping criterion factory scope");
            String replacement=TARGET+"."+s.method;
            result.append(input,pending,s.start);
            int start=result.length(),end=start+replacement.length();
            int delta=replacement.length()-(s.nameEnd-s.start);
            result.append(replacement).append(input,s.nameEnd,s.terminalEnd);pending=s.terminalEnd;
            src.add(Probe.qualifiedStatic(file,beforeSha,s.start,input.substring(s.start,s.nameEnd),s.oldOwner,s.method,factoryArgs(s.method)));
            src.add(new Probe(file,beforeSha,s.start,s.terminalEnd,input.substring(s.start,s.terminalEnd),
                CONTEXT,s.terminal,true,false,terminalArgs(s.terminal)));
            if(s.anyBegin>=0)
                src.add(Probe.qualifiedStaticField(file,beforeSha,s.anyBegin,s.anyText,ENTITY,"ANY"));
            for(var r:s.roles)src.add(probe(file,beforeSha,input,r,0));
            int endUse=start+(s.terminalEnd-s.start)+delta;
            aimed.add(new Target(start,end,endUse,s.anyBegin<0?-1:start+(s.anyBegin-s.start)+delta,s.method,s.terminal,s.anyText,s.roles.stream().map(r->new Role(r.start+start-s.start+delta,r.end+start-s.start+delta,r.owner,r.name,r.isMethod,r.stat,r.args)).toList()));
        }
        String target=result.append(input,pending,input.length()).toString(),t=sha(target);
        var legacy=new ArrayList<Probe>();
        for(var s:aimed){
            legacy.add(Probe.qualifiedStatic(file,t,s.start,target.substring(s.start,s.factoryEnd),COMPOSITE,s.method,factoryArgs(s.method)));
            legacy.add(new Probe(file,t,s.start,s.terminalEnd,target.substring(s.start,s.terminalEnd),
                COMPOSITE,s.terminal,true,false,terminalArgs(s.terminal)));
            for(var r:s.roles)legacy.add(probe(file,t,target,r,0));
            if(s.any>=0)legacy.add(Probe.qualifiedStaticField(file,t,s.any,s.anyText,ENTITY,"ANY"));
        }
        return new Draft(target,List.copyOf(src),List.copyOf(legacy),
            1+(int)input.substring(0,plans.get(0).start).chars().filter(x->x=='\n').count());
    }
    private static Probe probe(String f,String h,String source,Role r,int shift){
        int a=r.start+shift,b=r.end+shift;
        return new Probe(f,h,a,b,source.substring(a,b),r.owner,r.name,r.isMethod,r.stat,r.args,r.stat);
    }
    private static List<String> factoryArgs(String kind){return List.of(kind.equals("create")?CONDITION+"[]":ENTITY);}
    private static List<String> terminalArgs(String kind){return List.of(kind.equals("matches")?LOOT:SERIAL);}
    private record Parsed(List<Site> sites,int importStart,int importEnd){}
    private static Parsed sites(String file,String input,boolean typed)throws Exception {
        require(file.matches("src/main/java/[a-zA-Z0-9_/$.-]+[.]java")&&input.length()<1_000_000,"Invalid reviewed criterion file");
        var compiler=ToolProvider.getSystemJavaCompiler();require(compiler!=null,"A full JDK is required for criterion proof");
        var src=new SimpleJavaFileObject(URI.create("string:///"+file),JavaFileObject.Kind.SOURCE){
            @Override public CharSequence getCharContent(boolean ignoreEncodingErrors){return input;}
        };
        var errors=new DiagnosticCollector<JavaFileObject>();
        try(var manager=compiler.getStandardFileManager(errors,null,StandardCharsets.UTF_8)){
            var task=(JavacTask)compiler.getTask(null,manager,errors,List.of("-proc:none","--release","17"),null,List.of(src));
            var unit=task.parse().iterator().next();
            require(errors.getDiagnostics().stream().noneMatch(e->e.getKind()==Diagnostic.Kind.ERROR),"Unparsed criterion source");
            var where=Trees.instance(task).getSourcePositions();
            var all=new ArrayList<Site>();var unresolved=new ArrayList<String>();
            int importStart=-1,importEnd=-1;
            for(var imp:unit.getImports()){
                String q=imp.getQualifiedIdentifier().toString();
                if(q.equals(CONTEXT)&&!imp.isStatic()){
                    require(importStart<0,"Duplicate criterion import");
                    importStart=Math.toIntExact(where.getStartPosition(unit,imp));
                    importEnd=Math.toIntExact(where.getEndPosition(unit,imp));
                    require(input.substring(importStart,importEnd).matches("import[ \t]+"+java.util.regex.Pattern.quote(CONTEXT)+"[ \t]*;"),
                        "Noncanonical criterion import must not be rewritten");
                }else if(q.startsWith(CONTEXT+".")||q.equals(PKG+"*")||imp.isStatic()&&q.startsWith(ENTITY+".")){
                    require(false,"Wildcard or static criterion import is unsupported");
                }
            }
            var approvedNames=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            new TreePathScanner<Void,Void>(){
                int begin(Tree t){return Math.toIntExact(where.getStartPosition(unit,t));}
                int end(Tree t){return Math.toIntExact(where.getEndPosition(unit,t));}
                String text(Tree t){return input.substring(begin(t),end(t));}
                Object simpleCall(Tree t,String name,int arity){
                    if(!(t instanceof MethodInvocationTree call)||!call.getTypeArguments().isEmpty()||
                        call.getArguments().size()!=arity||!(call.getMethodSelect() instanceof MemberSelectTree m)||
                        !m.getIdentifier().contentEquals(name)||!text(m).equals(text(m.getExpression())+"."+name))return null;
                    return m;
                }
                @Override public Void visitImport(ImportTree tree,Void unused){return null;}
                @Override public Void visitIdentifier(IdentifierTree tree,Void unused){
                    if(tree.getName().contentEquals("ContextAwarePredicate")&&!approvedNames.contains(tree))
                        unresolved.add("unconsumed criterion type reference");
                    return super.visitIdentifier(tree,unused);
                }
                @Override public Void visitMemberSelect(MemberSelectTree tree,Void unused){
                    if(tree.getIdentifier().contentEquals("ContextAwarePredicate")&&text(tree).equals(CONTEXT)&&!approvedNames.contains(tree))
                        unresolved.add("unconsumed criterion type reference");
                    return super.visitMemberSelect(tree,unused);
                }
                @Override public Void visitMemberReference(MemberReferenceTree f,Void unused){
                    if((f.getName().contentEquals("create")&&Set.of("ContextAwarePredicate",CONTEXT).contains(f.getQualifierExpression().toString()))||
                       (f.getName().contentEquals("wrap")&&Set.of("EntityPredicate",ENTITY).contains(f.getQualifierExpression().toString())))
                        unresolved.add("native criterion method reference");
                    return super.visitMemberReference(f,unused);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree factory,Void unused){
                    if(!(factory.getMethodSelect() instanceof MemberSelectTree select))
                        return super.visitMethodInvocation(factory,unused);
                    String name=select.getIdentifier().toString(),q=select.getExpression().toString();
                    String owner=null;
                    if (name.equals("create")&&Set.of("ContextAwarePredicate",CONTEXT).contains(q))owner=CONTEXT;
                    if (name.equals("wrap")&&Set.of("EntityPredicate",ENTITY).contains(q))owner=ENTITY;
                    if (owner==null)return super.visitMethodInvocation(factory,unused);
                    var parent=getCurrentPath().getParentPath();
                    if(!text(select).equals(q+"."+name)||!factory.getTypeArguments().isEmpty()||factory.getArguments().size()>16||
                       factory.getArguments().stream().anyMatch(t->t instanceof LiteralTree l&&l.getValue()==null)||
                       parent==null||!(parent.getLeaf() instanceof MemberSelectTree out)||out.getExpression()!=factory||
                       parent.getParentPath()==null||!(parent.getParentPath().getLeaf() instanceof MethodInvocationTree terminal)||
                       terminal.getMethodSelect()!=out||!terminal.getTypeArguments().isEmpty()||terminal.getArguments().size()!=1||
                       !Set.of("matches","toJson").contains(out.getIdentifier().toString())){
                        unresolved.add("escaping, reflective, or unresolved criterion shape");
                        return super.visitMethodInvocation(factory,unused);
                    }
                    int any=-1;String anyText="";var roles=new ArrayList<Role>();
                    if(name.equals("wrap")){
                        if(factory.getArguments().size()!=1){unresolved.add("Unsupported entity predicate arity");return super.visitMethodInvocation(factory,unused);}
                        Tree arg=factory.getArguments().get(0);
                        if(arg instanceof MemberSelectTree constant && constant.getIdentifier().contentEquals("ANY") &&
                            Set.of("EntityPredicate",ENTITY).contains(constant.getExpression().toString())){
                            any=begin(constant);anyText=text(constant);
                        }else if(typed&&out.getIdentifier().contentEquals("toJson")&&
                                 simpleCall(arg,"build",0) instanceof MemberSelectTree build &&
                                 simpleCall(build.getExpression(),"of",1) instanceof MemberSelectTree of &&
                                 simpleCall(of.getExpression(),"entity",0) instanceof MemberSelectTree entry &&
                                 Set.of("EntityPredicate.Builder",ENTITY+".Builder").contains(text(entry.getExpression())) &&
                                 ((MethodInvocationTree)build.getExpression()).getArguments().get(0) instanceof MemberSelectTree type &&
                                 Set.of("EntityType",ENTITY_TYPE).contains(text(type.getExpression())) &&
                                 type.getIdentifier().toString().matches("[A-Z][A-Z_0-9]*")){
                            roles.add(new Role(begin(entry),end(entry),BUILDER,"entity",true,true,List.of()));
                            roles.add(new Role(begin(of),end(of),BUILDER,"of",true,false,List.of(ENTITY_TYPE)));
                            roles.add(new Role(begin(build),end(build),BUILDER,"build",true,false,List.of()));
                            roles.add(new Role(begin(type),end(type),ENTITY_TYPE,type.getIdentifier().toString(),false,true,List.of()));
                        }else{
                            unresolved.add("open entity predicate; expected exact ANY or an immediately serialized closed entity-type builder");
                            return super.visitMethodInvocation(factory,unused);
                        }
                    }
                    if(owner.equals(CONTEXT))approvedNames.add(select.getExpression());
                    all.add(new Site(begin(select),end(select),end(out),out.getIdentifier().toString(),owner,name,any,anyText,List.copyOf(roles)));
                    return super.visitMethodInvocation(factory,unused);
                }
            }.scan(unit,null);
            require(unresolved.isEmpty(),"Unsupported native criterion escape: "+unresolved);
            return new Parsed(all,importStart,importEnd);
        }
    }
    private static String sha(String input)throws Exception{return HexFormat.of()
        .formatHex(MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8)));}
    private static void require(boolean valid,String reason){if(!valid)throw new IllegalArgumentException(reason);}
}
