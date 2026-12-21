package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Match the same native values clone and raw index, not a clamped or wrapped hand selector. */
final class NativeHandIndexJavacPair {
    private static final String OLD="net.minecraft.util.EnumHand", NEW="net.minecraft.util.Hand";
    private static final Set<String> LABELS=Set.of("MAIN_HAND","OFF_HAND");
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}

    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception {
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,libs);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var source=new SimpleJavaFileObject(new URI("string",null,"/"+filename,null),JavaFileObject.Kind.SOURCE){
                @Override public CharSequence getCharContent(boolean ignored){return raw;}
            };
            var task=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(source));
            var units=task.parse();task.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Native hand index attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var hand=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD:NEW));
            check(trees.getPath(hand)==null&&hand.getKind()==ElementKind.ENUM);
            check(hand.getEnclosedElements().stream().filter(e->e.getKind()==ElementKind.ENUM_CONSTANT)
                .map(e->e.getSimpleName().toString()).toList().equals(List.of("MAIN_HAND","OFF_HAND")));
            var edits=new LinkedHashSet<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            var locals=new IdentityHashMap<Element,Tree>();
            var allowed=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            for(var unit:units)new TreePathScanner<Void,Void>() {
                Element sym(TreePath p){return trees.getElement(p);}
                String span(Tree t){
                    int a=(int)trees.getSourcePositions().getStartPosition(unit,t),b=(int)trees.getSourcePositions().getEndPosition(unit,t);
                    check(a>=0&&b>a&&b<=raw.length());return raw.substring(a,b);
                }
                void nominal(TreePath p){
                    var n=p.getLeaf();check(hand.equals(sym(p)));allowed.add(n);
                    if(legacy){
                        var text=span(n);check(Set.of("EnumHand",OLD).contains(text));
                        int a=(int)trees.getSourcePositions().getStartPosition(unit,n);
                        edits.add(new Edit(a,a+text.length(),text,NEW));
                    }
                }
                boolean exact(TypeMirror x){return x!=null&&task.getTypes().isSameType(x,hand.asType());}
                Tree method(TreePath p){
                    for(var q=p.getParentPath();q!=null;q=q.getParentPath()){
                        if(q.getLeaf() instanceof ClassTree||q.getLeaf() instanceof LambdaExpressionTree)return null;
                        if(q.getLeaf() instanceof MethodTree)return q.getLeaf();
                    }
                    return null;
                }
                void val(TreePath p,boolean localAllowed){
                    var t=p.getLeaf();
                    if(t instanceof ParenthesizedTree par){val(child(p,par.getExpression()),localAllowed);return;}
                    if(localAllowed&&t instanceof IdentifierTree&&locals.containsKey(sym(p))){
                        check(locals.get(sym(p))==method(p));allowed.add(t);return;
                    }
                    if(t instanceof MemberSelectTree s&&sym(p) instanceof VariableElement e&&
                        e.getKind()==ElementKind.ENUM_CONSTANT&&hand.equals(e.getEnclosingElement())&&LABELS.contains(e.getSimpleName().toString())){
                        nominal(child(p,s.getExpression()));allowed.add(t);sites.add(n(s));return;
                    }
                    check(t instanceof ArrayAccessTree);
                    var at=(ArrayAccessTree)t;
                    var src=child(p,at.getExpression());
                    check(src.getLeaf() instanceof MethodInvocationTree c&&c.getMethodSelect() instanceof MemberSelectTree&&
                        c.getArguments().isEmpty()&&c.getTypeArguments().isEmpty()&&sym(src) instanceof ExecutableElement);
                    var c=(MethodInvocationTree)src.getLeaf();var e=(ExecutableElement)sym(src);
                    check(hand.equals(e.getEnclosingElement())&&e.getSimpleName().contentEquals("values")&&
                        e.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC))&&e.getParameters().isEmpty()&&
                        e.getReturnType() instanceof ArrayType array&&exact(array.getComponentType())&&exact(trees.getTypeMirror(p)));
                    var q=(MemberSelectTree)c.getMethodSelect();
                    nominal(child(child(src,q),q.getExpression()));
                    allowed.add(c);allowed.add(t);sites.add("native raw index:"+span(at.getIndex()));
                }
                String n(MemberSelectTree s){return s.getIdentifier().toString();}
                void use(TreePath p){
                    var t=p.getLeaf();var e=sym(p);
                    if(hand.equals(e)||locals.containsKey(e)||
                        (e!=null&&hand.equals(e.getEnclosingElement())&&e.getKind()==ElementKind.ENUM_CONSTANT))check(allowed.contains(t));
                }
                @Override public Void visitImport(ImportTree t,Void v){
                    var p=child(getCurrentPath(),t.getQualifiedIdentifier());
                    if(hand.equals(sym(p))){check(!t.isStatic());nominal(p);}
                    return super.visitImport(t,v);
                }
                @Override public Void visitVariable(VariableTree t,Void v){
                    var p=getCurrentPath();var e=sym(p);
                    if(e!=null&&exact(e.asType())){
                        check(e.getKind()==ElementKind.LOCAL_VARIABLE&&method(p)!=null&&t.getInitializer()!=null);
                        nominal(child(p,t.getType()));val(child(p,t.getInitializer()),false);
                        locals.put(e,method(p));
                    }
                    return super.visitVariable(t,v);
                }
                @Override public Void visitBinary(BinaryTree t,Void v){
                    if(t.getKind()==Tree.Kind.EQUAL_TO||t.getKind()==Tree.Kind.NOT_EQUAL_TO){
                        var p=getCurrentPath();var a=child(p,t.getLeftOperand());var b=child(p,t.getRightOperand());
                        if(exact(trees.getTypeMirror(a))||exact(trees.getTypeMirror(b))){
                            val(a,true);val(b,true);sites.add("identity:"+t.getKind());
                        }
                    }
                    return super.visitBinary(t,v);
                }
                @Override public Void visitArrayAccess(ArrayAccessTree t,Void v){
                    if(exact(trees.getTypeMirror(getCurrentPath())))check(allowed.contains(t));
                    return super.visitArrayAccess(t,v);
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void v){use(getCurrentPath());return super.visitIdentifier(t,v);}
                @Override public Void visitMemberSelect(MemberSelectTree t,Void v){use(getCurrentPath());return super.visitMemberSelect(t,v);}
                @Override public Void visitLiteral(LiteralTree t,Void v){
                    if(t.getValue() instanceof String s)check(!Set.of(OLD,NEW,"EnumHand").contains(s));
                    return super.visitLiteral(t,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                    var p=getCurrentPath();var resolved=sym(p);check(resolved instanceof ExecutableElement);
                    var e=(ExecutableElement)resolved;
                    if(hand.equals(e.getEnclosingElement()))check(allowed.contains(t));
                    else if(t.getMethodSelect() instanceof MemberSelectTree s&&
                        exact(trees.getTypeMirror(child(child(p,s),s.getExpression())))){
                        var n=e.getSimpleName().toString();
                        check(e.getEnclosingElement().toString().equals("java.lang.Enum")&&e.getParameters().isEmpty()&&
                            t.getArguments().isEmpty()&&t.getTypeArguments().isEmpty()&&e.getModifiers().contains(Modifier.FINAL)&&
                            (n.equals("name")&&e.getReturnType().toString().equals("java.lang.String")||
                             n.equals("ordinal")&&e.getReturnType().getKind()==TypeKind.INT));
                        val(child(child(p,s),s.getExpression()),true);sites.add("scalar:"+n);
                    }else surrounding.add("call:"+e.getEnclosingElement()+":"+e+":"+e.asType());
                    return super.visitMethodInvocation(t,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                    var e=sym(getCurrentPath());check(e!=null&&!hand.equals(e.getEnclosingElement()));
                    surrounding.add("ref:"+e.getEnclosingElement()+":"+e+":"+e.asType());
                    return super.visitMemberReference(t,v);
                }
                @Override public Void visitNewClass(NewClassTree t,Void v){
                    var e=sym(getCurrentPath());check(e!=null);
                    surrounding.add("new:"+e.getEnclosingElement()+":"+e+":"+e.asType());
                    return super.visitNewClass(t,v);
                }
            }.scan(unit,null);
            check(sites.stream().anyMatch(s->s.startsWith("native raw index:"))&&
                sites.stream().anyMatch(s->s.startsWith("scalar:")||s.startsWith("identity:")));
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,t);}
    private static void check(boolean truth){
        if(!truth)throw new IllegalArgumentException("Hand index is not a closed native raw array selection with an exact scalar observation");
    }
}
