package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.nio.file.Path;
import java.util.*;

/** A fresh, method-owned graph of vanilla compounds and homogeneous native compound lists. */
final class NativeCompoundListJavacPair {
    private static final String BASE="net.minecraft.nbt.";
    private static final String C0=BASE+"NBTTagCompound", C1=BASE+"CompoundNBT",
        L0=BASE+"NBTTagList", L1=BASE+"ListNBT";
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}

    // This is only a no-write fence: even a syntactically present native-looking transaction
    // does not authorize changes. The selected rule still requires compiler attribution on both sides.
    static boolean explicitLegacyBoundary(String filename,String raw)throws Exception{
        var d=new DiagnosticCollector<JavaFileObject>();
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        try(var fm=compiler.getStandardFileManager(d,Locale.ROOT,null)){
            var file=NativeRegistryCompilerCompanions.unit(filename,raw);
            var task=(JavacTask)compiler.getTask(null,fm,d,List.of("--release","8","-proc:none"),null,List.of(file));
            var unit=task.parse().iterator().next();
            if(d.getDiagnostics().stream().anyMatch(x->x.getKind()==Diagnostic.Kind.ERROR))return false;
            var imports=unit.getImports().stream().filter(i->!i.isStatic()).map(i->i.getQualifiedIdentifier().toString()).toList();
            if(!imports.containsAll(List.of(C0,L0)))return false;
            Set<String> constructors=new HashSet<>(), members=new HashSet<>(), names=new HashSet<>();
            new TreeScanner<Void,Void>(){
                @Override public Void visitClass(ClassTree x,Void v){names.add(x.getSimpleName().toString());return super.visitClass(x,v);}
                @Override public Void visitTypeParameter(TypeParameterTree x,Void v){names.add(x.getName().toString());return super.visitTypeParameter(x,v);}
                @Override public Void visitNewClass(NewClassTree x,Void v){constructors.add(x.getIdentifier().toString());return super.visitNewClass(x,v);}
                @Override public Void visitMethodInvocation(MethodInvocationTree x,Void v){
                    if(x.getMethodSelect() instanceof MemberSelectTree m) members.add(m.getIdentifier().toString());
                    return super.visitMethodInvocation(x,v);
                }
            }.scan(unit,null);
            return names.stream().noneMatch(Set.of("NBTTagCompound","NBTTagList")::contains)&&
                constructors.stream().anyMatch(Set.of(C0,"NBTTagCompound")::contains)&&
                constructors.stream().anyMatch(Set.of(L0,"NBTTagList")::contains)&&
                (members.containsAll(Set.of("getTagList","getCompoundTagAt"))||
                    members.containsAll(Set.of("appendTag","getCompoundTagAt","hasNoTags")));
        }
    }

    static Proof inspect(List<Path> libs,String filename,String raw,boolean old)throws Exception {
        var d=new DiagnosticCollector<JavaFileObject>();
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        try(var fm=compiler.getStandardFileManager(d,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,libs);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var file=NativeRegistryCompilerCompanions.unit(filename,raw);
            var task=(JavacTask)compiler.getTask(null,fm,d,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(file));
            var roots=task.parse();task.analyze();
            for(var error:d.getDiagnostics())if(error.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Closed compound list attribution failed: "+error.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var compound=Objects.requireNonNull(task.getElements().getTypeElement(old?C0:C1));
            var list=Objects.requireNonNull(task.getElements().getTypeElement(old?L0:L1));
            check(trees.getPath(compound)==null&&trees.getPath(list)==null);
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            for(var unit:roots){
                var owner=Map.of(compound,C1,list,L1);
                var owned=new HashMap<Element,Element>();
                Set<Tree> admitted=Collections.newSetFromMap(new IdentityHashMap<>());
                Set<Tree> ops=Collections.newSetFromMap(new IdentityHashMap<>());
                new TreePathScanner<Void,Void>(){
                    Element sym(TreePath p){return trees.getElement(p);}
                    ExecutableElement exec(TreePath p){var e=sym(p);check(e instanceof ExecutableElement);return (ExecutableElement)e;}
                    int start(Tree t){return (int)trees.getSourcePositions().getStartPosition(unit,t);}
                    int end(Tree t){return (int)trees.getSourcePositions().getEndPosition(unit,t);}
                    String span(Tree t){int a=start(t),b=end(t);check(a>=0&&b>a&&b<=raw.length());return raw.substring(a,b);}
                    void edit(Tree t,String v){if(old)edits.add(new Edit(start(t),end(t),span(t),v));}
                    void type(TreePath p,TypeElement type){
                        check(type.equals(sym(p)));var t=p.getLeaf();admitted.add(t);
                        check(Set.of(type.toString(),type.getSimpleName().toString()).contains(span(t)));
                        edit(t,owner.get(type));
                    }
                    Element method(TreePath p){
                        for(var q=p;q!=null;q=q.getParentPath()){
                            if(q.getLeaf() instanceof MethodTree)return sym(q);
                            if(q.getLeaf() instanceof ClassTree||q.getLeaf() instanceof LambdaExpressionTree)return null;
                        }
                        return null;
                    }
                    TypeElement graphType(Element e){
                        if(e==null)return null;
                        return owner.keySet().stream().filter(t->task.getTypes().isSameType(e.asType(),t.asType())).findFirst().orElse(null);
                    }
                    void local(TreePath p,TypeElement expected){
                        var var=sym(p);Element where=method(p);
                        check(p.getLeaf() instanceof IdentifierTree&&where!=null&&where.equals(owned.get(var))&&expected.equals(graphType(var)));
                        admitted.add(p.getLeaf());
                    }
                    TreePath receiver(TreePath p){
                        var q=((MethodInvocationTree)p.getLeaf()).getMethodSelect();
                        check(q instanceof MemberSelectTree);return child(child(p,q),((MemberSelectTree)q).getExpression());
                    }
                    void name(TreePath p,String to){
                        if(old){
                            var selector=(MemberSelectTree)((MethodInvocationTree)p.getLeaf()).getMethodSelect();
                            String n=selector.getIdentifier().toString();int b=end(selector);
                            check(raw.substring(b-n.length(),b).equals(n));
                            if(!to.equals(n))edits.add(new Edit(b-n.length(),b,n,to));
                        }
                    }
                    boolean call(ExecutableElement m,TypeElement declared,String n,String ret,String...params){
                        return declared.equals(m.getEnclosingElement())&&m.getSimpleName().contentEquals(n)&&
                            !m.getModifiers().contains(Modifier.STATIC)&&m.getReturnType().toString().equals(ret)&&
                            m.getParameters().stream().map(e->e.asType().toString()).toList().equals(List.of(params));
                    }
                    void args(MethodInvocationTree t,int size){check(t.getTypeArguments().isEmpty()&&t.getArguments().size()==size);}
                    void done(TreePath p,String normalized){check(ops.add(p.getLeaf()));sites.add(normalized);}
                    void freshCompound(TreePath p){
                        check(p.getLeaf() instanceof NewClassTree);
                        var n=(NewClassTree)p.getLeaf();var ctor=exec(p);
                        check(compound.equals(ctor.getEnclosingElement())&&ctor.getKind()==ElementKind.CONSTRUCTOR&&
                            ctor.getModifiers().contains(Modifier.PUBLIC)&&ctor.getParameters().isEmpty()&&n.getArguments().isEmpty()&&
                            n.getClassBody()==null&&n.getEnclosingExpression()==null&&n.getTypeArguments().isEmpty());
                        type(child(p,n.getIdentifier()),compound);admitted.add(n);sites.add("new:compound");
                    }
                    void declGetter(TreePath p,TypeElement returns){
                        check(p.getLeaf() instanceof MethodInvocationTree);var t=(MethodInvocationTree)p.getLeaf();var e=exec(p);
                        if(returns.equals(list)){
                            check(call(e,compound,old?"getTagList":"getList",list.toString(),"java.lang.String","int"));args(t,2);
                            check(t.getArguments().get(1) instanceof LiteralTree l&&Integer.valueOf(10).equals(l.getValue()));
                            local(receiver(p),compound);name(p,"getList");done(p,"list-of-compounds");
                        }else{
                            check(call(e,list,old?"getCompoundTagAt":"getCompound",compound.toString(),"int"));args(t,1);
                            local(receiver(p),list);name(p,"getCompound");done(p,"get-compound");
                        }
                    }
                    @Override public Void visitImport(ImportTree t,Void v){
                        String q=t.getQualifiedIdentifier().toString();
                        check(!(q.startsWith(BASE)&&(t.isStatic()||q.endsWith(".*"))));
                        if(old&&(q.equals(C0)||q.equals(L0))){check(!span(t).contains("/*")&&!span(t).contains("//"));edit(t,"");}
                        return null;
                    }
                    @Override public Void visitVariable(VariableTree t,Void v){
                        var p=getCurrentPath();var x=sym(p);var rt=graphType(x);
                        if(rt!=null){
                            Element m=method(p);
                            check(m!=null&&x.getKind()==ElementKind.LOCAL_VARIABLE&&t.getModifiers().getAnnotations().isEmpty()&&t.getInitializer()!=null&&p.getParentPath().getLeaf() instanceof BlockTree);
                            type(child(p,t.getType()),rt);var ip=child(p,t.getInitializer());
                            if(t.getInitializer() instanceof NewClassTree ctor){
                                var f=exec(ip);
                                check(rt.equals(f.getEnclosingElement())&&f.getParameters().isEmpty()&&ctor.getArguments().isEmpty()&&
                                    ctor.getClassBody()==null&&ctor.getEnclosingExpression()==null&&ctor.getTypeArguments().isEmpty());
                                type(child(ip,ctor.getIdentifier()),rt);admitted.add(ctor);
                                sites.add("new:"+(rt.equals(list)?"list":"compound"));
                            }else declGetter(ip,rt);
                            owned.put(x,m);
                        }
                        return super.visitVariable(t,v);
                    }
                    @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                        var p=getCurrentPath();var m=exec(p);
                        if(!ops.contains(t)){
                            var o=m.getEnclosingElement();
                            if(call(m,list,old?"tagCount":"size","int")){
                                args(t,0);local(receiver(p),list);name(p,"size");done(p,"size");
                            }else if(call(m,compound,old?"getInteger":"getInt","int","java.lang.String")){
                                args(t,1);local(receiver(p),compound);name(p,"getInt");done(p,"scalar-int");
                            }else if(call(m,compound,old?"hasNoTags":"isEmpty","boolean")){
                                args(t,0);var instance=receiver(p);
                                if(instance.getLeaf() instanceof MethodInvocationTree)declGetter(instance,compound);
                                else local(instance,compound);
                                name(p,"isEmpty");done(p,"scalar-empty");
                            }else if(call(m,compound,old?"setInteger":"putInt","void","java.lang.String","int")){
                                args(t,2);local(receiver(p),compound);name(p,"putInt");done(p,"put-int");
                            }else if(call(m,compound,old?"setTag":"put",old?"void":BASE+"INBT","java.lang.String",BASE+(old?"NBTBase":"INBT"))){
                                args(t,2);check(p.getParentPath().getLeaf() instanceof ExpressionStatementTree);
                                local(receiver(p),compound);local(child(p,t.getArguments().get(1)),list);name(p,"put");done(p,"put-list");
                            }else if(call(m,list,"appendTag","void",BASE+"NBTBase")||!old&&
                                o.toString().equals("java.util.AbstractList")&&m.getSimpleName().contentEquals("add")&&
                                m.getReturnType().getKind()==TypeKind.BOOLEAN&&m.getParameters().size()==1&&
                                t.getMethodSelect() instanceof MemberSelectTree&&task.getTypes().isSameType(trees.getTypeMirror(receiver(p)),list.asType())){
                                args(t,1);check(p.getParentPath().getLeaf() instanceof ExpressionStatementTree);
                                local(receiver(p),list);var input=child(p,t.getArguments().get(0));
                                if(input.getLeaf() instanceof NewClassTree)freshCompound(input);
                                else local(input,compound);
                                name(p,"add");done(p,"append-compound");
                            }else{
                                check(!owner.containsKey(o));surrounding.add("call:"+o+"#"+m+":"+m.getReturnType());
                            }
                        }
                        return super.visitMethodInvocation(t,v);
                    }
                    @Override public Void visitMethod(MethodTree t,Void v){var m=exec(getCurrentPath());surrounding.add("decl:"+m.getEnclosingElement()+"#"+m+":"+m.getReturnType());return super.visitMethod(t,v);}
                    @Override public Void visitNewClass(NewClassTree t,Void v){
                        var m=exec(getCurrentPath());var o=m.getEnclosingElement();
                        if(!admitted.contains(t)){check(!owner.containsKey(o));surrounding.add("new:"+o+"#"+m);}
                        return super.visitNewClass(t,v);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                        var m=exec(getCurrentPath());var o=m.getEnclosingElement();check(!owner.containsKey(o));
                        surrounding.add("ref:"+o+"#"+m);return super.visitMemberReference(t,v);
                    }
                    void use(Tree t){
                        var e=sym(getCurrentPath());if(e!=null&&(owner.containsKey(e)||graphType(e)!=null))check(admitted.contains(t));
                    }
                    @Override public Void visitIdentifier(IdentifierTree t,Void v){use(t);return super.visitIdentifier(t,v);}
                    @Override public Void visitMemberSelect(MemberSelectTree t,Void v){use(t);return super.visitMemberSelect(t,v);}
                }.scan(unit,null);
            }
            check(sites.containsAll(Set.of("new:list","new:compound","append-compound","size","get-compound")));
            check(sites.contains("scalar-int")||sites.contains("scalar-empty"));
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
    private static void check(boolean b){if(!b)throw new IllegalArgumentException("Expected an owned native homogeneous compound list and scalar reads without outside aliases");}
}
