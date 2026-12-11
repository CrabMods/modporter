package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Rebind the real random-tick getter, and never hoist an old mutable update into Properties. */
final class NativeLateRandomTickJavacPair {
    static final String BLOCK = "net.minecraft.block.Block", STATE = "net.minecraft.block.BlockState";
    static final String MATERIAL = "net.minecraft.block.material.Material";
    static final String PROPERTIES = "net.minecraft.block.AbstractBlock.Properties";
    static final String FLAG = "modporter$lateRandomTick";
    static final String OVERRIDE = "@Override public boolean ticksRandomly(net.minecraft.block.BlockState state) { return this."
        + FLAG + "; }";
    record Edit(int start, int end, String before, String after) {}
    record Proof(List<Edit> edits, List<String> normal, List<String> sites) {}
    static Proof inspect(Path jar, String filename, String src, boolean legacy) throws Exception {
        var diag = new DiagnosticCollector<JavaFileObject>();
        var javac = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        try (var files = javac.getStandardFileManager(diag, Locale.ROOT, null)) {
            files.setLocationFromPaths(StandardLocation.CLASS_PATH, List.of(jar));
            files.setLocationFromPaths(StandardLocation.SOURCE_PATH, List.of());
            files.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH, List.of());
            var input = new SimpleJavaFileObject(new URI("string", null, "/" + filename, null), JavaFileObject.Kind.SOURCE) {
                @Override public CharSequence getCharContent(boolean ignored) { return src; }
            };
            var task = (JavacTask) javac.getTask(null, files, diag,
                List.of("--release", "8", "-proc:none", "-implicit:none"), null, List.of(input));
            var units = task.parse();
            task.analyze();
            for (var d : diag.getDiagnostics()) if (d.getKind() == Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Native random-tick javac: " + d.getMessage(Locale.ROOT));
            var trees = Trees.instance(task);
            var symbols = task.getElements();
            var block = Objects.requireNonNull(symbols.getTypeElement(BLOCK));
            requires(trees.getPath(block) == null, "Author Block owner is not a native input");
            var normal = new ArrayList<String>();
            var edits = new ArrayList<Edit>();
            var sites = new ArrayList<String>();
            for (var unit : units) {
                requires(unit.getTypeDecls().size() == 1 && unit.getTypeDecls().get(0) instanceof ClassTree,
                    "Exactly one directly supported block owner in file");
                var top = (ClassTree) unit.getTypeDecls().get(0);
                var author = (TypeElement) trees.getElement(TreePath.getPath(unit, top));
                requires(top.getKind() == Tree.Kind.CLASS && author.getModifiers().contains(Modifier.FINAL)
                    && author.getSuperclass() instanceof DeclaredType d && d.asElement().equals(block),
                    "Random tick needs a final exact direct stock Block owner; open or delegated hierarchy held");
                requires(!task.getTypes().isSubtype(author.asType(), symbols.getTypeElement("java.io.Serializable").asType()),
                    "Serializable author owner cannot have a new compatibility field");
                var known = Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
                var counts = new int[4]; // super, native setter, declared late field, override
                class Scope extends TreePathScanner<Void,Void> {
                    int at(Tree t) { return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t)); }
                    int end(Tree t) { return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t)); }
                    String text(Tree t) { return src.substring(at(t),end(t)); }
                    Element elt(TreePath p) {return trees.getElement(p);}
                    TreePath path(Tree t) {return TreePath.getPath(unit,t);}
                    void edit(int start,int end,String after) {
                        var original=src.substring(start,end);
                        requires(!original.contains("/*")&&!original.contains("//"),"Would erase author comment");
                        edits.add(new Edit(start,end,original,after));
                    }
                    private String sig(ExecutableElement f) {
                        return f.getEnclosingElement()+"."+f.getSimpleName()+f.getParameters().stream()
                            .map(x->x.asType().toString()).toList()+":"+f.getReturnType();
                    }
                    private boolean exact(ExecutableElement call, String owner, String n,String result,String ... parms) {
                        return call.getEnclosingElement().toString().equals(owner)&&call.getSimpleName().contentEquals(n)
                            &&call.getReturnType().toString().equals(result)
                            &&call.getParameters().stream().map(x->x.asType().toString()).toList().equals(List.of(parms));
                    }
                    private boolean ownerMethod(TreePath p) {
                        for(var v=p;v!=null;v=v.getParentPath()){
                            if(v.getLeaf() instanceof MethodTree) return elt(v) instanceof ExecutableElement e
                                &&author.equals(e.getEnclosingElement())&&!e.getModifiers().contains(Modifier.STATIC);
                            if(v.getLeaf() instanceof ClassTree||v.getLeaf() instanceof LambdaExpressionTree)return false;
                        }
                        return false;
                    }
                    @Override public Void visitClass(ClassTree t,Void v){
                        requires(t==top,"Open nested, anonymous, or local block owner");
                        return super.visitClass(t,v);
                    }
                    @Override public Void visitVariable(VariableTree t,Void v) {
                        if (!legacy&&t.getName().contentEquals(FLAG)) {
                            requires(elt(getCurrentPath()).getKind()==ElementKind.FIELD &&
                                t.getModifiers().getFlags().equals(Set.of(Modifier.PRIVATE)) &&
                                text(t).equals("private boolean "+FLAG+";"),"Unexpected random-tick generated field");
                            counts[2]++;
                            return null;
                        }
                        return super.visitVariable(t,v);
                    }
                    @Override public Void visitMethod(MethodTree t,Void v) {
                        var f=(ExecutableElement)elt(getCurrentPath());
                        var name=f.getSimpleName().toString();
                        if(!legacy&&name.equals("ticksRandomly")) {
                            var nativeMethod=block.getEnclosedElements().stream().filter(e->e instanceof ExecutableElement x
                                &&exact(x,BLOCK,"ticksRandomly","boolean",STATE)).map(ExecutableElement.class::cast).findFirst().orElseThrow();
                            requires(text(t).equals(OVERRIDE)&&symbols.overrides(f,nativeMethod,author),
                                "Generated override did not bind exact stock random-tick dispatch");
                            counts[3]++;
                            return null;
                        }
                        requires(!Set.of("getTickRandomly","setTickRandomly","ticksRandomly","createBlockState","fillStateContainer").contains(name),
                            "Author-defined random-tick/state constructor hook is not part of this closed recipe");
                        normal.add("method:"+sig(f));
                        return super.visitMethod(t,v);
                    }
                    @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v) {
                        var p=getCurrentPath();
                        var sourceName=t.getMethodSelect().toString();
                        var f=(ExecutableElement)elt(p);
                        if(f.getKind()==ElementKind.CONSTRUCTOR&&f.getEnclosingElement().equals(block)){
                            requires(sourceName.equals("super")&&t.getArguments().size()==1&&ownerMethod(p),
                                "Only one-argument direct Block super calls are admitted");
                            counts[0]++;
                            var arg=t.getArguments().get(0);
                            if(legacy){
                                requires(exact(f,BLOCK,"<init>","void",MATERIAL),"Old constructor is not stock Block(Material)");
                                edit(at(arg),end(arg),PROPERTIES+".create("+text(arg)+")");
                            }else{
                                requires(exact(f,BLOCK,"<init>","void",PROPERTIES)&&arg instanceof MethodInvocationTree,
                                    "Target constructor did not bind stock Block(Properties)");
                                var factory=(MethodInvocationTree)arg;
                                var factoryBinding=(ExecutableElement)elt(path(factory));
                                requires(exact(factoryBinding,PROPERTIES,"create",PROPERTIES,MATERIAL)
                                    &&factoryBinding.getModifiers().contains(Modifier.STATIC)&&factory.getArguments().size()==1
                                    &&((MemberSelectTree)factory.getMethodSelect()).getExpression().toString().equals(PROPERTIES),
                                    "Target builder did not preserve the Material overload");
                                known.add(factory);
                                arg=factory.getArguments().get(0);
                            }
                            sites.add("super:"+text(arg));
                        }else if(legacy&&exact(f,BLOCK,"setTickRandomly",BLOCK,"boolean")){
                            requires(ownerMethod(p)&&Set.of("setTickRandomly","this.setTickRandomly").contains(sourceName)
                                &&p.getParentPath().getLeaf() instanceof ExpressionStatementTree st&&st.getExpression()==t,
                                "Only a discarded exact self setter may become an assignment");
                            var arg=t.getArguments().get(0);counts[1]++;
                            sites.add("set:"+text(arg));
                            edit(at(t),end(t),"this."+FLAG+" = "+text(arg));
                        }else if(legacy&&exact(f,BLOCK,"getTickRandomly","boolean")){
                            requires(ownerMethod(p)&&Set.of("getTickRandomly","this.getTickRandomly").contains(sourceName),
                                "Borrowed receiver remains unported");
                            sites.add("get");
                            edit(at(t),end(t),"this."+FLAG);
                        }else if(!known.contains(t)){
                            requires(!Set.of("java.lang.Class","java.lang.System").contains(f.getEnclosingElement().toString())
                                &&!f.getEnclosingElement().toString().startsWith("java.lang.reflect.")
                                &&!f.getEnclosingElement().toString().startsWith("java.lang.invoke.")
                                &&!f.getSimpleName().contentEquals("getClass"), "Reflective/identity escape in random-tick owner");
                            requires(f.getKind()!=ElementKind.CONSTRUCTOR||!sourceName.equals("this"),"Delegating constructors are held");
                            normal.add("call:"+sig(f));
                        }
                        return super.visitMethodInvocation(t,v);
                    }
                    @Override public Void visitAssignment(AssignmentTree t,Void v) {
                        if(!legacy&&t.getVariable().toString().equals("this."+FLAG)){
                            var field=elt(path(t.getVariable()));
                            requires(field.getEnclosingElement().equals(author)&&field.asType().getKind()==TypeKind.BOOLEAN
                                &&getCurrentPath().getParentPath().getLeaf() instanceof ExpressionStatementTree,"Wrong target flag assignment");
                            known.add(t.getVariable()); counts[1]++;
                            sites.add("set:"+text(t.getExpression()));
                        }
                        return super.visitAssignment(t,v);
                    }
                    @Override public Void visitMemberSelect(MemberSelectTree t,Void v) {
                        var e=elt(getCurrentPath());
                        if(!legacy&&t.getIdentifier().contentEquals(FLAG)&&!known.contains(t)) {
                            requires(e!=null&&e.getEnclosingElement().equals(author)
                                &&e.asType().getKind()==TypeKind.BOOLEAN&&t.getExpression().toString().equals("this"),
                                "Wrong generated field read");
                            sites.add("get");
                        }
                        if(e!=null&&e.getKind()==ElementKind.FIELD) {
                            requires(!Set.of("needsRandomTick","ticksRandomly").contains(e.getSimpleName().toString()),
                                "Direct native random tick field access is held");
                            if(!e.getSimpleName().contentEquals(FLAG))normal.add("field:"+e.getEnclosingElement()+"."+e.getSimpleName()+":"+e.asType());
                        }
                        return super.visitMemberSelect(t,v);
                    }
                    @Override public Void visitIdentifier(IdentifierTree t,Void v) {
                        var e=elt(getCurrentPath());
                        requires(e==null || e.getKind()!=ElementKind.FIELD ||
                            !Set.of("needsRandomTick","ticksRandomly").contains(e.getSimpleName().toString()),
                            "Direct native random tick field access is held");
                        return super.visitIdentifier(t,v);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree t,Void v) {
                        throw new IllegalArgumentException("Method references in random-tick owner are held");
                    }
                }
                var scope=new Scope();
                scope.scan(unit,null);
                requires(counts[0]>0&&counts[1]>0,"No exact closed random-tick constructor and setter pair");
                if(legacy){
                    int at=scope.end(top)-1;
                    requires(src.charAt(at)=='}'&&!src.contains(FLAG),"Generated random tick name conflicts");
                    scope.edit(at,at,"\n    private boolean "+FLAG+";\n    "+OVERRIDE+"\n");
                }else requires(counts[2]==1&&counts[3]==1,"Target generated state hook not exact");
            }
            return new Proof(List.copyOf(edits), List.copyOf(normal), List.copyOf(sites));
        }
    }
    private static void requires(boolean predicate,String message) { if(!predicate)throw new IllegalArgumentException(message); }
}
