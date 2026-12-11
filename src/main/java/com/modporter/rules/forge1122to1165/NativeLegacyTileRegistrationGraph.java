package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.tools.*;
import java.nio.file.Path;
import java.util.*;

/** Compiled source obligations for one legacy reflective Block-to-TileEntity registration graph. */
final class NativeLegacyTileRegistrationGraph {
    private static final String TILE="net.minecraft.tileentity.TileEntity";
    private static final String BLOCK="net.minecraft.block.Block";
    private static final String FACTORY="net.minecraft.block.ITileEntityProvider";
    private static final String GAME="net.minecraftforge.fml.common.registry.GameRegistry";
    private static final String RESOURCE="net.minecraft.util.ResourceLocation";
    private static final String FIELD="java.lang.reflect.Field";
    private static final String LOCALE="java.util.Locale";
    record Legacy(String tile,String block,String holder,String holderField,String blockId,String tileId) {}
    record WithTick(Legacy graph, NativeLinkedTileCallback.Shape tick) {}

    static Legacy read(List<Path> abi,Map<String,String> input)throws Exception {
        return compile(abi,input,false).graph();
    }

    static WithTick compile(List<Path> abi,Map<String,String> input,boolean withTick)throws Exception {
        return compile(abi,input,withTick,false);
    }

    static WithTick compile(List<Path> abi,Map<String,String> input,boolean withTick,boolean withFactory)throws Exception {
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,abi);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var sources=new ArrayList<JavaFileObject>();
            for (var e:input.entrySet()) sources.add(NativeRegistryCompilerCompanions.unit(e.getKey(),e.getValue()));
            var javac=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,sources);
            var parsed=javac.parse();javac.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Legacy tile/block graph attribution failed: "+d.getMessage(Locale.ROOT));
            var scan=new Scope(javac);for(var u:parsed)scan.scan(u,null);
            var graph=scan.finish();
            var tile=javac.getElements().getTypeElement(graph.tile());
            if(withFactory){
                scan.requirePlainCtor(tile);
                scan.requireNativeBlockState(javac.getElements().getTypeElement(graph.block()));
            }
            return new WithTick(graph,withTick?NativeLinkedTileCallback.read(javac,tile,input,0):null);
        }
    }

    private record Method(TreePath path,ExecutableElement element,MethodTree tree){}
    private record Allocation(VariableElement field,TypeElement allocated){}
    private record Factory(TypeElement block,TypeElement tile){}
    private record App(TreePath path,MethodInvocationTree call,ExecutableElement function){}
    private record Reflection(TypeElement owner,ExecutableElement send){}
    private record Association(String namespace,ExecutableElement helper){}
    private record TileId(TypeElement tile,String key){}
    private static final class Scope extends TreePathScanner<Void,Void>{
        final Trees trees;final JavacTask task;
        final List<Method> methods=new ArrayList<>();
        final List<App> calls=new ArrayList<>();
        final List<Allocation> allocations=new ArrayList<>();
        final Map<VariableElement,Set<Element>> aliases=new HashMap<>();
        final List<TreePath> loops=new ArrayList<>();
        Scope(JavacTask j){task=j;trees=Trees.instance(j);}
        void requireNativeBlockState(TypeElement block){
            for(var m:task.getElements().getAllMembers(block))if(m instanceof ExecutableElement e&&
                Set.of("hasTileEntity","createTileEntity").contains(e.getSimpleName().toString()))
                check(trees.getPath(e.getEnclosingElement())==null,"Legacy author tile-state or Forge factory override is held");
            var base=task.getElements().getTypeElement(BLOCK);
            var original=base.getEnclosedElements().stream().filter(e->nativeMethod(e,BLOCK,"getMetaFromState",
                "net.minecraft.block.state.IBlockState")).map(e->(ExecutableElement)e).findFirst().orElseThrow();
            var methodsForMeta=methods.stream().filter(m->block.equals(m.element.getEnclosingElement())&&
                task.getElements().overrides(m.element,original,block)).toList();
            check(methodsForMeta.size()==1,"Legacy caller evaluates virtual getMetaFromState before allocation; no constant metadata proof");
            var metadata=methodsForMeta.get(0);
            check(!metadata.element.getModifiers().contains(Modifier.SYNCHRONIZED),
                "Dropping a synchronized metadata accessor removes observable locking");
            var body=metadata.tree.getBody();
            check(body!=null&&body.getStatements().size()==1&&body.getStatements().get(0) instanceof ReturnTree result&&
                result.getExpression() instanceof LiteralTree literal&&literal.getValue() instanceof Integer,
                "Dropped legacy getMetaFromState can observe state, execute side effects or throw");
        }
        void requirePlainCtor(TypeElement actor){
            var ctors=methods.stream().filter(m->m.element.getKind()==ElementKind.CONSTRUCTOR&&
                actor.equals(m.element.getEnclosingElement())).toList();
            check(ctors.size()==1,"Linked block factory requires an explicit legacy actor constructor");
            var c=ctors.get(0);
            var body=c.tree.getBody();
            check(trees.getSourcePositions().getEndPosition(c.path.getCompilationUnit(),c.tree)>=0&&c.element.getModifiers().contains(Modifier.PUBLIC)&&c.element.getParameters().isEmpty()&&
                body!=null&&body.getStatements().size()==1&&body.getStatements().get(0) instanceof ExpressionStatementTree,
                "Legacy actor constructor effects are held by the factory stage");
            var st=(ExpressionStatementTree)body.getStatements().get(0);
            var q=child(child(child(c.path,body),st),st.getExpression());
            check(q.getLeaf() instanceof MethodInvocationTree call&&call.getMethodSelect().toString().equals("super")&&call.getArguments().isEmpty()&&
                nativeMethod(sym(q),TILE,"<init>"),"Factory requires the actual old native no-arg super constructor");
        }
        Element sym(TreePath p){return trees.getElement(p);}
        TreePath child(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
        String owner(Element e){return e==null?"":e.getEnclosingElement().toString();}
        boolean primitiveConstant(Element field,Object wanted){
            return field instanceof VariableElement v&&Objects.equals(v.getConstantValue(),wanted);
        }
        boolean method(Element e,String own,String n,String...params){
            return e instanceof ExecutableElement f&&owner(f).equals(own)&&f.getSimpleName().contentEquals(n)
                &&f.getParameters().stream().map(v->task.getTypes().erasure(v.asType()).toString()).toList().equals(List.of(params));
        }
        boolean nativeMethod(Element e,String own,String n,String...params){
            return method(e,own,n,params)&&trees.getPath(e.getEnclosingElement())==null;
        }
        boolean subtype(TypeElement actual,String base){
            var b=task.getElements().getTypeElement(base);return b!=null&&trees.getPath(b)==null&&task.getTypes().isSubtype(actual.asType(),b.asType());
        }
        TreePath receiver(TreePath p,MethodInvocationTree m){
            check(m.getMethodSelect() instanceof MemberSelectTree,"Unqualified required call");
            var select=(MemberSelectTree)m.getMethodSelect();return child(child(p,select),select.getExpression());
        }
        Method enclosing(TreePath p){
            for(var q=p;q!=null;q=q.getParentPath())
                if(q.getLeaf() instanceof MethodTree k&&sym(q) instanceof ExecutableElement e)return new Method(q,e,k);
            throw new IllegalArgumentException("Legacy registration must be owned by a method");
        }
        String constant(TreePath p){
            if(p.getLeaf() instanceof LiteralTree l&&l.getValue() instanceof String z)return z;
            if(sym(p) instanceof VariableElement v&&v.getConstantValue() instanceof String z)return z;
            throw new IllegalArgumentException("Expected compiler-issued constant registry ID");
        }
        TypeElement classLiteral(TreePath p){
            check(p.getLeaf() instanceof MemberSelectTree s&&s.getIdentifier().contentEquals("class"),"Expected a class literal");
            var s=(MemberSelectTree)p.getLeaf();var e=sym(child(p,s.getExpression()));
            check(e instanceof TypeElement,"Unresolved class literal");return (TypeElement)e;
        }
        @Override public Void visitMethod(MethodTree m,Void ignored){
            if(sym(getCurrentPath()) instanceof ExecutableElement e)methods.add(new Method(getCurrentPath(),e,m));return super.visitMethod(m,ignored);
        }
        @Override public Void visitMethodInvocation(MethodInvocationTree c,Void ignored){
            if(sym(getCurrentPath()) instanceof ExecutableElement e)calls.add(new App(getCurrentPath(),c,e));return super.visitMethodInvocation(c,ignored);
        }
        @Override public Void visitEnhancedForLoop(EnhancedForLoopTree t,Void ignored){
            loops.add(getCurrentPath());return super.visitEnhancedForLoop(t,ignored);
        }
        @Override public Void visitVariable(VariableTree v,Void ignored){
            var p=getCurrentPath();var s=sym(p);
            if(s instanceof VariableElement f&&f.getKind()==ElementKind.FIELD&&f.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL))&&
                f.asType().toString().equals(BLOCK)&&v.getInitializer() instanceof NewClassTree a&&a.getClassBody()==null&&a.getArguments().isEmpty()){
                var c=sym(child(p,a));
                if(c instanceof ExecutableElement ctor&&ctor.getEnclosingElement() instanceof TypeElement type&&trees.getPath(type)!=null)
                    allocations.add(new Allocation(f,type));
            }
            if(s instanceof VariableElement f&&f.getKind()==ElementKind.FIELD&&f.getModifiers().contains(Modifier.STATIC)
                    &&v.getInitializer()!=null){
                var knownBlock=task.getElements().getTypeElement(BLOCK);
                if(knownBlock!=null&&task.getTypes().isSubtype(f.asType(),knownBlock.asType())){
                    Set<Element> mentions=new HashSet<>();
                    new TreePathScanner<Void,Void>(){
                        void record(){var x=sym(getCurrentPath());if(x instanceof VariableElement b&&b.getKind()==ElementKind.FIELD)mentions.add(x);}
                        @Override public Void visitIdentifier(IdentifierTree x,Void z){record();return super.visitIdentifier(x,z);}
                        @Override public Void visitMemberSelect(MemberSelectTree x,Void z){record();return super.visitMemberSelect(x,z);}
                    }.scan(child(p,v.getInitializer()),null);
                    aliases.put(f,mentions);
                }
            }
            return super.visitVariable(v,ignored);
        }

        Optional<Factory> factory(Method m){
            var e=m.element;
            if(!e.getSimpleName().contentEquals("createNewTileEntity"))return Optional.empty();
            var b=(TypeElement)e.getEnclosingElement();
            if(!subtype(b,BLOCK)||!subtype(b,FACTORY))return Optional.empty();
            var nativeI=task.getElements().getTypeElement(FACTORY);
            var nativeMethod=nativeI.getEnclosedElements().stream().filter(x->x instanceof ExecutableElement f&&
                method(f,FACTORY,"createNewTileEntity","net.minecraft.world.World","int")&&f.getReturnType().toString().equals(TILE)).map(x->(ExecutableElement)x).findFirst();
            if(nativeMethod.isEmpty()||!task.getElements().overrides(e,nativeMethod.get(),b))return Optional.empty();
            var body=m.tree.getBody();
            if(body==null||body.getStatements().size()!=1||!(body.getStatements().get(0) instanceof ReturnTree s))return Optional.empty();
            var exp=s.getExpression();
            if(!(exp instanceof NewClassTree n)||n.getClassBody()!=null||!n.getArguments().isEmpty()||n.getEnclosingExpression()!=null)return Optional.empty();
            var q=child(child(child(m.path,body),s),n);
            var ctor=sym(q);
            if(!(ctor instanceof ExecutableElement x)||!(x.getEnclosingElement() instanceof TypeElement t)||!subtype(t,TILE)||trees.getPath(t)==null)return Optional.empty();
            return Optional.of(new Factory(b,t));
        }

        Optional<Reflection> reflection(TreePath p){
            var loop=(EnhancedForLoopTree)p.getLeaf();
            var list=loop.getExpression();
            if(!(list instanceof MethodInvocationTree init))return Optional.empty();
            var q=child(p,init);
            if(!nativeMethod(sym(q),"java.lang.Class","getDeclaredFields"))return Optional.empty();
            TypeElement holder=classLiteral(receiver(q,init));
            if(!holder.equals(enclosing(p).element.getEnclosingElement()))return Optional.empty();
            if(!(loop.getStatement() instanceof BlockTree body)||body.getStatements().size()!=2||
                !(body.getStatements().get(0) instanceof VariableTree object)||!(body.getStatements().get(1) instanceof IfTree when))return Optional.empty();
            var f=sym(child(p,loop.getVariable()));
            var bp=child(p,body);var op=child(bp,object);
            if(!(object.getInitializer() instanceof MethodInvocationTree get))return Optional.empty();
            var gp=child(op,get);
            if(!nativeMethod(sym(gp),FIELD,"get","java.lang.Object")||!f.equals(sym(receiver(gp,get)))||
                get.getArguments().size()!=1||get.getArguments().get(0).getKind()!=Tree.Kind.NULL_LITERAL)return Optional.empty();
            var w=child(bp,when);var condition=when.getCondition();var c=child(w,condition);
            while(condition instanceof ParenthesizedTree enclosed){condition=enclosed.getExpression();c=child(c,condition);}
            if(!(condition instanceof InstanceOfTree witness)||witness.getPattern()!=null||when.getElseStatement()!=null||
                !sym(op).equals(sym(child(c,witness.getExpression())))||!sym(child(c,witness.getType())).toString().equals(BLOCK)||
                !(when.getThenStatement() instanceof BlockTree inside)||inside.getStatements().size()!=3)return Optional.empty();
            var ip=child(w,inside);
            if(!(inside.getStatements().get(0) instanceof VariableTree cast)||!(cast.getInitializer() instanceof TypeCastTree casted)||
                !(inside.getStatements().get(1) instanceof VariableTree name)||!(name.getInitializer() instanceof MethodInvocationTree lower)||
                !(inside.getStatements().get(2) instanceof ExpressionStatementTree statement)||!(statement.getExpression() instanceof MethodInvocationTree send))return Optional.empty();
            var cp=child(ip,cast);var cc=child(cp,casted);
            if(!sym(child(cc,casted.getType())).toString().equals(BLOCK)||!sym(op).equals(sym(child(cc,casted.getExpression()))))return Optional.empty();
            var np=child(ip,name);var lp=child(np,lower);
            if(!nativeMethod(sym(lp),"java.lang.String","toLowerCase",LOCALE)||lower.getArguments().size()!=1||
                !(sym(child(lp,lower.getArguments().get(0))) instanceof VariableElement locale)||!locale.getSimpleName().contentEquals("ENGLISH")||
                !owner(locale).equals(LOCALE)||!(receiver(lp,lower).getLeaf() instanceof MethodInvocationTree getName))return Optional.empty();
            var key=receiver(lp,lower);
            if(!nativeMethod(sym(key),FIELD,"getName")||!f.equals(sym(receiver(key,getName))))return Optional.empty();
            var sp=child(child(ip,statement),send);
            if(!(sym(sp) instanceof ExecutableElement func)||!holder.equals(func.getEnclosingElement())||
                !method(func,holder.toString(),func.getSimpleName().toString(),"java.lang.String",BLOCK)||
                !func.getModifiers().contains(Modifier.STATIC)||send.getArguments().size()!=2||
                !sym(np).equals(sym(child(sp,send.getArguments().get(0))))||!sym(cp).equals(sym(child(sp,send.getArguments().get(1)))))return Optional.empty();
            return Optional.of(new Reflection(holder,func));
        }

        boolean unconditional(App app,Method method){
            TreePath p=app.path;
            while(p.getParentPath()!=null){
                var next=p.getParentPath();var leaf=next.getLeaf();
                if(leaf instanceof MemberSelectTree m&&m.getExpression()==p.getLeaf()){
                    p=next;continue;
                }
                if(leaf instanceof MethodInvocationTree m&&m.getMethodSelect()==p.getLeaf()){
                    p=next;continue;
                }
                return leaf instanceof ExpressionStatementTree&&next.getParentPath()!=null
                    &&next.getParentPath().getLeaf()==method.tree.getBody();
            }
            return false;
        }

        Association association(Reflection r){
            var reg=r.send;
            var results=new ArrayList<Association>();
            for(var c:calls){
                if(!c.function.getSimpleName().contentEquals("setRegistryName")||c.call.getArguments().size()!=2||
                    !c.function.getParameters().stream().map(x->x.asType().toString()).toList().equals(List.of("java.lang.String","java.lang.String")))continue;
                var container=enclosing(c.path);
                if(!container.element.equals(reg)||!unconditional(c,container)||!owner(c.function).equals("net.minecraftforge.registries.IForgeRegistryEntry.Impl")||
                    trees.getPath(c.function.getEnclosingElement())!=null)continue;
                if(!reg.getParameters().get(1).equals(sym(receiver(c.path,c.call)))||
                    !reg.getParameters().get(0).equals(sym(child(c.path,c.call.getArguments().get(1)))))continue;
                results.add(new Association(constant(child(c.path,c.call.getArguments().get(0))),reg));
            }
            check(results.size()==1,"Expected one native registry namespace assignment to the exact reflected block");
            // Additional independent uses of the same helper could remap the field differently.
            check(calls.stream().filter(c->c.function.equals(reg)).count()==1,"Ambiguous extra reflected registration helper calls");
            return results.get(0);
        }

        List<TileId> tileIds(){
            var results=new ArrayList<TileId>();
            for(var x:calls){
                if(!nativeMethod(x.function,GAME,"registerTileEntity","java.lang.Class",RESOURCE)||x.call.getArguments().size()!=2)continue;
                var typeArg=child(x.path,x.call.getArguments().get(0));
                var id=child(x.path,x.call.getArguments().get(1));
                if(!(id.getLeaf() instanceof NewClassTree n)||!nativeMethod(sym(id),RESOURCE,"<init>","java.lang.String","java.lang.String")||n.getArguments().size()!=2)continue;
                String ns=constant(child(id,n.getArguments().get(0)));
                var path=child(id,n.getArguments().get(1));
                if(typeArg.getLeaf() instanceof MemberSelectTree type&&type.getIdentifier().contentEquals("class")){
                    results.add(new TileId(classLiteral(typeArg),compose(ns,constant(path))));
                    continue;
                }
                var helper=enclosing(x.path).element;
                if(!helper.getModifiers().containsAll(Set.of(Modifier.PRIVATE,Modifier.STATIC))||
                    !method(helper,owner(helper),helper.getSimpleName().toString(),"java.lang.Class","java.lang.String")||
                    !helper.getParameters().get(0).equals(sym(typeArg))||!helper.getParameters().get(1).equals(sym(path))||
                    enclosing(x.path).tree.getBody().getStatements().size()!=1)continue;
                for(var call:calls){
                    if(!call.function.equals(helper))continue;
                    check(call.call.getArguments().size()==2,"Unresolved tile registration helper call");
                    results.add(new TileId(classLiteral(child(call.path,call.call.getArguments().get(0))),
                        compose(ns,constant(child(call.path,call.call.getArguments().get(1))))));
                }
            }
            return results;
        }

        Legacy finish(){
            var factories=methods.stream().map(this::factory).flatMap(Optional::stream).toList();
            var readers=loops.stream().map(this::reflection).flatMap(Optional::stream).toList();
            check(factories.size()==1&&readers.size()==1,"Expected one native block factory and one approved reflected legacy block registry");
            var found=factories.get(0);var reflected=readers.get(0);
            var fields=allocations.stream().filter(a->a.allocated.equals(found.block)&&a.field.getEnclosingElement().equals(reflected.owner)).toList();
            check(fields.size()==1,"No unique exact block owner assignment into the reflected native registry");
            var field=fields.get(0).field;
            check(aliases.entrySet().stream().noneMatch(a->a.getKey().getEnclosingElement().equals(reflected.owner)&&
                !a.getKey().equals(field)&&a.getValue().contains(field)),"A second reflected block field aliases the selected allocation");
            var bound=association(reflected);
            var tile=tileIds().stream().filter(x->x.tile.equals(found.tile)).toList();
            check(tile.size()==1,"No unique actual native registry ID for the factory's exact tile type");
            var blockId=compose(bound.namespace,field.getSimpleName().toString().toLowerCase(Locale.ENGLISH));
            return new Legacy(found.tile.toString(),found.block.toString(),reflected.owner.toString(),field.getSimpleName().toString(),blockId,tile.get(0).key);
        }
    }
    private static String compose(String n,String path){
        check(n.matches("[a-z0-9_.-]{2,}")&&path.matches("[a-z0-9_./-]+"),"Unsupported exact two-part registry ID");
        return n+":"+path;
    }
    private static void check(boolean done,String msg){if(!done)throw new IllegalArgumentException(msg);}
}
