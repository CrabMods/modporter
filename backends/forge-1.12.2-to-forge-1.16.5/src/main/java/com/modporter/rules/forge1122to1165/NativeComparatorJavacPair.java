package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.nio.file.Path;
import java.util.*;

/** Only the two native, side-effect-sensitive static inventory comparator overloads. */
final class NativeComparatorJavacPair {
    private static final String OLD="net.minecraft.inventory.Container",TARGET="net.minecraft.inventory.container.Container";
    private static final Map<String,String> ARGS=Map.of(
        "calcRedstone","net.minecraft.tileentity.TileEntity",
        "calcRedstoneFromInventory","net.minecraft.inventory.IInventory");
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}

    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception {
        String owner=legacy?OLD:TARGET;
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,libs);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var file=NativeRegistryCompilerCompanions.unit(filename,raw);
            var task=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(file));
            var roots=task.parse();task.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Comparator attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var nativeOwner=Objects.requireNonNull(task.getElements().getTypeElement(owner));
            check(trees.getPath(nativeOwner)==null);
            var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();var edits=new ArrayList<Edit>();
            for(var unit:roots){
                Set<Tree> owned=Collections.newSetFromMap(new IdentityHashMap<>());
                new TreePathScanner<Void,Void>(){
                    Element symbol(TreePath p){return trees.getElement(p);}
                    String span(Tree t){
                        int a=start(t),b=end(t);check(a>=0&&b>a&&b<=raw.length());return raw.substring(a,b);
                    }
                    int start(Tree t){return (int)trees.getSourcePositions().getStartPosition(unit,t);}
                    int end(Tree t){return (int)trees.getSourcePositions().getEndPosition(unit,t);}
                    void edit(Tree t,String v){
                        if(legacy){
                            String s=span(t);check(!s.contains("//")&&!s.contains("/*"));
                            edits.add(new Edit(start(t),end(t),s,v));
                        }
                    }
                    boolean comparator(Element e){
                        return e instanceof ExecutableElement m&&nativeOwner.equals(m.getEnclosingElement())&&
                            ARGS.containsKey(m.getSimpleName().toString());
                    }
                    void record(Element e,String k){
                        if(e instanceof ExecutableElement m)
                            surrounding.add(k+":"+m.getEnclosingElement()+":"+m.getSimpleName()+":"+m.asType());
                    }
                    @Override public Void visitImport(ImportTree i,Void v){
                        String q=i.getQualifiedIdentifier().toString();
                        check(!(i.isStatic()&&(q.startsWith(OLD+".")||q.startsWith(TARGET+"."))));
                        if(legacy&&!i.isStatic()&&q.equals(OLD)){edit(i,"");return null;}
                        return super.visitImport(i,v);
                    }
                    @Override public Void visitMethodInvocation(MethodInvocationTree x,Void v){
                        var p=getCurrentPath();var e=symbol(p);
                        if(comparator(e)){
                            var m=(ExecutableElement)e;var n=m.getSimpleName().toString();
                            var arg=Objects.requireNonNull(task.getElements().getTypeElement(ARGS.get(n)));
                            check(trees.getPath(arg)==null&&m.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC))
                                &&m.getParameters().size()==1&&task.getTypes().isSameType(m.getParameters().get(0).asType(),arg.asType())
                                &&m.getReturnType().getKind()==TypeKind.INT&&x.getArguments().size()==1&&x.getTypeArguments().isEmpty()
                                &&x.getMethodSelect() instanceof MemberSelectTree);
                            var sel=(MemberSelectTree)x.getMethodSelect();
                            var q=sel.getExpression();
                            check(nativeOwner.equals(symbol(child(child(p,sel),q)))&&Set.of(owner,"Container").contains(span(q)));
                            owned.add(q);edit(q,TARGET);sites.add(n+":"+span(x.getArguments().get(0)));
                        }else record(e,"call");
                        return super.visitMethodInvocation(x,v);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree x,Void v){
                        var e=symbol(getCurrentPath());check(!comparator(e));record(e,"ref");return super.visitMemberReference(x,v);
                    }
                    @Override public Void visitVariable(VariableTree x,Void v){
                        Element e=symbol(getCurrentPath());
                        check(e==null||!task.getTypes().isSameType(e.asType(),nativeOwner.asType()));
                        return super.visitVariable(x,v);
                    }
                    @Override public Void visitMethod(MethodTree x,Void v){record(symbol(getCurrentPath()),"decl");return super.visitMethod(x,v);}
                    @Override public Void visitNewClass(NewClassTree x,Void v){record(symbol(getCurrentPath()),"new");return super.visitNewClass(x,v);}
                    @Override public Void visitIdentifier(IdentifierTree x,Void v){
                        if(nativeOwner.equals(symbol(getCurrentPath())))check(owned.contains(x));
                        return super.visitIdentifier(x,v);
                    }
                    @Override public Void visitMemberSelect(MemberSelectTree x,Void v){
                        if(nativeOwner.equals(symbol(getCurrentPath())))check(owned.contains(x));
                        return super.visitMemberSelect(x,v);
                    }
                }.scan(unit,null);
            }
            check(!sites.isEmpty());
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
    private static void check(boolean v){if(!v)throw new IllegalArgumentException("Expected a type-qualified native comparator call with no ambient Container references");}
}
