package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Case-insensitive names, closed locals and scalar observations, never the old public enum arrays. */
final class NativeFacingNameJavacPair {
    private static final String OLD="net.minecraft.util.EnumFacing", NEW="net.minecraft.util.Direction";
    private static final Set<String> MEMBERS=Set.of("DOWN","UP","NORTH","SOUTH","WEST","EAST");
    private static final Map<String,String> SCALARS=Map.of("getIndex","getIndex","getHorizontalIndex","getHorizontalIndex",
        "getName","getString","getFrontOffsetX","getXOffset","getFrontOffsetY","getYOffset","getFrontOffsetZ","getZOffset",
        "getHorizontalAngle","getHorizontalAngle");
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception {
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)) {
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,libs);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var input=new SimpleJavaFileObject(new URI("string",null,"/"+filename,null),JavaFileObject.Kind.SOURCE) {
                @Override public CharSequence getCharContent(boolean ignored){return raw;}
            };
            var task=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(input));
            var units=task.parse();task.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Native facing name attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);var owner=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD:NEW));
            check(trees.getPath(owner)==null);

            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            var allowed=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var parseCalls=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var locals=new HashMap<Element,Element>();
            var used=new HashSet<Element>();
            for(var unit:units)new TreePathScanner<Void,Void>(){
                Element sym(TreePath p){return trees.getElement(p);}
                ExecutableElement fn(TreePath p){var e=sym(p);check(e instanceof ExecutableElement);return (ExecutableElement)e;}
                int start(Tree t){return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));}
                int end(Tree t){return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));}
                String span(Tree t){int a=start(t),b=end(t);check(a>=0&&b>a&&b<=raw.length());return raw.substring(a,b);}
                void edit(Tree t,String dst){
                    if(legacy){var orig=span(t);if(!orig.equals(dst))edits.add(new Edit(start(t),end(t),orig,dst));}
                }
                TreePath peel(TreePath p){
                    while(p.getLeaf() instanceof ParenthesizedTree x)p=child(p,x.getExpression());
                    return p;
                }
                Element method(TreePath p){
                    for(var q=p;q!=null;q=q.getParentPath()){
                        if(q.getLeaf() instanceof MethodTree)return sym(q);
                        if(q.getLeaf() instanceof ClassTree||q.getLeaf() instanceof LambdaExpressionTree)return null;
                    }
                    return null;
                }
                boolean named(Element e){return e!=null&&owner.equals(e.getEnclosingElement())&&e.getKind()==ElementKind.ENUM_CONSTANT&&MEMBERS.contains(e.getSimpleName().toString());}
                void typeUse(TreePath t){
                    check(owner.equals(sym(t)));var orig=span(t.getLeaf());
                    check(Set.of(owner.toString(),owner.getSimpleName().toString()).contains(orig));
                    allowed.add(t.getLeaf());edit(t.getLeaf(),orig.contains(".")?NEW:"Direction");
                }
                boolean local(TreePath p,boolean observe){
                    var e=sym(p);var m=method(p);
                    if(!(p.getLeaf() instanceof IdentifierTree)||e==null||m==null||!m.equals(locals.get(e)))return false;
                    allowed.add(p.getLeaf());if(observe)used.add(e);return true;
                }
                boolean nullValue(TreePath p){return p.getLeaf() instanceof LiteralTree x&&x.getValue()==null;}
                boolean isOwnedNominal(TreePath p){
                    var m=trees.getTypeMirror(peel(p));
                    return m!=null&&task.getTypes().isSameType(m,owner.asType());
                }
                String value(TreePath candidate){
                    var p=peel(candidate);var t=p.getLeaf();
                    if(nullValue(p))return "null";
                    if(local(p,true))return "local:"+sym(p).getSimpleName();
                    var e=sym(p);
                    if(t instanceof MemberSelectTree constant&&named(e)){
                        typeUse(child(p,constant.getExpression()));allowed.add(t);return "const:"+e.getSimpleName();
                    }
                    if(t instanceof MethodInvocationTree a){
                        var f=fn(p);
                        check(owner.equals(f.getEnclosingElement())&&f.getSimpleName().contentEquals("byName")
                            &&f.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC))
                            &&task.getTypes().isSameType(f.getReturnType(),owner.asType())
                            &&a.getArguments().size()==1&&a.getTypeArguments().isEmpty()&&f.getParameters().size()==1
                            &&f.getParameters().get(0).asType().toString().equals("java.lang.String")
                            &&a.getMethodSelect() instanceof MemberSelectTree);
                        var sel=(MemberSelectTree)a.getMethodSelect();
                        typeUse(child(child(p,sel),sel.getExpression()));allowed.add(sel);
                        if(parseCalls.add(t))sites.add("parse:"+span(a.getArguments().get(0)));
                        return "parse";
                    }
                    throw new IllegalArgumentException("Direction value escapes the closed named parser scope");
                }
                @Override public Void visitImport(ImportTree t,Void n){
                    var p=child(getCurrentPath(),t.getQualifiedIdentifier());
                    if(owner.equals(sym(p))){check(!t.isStatic());typeUse(p);}
                    else check(!p.getLeaf().toString().startsWith(owner+"."));
                    return super.visitImport(t,n);
                }
                @Override public Void visitVariable(VariableTree t,Void v){
                    var p=getCurrentPath();var e=sym(p);
                    if(e!=null&&task.getTypes().isSameType(e.asType(),owner.asType())){
                        var m=method(p);
                        check(e.getKind()==ElementKind.LOCAL_VARIABLE&&m!=null&&p.getParentPath().getLeaf() instanceof BlockTree
                            &&t.getInitializer()!=null&&t.getModifiers().getAnnotations().isEmpty());
                        typeUse(child(p,t.getType()));locals.put(e,m);
                        sites.add("declare:"+e.getSimpleName()+":"+value(child(p,t.getInitializer())));
                    }
                    return super.visitVariable(t,v);
                }
                @Override public Void visitAssignment(AssignmentTree t,Void v){
                    var p=getCurrentPath();var to=child(p,t.getVariable());var from=child(p,t.getExpression());
                    if(isOwnedNominal(to)||isOwnedNominal(from)){
                        check(p.getParentPath().getLeaf() instanceof ExpressionStatementTree&&local(peel(to),false));
                        sites.add("assign:"+sym(peel(to)).getSimpleName()+":"+value(from));
                    }
                    return super.visitAssignment(t,v);
                }
                @Override public Void visitBinary(BinaryTree t,Void v){
                    var p=getCurrentPath();var a=child(p,t.getLeftOperand());var b=child(p,t.getRightOperand());
                    if(isOwnedNominal(a)||isOwnedNominal(b)){
                        check(t.getKind()==Tree.Kind.EQUAL_TO||t.getKind()==Tree.Kind.NOT_EQUAL_TO);
                        sites.add("compare:"+t.getKind()+":"+value(a)+":"+value(b));
                    }
                    return super.visitBinary(t,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                    var p=getCurrentPath();var e=fn(p);
                    if(owner.equals(e.getEnclosingElement())){
                        if(parseCalls.contains(t))return super.visitMethodInvocation(t,v);
                        var name=e.getSimpleName().toString();
                        String canon=legacy?name:SCALARS.entrySet().stream().filter(x->x.getValue().equals(name)).map(Map.Entry::getKey).findFirst().orElse("");
                        check(SCALARS.containsKey(canon)&&t.getArguments().isEmpty()&&t.getTypeArguments().isEmpty()&&e.getParameters().isEmpty()
                           &&e.getModifiers().contains(Modifier.PUBLIC)&&!e.getModifiers().contains(Modifier.STATIC)
                           &&t.getMethodSelect() instanceof MemberSelectTree);
                        var kind=e.getReturnType().toString();
                        check(kind.equals(canon.equals("getName")?"java.lang.String":canon.equals("getHorizontalAngle")?"float":"int"));
                        var sel=(MemberSelectTree)t.getMethodSelect();
                        sites.add("scalar:"+canon+":"+value(child(child(p,sel),sel.getExpression())));
                        if(legacy){
                            int b=end(sel);check(raw.substring(b-name.length(),b).equals(name));
                            if(!name.equals(SCALARS.get(canon)))edits.add(new Edit(b-name.length(),b,name,SCALARS.get(canon)));
                        }
                        allowed.add(sel);
                    }else surrounding.add("call:"+e.getEnclosingElement()+":"+e+":"+e.getReturnType()+":"+trees.getTypeMirror(p));
                    return super.visitMethodInvocation(t,v);
                }
                @Override public Void visitMethod(MethodTree t,Void v){
                    var e=fn(getCurrentPath());check(!task.getTypes().isSameType(e.getReturnType(),owner.asType()));
                    surrounding.add("decl:"+e.getEnclosingElement()+":"+e+":"+e.getReturnType());return super.visitMethod(t,v);
                }
                @Override public Void visitNewClass(NewClassTree t,Void v){
                    var e=fn(getCurrentPath());surrounding.add("new:"+e.getEnclosingElement()+":"+e);
                    return super.visitNewClass(t,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                    var e=fn(getCurrentPath());check(!owner.equals(e.getEnclosingElement()));
                    surrounding.add("ref:"+e.getEnclosingElement()+":"+e);return super.visitMemberReference(t,v);
                }
                void verify(Tree t){
                    var e=sym(getCurrentPath());
                    if(e!=null&&(owner.equals(e)||owner.equals(e.getEnclosingElement())||locals.containsKey(e)
                        ||e instanceof VariableElement q&&task.getTypes().isSameType(q.asType(),owner.asType())))check(allowed.contains(t));
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void v){verify(t);return super.visitIdentifier(t,v);}
                @Override public Void visitMemberSelect(MemberSelectTree t,Void v){verify(t);return super.visitMemberSelect(t,v);}
            }.scan(unit,null);
            check(!parseCalls.isEmpty()&&used.equals(locals.keySet()));
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){check(t!=null);return new TreePath(p,t);}
    private static void check(boolean v){if(!v)throw new IllegalArgumentException("Expected the stock named direction parser with only closed scalar or identity semantics");}
}
