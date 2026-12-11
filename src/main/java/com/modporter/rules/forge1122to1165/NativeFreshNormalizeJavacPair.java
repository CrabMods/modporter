package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Direct native normalize on a fresh owner, used only as native dot operands or scalar axes. */
final class NativeFreshNormalizeJavacPair {
    private static final String OLD="net.minecraft.util.math.Vec3d", NEW="net.minecraft.util.math.vector.Vector3d";
    private static final String HELPER="modporter$legacyNormalize";
    private static final String BODY="private static "+NEW+" "+HELPER+"(double x, double y, double z) {\n"
        +"        "+NEW+" result = new "+NEW+"(x == -0.0D ? 0.0D : x, y == -0.0D ? 0.0D : y, z == -0.0D ? 0.0D : z).normalize();\n"
        +"        if (result == "+NEW+".ZERO) return result;\n"
        +"        return new "+NEW+"(result.x == -0.0D ? 0.0D : result.x, result.y == -0.0D ? 0.0D : result.y, result.z == -0.0D ? 0.0D : result.z);\n"
        +"    }";
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception {
        check(!legacy||!raw.contains(HELPER));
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
                throw new IllegalArgumentException("Native fresh normalize attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var owner=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD:NEW));
            check(trees.getPath(owner)==null);
            var types=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var instances=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var refs=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var vectors=new HashMap<Element,Element>();
            var used=new HashSet<Element>();
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            for(var unit:units){
                check(unit.getTypeDecls().size()==1 && unit.getTypeDecls().get(0) instanceof ClassTree);
                var top=(ClassTree)unit.getTypeDecls().get(0);
                check(top.getKind()==Tree.Kind.CLASS);
                var author=trees.getElement(TreePath.getPath(unit,top));
                boolean[] helperSeen={false};
                new TreePathScanner<Void,Void>(){
                Element sym(TreePath p){return trees.getElement(p);}
                ExecutableElement fn(TreePath p){var e=sym(p);check(e instanceof ExecutableElement);return (ExecutableElement)e;}
                Element method(TreePath p){
                    for(var q=p;q!=null;q=q.getParentPath()){
                        if(q.getLeaf() instanceof MethodTree)return sym(q);
                        if(q.getLeaf() instanceof LambdaExpressionTree||q.getLeaf() instanceof ClassTree)return null;
                    }
                    return null;
                }
                int start(Tree t){return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));}
                int end(Tree t){return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));}
                String span(Tree t){int a=start(t),b=end(t);check(a>=0&&b>a&&b<=raw.length());return raw.substring(a,b);}
                void edit(Tree t,String v){if(legacy)edits.add(new Edit(start(t),end(t),span(t),v));}
                void type(TreePath p){
                    var t=p.getLeaf();check(owner.equals(sym(p)));types.add(t);
                    var from=span(t);check(Set.of(legacy?OLD:NEW,legacy?"Vec3d":"Vector3d").contains(from));
                    edit(t,from.equals(OLD)?NEW:"Vector3d");
                }
                void owned(TreePath p){
                    while(p.getLeaf() instanceof ParenthesizedTree t)p=child(p,t.getExpression());
                    var t=p.getLeaf();var x=sym(p);var outer=method(p);
                    check(t instanceof IdentifierTree&&outer!=null&&outer.equals(vectors.get(x)));
                    refs.add(t);used.add(x);
                }
                @Override public Void visitImport(ImportTree t,Void v){
                    var p=child(getCurrentPath(),t.getQualifiedIdentifier());
                    if(owner.equals(sym(p))){check(!t.isStatic());type(p);}
                    return super.visitImport(t,v);
                }
                boolean nativeCtor(TreePath p){
                    var e=fn(p);
                    return p.getLeaf() instanceof NewClassTree t && owner.equals(e.getEnclosingElement())
                        && t.getArguments().size()==3 && t.getTypeArguments().isEmpty()
                        && t.getEnclosingExpression()==null && t.getClassBody()==null
                        && e.getModifiers().contains(Modifier.PUBLIC)
                        && e.getParameters().size()==3 && e.getParameters().stream().allMatch(x->x.asType().getKind()==TypeKind.DOUBLE);
                }
                @Override public Void visitVariable(VariableTree t,Void v){
                    var p=getCurrentPath();var e=sym(p);
                    if(e!=null&&e.asType().toString().equals(owner.toString())){
                        var outer=method(p);
                        check(e.getKind()==ElementKind.LOCAL_VARIABLE&&p.getParentPath().getLeaf() instanceof BlockTree
                            &&t.getInitializer() instanceof MethodInvocationTree&&outer!=null
                            &&author.equals(outer.getEnclosingElement())&&t.getModifiers().getAnnotations().isEmpty());
                        var call=(MethodInvocationTree)t.getInitializer();
                        var q=child(p,call);var f=fn(q);
                        check(f.getReturnType().toString().equals(owner.toString())&&call.getTypeArguments().isEmpty());
                        types.add(t.getType());
                        type(child(p,t.getType()));
                        vectors.put(e,outer);instances.add(call);
                        List<? extends ExpressionTree> arguments;
                        if(legacy){
                            check(owner.equals(f.getEnclosingElement()) && f.getSimpleName().contentEquals("normalize")
                                && f.getModifiers().contains(Modifier.PUBLIC) && !f.getModifiers().contains(Modifier.STATIC)
                                && f.getParameters().isEmpty() && call.getArguments().isEmpty() && call.getMethodSelect() instanceof MemberSelectTree);
                            var select=(MemberSelectTree)call.getMethodSelect();
                            var recv=child(child(q,select),select.getExpression());
                            while(recv.getLeaf() instanceof ParenthesizedTree a)recv=child(recv,a.getExpression());
                            check(nativeCtor(recv));
                            var ctor=(NewClassTree)recv.getLeaf();instances.add(ctor);
                            var id=ctor.getIdentifier();check(owner.equals(sym(child(recv,id))));
                            types.add(id);
                            check(Set.of("Vec3d",OLD).contains(span(id)));
                            var old=span(call);check(!old.contains("//")&&!old.contains("/*"));
                            arguments=ctor.getArguments();
                            edit(call,HELPER+"("+String.join(", ",arguments.stream().map(this::span).toList())+")");
                        }else {
                            check(author.equals(f.getEnclosingElement())&&f.getSimpleName().contentEquals(HELPER)
                                &&f.getModifiers().containsAll(Set.of(Modifier.PRIVATE,Modifier.STATIC))
                                &&f.getParameters().size()==3&&f.getParameters().stream().allMatch(x->x.asType().getKind()==TypeKind.DOUBLE)
                                &&call.getArguments().size()==3&&span(call.getMethodSelect()).equals(HELPER));
                            arguments=call.getArguments();
                        }
                        for(var a:arguments) sites.add("coordinate:"+span(a));
                    }
                    return super.visitVariable(t,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                    var p=getCurrentPath();var e=fn(p);
                    if(instances.contains(t))return super.visitMethodInvocation(t,v);
                    if(owner.equals(e.getEnclosingElement())){
                        check(e.getSimpleName().contentEquals("dotProduct")&&e.getParameters().size()==1&&
                            e.getParameters().get(0).asType().toString().equals(owner.toString())&&e.getReturnType().getKind()==TypeKind.DOUBLE&&
                            e.getModifiers().contains(Modifier.PUBLIC)&&!e.getModifiers().contains(Modifier.STATIC)&&
                            t.getTypeArguments().isEmpty()&&t.getArguments().size()==1&&t.getMethodSelect() instanceof MemberSelectTree);
                        var sel=(MemberSelectTree)t.getMethodSelect();
                        owned(child(child(p,sel),sel.getExpression()));owned(child(p,t.getArguments().get(0)));
                        sites.add("native nonescaping dot (strict operand order)");
                    }else {
                        check(!author.equals(e.getEnclosingElement())||!e.getSimpleName().contentEquals(HELPER));
                        surrounding.add("call:"+e.getEnclosingElement()+":"+e+":"+e.getReturnType()+":"+trees.getTypeMirror(p));
                    }
                    return super.visitMethodInvocation(t,v);
                }
                @Override public Void visitNewClass(NewClassTree t,Void v){
                    var e=fn(getCurrentPath());
                    if(owner.equals(e.getEnclosingElement()))check(instances.contains(t));
                    else surrounding.add("new:"+e.getEnclosingElement()+":"+e);
                    return super.visitNewClass(t,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                    var e=fn(getCurrentPath());check(!owner.equals(e.getEnclosingElement()));
                    surrounding.add("reference:"+e.getEnclosingElement()+":"+e);return super.visitMemberReference(t,v);
                }
                @Override public Void visitMethod(MethodTree t,Void v){
                    var path=getCurrentPath();var e=fn(path);
                    if(!legacy&&author.equals(e.getEnclosingElement())&&e.getSimpleName().contentEquals(HELPER)){
                        check(!helperSeen[0]&&span(t).equals(BODY)&&e.getModifiers().containsAll(Set.of(Modifier.PRIVATE,Modifier.STATIC)));
                        var seen=new ArrayList<String>();
                        new TreePathScanner<Void,Void>(){
                            @Override public Void visitMethodInvocation(MethodInvocationTree x,Void z){
                                var f=fn(getCurrentPath());seen.add(f.getEnclosingElement()+"#"+f+":"+f.getReturnType());
                                return super.visitMethodInvocation(x,z);
                            }
                            @Override public Void visitNewClass(NewClassTree x,Void z){
                                check(nativeCtor(getCurrentPath()));seen.add("ctor");
                                return super.visitNewClass(x,z);
                            }
                            @Override public Void visitMemberSelect(MemberSelectTree x,Void z){
                                if(Set.of("x","y","z","ZERO").contains(x.getIdentifier().toString())){
                                    var member=sym(getCurrentPath());
                                    check(owner.equals(member.getEnclosingElement())&&member.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.FINAL)));
                                    if(x.getIdentifier().contentEquals("ZERO"))
                                        check(member.getModifiers().contains(Modifier.STATIC)&&member.asType().toString().equals(NEW));
                                    else check(!member.getModifiers().contains(Modifier.STATIC)&&member.asType().getKind()==TypeKind.DOUBLE);
                                    seen.add(x.getIdentifier().toString());
                                }
                                return super.visitMemberSelect(x,z);
                            }
                        }.scan(child(path,t.getBody()),null);
                        check(seen.equals(List.of(NEW+"#normalize():"+NEW,"ctor","ZERO","ctor","x","x","y","y","z","z")));
                        helperSeen[0]=true;return null;
                    }
                    surrounding.add("decl:"+e.getEnclosingElement()+":"+e+":"+e.getReturnType());return super.visitMethod(t,v);
                }
                void verify(Tree t){
                    var element=sym(getCurrentPath());
                    if(owner.equals(element))check(types.contains(t));
                    if(vectors.containsKey(element))check(refs.contains(t));
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void v){verify(t);return super.visitIdentifier(t,v);}
                @Override public Void visitMemberSelect(MemberSelectTree t,Void v){
                    var p=getCurrentPath();var e=sym(p);
                    if(e!=null&&owner.equals(e.getEnclosingElement())&&e.getKind()==ElementKind.FIELD){
                        check(Set.of("x","y","z").contains(e.getSimpleName().toString())&&e.asType().getKind()==TypeKind.DOUBLE
                            &&e.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.FINAL)));
                        owned(child(p,t.getExpression()));
                        sites.add("axis:"+e.getSimpleName());
                    }
                    verify(t);return super.visitMemberSelect(t,v);
                }
                }.scan(unit,null);
                if(legacy){
                    int at=Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,top))-1;
                    check(at>0&&raw.charAt(at)=='}');
                    edits.add(new Edit(at,at,"","\n    "+BODY+"\n"));
                }else check(helperSeen[0]);
            }
            check(!sites.isEmpty()&&!vectors.isEmpty()&&used.equals(vectors.keySet()));
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
    private static void check(boolean v){if(!v)throw new IllegalArgumentException("Expected a fresh normalized vector consumed only by scalar axes or owned dot");}
}
