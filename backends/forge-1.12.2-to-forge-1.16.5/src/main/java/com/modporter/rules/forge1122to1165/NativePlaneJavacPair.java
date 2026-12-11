package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.nio.file.Path;
import java.util.*;

/** Checks native ordered horizontal foreach without exposing the iterator or the enum. */
final class NativePlaneJavacPair {
    private static final String OLD="net.minecraft.util.EnumFacing",NEW="net.minecraft.util.Direction";
    private static final String POS="net.minecraft.util.math.BlockPos";
    record Edit(int start,int end,String text,String to) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> otherBindings) {}

    static Proof inspect(List<Path> cp,String filename,String source,boolean legacy)throws Exception {
        String name=legacy?OLD:NEW;
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,cp);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var file=NativeRegistryCompilerCompanions.unit(filename,source);
            var javac=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(file));
            var tree=javac.parse();javac.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Horizontal plane attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(javac);var unit=tree.iterator().next();
            var owner=Objects.requireNonNull(javac.getElements().getTypeElement(name));
            var plane=Objects.requireNonNull(javac.getElements().getTypeElement(name+".Plane"));
            var pos=Objects.requireNonNull(javac.getElements().getTypeElement(POS));
            must(trees.getPath(owner)==null&&trees.getPath(plane)==null&&trees.getPath(pos)==null);
            Map<Element,EnhancedForLoopTree> locals=new HashMap<>();
            Set<Tree> horizontal=Collections.newSetFromMap(new IdentityHashMap<>());
            Set<Tree> admittedTypes=Collections.newSetFromMap(new IdentityHashMap<>());
            Set<Tree> admitted=Collections.newSetFromMap(new IdentityHashMap<>());
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var other=new ArrayList<String>();
            new TreePathScanner<Void,Void>(){
                Element symbol(TreePath t){return trees.getElement(t);}
                boolean rail(Element e){return e!=null&&plane.equals(e.getEnclosingElement())
                    &&e.getKind()==ElementKind.ENUM_CONSTANT&&e.getSimpleName().contentEquals("HORIZONTAL");}
                String text(Tree t){
                    int a=(int)trees.getSourcePositions().getStartPosition(unit,t),b=(int)trees.getSourcePositions().getEndPosition(unit,t);
                    must(a>=0&&b>a&&b<=source.length());return source.substring(a,b);
                }
                void edit(Tree t,String to){
                    String original=text(t);must(!original.contains("//")&&!original.contains("/*"));
                    if(!original.equals(to))edits.add(new Edit((int)trees.getSourcePositions().getStartPosition(unit,t),
                        (int)trees.getSourcePositions().getEndPosition(unit,t),original,to));
                }
                @Override public Void visitImport(ImportTree t,Void n){
                    String q=t.getQualifiedIdentifier().toString();
                    must(!t.isStatic()||!(q.startsWith(OLD+".")||q.startsWith(NEW+".")));
                    if(legacy&&!t.isStatic()&&q.equals(OLD)){admittedTypes.add(t.getQualifiedIdentifier());edit(t,"");}
                    return super.visitImport(t,n);
                }
                @Override public Void visitEnhancedForLoop(EnhancedForLoopTree loop,Void n){
                    var p=getCurrentPath();var e=loop.getExpression();
                    if(rail(symbol(child(p,e)))){
                        var v=loop.getVariable();var declared=symbol(child(p,v));
                        must(e instanceof MemberSelectTree);
                        var selection=(MemberSelectTree)e;
                        must(selection.getExpression() instanceof MemberSelectTree&&plane.equals(symbol(child(child(p,e),selection.getExpression()))));
                        var planeSelect=(MemberSelectTree)selection.getExpression();
                        must(owner.equals(symbol(child(child(child(p,e),planeSelect),planeSelect.getExpression()))));
                        admittedTypes.add(planeSelect);admittedTypes.add(planeSelect.getExpression());admittedTypes.add(v.getType());
                        must(declared!=null&&declared.getKind()==ElementKind.LOCAL_VARIABLE&&javac.getTypes().isSameType(declared.asType(),owner.asType()));
                        must(v.getModifiers().getAnnotations().isEmpty()); locals.put(declared,loop);horizontal.add(e);
                        must(Set.of(name,owner.getSimpleName().toString()).contains(text(v.getType())));
                        if(legacy){edit(v.getType(),NEW);edit(e,NEW+".Plane.HORIZONTAL");}
                        sites.add("horizontal");
                    }
                    return super.visitEnhancedForLoop(loop,n);
                }
                @Override public Void visitMemberSelect(MemberSelectTree t,Void n){
                    var s=symbol(getCurrentPath());
                    if(rail(s))must(horizontal.contains(t));
                    if(owner.equals(s)||plane.equals(s))must(admittedTypes.contains(t));
                    return super.visitMemberSelect(t,n);
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void n){
                    var p=getCurrentPath();var s=symbol(p);
                    if(locals.containsKey(s)){
                        TreePath scope=p;
                        while(scope!=null&&scope.getLeaf()!=locals.get(s)){
                            must(!(scope.getLeaf() instanceof LambdaExpressionTree)&&!(scope.getLeaf() instanceof ClassTree));
                            scope=scope.getParentPath();
                        }
                        must(scope!=null);use(p,t,true);
                    }
                    must(!rail(s));
                    if(owner.equals(s)||plane.equals(s))must(admittedTypes.contains(t));
                    return super.visitIdentifier(t,n);
                }
                void use(TreePath path,Tree t,boolean permitOpposite){
                    TreePath p=path.getParentPath();
                    while(p!=null&&p.getLeaf() instanceof ParenthesizedTree group&&group.getExpression()==t){t=p.getLeaf();p=p.getParentPath();}
                    must(p!=null);
                    if(permitOpposite&&p.getLeaf() instanceof MemberSelectTree sel&&sel.getExpression()==t&&
                            p.getParentPath().getLeaf() instanceof MethodInvocationTree call&&call.getMethodSelect()==sel&&
                            call.getArguments().isEmpty()&&call.getTypeArguments().isEmpty()&&symbol(p.getParentPath()) instanceof ExecutableElement e&&
                            owner.equals(e.getEnclosingElement())&&e.getSimpleName().contentEquals("getOpposite")&&javac.getTypes().isSameType(e.getReturnType(),owner.asType())){
                        admitted.add(call);sites.add("opposite");use(p.getParentPath(),call,false);return;
                    }
                    if(p.getLeaf() instanceof MethodInvocationTree call&&call.getArguments().size()==1&&call.getArguments().get(0)==t&&
                            call.getTypeArguments().isEmpty()&&call.getMethodSelect() instanceof MemberSelectTree sel&&
                            sel.getExpression() instanceof NewClassTree fresh&&fresh.getClassBody()==null&&
                            symbol(p) instanceof ExecutableElement e&&pos.equals(e.getEnclosingElement())&&e.getSimpleName().contentEquals("offset")&&
                            e.getParameters().size()==1&&javac.getTypes().isSameType(e.getParameters().get(0).asType(),owner.asType())&&
                            javac.getTypes().isSameType(e.getReturnType(),pos.asType())){
                        var ctor=symbol(child(child(p,sel),fresh));
                        must(ctor instanceof ExecutableElement c&&pos.equals(c.getEnclosingElement())&&c.getParameters().size()==3&&
                            c.getParameters().stream().allMatch(a->a.asType().getKind()==TypeKind.INT));
                        admitted.add(call);sites.add("fresh-offset");return;
                    }
                    throw new IllegalArgumentException("Horizontal loop direction escapes its native fresh BlockPos consumer");
                }
                void binding(Element member,String kind){
                    if(member instanceof ExecutableElement method)
                        other.add(kind+":"+method.getEnclosingElement()+":"+method+":"+method.getReturnType());
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void n){
                    var s=symbol(getCurrentPath());
                    // A call precedes references in the scan; normalize only AFTER its receiver/argument was proven.
                    var r=super.visitMethodInvocation(t,n);
                    if(!admitted.contains(t))binding(s,"call");
                    return r;
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void n){binding(symbol(getCurrentPath()),"ref");return super.visitMemberReference(t,n);}
                @Override public Void visitNewClass(NewClassTree t,Void n){binding(symbol(getCurrentPath()),"new");return super.visitNewClass(t,n);}
                @Override public Void visitMethod(MethodTree t,Void n){binding(symbol(getCurrentPath()),"decl");return super.visitMethod(t,n);}
            }.scan(unit,null);
            must(sites.contains("horizontal")&&sites.contains("fresh-offset"));
            edits.sort(Comparator.comparingInt(Edit::start).reversed());
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(other));
        }
    }
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
    private static void must(boolean v){if(!v)throw new IllegalArgumentException("Expected ordered native horizontal loop with only closed fresh BlockPos consumers");}
}
