package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Preserve the legacy null result and exactly qualified axis name parser. */
final class NativeAxisNameJavacPair {
    private static final String OLD="net.minecraft.util.EnumFacing.Axis", NEW="net.minecraft.util.Direction.Axis";
    private static final String OLD_OUTER="net.minecraft.util.EnumFacing", NEW_OUTER="net.minecraft.util.Direction";
    private static final String HELPER="modporter$legacyNullableAxisByName";
    private static final String BODY="private static "+NEW+" "+HELPER+"(String value) {\n"
        +"        if (value == null) { "+NEW+" initialized = "+NEW+".X; return null; }\n"
        +"        return "+NEW+".byName(value);\n    }";
    private static final Set<String> LABELS=Set.of("X","Y","Z");
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}

    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception {
        check(!legacy || !raw.contains(HELPER));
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
                throw new IllegalArgumentException("Native axis name attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var hand=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD:NEW));
            check(trees.getPath(hand)==null&&hand.getKind()==ElementKind.ENUM);
            check(hand.getEnclosedElements().stream().filter(e->e.getKind()==ElementKind.ENUM_CONSTANT)
                .map(e->e.getSimpleName().toString()).toList().equals(List.of("X","Y","Z")));
            var edits=new LinkedHashSet<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            var locals=new IdentityHashMap<Element,Tree>();
            var allowed=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var outer=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD_OUTER:NEW_OUTER));
            check(trees.getPath(outer)==null);
            for(var unit:units){
                check(unit.getTypeDecls().size()==1&&unit.getTypeDecls().get(0) instanceof ClassTree top&&top.getKind()==Tree.Kind.CLASS);
                var top=(ClassTree)unit.getTypeDecls().get(0);
                var author=trees.getElement(TreePath.getPath(unit,top));
                var helpers=new int[1];
                new TreePathScanner<Void,Void>() {
                Element sym(TreePath p){return trees.getElement(p);}
                String span(Tree t){
                    int a=(int)trees.getSourcePositions().getStartPosition(unit,t),b=(int)trees.getSourcePositions().getEndPosition(unit,t);
                    check(a>=0&&b>a&&b<=raw.length());return raw.substring(a,b);
                }
                void nominal(TreePath p){nominal(p,true);}
                void nominal(TreePath p,boolean replace){
                    var n=p.getLeaf();check(hand.equals(sym(p)));allowed.add(n);
                    if(n instanceof MemberSelectTree s&&outer.equals(sym(child(p,s.getExpression()))))allowed.add(s.getExpression());
                    if(legacy&&replace){
                        var text=span(n);check(Set.of("Axis","EnumFacing.Axis",OLD).contains(text));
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
                    if(t.getKind()==Tree.Kind.NULL_LITERAL){sites.add("null");return;}
                    check(t instanceof MethodInvocationTree&&sym(p) instanceof ExecutableElement);
                    var call=(MethodInvocationTree)t;var e=(ExecutableElement)sym(p);
                    check(call.getArguments().size()==1&&call.getTypeArguments().isEmpty()&&e.getParameters().size()==1&&
                        e.getParameters().get(0).asType().toString().equals("java.lang.String")&&exact(e.getReturnType()));
                    if(legacy){
                        check(e.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC))&&
                            hand.equals(e.getEnclosingElement())&&e.getSimpleName().contentEquals("byName")&&call.getMethodSelect() instanceof MemberSelectTree);
                        var select=(MemberSelectTree)call.getMethodSelect();nominal(child(child(p,select),select.getExpression()),false);
                        var text=span(select);check(!text.contains("/*")&&!text.contains("//"));
                        edits.add(new Edit((int)trees.getSourcePositions().getStartPosition(unit,select),
                            (int)trees.getSourcePositions().getEndPosition(unit,select),text,HELPER));
                    }else check(helper(e)&&call.getMethodSelect() instanceof IdentifierTree);
                    allowed.add(t);sites.add("nullable axis parse:"+span(call.getArguments().get(0)));
                }
                boolean helper(ExecutableElement e){
                    return author.equals(e.getEnclosingElement())&&e.getSimpleName().contentEquals(HELPER)&&
                        e.getModifiers().containsAll(Set.of(Modifier.PRIVATE,Modifier.STATIC))&&exact(e.getReturnType())&&
                        e.getParameters().size()==1&&e.getParameters().get(0).asType().toString().equals("java.lang.String");
                }
                String n(MemberSelectTree s){return s.getIdentifier().toString();}
                void use(TreePath p){
                    var t=p.getLeaf();var e=sym(p);
                    if(hand.equals(e)||outer.equals(e)||locals.containsKey(e)||
                        (e!=null&&hand.equals(e.getEnclosingElement())&&e.getKind()==ElementKind.ENUM_CONSTANT))check(allowed.contains(t));
                }
                @Override public Void visitImport(ImportTree t,Void v){
                    var p=child(getCurrentPath(),t.getQualifiedIdentifier());
                    if(hand.equals(sym(p))){check(!t.isStatic());nominal(p);}
                    else if(outer.equals(sym(p))){
                        check(!t.isStatic());
                        if(legacy){
                            var q=p.getLeaf();String text=span(q);check(text.equals(OLD_OUTER));
                            edits.add(new Edit((int)trees.getSourcePositions().getStartPosition(unit,q),
                                (int)trees.getSourcePositions().getEndPosition(unit,q),text,NEW_OUTER));
                        }
                        return null;
                    }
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
                @Override public Void visitIdentifier(IdentifierTree t,Void v){use(getCurrentPath());return super.visitIdentifier(t,v);}
                @Override public Void visitMemberSelect(MemberSelectTree t,Void v){use(getCurrentPath());return super.visitMemberSelect(t,v);}
                @Override public Void visitLiteral(LiteralTree t,Void v){
                    if(t.getValue() instanceof String s)check(!Set.of(OLD,NEW,OLD_OUTER,NEW_OUTER,"EnumFacing.Axis",HELPER).contains(s));
                    return super.visitLiteral(t,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                    var p=getCurrentPath();var resolved=sym(p);check(resolved instanceof ExecutableElement);
                    var e=(ExecutableElement)resolved;
                    if(allowed.contains(t))return super.visitMethodInvocation(t,v);
                    rejectReflection(e);
                    if(t.getMethodSelect() instanceof MemberSelectTree s&&
                        exact(trees.getTypeMirror(child(child(p,s),s.getExpression())))){
                        var n=e.getSimpleName().toString();
                        var owner=e.getEnclosingElement().toString();
                        check(e.getParameters().isEmpty()&&t.getArguments().isEmpty()&&t.getTypeArguments().isEmpty()&&
                            e.getModifiers().contains(Modifier.PUBLIC)&&!e.getModifiers().contains(Modifier.STATIC));
                        if(owner.equals("java.lang.Enum"))check(e.getModifiers().contains(Modifier.FINAL)&&
                            (n.equals("name")&&e.getReturnType().toString().equals("java.lang.String")||
                             n.equals("ordinal")&&e.getReturnType().getKind()==TypeKind.INT));
                        else{
                            check(hand.equals(e.getEnclosingElement())&&
                                (Set.of("isHorizontal","isVertical").contains(n)&&e.getReturnType().getKind()==TypeKind.BOOLEAN||
                                Set.of("getName2",legacy?"getName":"getString").contains(n)&&e.getReturnType().toString().equals("java.lang.String")));
                            if(legacy&&n.equals("getName")){
                                int b=(int)trees.getSourcePositions().getEndPosition(unit,s);
                                check(raw.substring(b-7,b).equals("getName"));
                                edits.add(new Edit(b-7,b,"getName","getString"));
                            }
                        }
                        val(child(child(p,s),s.getExpression()),true);sites.add("scalar:"+(n.equals("getName")?"getString":n));
                    }else {
                        check(!hand.equals(e.getEnclosingElement())&&!helper(e));
                        surrounding.add("call:"+e.getEnclosingElement()+":"+e+":"+e.asType());
                    }
                    return super.visitMethodInvocation(t,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                    var e=sym(getCurrentPath());check(e!=null&&!hand.equals(e.getEnclosingElement()));
                    if(e instanceof ExecutableElement f)rejectReflection(f);
                    surrounding.add("ref:"+e.getEnclosingElement()+":"+e+":"+e.asType());
                    return super.visitMemberReference(t,v);
                }
                @Override public Void visitNewClass(NewClassTree t,Void v){
                    var e=sym(getCurrentPath());check(e!=null);
                    surrounding.add("new:"+e.getEnclosingElement()+":"+e+":"+e.asType());
                    return super.visitNewClass(t,v);
                }
                void rejectReflection(ExecutableElement e){
                    var d=e.getEnclosingElement().toString();
                    check(!d.equals("java.lang.Class")&&!d.startsWith("java.lang.reflect.")&&!d.startsWith("java.lang.invoke.")&&
                        (!d.equals("java.lang.Object")||!e.getSimpleName().contentEquals("getClass")));
                }
                @Override public Void visitMethod(MethodTree t,Void v){
                    var p=getCurrentPath();
                    if(!legacy&&sym(p) instanceof ExecutableElement e&&helper(e)){
                        check(++helpers[0]==1&&span(t).equals(BODY));
                        var bound=new ArrayList<String>();
                        new TreePathScanner<Void,Void>(){
                            @Override public Void visitMemberSelect(MemberSelectTree s,Void x){
                                var r=sym(getCurrentPath());
                                if(r!=null&&r.getKind()==ElementKind.ENUM_CONSTANT){
                                    check(hand.equals(r.getEnclosingElement())&&r.getSimpleName().contentEquals("X"));
                                    bound.add("initializer");
                                }
                                return super.visitMemberSelect(s,x);
                            }
                            @Override public Void visitMethodInvocation(MethodInvocationTree c,Void x){
                                var r=sym(getCurrentPath());
                                check(r instanceof ExecutableElement f&&hand.equals(f.getEnclosingElement())&&
                                    f.getSimpleName().contentEquals("byName")&&f.getModifiers().contains(Modifier.STATIC)&&
                                    f.getParameters().size()==1&&f.getParameters().get(0).asType().toString().equals("java.lang.String")&&exact(f.getReturnType()));
                                bound.add("native lookup");return super.visitMethodInvocation(c,x);
                            }
                        }.scan(child(p,t.getBody()),null);
                        check(bound.equals(List.of("initializer","native lookup")));
                        return null;
                    }
                    return super.visitMethod(t,v);
                }
            }.scan(unit,null);
            if(legacy){
                int at=(int)trees.getSourcePositions().getEndPosition(unit,top)-1;
                check(at>=0&&raw.charAt(at)=='}');
                edits.add(new Edit(at,at,"","\n    "+BODY+"\n"));
            }else check(helpers[0]==1);
            }
            check(sites.stream().anyMatch(s->s.startsWith("nullable axis parse:"))&&
                sites.stream().anyMatch(s->s.startsWith("scalar:")||s.startsWith("identity:")));
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,t);}
    private static void check(boolean truth){
        if(!truth)throw new IllegalArgumentException("Axis lookup is not a closed null-preserving native parser and scalar observation");
    }
}
