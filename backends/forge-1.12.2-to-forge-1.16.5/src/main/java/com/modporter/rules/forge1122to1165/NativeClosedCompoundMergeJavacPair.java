package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Authoritative recursive Compound merge on two closed, unshared native trees. */
final class NativeClosedCompoundMergeJavacPair {
    static final String OLD="net.minecraft.nbt.NBTTagCompound", NEW="net.minecraft.nbt.CompoundNBT";
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> operations,List<String> surrounding) {}
    private static final class Graph {
        final Set<Element> owned=Collections.newSetFromMap(new IdentityHashMap<>());
        final Map<Element,Element> parent=new IdentityHashMap<>();
        final Map<Element,Set<String>> usedKeys=new IdentityHashMap<>();
        final Set<Element> roots=Collections.newSetFromMap(new IdentityHashMap<>());
        boolean merged;
        void key(Element e,String k){check(usedKeys.computeIfAbsent(e,unused->new HashSet<>()).add(k));}
        void edge(Element from,Element to){
            check(from!=to&&!parent.containsKey(to)&&!roots.contains(to));
            for(var at=from;at!=null;at=parent.get(at))check(at!=to);
            parent.put(to,from);
        }
        void merge(Element dst,Element src){
            check(!merged&&dst!=src&&!parent.containsKey(dst)&&!parent.containsKey(src));
            merged=true;roots.add(dst);roots.add(src);
        }
    }

    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception{
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,libs);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var input=new SimpleJavaFileObject(new URI("string",null,"/"+filename,null),JavaFileObject.Kind.SOURCE){
                @Override public CharSequence getCharContent(boolean ignored){return raw;}
            };
            var task=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(input));
            var units=task.parse();task.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("closed compound merge attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var type=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD:NEW));
            check(trees.getPath(type)==null);
            var accepted=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var declared=new IdentityHashMap<Element,Graph>();var graphs=new IdentityHashMap<MethodTree,Graph>();
            var ops=new ArrayList<String>();var surrounding=new ArrayList<String>();var edits=new ArrayList<Edit>();
            for(var unit:units)new TreePathScanner<Void,Void>(){
                Element symbol(TreePath p){return trees.getElement(p);}
                ExecutableElement executable(TreePath p){var e=symbol(p);check(e instanceof ExecutableElement);return (ExecutableElement)e;}
                MethodTree enclosing(TreePath p) {
                    for(var q=p.getParentPath();q!=null;q=q.getParentPath()){
                        var a=q.getLeaf();if(a instanceof LambdaExpressionTree||a instanceof ClassTree)return null;
                        if(a instanceof MethodTree m)return m;
                    }
                    return null;
                }
                Graph graph(TreePath p){
                    var m=enclosing(p);check(m!=null);return graphs.computeIfAbsent(m,k->new Graph());
                }
                int end(Tree t){return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));}
                void token(Tree t,String from,String to){
                    if(!legacy)return;
                    int b=end(t),a=b-from.length();
                    check(a>=trees.getSourcePositions().getStartPosition(unit,t)&&a>=0&&b<=raw.length()&&raw.substring(a,b).equals(from));
                    edits.add(new Edit(a,b,from,to));
                }
                void consumeType(TreePath path){check(type.equals(symbol(path)));accepted.add(path.getLeaf());token(path.getLeaf(),"NBTTagCompound","CompoundNBT");}
                void orderedStatement(TreePath p){
                    var q=p.getParentPath();
                    check(q.getLeaf() instanceof ExpressionStatementTree e&&e.getExpression()==p.getLeaf()&&
                        q.getParentPath()!=null&&q.getParentPath().getLeaf()==enclosing(p).getBody());
                }
                Element consumeLocal(TreePath p) {
                    var e=symbol(p);
                    check(p.getLeaf() instanceof IdentifierTree&&e!=null&&declared.get(e)==graph(p));
                    accepted.add(p.getLeaf());return e;
                }
                @Override public Void visitImport(ImportTree t,Void v){
                    var p=child(getCurrentPath(),t.getQualifiedIdentifier());
                    if(p.getLeaf().toString().equals(legacy?OLD:NEW)){check(!t.isStatic());consumeType(p);}
                    return super.visitImport(t,v);
                }
                @Override public Void visitVariable(VariableTree t,Void v){
                    var p=getCurrentPath();var e=symbol(p);
                    if(e!=null&&e.asType().toString().equals(type.toString())){
                        check(e.getKind()==ElementKind.LOCAL_VARIABLE&&enclosing(p)!=null&&
                            p.getParentPath().getLeaf()==enclosing(p).getBody());
                        var g=graph(p);
                        consumeType(child(p,t.getType()));
                        var init=child(p,t.getInitializer());var make=as(init,NewClassTree.class);var ctor=executable(init);
                        check(ctor.getEnclosingElement().equals(type)&&ctor.getParameters().isEmpty()&&
                            make.getEnclosingExpression()==null&&make.getClassBody()==null&&make.getTypeArguments().isEmpty());
                        consumeType(child(init,make.getIdentifier()));accepted.add(make);
                        g.owned.add(e);declared.put(e,g);ops.add("fresh-compound");
                    }
                    return super.visitVariable(t,v);
                }
                TreePath receiver(TreePath p){
                    var c=as(p,MethodInvocationTree.class);var s=child(p,c.getMethodSelect());
                    return child(s,as(s,MemberSelectTree.class).getExpression());
                }
                String literal(TreePath p){
                    var v=as(p,LiteralTree.class).getValue();check(v instanceof String);return (String)v;
                }
                void signature(ExecutableElement e,String... params){
                    check(e.getParameters().size()==params.length&&e.getModifiers().contains(Modifier.PUBLIC)&&
                        !e.getModifiers().contains(Modifier.STATIC));
                    for(int i=0;i<params.length;i++)check(e.getParameters().get(i).asType().toString().equals(params[i]));
                }
                void nestedReceiver(TreePath path){
                    if(path.getLeaf() instanceof IdentifierTree){consumeLocal(path);return;}
                    var c=as(path,MethodInvocationTree.class);var e=executable(path);
                    check(type.equals(e.getEnclosingElement())&&e.getSimpleName().contentEquals(legacy?"getCompoundTag":"getCompound")&&
                        e.getReturnType().toString().equals(type.toString())&&c.getTypeArguments().isEmpty()&&c.getArguments().size()==1);
                    signature(e,"java.lang.String");consumeLocal(receiver(path));literal(child(path,c.getArguments().get(0)));
                    token(c.getMethodSelect(),"getCompoundTag","getCompound");accepted.add(c);ops.add("private-child-read");
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                    var p=getCurrentPath();var e=executable(p);
                    var n=e.getSimpleName().toString();
                    if(!type.equals(e.getEnclosingElement())) {
                        surrounding.add("call:"+e.getEnclosingElement()+":"+e+":"+e.getReturnType());
                        return super.visitMethodInvocation(t,v);
                    }
                    if(accepted.contains(t))return super.visitMethodInvocation(t,v);
                    check(t.getTypeArguments().isEmpty());
                    var r=receiver(p);var args=t.getArguments();var g=graph(p);var ret=e.getReturnType();
                    if(n.equals("merge")){
                        signature(e,type.toString());check(args.size()==1&&(legacy?ret.getKind()==TypeKind.VOID:ret.toString().equals(type.toString())));
                        orderedStatement(p);g.merge(consumeLocal(r),consumeLocal(child(p,args.get(0))));ops.add("ordered-merge");
                    }else if(n.equals(legacy?"setTag":"put")){
                        signature(e,"java.lang.String",legacy?"net.minecraft.nbt.NBTBase":"net.minecraft.nbt.INBT");
                        check(args.size()==2&&(legacy?ret.getKind()==TypeKind.VOID:ret.toString().equals("net.minecraft.nbt.INBT")));
                        orderedStatement(p);var dst=consumeLocal(r);var key=literal(child(p,args.get(0)));g.key(dst,key);
                        g.edge(dst,consumeLocal(child(p,args.get(1))));
                        token(t.getMethodSelect(),"setTag","put");ops.add("typed-child-write");
                    }else if(n.equals(legacy?"setInteger":"putInt")){
                        signature(e,"java.lang.String","int");check(args.size()==2&&ret.getKind()==TypeKind.VOID);
                        orderedStatement(p);var dst=consumeLocal(r);g.key(dst,literal(child(p,args.get(0))));
                        check(trees.getTypeMirror(child(p,args.get(1))).getKind()==TypeKind.INT);
                        token(t.getMethodSelect(),"setInteger","putInt");ops.add("typed-int-write");
                    }else if(n.equals(legacy?"getInteger":"getInt")){
                        signature(e,"java.lang.String");check(args.size()==1&&ret.getKind()==TypeKind.INT);
                        nestedReceiver(r);literal(child(p,args.get(0)));token(t.getMethodSelect(),"getInteger","getInt");ops.add("primitive-int-read");
                    }else throw reject();
                    return super.visitMethodInvocation(t,v);
                }
                @Override public Void visitNewClass(NewClassTree t,Void v){
                    var e=executable(getCurrentPath());
                    if(type.equals(e.getEnclosingElement()))check(accepted.contains(t));
                    else surrounding.add("new:"+e.getEnclosingElement()+":"+e);
                    return super.visitNewClass(t,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                    var e=executable(getCurrentPath());check(!type.equals(e.getEnclosingElement()));
                    surrounding.add("reference:"+e.getEnclosingElement()+":"+e);
                    return super.visitMemberReference(t,v);
                }
                void reference(Tree t){
                    var e=symbol(getCurrentPath());
                    if(e!=null&&(type.equals(e)||declared.containsKey(e)))check(accepted.contains(t));
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void v){reference(t);return super.visitIdentifier(t,v);}
                @Override public Void visitMemberSelect(MemberSelectTree t,Void v){reference(t);return super.visitMemberSelect(t,v);}
                @Override public Void visitLiteral(LiteralTree t,Void v){
                    if(t.getValue() instanceof String s)check(!Set.of(OLD,"NBTTagCompound").contains(s));
                    return super.visitLiteral(t,v);
                }
            }.scan(unit,null);
            check(graphs.values().stream().anyMatch(g->g.merged)&&ops.contains("typed-child-write")&&ops.contains("primitive-int-read"));
            for(var g:graphs.values())check(g.owned.isEmpty()||g.merged);
            return new Proof(List.copyOf(edits),List.copyOf(ops),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){check(t!=null);return new TreePath(p,t);}
    private static <T>T as(TreePath p,Class<T> type){check(type.isInstance(p.getLeaf()));return type.cast(p.getLeaf());}
    private static void check(boolean v){if(!v)throw reject();}
    private static IllegalArgumentException reject(){return new IllegalArgumentException("recursive compound merge lacks a closed pair of independently rooted native trees");}
}
