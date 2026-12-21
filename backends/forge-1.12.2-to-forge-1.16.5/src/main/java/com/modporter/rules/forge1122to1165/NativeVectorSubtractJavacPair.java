package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Closed native Vec3d subtracting, preserving both legacy zero-normalizing allocations. */
final class NativeVectorSubtractJavacPair {
    private static final String OLD="net.minecraft.util.math.Vec3d", TARGET="net.minecraft.util.math.vector.Vector3d",
        CREATE="modporter$legacySubtractVectorCreate", SUBTRACT="modporter$legacySubtractVector";
    private static final String CREATE_BODY="private static "+TARGET+" "+CREATE+"(double x, double y, double z) {\n"
        +"        return new "+TARGET+"(x == 0.0D ? 0.0D : x, y == 0.0D ? 0.0D : y, z == 0.0D ? 0.0D : z);\n    }";
    private static final String SUBTRACT_BODY="private static "+TARGET+" "+SUBTRACT+"("+TARGET+" a, "+TARGET+" b) {\n"
        +"        return "+CREATE+"(a.x + -b.x, a.y + -b.y, a.z + -b.z);\n    }";
    private static final String NORMALIZE="modporter$legacySubtractNormalize";
    private static final String NORMALIZE_BODY="private static "+TARGET+" "+NORMALIZE+"("+TARGET+" input) {\n"
        +"        "+TARGET+" result = input.normalize();\n"
        +"        if (result == "+TARGET+".ZERO) return result;\n"
        +"        return "+CREATE+"(result.x, result.y, result.z);\n"
        +"    }";
    private static final String TRIANGLE="modporter$legacyTriangleCross";
    private static final String TRIANGLE_BODY="private static "+TARGET+" "+TRIANGLE+"("+TARGET+" a, "+TARGET+" b) {\n"
        +"        return "+CREATE+"(a.y * b.z - a.z * b.y, a.z * b.x - a.x * b.z, a.x * b.y - a.y * b.x);\n"
        +"    }";
    private static final Set<String> AXES=Set.of("x","y","z");
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception {
        return inspect(libs,filename,raw,legacy,false);
    }
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy,boolean withNormalize)throws Exception {
        return inspect(libs,filename,raw,legacy,withNormalize,false);
    }
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy,boolean withNormalize,boolean withTriangle)throws Exception {
        check(!withTriangle||!withNormalize);
        String owner=legacy?OLD:TARGET;
        check(!legacy||!raw.contains(CREATE)&&!raw.contains(SUBTRACT)&&(!withNormalize||!raw.contains(NORMALIZE))&&(!withTriangle||!raw.contains(TRIANGLE)));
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
                throw new IllegalArgumentException("Native vector subtract attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var vec=Objects.requireNonNull(task.getElements().getTypeElement(owner));
            check(trees.getPath(vec)==null);
            var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();var edits=new ArrayList<Edit>();
            for(var unit:units){
                check(unit.getTypeDecls().size()==1&&unit.getTypeDecls().get(0) instanceof ClassTree top&&top.getKind()==Tree.Kind.CLASS);
                var top=(ClassTree)unit.getTypeDecls().get(0);
                var author=trees.getElement(TreePath.getPath(unit,top));
                var types=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
                var receivers=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
                var constructions=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
                var subtractings=new IdentityHashMap<Tree,String>();
                var normalizations=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
                var triangles=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
                var locals=new HashMap<Element,Element>();var used=new HashSet<Element>();var helpers=new HashSet<String>();
                class Scope extends TreePathScanner<Void,Void>{
                    int start(Tree t){return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));}
                    int end(Tree t){return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));}
                    String span(Tree t){int a=start(t),b=end(t);check(a>=0&&b>a&&b<=raw.length());return raw.substring(a,b);}
                    void edit(Tree t,String replacement){if(legacy)edits.add(new Edit(start(t),end(t),span(t),replacement));}
                    boolean exact(TypeMirror t){return t instanceof DeclaredType a&&vec.equals(a.asElement());}
                    Element symbol(TreePath p){return trees.getElement(p);}
                    Element method(TreePath p){
                        for(var q=p;q!=null;q=q.getParentPath()){
                            if(q.getLeaf() instanceof MethodTree)return symbol(q);
                            if(q.getLeaf() instanceof LambdaExpressionTree||q.getLeaf() instanceof ClassTree)return null;
                        }
                        return null;
                    }
                    ExecutableElement exec(TreePath p){var e=symbol(p);check(e instanceof ExecutableElement);return (ExecutableElement)e;}
                    void type(TreePath p){
                        var t=p.getLeaf();check(vec.equals(symbol(p))&&types.add(t));
                        if(legacy){check(Set.of(OLD,"Vec3d").contains(span(t)));edit(t,TARGET);}
                    }
                    boolean doubles(List<? extends VariableElement> p,int from){
                        return p.size()==from+3&&p.subList(from,p.size()).stream().allMatch(x->x.asType().getKind()==TypeKind.DOUBLE);
                    }
                    boolean targetHelper(ExecutableElement f,String n,int lead) {
                        return author.equals(f.getEnclosingElement())&&f.getSimpleName().contentEquals(n)
                            &&f.getModifiers().containsAll(Set.of(Modifier.PRIVATE,Modifier.STATIC))&&exact(f.getReturnType())
                            &&(lead==0?doubles(f.getParameters(),0):f.getParameters().size()==lead
                            &&f.getParameters().stream().allMatch(a->exact(a.asType())));
                    }
                    boolean nativeCtor(TreePath p){
                        var f=exec(p);
                        return p.getLeaf() instanceof NewClassTree n&&vec.equals(f.getEnclosingElement())
                            &&f.getKind()==ElementKind.CONSTRUCTOR&&f.getModifiers().contains(Modifier.PUBLIC)
                            &&doubles(f.getParameters(),0)&&n.getClassBody()==null&&n.getEnclosingExpression()==null
                            &&n.getTypeArguments().isEmpty()&&n.getArguments().size()==3;
                    }
                    String args(List<? extends ExpressionTree> exprs){return String.join(", ",exprs.stream().map(this::span).toList());}
                    void owns(TreePath p){
                        var e=symbol(p);var m=method(p);
                        check(p.getLeaf() instanceof IdentifierTree&&m!=null&&m.equals(locals.get(e)));
                        receivers.add(p.getLeaf()); used.add(e);
                    }
                    void make(TreePath p) { make(p,false); }
                    void make(TreePath p,boolean covered) {
                        if(!constructions.add(p.getLeaf()))return;
                        List<? extends ExpressionTree> args;
                        if(legacy){
                            check(nativeCtor(p));
                            var n=(NewClassTree)p.getLeaf();var id=n.getIdentifier();
                            check(vec.equals(symbol(child(p,id)))&&Set.of(OLD,"Vec3d").contains(span(id)));
                            types.add(id);args=n.getArguments();
                            var prefix=raw.substring(start(n),end(id));check(!prefix.contains("/*")&&!prefix.contains("//"));
                            if(!covered)edits.add(new Edit(start(n),end(id),prefix,CREATE));
                        }else{
                            check(p.getLeaf() instanceof MethodInvocationTree);
                            var n=(MethodInvocationTree)p.getLeaf();
                            check(targetHelper(exec(p),CREATE,0)&&n.getMethodSelect() instanceof IdentifierTree&&n.getTypeArguments().isEmpty());
                            args=n.getArguments();check(args.size()==3);
                        }
                        sites.add("create:"+args);
                    }
                    String subtract(TreePath p,boolean covered) {
                        if(subtractings.containsKey(p.getLeaf()))return subtractings.get(p.getLeaf());
                        check(p.getLeaf() instanceof MethodInvocationTree);
                        var n=(MethodInvocationTree)p.getLeaf();var f=exec(p);var q=n.getMethodSelect();
                        List<? extends ExpressionTree> offsets;TreePath receiver;
                        if(legacy){
                            check(vec.equals(f.getEnclosingElement())&&f.getSimpleName().contentEquals("subtract")
                                &&f.getModifiers().contains(Modifier.PUBLIC)&&!f.getModifiers().contains(Modifier.STATIC)
                                &&f.getParameters().size()==1&&exact(f.getParameters().get(0).asType())
                                &&exact(f.getReturnType())&&q instanceof MemberSelectTree
                                &&n.getArguments().size()==1&&n.getTypeArguments().isEmpty());
                            var select=(MemberSelectTree)q;receiver=child(child(p,select),select.getExpression());offsets=n.getArguments();
                        }else {
                            check(targetHelper(f,SUBTRACT,2)&&q instanceof IdentifierTree&&n.getTypeArguments().isEmpty()&&n.getArguments().size()==2);
                            receiver=child(p,n.getArguments().get(0));offsets=n.getArguments().subList(1,2);
                        }
                        var other=child(p,offsets.get(0));
                        String lhs=operand(receiver),rhs=operand(other);
                        sites.add("subtract");
                        String emitted=SUBTRACT+"("+lhs+", "+rhs+")";
                        subtractings.put(p.getLeaf(),emitted);
                        if(legacy&&!covered){
                            String rawCall=span(n);
                            check(!rawCall.contains("/*")&&!rawCall.contains("//"));
                            edit(n,emitted);
                        }
                        return emitted;
                    }
                    void triangle(TreePath p,ExecutableElement f){
                        check(withTriangle);
                        if(!triangles.add(p.getLeaf()))return;
                        check(p.getLeaf() instanceof MethodInvocationTree);
                        var call=(MethodInvocationTree)p.getLeaf();
                        TreePath a,b;
                        if(legacy){
                            check(vec.equals(f.getEnclosingElement())&&exact(f.getReturnType())&&f.getParameters().size()==1&&
                                exact(f.getParameters().get(0).asType())&&f.getModifiers().contains(Modifier.PUBLIC)&&
                                !f.getModifiers().contains(Modifier.STATIC)&&call.getMethodSelect() instanceof MemberSelectTree&&
                                call.getArguments().size()==1&&call.getTypeArguments().isEmpty());
                            var select=(MemberSelectTree)call.getMethodSelect();
                            a=child(child(p,select),select.getExpression());b=child(p,call.getArguments().get(0));
                        }else{
                            check(targetHelper(f,TRIANGLE,2)&&call.getMethodSelect() instanceof IdentifierTree&&
                                call.getArguments().size()==2&&call.getTypeArguments().isEmpty());
                            a=child(p,call.getArguments().get(0));b=child(p,call.getArguments().get(1));
                        }
                        check(a.getLeaf() instanceof MethodInvocationTree&&b.getLeaf() instanceof MethodInvocationTree);
                        String first=subtract(a,true),second=subtract(b,true);
                        sites.add("cross:two-exact-native-subtractions");
                        if(legacy){
                            String original=span(call);
                            check(!original.contains("/*")&&!original.contains("//"));
                            edit(call,TRIANGLE+"("+first+", "+second+")");
                        }
                    }
                    void operation(TreePath p){
                        var f=exec(p);
                        if((legacy?"crossProduct":TRIANGLE).contentEquals(f.getSimpleName())){
                            triangle(p,f);return;
                        }
                        boolean isNormalize=legacy?f.getSimpleName().contentEquals("normalize"):f.getSimpleName().contentEquals(NORMALIZE);
                        if(!isNormalize){subtract(p,false);return;}
                        check(withNormalize);
                        if(!normalizations.add(p.getLeaf()))return;
                        check(p.getLeaf() instanceof MethodInvocationTree);
                        var call=(MethodInvocationTree)p.getLeaf();
                        TreePath producer;
                        if(legacy){
                            check(vec.equals(f.getEnclosingElement())&&f.getParameters().isEmpty()&&exact(f.getReturnType())&&
                                f.getModifiers().contains(Modifier.PUBLIC)&&!f.getModifiers().contains(Modifier.STATIC)&&
                                call.getMethodSelect() instanceof MemberSelectTree&&call.getArguments().isEmpty()&&call.getTypeArguments().isEmpty());
                            var select=(MemberSelectTree)call.getMethodSelect();
                            producer=child(child(p,select),select.getExpression());
                        }else{
                            check(targetHelper(f,NORMALIZE,1)&&call.getMethodSelect() instanceof IdentifierTree&&call.getArguments().size()==1&&call.getTypeArguments().isEmpty());
                            producer=child(p,call.getArguments().get(0));
                        }
                        check(producer.getLeaf() instanceof MethodInvocationTree);
                        String output=subtract(producer,true);
                        sites.add("normalize:fresh-subtract");
                        if(legacy){
                            String rawCall=span(call);
                            check(!rawCall.contains("/*")&&!rawCall.contains("//"));
                            edit(call,NORMALIZE+"("+output+")");
                        }
                    }
                    String operand(TreePath p){
                        var e=p.getLeaf();
                        boolean fresh=legacy?e instanceof NewClassTree:e instanceof MethodInvocationTree;
                        if(!fresh){
                            owns(p);sites.add("operand:"+span(e));return span(e);
                        }
                        make(p,true);sites.add("operand:fresh");
                        return legacy?CREATE+"("+args(((NewClassTree)e).getArguments())+")":span(e);
                    }
                    @Override public Void visitImport(ImportTree t,Void v){
                        if(t.getQualifiedIdentifier().toString().equals(owner)){
                            check(!t.isStatic()); type(child(getCurrentPath(),t.getQualifiedIdentifier()));
                            return null;
                        }
                        check(!t.getQualifiedIdentifier().toString().contains(owner));
                        return super.visitImport(t,v);
                    }
                    @Override public Void visitVariable(VariableTree t,Void v){
                        var p=getCurrentPath();var e=symbol(p);
                        if(e!=null&&exact(e.asType())){
                            var outer=method(p);check(outer!=null&&author.equals(outer.getEnclosingElement())
                                &&p.getParentPath().getLeaf() instanceof BlockTree&&e.getKind()==ElementKind.LOCAL_VARIABLE
                                &&t.getInitializer()!=null&&t.getModifiers().getAnnotations().isEmpty());
                            var init=child(p,t.getInitializer());type(child(p,t.getType()));
                            if(legacy?t.getInitializer() instanceof NewClassTree:targetHelper(exec(init),CREATE,0))make(init);
                            else operation(init);
                            locals.put(e,outer); sites.add("local:"+t.getName());
                        }
                        return super.visitVariable(t,v);
                    }
                    boolean axis(Element e){return e!=null&&vec.equals(e.getEnclosingElement())&&e.getKind()==ElementKind.FIELD
                        &&AXES.contains(e.getSimpleName().toString())&&e.asType().getKind()==TypeKind.DOUBLE
                        &&e.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.FINAL))&&!e.getModifiers().contains(Modifier.STATIC);}
                    @Override public Void visitMemberSelect(MemberSelectTree t,Void v){
                        var p=getCurrentPath();var e=symbol(p);
                        if(e!=null&&vec.equals(e.getEnclosingElement())&&e.getKind()==ElementKind.FIELD){
                            check(axis(e));var recv=child(p,t.getExpression());
                            if(recv.getLeaf() instanceof MethodInvocationTree)operation(recv);else owns(recv);
                            sites.add("axis:"+t.getIdentifier());
                        }
                        return super.visitMemberSelect(t,v);
                    }
                    @Override public Void visitNewClass(NewClassTree t,Void v){
                        var e=exec(getCurrentPath());
                        if(vec.equals(e.getEnclosingElement()))check(constructions.contains(t));
                        else surrounding.add("new:"+signature(e));
                        return super.visitNewClass(t,v);
                    }
                    @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                        var e=exec(getCurrentPath());
                        if(!subtractings.containsKey(t)&&!normalizations.contains(t)&&!triangles.contains(t)&&!constructions.contains(t)){
                            closedCall(e);
                            surrounding.add("call:"+signature(e)+":"+trees.getTypeMirror(getCurrentPath()));
                        }
                        return super.visitMethodInvocation(t,v);
                    }
                    void closedCall(ExecutableElement e){
                        var decl=e.getEnclosingElement().toString();
                        check(!vec.equals(e.getEnclosingElement())&&!decl.equals("java.lang.Class")&&!decl.startsWith("java.lang.reflect.")
                            &&!decl.startsWith("java.lang.invoke.")&&(!decl.equals("java.lang.Object")||!e.getSimpleName().contentEquals("getClass")));
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                        var e=exec(getCurrentPath());closedCall(e);
                        surrounding.add("ref:"+signature(e));return super.visitMemberReference(t,v);
                    }
                    @Override public Void visitMethod(MethodTree t,Void v){
                        var p=getCurrentPath();var e=exec(p);
                        if(!legacy&&withNormalize&&author.equals(e.getEnclosingElement())&&e.getSimpleName().contentEquals(NORMALIZE)){
                            check(helpers.add(NORMALIZE)&&span(t).equals(NORMALIZE_BODY)&&targetHelper(e,NORMALIZE,1));
                            var seen=new ArrayList<String>();
                            new TreePathScanner<Void,Void>(){
                                @Override public Void visitMethodInvocation(MethodInvocationTree x,Void z){
                                    var f=exec(getCurrentPath());
                                    if(vec.equals(f.getEnclosingElement())){
                                        check(f.getSimpleName().contentEquals("normalize")&&f.getParameters().isEmpty()&&exact(f.getReturnType()));
                                        seen.add("normalize");
                                    } else {
                                        check(targetHelper(f,CREATE,0));seen.add("create");
                                    }
                                    return super.visitMethodInvocation(x,z);
                                }
                                @Override public Void visitMemberSelect(MemberSelectTree x,Void z){
                                    var f=symbol(getCurrentPath());
                                    if(f!=null&&f.getKind()==ElementKind.FIELD){
                                        check(axis(f)||vec.equals(f.getEnclosingElement())&&f.getSimpleName().contentEquals("ZERO")&&
                                            f.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL))&&exact(f.asType()));
                                        seen.add(f.getSimpleName().toString());
                                    }
                                    return super.visitMemberSelect(x,z);
                                }
                            }.scan(child(p,t.getBody()),null);
                            check(seen.equals(List.of("normalize","ZERO","create","x","y","z")));
                            return null;
                        }
                        if(!legacy&&author.equals(e.getEnclosingElement())&&(Set.of(SUBTRACT,CREATE).contains(e.getSimpleName().toString())||withTriangle&&e.getSimpleName().contentEquals(TRIANGLE))){
                            var n=e.getSimpleName().toString();var create=n.equals(CREATE);
                            var isTriangle=n.equals(TRIANGLE);
                            check(helpers.add(n)&&span(t).equals(create?CREATE_BODY:isTriangle?TRIANGLE_BODY:SUBTRACT_BODY)&&targetHelper(e,n,create?0:2));
                            var proof=new ArrayList<String>();
                            new TreePathScanner<Void,Void>(){
                                @Override public Void visitNewClass(NewClassTree x,Void z){check(nativeCtor(getCurrentPath()));proof.add("ctor");return super.visitNewClass(x,z);}
                                @Override public Void visitMethodInvocation(MethodInvocationTree x,Void z){check(targetHelper(exec(getCurrentPath()),CREATE,0));proof.add("create");return super.visitMethodInvocation(x,z);}
                                @Override public Void visitMemberSelect(MemberSelectTree x,Void z){
                                    var s=symbol(getCurrentPath());if(s!=null&&s.getKind()==ElementKind.FIELD){check(axis(s));proof.add(s.getSimpleName().toString());}
                                    return super.visitMemberSelect(x,z);
                                }
                            }.scan(child(p,t.getBody()),null);
                            check(proof.equals(create?List.of("ctor"):isTriangle?
                                List.of("create","y","z","z","y","z","x","x","z","x","y","y","x"):
                                List.of("create","x","x","y","y","z","z")));
                            return null;
                        }
                        surrounding.add("method:"+signature(e));return super.visitMethod(t,v);
                    }
                    @Override public Void scan(Tree t,Void v){
                        if(t instanceof IdentifierTree||t instanceof MemberSelectTree){
                            var p=child(getCurrentPath(),t);var e=symbol(p);
                            if(vec.equals(e))check(types.contains(t));
                            else if(e!=null&&exact(e.asType()))check(receivers.contains(t));
                        }
                        return super.scan(t,v);
                    }
                }
                new Scope().scan(unit,null);
                check(!constructions.isEmpty()&&!subtractings.isEmpty()&&used.equals(locals.keySet()));
                if(withNormalize)check(!normalizations.isEmpty());
                if(withTriangle)check(!triangles.isEmpty());
                if(legacy){
                    int at=Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,top))-1;
                    check(at>=0&&raw.charAt(at)=='}');
                    edits.add(new Edit(at,at,"","\n    "+CREATE_BODY+"\n    "+SUBTRACT_BODY+"\n"+
                        (normalizations.isEmpty()?"":"    "+NORMALIZE_BODY+"\n")+
                        (triangles.isEmpty()?"":"    "+TRIANGLE_BODY+"\n")));
                }else check(helpers.equals(!triangles.isEmpty()?Set.of(CREATE,SUBTRACT,TRIANGLE):
                    normalizations.isEmpty()?Set.of(CREATE,SUBTRACT):Set.of(CREATE,SUBTRACT,NORMALIZE)));
            }
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static String signature(Element e){return e.getEnclosingElement()+":"+e.asType()+":"+e.getSimpleName();}
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
    private static void check(boolean v){if(!v)throw new IllegalArgumentException("Expected exact fresh local stock Vec3d subtracting observed only through subtractar coordinates");}
}
