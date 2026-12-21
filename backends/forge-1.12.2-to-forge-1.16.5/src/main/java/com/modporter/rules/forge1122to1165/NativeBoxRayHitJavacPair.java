package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Keeps only null/non-null observation of stock legacy segment boundary contact. */
final class NativeBoxRayHitJavacPair {
    private static final String BOX="net.minecraft.util.math.AxisAlignedBB",
        OLD_VEC="net.minecraft.util.math.Vec3d", NEW_VEC="net.minecraft.util.math.vector.Vector3d",
        OLD_HIT="net.minecraft.util.math.RayTraceResult", NEW_HIT="java.lang.Boolean",
        HIT="modporter$legacyBoxBoundary", FACE="modporter$legacyBoxFace", ZERO="modporter$legacyBoxAxisZero";
    private static final String ZERO_BODY="private static double "+ZERO+"(double value) {\n"
        +"        return value == 0.0D ? 0.0D : value;\n    }";
    private static final String FACE_BODY="private static boolean "+FACE+"(double plane, double from, double delta,\n"
        +"            double a, double da, double loA, double hiA, double b, double db, double loB, double hiB) {\n"
        +"        if (delta * delta < 1.0000000116860974E-7D) return false;\n"
        +"        double phase = (plane - from) / delta;\n"
        +"        if (!(phase >= 0.0D && phase <= 1.0D)) return false;\n"
        +"        double atA = a + da * phase, atB = b + db * phase;\n"
        +"        return atA >= loA && atA <= hiA && atB >= loB && atB <= hiB;\n"
        +"    }";
    private static final String HIT_BODY="private static "+NEW_HIT+" "+HIT+"("+BOX+" q, "+NEW_VEC+" a, "+NEW_VEC+" b) {\n"
        +"        double x = "+ZERO+"(a.x), y = "+ZERO+"(a.y), z = "+ZERO+"(a.z);\n"
        +"        double dx = "+ZERO+"(b.x) - x, dy = "+ZERO+"(b.y) - y, dz = "+ZERO+"(b.z) - z;\n"
        +"        return ("+FACE+"(q.minX, x, dx, y, dy, q.minY, q.maxY, z, dz, q.minZ, q.maxZ)\n"
        +"              | "+FACE+"(q.maxX, x, dx, y, dy, q.minY, q.maxY, z, dz, q.minZ, q.maxZ)\n"
        +"              | "+FACE+"(q.minY, y, dy, x, dx, q.minX, q.maxX, z, dz, q.minZ, q.maxZ)\n"
        +"              | "+FACE+"(q.maxY, y, dy, x, dx, q.minX, q.maxX, z, dz, q.minZ, q.maxZ)\n"
        +"              | "+FACE+"(q.minZ, z, dz, x, dx, q.minX, q.maxX, y, dy, q.minY, q.maxY)\n"
        +"              | "+FACE+"(q.maxZ, z, dz, x, dx, q.minX, q.maxX, y, dy, q.minY, q.maxY))\n"
        +"                ? java.lang.Boolean.TRUE : null;\n"
        +"    }";
    private static final Map<String,String> BODIES=Map.of(HIT,HIT_BODY,FACE,FACE_BODY,ZERO,ZERO_BODY);
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception {
        check(!legacy||BODIES.keySet().stream().noneMatch(raw::contains));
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
                throw new IllegalArgumentException("Native boundary-contact attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var box=Objects.requireNonNull(task.getElements().getTypeElement(BOX));
            var vec=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD_VEC:NEW_VEC));
            var hit=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD_HIT:NEW_HIT));
            check(trees.getPath(box)==null&&trees.getPath(vec)==null&&trees.getPath(hit)==null);
            var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();var edits=new ArrayList<Edit>();
            for(var unit:units){
                check(unit.getTypeDecls().size()==1&&unit.getTypeDecls().get(0) instanceof ClassTree c&&c.getKind()==Tree.Kind.CLASS);
                var top=(ClassTree)unit.getTypeDecls().get(0);var author=trees.getElement(TreePath.getPath(unit,top));
                var typed=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
                var allowed=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
                var constructs=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
                var traces=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
                var locals=new HashMap<Element,Element>(); var hits=new HashMap<Element,Element>();var used=new HashSet<Element>();var helperProof=new HashSet<String>();
                class Scope extends TreePathScanner<Void,Void>{
                    Element symbol(TreePath p){return trees.getElement(p);}
                    boolean exact(TypeMirror t,TypeElement owner){return t instanceof DeclaredType d&&owner.equals(d.asElement());}
                    ExecutableElement exec(TreePath p){var e=symbol(p);check(e instanceof ExecutableElement);return (ExecutableElement)e;}
                    int start(Tree t){return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));}
                    int end(Tree t){return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));}
                    String span(Tree t){int a=start(t),b=end(t);check(a>=0&&b>a&&b<=raw.length());return raw.substring(a,b);}
                    void edit(int a,int b,String content){
                        check(a>=0&&b>=a&&b<=raw.length());String orig=raw.substring(a,b);
                        check(!orig.contains("/*")&&!orig.contains("//"));edits.add(new Edit(a,b,orig,content));
                    }
                    Element method(TreePath p){
                        for(var q=p;q!=null;q=q.getParentPath()){
                            if(q.getLeaf() instanceof MethodTree)return symbol(q);
                            if(q.getLeaf() instanceof LambdaExpressionTree||q.getLeaf() instanceof ClassTree)return null;
                        }
                        return null;
                    }
                    void type(TreePath p,TypeElement owner,String replacement){
                        Tree t=p.getLeaf();check(owner.equals(symbol(p))&&typed.add(t));
                        if(legacy&&replacement!=null){check(Set.of(owner.toString(),owner.getSimpleName().toString()).contains(span(t)));edit(start(t),end(t),replacement);}
                    }
                    void ctor(TreePath p,TypeElement owner,int arity){
                        if(!constructs.add(p.getLeaf()))return;
                        var f=exec(p);
                        check(p.getLeaf() instanceof NewClassTree n&&owner.equals(f.getEnclosingElement())
                            &&f.getModifiers().contains(Modifier.PUBLIC)&&n.getClassBody()==null&&n.getEnclosingExpression()==null
                            &&n.getTypeArguments().isEmpty()&&n.getArguments().size()==arity
                            &&f.getParameters().size()==arity&&f.getParameters().stream().allMatch(a->a.asType().getKind()==TypeKind.DOUBLE));
                        var n=(NewClassTree)p.getLeaf();
                        type(child(p,n.getIdentifier()),owner,owner.equals(vec)?NEW_VEC:null);
                        sites.add((owner.equals(vec)?"vector":"box")+":"+n.getArguments());
                    }
                    void operand(TreePath path,TypeElement owner,int arity){
                        if(path.getLeaf() instanceof NewClassTree){ctor(path,owner,arity);return;}
                        var e=symbol(path);var m=method(path);
                        check(path.getLeaf() instanceof IdentifierTree&&m!=null&&m.equals(locals.get(e))&&exact(e.asType(),owner));
                        allowed.add(path.getLeaf());used.add(e);sites.add("operand:"+e.getSimpleName());
                    }
                    boolean helper(ExecutableElement e,String name){
                        if(!author.equals(e.getEnclosingElement())||!e.getSimpleName().contentEquals(name)
                            ||!e.getModifiers().containsAll(Set.of(Modifier.PRIVATE,Modifier.STATIC)))return false;
                        var p=e.getParameters();
                        if(name.equals(HIT))return p.size()==3&&exact(p.get(0).asType(),box)&&exact(p.get(1).asType(),vec)
                            &&exact(p.get(2).asType(),vec)&&exact(e.getReturnType(),hit);
                        return p.size()==(name.equals(FACE)?11:1)&&p.stream().allMatch(v->v.asType().getKind()==TypeKind.DOUBLE)
                            &&e.getReturnType().getKind()==(name.equals(FACE)?TypeKind.BOOLEAN:TypeKind.DOUBLE);
                    }
                    void trace(TreePath p){
                        check(p.getLeaf() instanceof MethodInvocationTree);
                        var n=(MethodInvocationTree)p.getLeaf();var f=exec(p);
                        check(traces.add(n)&&n.getTypeArguments().isEmpty());
                        TreePath receiver;var args=n.getArguments();int offset;
                        if(legacy){
                            check(box.equals(f.getEnclosingElement())&&f.getSimpleName().contentEquals("calculateIntercept")
                                &&f.getModifiers().contains(Modifier.PUBLIC)&&!f.getModifiers().contains(Modifier.STATIC)
                                &&f.getParameters().size()==2&&f.getParameters().stream().allMatch(a->exact(a.asType(),vec))
                                &&exact(f.getReturnType(),hit)&&args.size()==2&&n.getMethodSelect() instanceof MemberSelectTree);
                            var selector=(MemberSelectTree)n.getMethodSelect();
                            receiver=child(child(p,selector),selector.getExpression());
                            // The receiver is a stable local by the production rail, not an arbitrary expression.
                            check(receiver.getLeaf() instanceof IdentifierTree);
                            edit(start(selector),end(selector),HIT);
                            edit(start(args.get(0)),start(args.get(0)),span(receiver.getLeaf())+", ");
                            offset=0;
                        }else{
                            check(helper(f,HIT)&&args.size()==3&&n.getMethodSelect() instanceof IdentifierTree);
                            receiver=child(p,args.get(0));offset=1;
                        }
                        operand(receiver,box,6);operand(child(p,args.get(offset)),vec,3);operand(child(p,args.get(offset+1)),vec,3);
                    }
                    @Override public Void visitImport(ImportTree n,Void v){
                        var p=child(getCurrentPath(),n.getQualifiedIdentifier());var e=symbol(p);
                        if(e!=null&&(e.equals(vec)||legacy&&e.equals(hit)||e.equals(box))){
                            check(!n.isStatic());
                            if(legacy&&e.equals(hit))edit(start(n),end(n),"");
                            else type(p,(TypeElement)e,e.equals(vec)?NEW_VEC:null);
                            return null;
                        }
                        return super.visitImport(n,v);
                    }
                    @Override public Void visitVariable(VariableTree n,Void v){
                        var p=getCurrentPath();var e=symbol(p);
                        if(e==null)return super.visitVariable(n,v);
                        boolean boxType=exact(e.asType(),box),vecType=exact(e.asType(),vec);
                        boolean result=legacy?exact(e.asType(),hit):
                            n.getInitializer() instanceof MethodInvocationTree m&&helper(exec(child(p,m)),HIT);
                        if(boxType||vecType||result){
                            var method=method(p);
                            check(method!=null&&author.equals(method.getEnclosingElement())&&e.getKind()==ElementKind.LOCAL_VARIABLE
                                &&p.getParentPath().getLeaf() instanceof BlockTree&&n.getInitializer()!=null&&n.getModifiers().getAnnotations().isEmpty());
                            var init=child(p,n.getInitializer());
                            if(result){
                                type(child(p,n.getType()),hit,NEW_HIT);trace(init);hits.put(e,method);
                                sites.add("hit:"+n.getName());
                            }else{
                                type(child(p,n.getType()),boxType?box:vec,vecType?NEW_VEC:null);
                                ctor(init,boxType?box:vec,boxType?6:3);locals.put(e,method);
                            }
                        }
                        return super.visitVariable(n,v);
                    }
                    TreePath unparen(TreePath p){
                        while(p.getLeaf() instanceof ParenthesizedTree n)p=child(p,n.getExpression());
                        return p;
                    }
                    @Override public Void visitBinary(BinaryTree n,Void v){
                        var p=getCurrentPath();
                        if(n.getKind()==Tree.Kind.EQUAL_TO||n.getKind()==Tree.Kind.NOT_EQUAL_TO){
                            var l=unparen(child(p,n.getLeftOperand()));var r=unparen(child(p,n.getRightOperand()));
                            var test=l.getLeaf().getKind()==Tree.Kind.NULL_LITERAL?r:r.getLeaf().getKind()==Tree.Kind.NULL_LITERAL?l:null;
                            if(test!=null){
                                var e=symbol(test);var m=method(test);
                                if(e!=null&&hits.containsKey(e)){
                                    check(test.getLeaf() instanceof IdentifierTree&&m!=null&&m.equals(hits.get(e)));
                                    allowed.add(test.getLeaf());used.add(e);sites.add("comparison:"+n.getKind()+":"+e.getSimpleName());
                                }
                            }
                        }
                        return super.visitBinary(n,v);
                    }
                    @Override public Void visitNewClass(NewClassTree n,Void v){
                        var e=exec(getCurrentPath());
                        if(constructs.contains(n))return super.visitNewClass(n,v);
                        check(!vec.equals(e.getEnclosingElement())&&!(legacy&&hit.equals(e.getEnclosingElement())));
                        surrounding.add("new:"+signature(e));return super.visitNewClass(n,v);
                    }
                    void closedCall(ExecutableElement e){
                        String owner=e.getEnclosingElement().toString();
                        check(!owner.equals("java.lang.Class")&&!owner.startsWith("java.lang.reflect.")&&!owner.startsWith("java.lang.invoke.")
                            &&(!owner.equals("java.lang.Object")||!e.getSimpleName().contentEquals("getClass")));
                    }
                    @Override public Void visitMethodInvocation(MethodInvocationTree n,Void v){
                        var p=getCurrentPath();var e=exec(p);
                        if(!traces.contains(n)){
                            closedCall(e);
                            check(!(box.equals(e.getEnclosingElement())&&e.getSimpleName().contentEquals("calculateIntercept"))
                                &&!helper(e,HIT));
                            surrounding.add("invoke:"+signature(e)+":"+trees.getTypeMirror(p).toString().replaceAll("capture#[0-9]+ of ","capture of "));
                        }
                        return super.visitMethodInvocation(n,v);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree n,Void v){
                        var e=exec(getCurrentPath());closedCall(e);
                        check(!box.equals(e.getEnclosingElement())&&!vec.equals(e.getEnclosingElement()));
                        surrounding.add("ref:"+signature(e));return super.visitMemberReference(n,v);
                    }
                    @Override public Void visitMethod(MethodTree n,Void v){
                        var p=getCurrentPath();var e=exec(p);var name=e.getSimpleName().toString();
                        if(!legacy&&BODIES.containsKey(name)&&author.equals(e.getEnclosingElement())){
                            check(helper(e,name)&&helperProof.add(name)&&span(n).equals(BODIES.get(name)));
                            var calls=new ArrayList<String>(); var fields=new ArrayList<String>();
                            new TreePathScanner<Void,Void>(){
                                @Override public Void visitMethodInvocation(MethodInvocationTree n,Void v){
                                    var e=exec(getCurrentPath());String f=e.getSimpleName().toString();
                                    check((f.equals(FACE)||f.equals(ZERO))&&helper(e,f));calls.add(f);
                                    return super.visitMethodInvocation(n,v);
                                }
                                @Override public Void visitMemberSelect(MemberSelectTree n,Void v){
                                    var e=symbol(getCurrentPath());
                                    if(e!=null&&e.getKind()==ElementKind.FIELD){
                                        if(hit.equals(e.getEnclosingElement()))
                                            check(e.getSimpleName().contentEquals("TRUE")&&exact(e.asType(),hit)&&e.getModifiers().contains(Modifier.STATIC));
                                        else check((box.equals(e.getEnclosingElement())||vec.equals(e.getEnclosingElement()))
                                            &&e.asType().getKind()==TypeKind.DOUBLE&&!e.getModifiers().contains(Modifier.STATIC)
                                            &&e.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.FINAL)));
                                        fields.add(e.getSimpleName().toString());
                                    }
                                    return super.visitMemberSelect(n,v);
                                }
                            }.scan(child(p,n.getBody()),null);
                            if(name.equals(HIT))check(calls.size()==12&&calls.subList(0,6).equals(Collections.nCopies(6,ZERO))
                                &&calls.subList(6,12).equals(Collections.nCopies(6,FACE))&&fields.size()==37&&fields.get(36).equals("TRUE"));
                            else check(calls.isEmpty()&&fields.isEmpty());
                            return null;
                        }
                        surrounding.add("method:"+signature(e));return super.visitMethod(n,v);
                    }
                    @Override public Void scan(Tree n,Void v){
                        if(n instanceof IdentifierTree||n instanceof MemberSelectTree){
                            var p=child(getCurrentPath(),n);var e=symbol(p);
                            if(vec.equals(e)||legacy&&hit.equals(e))check(typed.contains(n));
                            else if(e!=null&&(locals.containsKey(e)||hits.containsKey(e)))check(allowed.contains(n));
                        }
                        return super.scan(n,v);
                    }
                }
                new Scope().scan(unit,null);
                check(!traces.isEmpty()&&used.containsAll(locals.keySet())&&used.containsAll(hits.keySet()));
                if(legacy){
                    int at=Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,top))-1;
                    check(at>=0&&raw.charAt(at)=='}');
                    edits.add(new Edit(at,at,"","\n    "+HIT_BODY+"\n    "+FACE_BODY+"\n    "+ZERO_BODY+"\n"));
                }else check(helperProof.equals(BODIES.keySet()));
            }
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static String signature(Element e){return e.getEnclosingElement()+":"+e.asType()+":"+e.getSimpleName();}
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
    private static void check(boolean v){if(!v)throw new IllegalArgumentException("Expected a fresh stock AABB and endpoint pair whose legacy result is used only in local null tests");}
}
