package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Owned pitch/yaw and single scale with only scalar consumers. */
final class NativePitchYawJavacPair {
    private static final String OLD="net.minecraft.util.math.Vec3d", NEW="net.minecraft.util.math.vector.Vector3d";
    private static final String FACTORY="modporter$legacyPitchYaw", NORMAL="modporter$legacyVectorZeros";
    private static final String FACTORY_CODE="private static "+NEW+" "+FACTORY+"(float pitch, float yaw) {\n"
        +"        return "+NORMAL+"("+NEW+".fromPitchYaw(pitch, yaw));\n    }";
    private static final String NORMAL_CODE="private static "+NEW+" "+NORMAL+"("+NEW+" value) {\n"
        +"        return new "+NEW+"(value.x == -0.0D ? 0.0D : value.x, value.y == -0.0D ? 0.0D : value.y, value.z == -0.0D ? 0.0D : value.z);\n    }";
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception {
        check(!legacy||!raw.contains(FACTORY)&&!raw.contains(NORMAL));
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
                throw new IllegalArgumentException("Native pitch/yaw attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var owner=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD:NEW));
            check(trees.getPath(owner)==null);
            var types=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var allowed=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var refs=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var vectors=new HashMap<Element,Element>();
            var used=new HashSet<Element>();
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            for(var unit:units){
                check(unit.getTypeDecls().size()==1 && unit.getTypeDecls().get(0) instanceof ClassTree);
                var top=(ClassTree)unit.getTypeDecls().get(0);
                check(top.getKind()==Tree.Kind.CLASS);
                var author=trees.getElement(TreePath.getPath(unit,top));
                var helpers=new HashSet<String>();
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
                boolean call(TreePath p,Element declared,String name,boolean stat,TypeKind ... kinds){
                    if(!(p.getLeaf() instanceof MethodInvocationTree t))return false;
                    var f=fn(p);
                    if(!declared.equals(f.getEnclosingElement())||!f.getSimpleName().contentEquals(name)
                       ||!f.getReturnType().toString().equals(owner.toString())
                       ||f.getModifiers().contains(Modifier.STATIC)!=stat
                       ||!t.getTypeArguments().isEmpty()||t.getArguments().size()!=kinds.length
                       ||f.getParameters().size()!=kinds.length)return false;
                    for(int i=0;i<kinds.length;i++)if(f.getParameters().get(i).asType().getKind()!=kinds[i])return false;
                    return true;
                }
                TreePath arg(TreePath p,int i){return child(p,((MethodInvocationTree)p.getLeaf()).getArguments().get(i));}
                TreePath receiver(TreePath p){
                    var s=((MethodInvocationTree)p.getLeaf()).getMethodSelect();
                    check(s instanceof MemberSelectTree);
                    return child(child(p,s),((MemberSelectTree)s).getExpression());
                }
                void atom(TreePath p){
                    check(call(p,legacy?owner:author,legacy?"fromPitchYaw":FACTORY,true,TypeKind.FLOAT,TypeKind.FLOAT));
                    var t=(MethodInvocationTree)p.getLeaf();
                    if(legacy){
                        var receiver=receiver(p);check(owner.equals(sym(receiver)));
                        String syntax=span(t.getMethodSelect());
                        check(syntax.equals("Vec3d.fromPitchYaw")||syntax.equals(OLD+".fromPitchYaw"));
                        types.add(receiver.getLeaf());edit(t.getMethodSelect(),FACTORY);
                    } else check(span(t.getMethodSelect()).equals(FACTORY));
                    allowed.add(t);
                    sites.add("pitch:"+span(arg(p,0).getLeaf()));
                    sites.add("yaw:"+span(arg(p,1).getLeaf()));
                }
                @Override public Void visitVariable(VariableTree t,Void v){
                    var p=getCurrentPath();var e=sym(p);
                    if(e!=null&&e.asType().toString().equals(owner.toString())){
                        var enclosing=method(p);
                        check(e.getKind()==ElementKind.LOCAL_VARIABLE&&p.getParentPath().getLeaf() instanceof BlockTree
                            &&t.getInitializer() instanceof MethodInvocationTree&&enclosing!=null
                            &&author.equals(enclosing.getEnclosingElement())&&t.getModifiers().getAnnotations().isEmpty());
                        vectors.put(e,enclosing);
                        type(child(p,t.getType()));
                        var init=child(p,t.getInitializer());
                        if(legacy && call(init,owner,"scale",false,TypeKind.DOUBLE)){
                            allowed.add(init.getLeaf());
                            atom(receiver(init));
                            sites.add("scale:"+span(arg(init,0).getLeaf()));
                            int a=start(init.getLeaf()),b=end(init.getLeaf());
                            // Replace the nested factory, then insert the outer canonicalization without moving argument evaluation.
                            edits.add(new Edit(a,a,"",NORMAL+"("));
                            edits.add(new Edit(b,b,"",")"));
                        }else if(!legacy && sym(init) instanceof ExecutableElement f && author.equals(f.getEnclosingElement())
                                  &&f.getSimpleName().contentEquals(NORMAL)){
                            check(call(init,author,NORMAL,true,TypeKind.DECLARED) && span(((MethodInvocationTree)init.getLeaf()).getMethodSelect()).equals(NORMAL)
                                  &&f.getParameters().get(0).asType().toString().equals(NEW));
                            allowed.add(init.getLeaf());
                            var scale=arg(init,0);
                            check(call(scale,owner,"scale",false,TypeKind.DOUBLE));
                            allowed.add(scale.getLeaf());
                            atom(receiver(scale));
                            sites.add("scale:"+span(arg(scale,0).getLeaf()));
                        }else atom(init);
                    }
                    return super.visitVariable(t,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                    var e=fn(getCurrentPath());
                    if(!allowed.contains(t)){
                        check(!owner.equals(e.getEnclosingElement())&&!(author.equals(e.getEnclosingElement())
                              &&Set.of(FACTORY,NORMAL).contains(e.getSimpleName().toString())));
                        surrounding.add("call:"+e.getEnclosingElement()+":"+e+":"+e.getReturnType()+":"+trees.getTypeMirror(getCurrentPath()));
                    }
                    return super.visitMethodInvocation(t,v);
                }
                @Override public Void visitNewClass(NewClassTree t,Void v){
                    var e=fn(getCurrentPath());
                    check(!owner.equals(e.getEnclosingElement()));
                    surrounding.add("new:"+e.getEnclosingElement()+":"+e);
                    return super.visitNewClass(t,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                    var e=fn(getCurrentPath());check(!owner.equals(e.getEnclosingElement()));
                    surrounding.add("reference:"+e.getEnclosingElement()+":"+e);return super.visitMemberReference(t,v);
                }
                @Override public Void visitMethod(MethodTree t,Void v){
                    var path=getCurrentPath();var e=fn(path);
                    var name=e.getSimpleName().toString();
                    if(!legacy&&author.equals(e.getEnclosingElement())&&Set.of(FACTORY,NORMAL).contains(name)){
                        check(helpers.add(name)&&span(t).equals(name.equals(FACTORY)?FACTORY_CODE:NORMAL_CODE)
                            &&e.getModifiers().containsAll(Set.of(Modifier.PRIVATE,Modifier.STATIC))
                            &&e.getReturnType().toString().equals(NEW));
                        var seen=new ArrayList<String>();
                        new TreePathScanner<Void,Void>(){
                            @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                                var f=fn(getCurrentPath());seen.add(f.getEnclosingElement()+"#"+f+":"+f.getReturnType());
                                return super.visitMethodInvocation(t,v);
                            }
                            @Override public Void visitNewClass(NewClassTree t,Void v){
                                var f=fn(getCurrentPath());seen.add(f.getEnclosingElement()+"#"+f);
                                return super.visitNewClass(t,v);
                            }
                            @Override public Void visitMemberSelect(MemberSelectTree t,Void v){
                                if(Set.of("x","y","z").contains(t.getIdentifier().toString())){
                                    var f=sym(getCurrentPath());
                                    check(owner.equals(f.getEnclosingElement())&&f.asType().getKind()==TypeKind.DOUBLE
                                        &&f.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.FINAL)));
                                    seen.add(t.getIdentifier().toString());
                                }
                                return super.visitMemberSelect(t,v);
                            }
                        }.scan(child(path,t.getBody()),null);
                        check(seen.equals(name.equals(FACTORY)?List.of(author+"#"+NORMAL+"("+NEW+"):"+NEW,NEW+"#fromPitchYaw(float,float):"+NEW)
                            :List.of(NEW+"#Vector3d(double,double,double)","x","x","y","y","z","z")));
                        return null;
                    }
                    surrounding.add("decl:"+e.getEnclosingElement()+":"+e+":"+e.getReturnType());
                    return super.visitMethod(t,v);
                }
                void verify(Tree t){
                    var element=sym(getCurrentPath());
                    if(owner.equals(element))check(types.contains(t));
                    if(vectors.containsKey(element))check(refs.contains(t));
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void v){verify(t);return super.visitIdentifier(t,v);}
                @Override public Void visitMemberSelect(MemberSelectTree t,Void v){
                    var p=getCurrentPath();var x=sym(p);
                    if(x!=null&&owner.equals(x.getEnclosingElement())&&x.getKind()==ElementKind.FIELD){
                        check(Set.of("x","y","z").contains(x.getSimpleName().toString())&&x.asType().getKind()==TypeKind.DOUBLE
                            &&x.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.FINAL)));
                        owned(child(p,t.getExpression()));
                        sites.add("axis:"+x.getSimpleName());
                    }
                    verify(t);return super.visitMemberSelect(t,v);
                }
                }.scan(unit,null);
                if(legacy){
                    int pos=Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,top))-1;
                    check(pos>0&&raw.charAt(pos)=='}');
                    edits.add(new Edit(pos,pos,"","\n    "+FACTORY_CODE+"\n\n    "+NORMAL_CODE+"\n"));
                }else check(helpers.equals(Set.of(FACTORY,NORMAL)));
            }
            check(!sites.isEmpty()&&!vectors.isEmpty()&&used.equals(vectors.keySet()));
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
    private static void check(boolean v){if(!v)throw new IllegalArgumentException("Expected fresh native pitch yaw (optional one scale), observed only through scalar axes");}
}
