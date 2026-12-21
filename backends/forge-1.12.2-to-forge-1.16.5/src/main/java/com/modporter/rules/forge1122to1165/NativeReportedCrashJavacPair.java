package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.tools.*;
import java.nio.file.Path;
import java.util.*;

/** Official exception relocation only, not Java crash-report diagnostics, formatting or persistence. */
final class NativeReportedCrashJavacPair {
    private static final String OLD="net.minecraft.util.ReportedException";
    private static final String NEW="net.minecraft.crash.ReportedException";
    private static final String REPORT="net.minecraft.crash.CrashReport";
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> operations,List<String> surrounding) {}

    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception {
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,libs);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var task=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,
                List.of(NativeRegistryCompilerCompanions.unit(filename,raw)));
            var units=task.parse(); task.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("ReportedException attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var types=task.getTypes();
            var owner=task.getElements().getTypeElement(legacy?OLD:NEW);
            var report=task.getElements().getTypeElement(REPORT);
            check(owner!=null&&report!=null&&trees.getPath(owner)==null&&trees.getPath(report)==null&&
                owner.getSuperclass().toString().equals("java.lang.RuntimeException"));
            var admitted=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var edits=new ArrayList<Edit>();
            var operations=new ArrayList<String>();
            var surrounding=new ArrayList<String>();
            for(var unit:units)new TreePathScanner<Void,Void>(){
                TreePath child(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
                Element symbol(TreePath path){return trees.getElement(path);}
                ExecutableElement executable(TreePath path){var e=symbol(path);check(e instanceof ExecutableElement);return (ExecutableElement)e;}
                String stableType(TreePath p){
                    // javac assigns unrelated per-task capture IDs, but their bounds are stable.
                    return trees.getTypeMirror(p).toString().replaceAll("capture#[0-9]+", "capture");
                }
                boolean type(TypeMirror t){
                    if(t instanceof DeclaredType d)return owner.equals(d.asElement())||d.getTypeArguments().stream().anyMatch(this::type);
                    if(t instanceof ArrayType a)return type(a.getComponentType());
                    if(t instanceof UnionType u)return u.getAlternatives().stream().anyMatch(this::type);
                    if(t instanceof WildcardType w)return w.getSuperBound()!=null&&type(w.getSuperBound())||
                        w.getExtendsBound()!=null&&type(w.getExtendsBound());
                    return false;
                }
                void nominal(TreePath p,boolean imported){
                    var node=p.getLeaf();check(owner.equals(symbol(p)));admitted.add(node);
                    var pos=trees.getSourcePositions();
                    int start=(int)pos.getStartPosition(unit,node),end=(int)pos.getEndPosition(unit,node);
                    check(start>=0&&end>start&&end<=raw.length());
                    var span=raw.substring(start,end);
                    var canonical=legacy?OLD:NEW;
                    check(span.equals(canonical)||!imported&&span.equals("ReportedException"));
                    if(legacy&&span.equals(OLD))edits.add(new Edit(start,end,span,NEW));
                }
                @Override public Void visitImport(ImportTree t,Void v){
                    var p=child(getCurrentPath(),t.getQualifiedIdentifier());
                    if(owner.equals(symbol(p))){check(!t.isStatic());nominal(p,true);}
                    return super.visitImport(t,v);
                }
                boolean intercepted(TreePath p){
                    for(var inner=p;inner.getParentPath()!=null;inner=inner.getParentPath()){
                        var outer=inner.getParentPath();
                        if(outer.getLeaf() instanceof ClassTree||outer.getLeaf() instanceof LambdaExpressionTree)break;
                        if(!(outer.getLeaf() instanceof TryTree tr)||tr.getBlock()!=inner.getLeaf())continue;
                        for(var c:tr.getCatches()){
                            var cp=child(outer,c);
                            var caught=trees.getTypeMirror(child(child(cp,c.getParameter()),c.getParameter().getType()));
                            if(caught instanceof UnionType u){
                                if(u.getAlternatives().stream().anyMatch(x->types.isAssignable(owner.asType(),x)))return true;
                            }else if(types.isAssignable(owner.asType(),caught))return true;
                        }
                    }
                    return false;
                }
                @Override public Void visitNewClass(NewClassTree t,Void v){
                    var p=getCurrentPath();var ctor=executable(p);
                    if(owner.equals(ctor.getEnclosingElement())){
                        var parent=p.getParentPath().getLeaf();
                        check(parent instanceof ThrowTree thrown&&thrown.getExpression()==t&&
                            t.getClassBody()==null&&t.getEnclosingExpression()==null&&t.getTypeArguments().isEmpty()&&t.getArguments().size()==1&&
                            !intercepted(p));
                        check(ctor.getKind()==ElementKind.CONSTRUCTOR&&ctor.getModifiers().contains(Modifier.PUBLIC)&&
                            ctor.getParameters().size()==1&&types.isSameType(ctor.getParameters().get(0).asType(),report.asType()));
                        nominal(child(p,t.getIdentifier()),false);
                        operations.add("native-throw:"+stableType(child(p,t.getArguments().get(0))));
                    }else surrounding.add("new:"+ctor.getEnclosingElement()+":"+ctor+":"+stableType(p));
                    return super.visitNewClass(t,v);
                }
                @Override public Void visitVariable(VariableTree t,Void v){
                    var e=symbol(getCurrentPath());check(e==null||!type(e.asType()));
                    return super.visitVariable(t,v);
                }
                @Override public Void visitMethod(MethodTree t,Void v){
                    var e=executable(getCurrentPath());
                    check(!type(e.getReturnType())&&e.getThrownTypes().stream().noneMatch(this::type));
                    surrounding.add("decl:"+e.getEnclosingElement()+":"+e+":"+e.getReturnType());
                    return super.visitMethod(t,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                    var p=getCurrentPath();var e=executable(p);
                    check(!owner.equals(e.getEnclosingElement()));
                    surrounding.add("call:"+e.getEnclosingElement()+":"+e+":"+stableType(p));
                    return super.visitMethodInvocation(t,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                    var e=executable(getCurrentPath());check(!owner.equals(e.getEnclosingElement()));
                    surrounding.add("ref:"+e.getEnclosingElement()+":"+e);return super.visitMemberReference(t,v);
                }
                @Override public Void visitLiteral(LiteralTree t,Void v){
                    if(t.getValue() instanceof String s)check(!(s.contains(OLD)||s.contains(NEW)||s.equals("ReportedException")));
                    return super.visitLiteral(t,v);
                }
                void use(Tree t){if(owner.equals(symbol(getCurrentPath())))check(admitted.contains(t));}
                @Override public Void visitIdentifier(IdentifierTree t,Void v){use(t);return super.visitIdentifier(t,v);}
                @Override public Void visitMemberSelect(MemberSelectTree t,Void v){use(t);return super.visitMemberSelect(t,v);}
            }.scan(unit,null);
            check(!operations.isEmpty()&&(!legacy||!edits.isEmpty()));
            return new Proof(List.copyOf(edits),List.copyOf(operations),List.copyOf(surrounding));
        }
    }
    private static void check(boolean condition){
        if(!condition)throw new IllegalArgumentException("Only direct native ReportedException(CrashReport) throws are proven; explicit catch/alias/ABI or class observation held");
    }
}
