package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Exact local vector allocation and scalar consumption without arbitrary virtual value ownership. */
final class NativeOwnedDotProductJavacPair {
    private static final String OLD="net.minecraft.util.math.Vec3d", NEW="net.minecraft.util.math.vector.Vector3d";
    private static final String PREFIX="__modporterDot";
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception {
        check(!legacy||!raw.contains(PREFIX));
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
                throw new IllegalArgumentException("Native local dot product attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var owner=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD:NEW));
            check(trees.getPath(owner)==null);
            var types=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var instances=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var refs=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var vectors=new HashMap<Element,Element>();
            var used=new HashSet<Element>();
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            for(var unit:units)new TreePathScanner<Void,Void>(){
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
                @Override public Void visitVariable(VariableTree t,Void v){
                    var p=getCurrentPath();var e=sym(p);
                    if(e!=null&&e.asType().toString().equals(owner.toString())){
                        check(e.getKind()==ElementKind.LOCAL_VARIABLE&&p.getParentPath().getLeaf() instanceof BlockTree&&
                            t.getInitializer() instanceof NewClassTree&&method(p)!=null&&t.getModifiers().getAnnotations().isEmpty());
                        var n=(NewClassTree)t.getInitializer();var q=child(p,n);var c=fn(q);
                        check(n.getEnclosingExpression()==null&&n.getClassBody()==null&&n.getTypeArguments().isEmpty()&&
                            owner.equals(c.getEnclosingElement())&&c.getParameters().size()==3&&n.getArguments().size()==3&&
                            c.getModifiers().contains(Modifier.PUBLIC)&&c.getParameters().stream().allMatch(a->a.asType().getKind()==TypeKind.DOUBLE));
                        var variableAt=vectors.size();vectors.put(e,method(p));instances.add(n);
                        type(child(p,t.getType()));type(child(q,n.getIdentifier()));
                        if(legacy){
                            var before=span(t);check(before.endsWith(";")&&!before.contains("//")&&!before.contains("/*"));
                            var prefix=new StringBuilder();
                            for(int i=0;i<3;i++){
                                var arg=n.getArguments().get(i);
                                var name=PREFIX+variableAt+"_"+i;
                                prefix.append("final double ").append(name).append(" = ").append(span(arg)).append("; ");
                                edit(arg,"("+name+" == -0.0D ? 0.0D : "+name+")");
                            }
                            edits.add(new Edit(start(t),start(t),"",prefix.toString()));
                        }else{
                            for(int i=0;i<3;i++){
                                var name=PREFIX+variableAt+"_"+i;
                                var arg=span(n.getArguments().get(i));
                                check(arg.equals("("+name+" == -0.0D ? 0.0D : "+name+")"));
                            }
                        }
                    }
                    return super.visitVariable(t,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                    var p=getCurrentPath();var e=fn(p);
                    if(owner.equals(e.getEnclosingElement())){
                        check(e.getSimpleName().contentEquals("dotProduct")&&e.getParameters().size()==1&&
                            e.getParameters().get(0).asType().toString().equals(owner.toString())&&e.getReturnType().getKind()==TypeKind.DOUBLE&&
                            e.getModifiers().contains(Modifier.PUBLIC)&&!e.getModifiers().contains(Modifier.STATIC)&&
                            t.getTypeArguments().isEmpty()&&t.getArguments().size()==1&&t.getMethodSelect() instanceof MemberSelectTree);
                        var sel=(MemberSelectTree)t.getMethodSelect();
                        owned(child(child(p,sel),sel.getExpression()));owned(child(p,t.getArguments().get(0)));
                        sites.add("native nonescaping dot (strict operand order)");
                    }else surrounding.add("call:"+e.getEnclosingElement()+":"+e+":"+e.getReturnType());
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
                    var e=fn(getCurrentPath());surrounding.add("decl:"+e.getEnclosingElement()+":"+e+":"+e.getReturnType());return super.visitMethod(t,v);
                }
                void verify(Tree t){
                    var element=sym(getCurrentPath());
                    if(owner.equals(element))check(types.contains(t));
                    if(vectors.containsKey(element))check(refs.contains(t));
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void v){verify(t);return super.visitIdentifier(t,v);}
                @Override public Void visitMemberSelect(MemberSelectTree t,Void v){verify(t);return super.visitMemberSelect(t,v);}
            }.scan(unit,null);
            check(!sites.isEmpty()&&used.equals(vectors.keySet()));
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
    private static void check(boolean v){if(!v)throw new IllegalArgumentException("Expected fresh nonescaping native vectors consumed only by scalar dot products");}
}
