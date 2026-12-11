package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.nio.file.Path;
import java.util.*;

/** Closed lexical selector and exact native int overload, never a retained enum or stored field. */
final class NativeHorizontalIndexJavacPair {
    private static final String OLD="net.minecraft.util.EnumFacing",NEW="net.minecraft.util.Direction";
    private static final String TARGET="byHorizontalIndex";
    record Edit(int start,int end,String text,String to) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> otherBindings) {}

    static Proof inspect(List<Path> cp,String filename,String source,boolean legacy,boolean stable39)throws Exception {
        String method=legacy&&!stable39?"getHorizontal":TARGET;
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,cp);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var file=NativeRegistryCompilerCompanions.unit(filename,source);
            var javac=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(file));
            var tree=javac.parse();javac.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Horizontal index attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(javac);var unit=tree.iterator().next();
            var owner=Objects.requireNonNull(javac.getElements().getTypeElement(legacy?OLD:NEW));
            must(trees.getPath(owner)==null);
            Set<Element> locals=new HashSet<>();
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var other=new ArrayList<String>();
            new TreePathScanner<Void,Void>(){
                Element symbol(TreePath t){return trees.getElement(t);}
                boolean lookup(Element e){return e instanceof ExecutableElement&&owner.equals(e.getEnclosingElement())&&e.getSimpleName().contentEquals(method);}
                boolean scalarRead(Element e){return e instanceof ExecutableElement x&&owner.equals(e.getEnclosingElement())&&
                    x.getSimpleName().contentEquals("getHorizontalIndex")&&x.getParameters().isEmpty()&&x.getReturnType().getKind()==TypeKind.INT;}
                String text(Tree t){
                    int a=(int)trees.getSourcePositions().getStartPosition(unit,t),b=(int)trees.getSourcePositions().getEndPosition(unit,t);
                    must(a>=0&&b>a&&b<=source.length());return source.substring(a,b);
                }
                void edit(Tree t,String to){
                    String original=text(t);must(!original.contains("//")&&!original.contains("/*"));
                    if(!original.equals(to))edits.add(new Edit((int)trees.getSourcePositions().getStartPosition(unit,t),
                        (int)trees.getSourcePositions().getEndPosition(unit,t),original,to));
                }
                String consumer(TreePath path){
                    Tree t=path.getLeaf();TreePath p=path.getParentPath();
                    while(p!=null&&p.getLeaf() instanceof ParenthesizedTree group&&group.getExpression()==t){t=p.getLeaf();p=p.getParentPath();}
                    must(p!=null);
                    if(p.getLeaf() instanceof SwitchTree sw&&sw.getExpression()==t){
                        var labels=new ArrayList<String>();
                        for(var branch:sw.getCases())for(var label:branch.getExpressions()){
                            var type=symbol(child(child(p,branch),label));
                            must(type!=null&&owner.equals(type.getEnclosingElement())&&type.getKind()==ElementKind.ENUM_CONSTANT);
                            labels.add(type.getSimpleName().toString());
                        }
                        return "switch:"+labels;
                    }
                    if(p.getLeaf() instanceof MemberSelectTree m&&m.getExpression()==t&&
                            p.getParentPath().getLeaf() instanceof MethodInvocationTree call&&call.getMethodSelect()==m&&
                            call.getArguments().isEmpty()&&call.getTypeArguments().isEmpty()&&scalarRead(symbol(p.getParentPath())))return "horizontal-index";
                    throw new IllegalArgumentException("Horizontal direction escapes its closed switch/index consumer");
                }
                @Override public Void visitImport(ImportTree t,Void n){
                    String q=t.getQualifiedIdentifier().toString();
                    must(!t.isStatic()||!(q.startsWith(OLD+".")||q.startsWith(NEW+".")));
                    if(legacy&&!t.isStatic()&&q.equals(OLD))edit(t,"");
                    return super.visitImport(t,n);
                }
                @Override public Void visitVariable(VariableTree v,Void n){
                    if(v.getInitializer() instanceof MethodInvocationTree&&lookup(symbol(child(getCurrentPath(),v.getInitializer())))){
                        Element variable=symbol(getCurrentPath());
                        must(variable!=null&&variable.getKind()==ElementKind.LOCAL_VARIABLE&&
                            javac.getTypes().isSameType(variable.asType(),owner.asType())&&locals.add(variable));
                        must(v.getModifiers().getAnnotations().isEmpty());
                        if(legacy){must(Set.of(OLD,"EnumFacing").contains(text(v.getType())));edit(v.getType(),NEW);}
                    }
                    return super.visitVariable(v,n);
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void n){
                    var p=getCurrentPath();
                    if(locals.contains(symbol(p)))sites.add("read:"+consumer(p));
                    return super.visitIdentifier(t,n);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void n){
                    var p=getCurrentPath();var s=symbol(p);
                    if(lookup(s)){
                        var f=(ExecutableElement)s;
                        must(f.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC))&&f.getParameters().size()==1&&
                            f.getParameters().get(0).asType().getKind()==TypeKind.INT&&javac.getTypes().isSameType(f.getReturnType(),owner.asType()));
                        must(t.getArguments().size()==1&&t.getTypeArguments().isEmpty()&&t.getMethodSelect() instanceof MemberSelectTree);
                        var select=(MemberSelectTree)t.getMethodSelect();
                        must(owner.equals(symbol(child(child(p,select),select.getExpression()))));
                        String use=p.getParentPath().getLeaf() instanceof VariableTree variable&&locals.contains(symbol(p.getParentPath()))?"closed-local":consumer(p);
                        if(legacy)edit(select,NEW+"."+TARGET);
                        else must(text(select).equals(NEW+"."+TARGET));
                        sites.add("lookup:"+use+":"+text(t.getArguments().get(0)));
                    }else if(scalarRead(s)&&t.getMethodSelect() instanceof MemberSelectTree sel){
                        var input=child(child(p,sel),sel.getExpression());
                        if(!lookup(symbol(input))&&!locals.contains(symbol(input)))other.add("call:"+s.getEnclosingElement()+":"+s);
                    }else binding(s,"call");
                    return super.visitMethodInvocation(t,n);
                }
                void binding(Element member,String kind){
                    if(member instanceof ExecutableElement method)
                        other.add(kind+":"+method.getEnclosingElement()+":"+method+":"+method.getReturnType());
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void n){
                    var s=symbol(getCurrentPath());must(!lookup(s));binding(s,"ref");return super.visitMemberReference(t,n);
                }
                @Override public Void visitNewClass(NewClassTree t,Void n){binding(symbol(getCurrentPath()),"new");return super.visitNewClass(t,n);}
                @Override public Void visitMethod(MethodTree t,Void n){binding(symbol(getCurrentPath()),"decl");return super.visitMethod(t,n);}
            }.scan(unit,null);
            must(sites.stream().anyMatch(v->v.startsWith("lookup:")));
            edits.sort(Comparator.comparingInt(Edit::start).reversed());
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(other));
        }
    }
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
    private static void must(boolean v){if(!v)throw new IllegalArgumentException("Expected exact horizontal lookup with only lexical switch or primitive index consumers");}
}
