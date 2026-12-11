package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Narrow mutable coordinate plan, using the actual attributed compiler members on both sides. */
final class NativeMutableBlockPosJavacPair {
    static final String BLOCK="net.minecraft.util.math.BlockPos";
    static final String OLD=BLOCK+".MutableBlockPos", NEW=BLOCK+".Mutable";
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> operations,List<String> surrounding) {}

    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy) throws Exception {
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,libs);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var input=new SimpleJavaFileObject(new URI("string",null,"/"+filename,null),JavaFileObject.Kind.SOURCE){
                @Override public CharSequence getCharContent(boolean ignored){return raw;}
            };
            var task=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(input));
            var units=task.parse();task.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("mutable position source attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var module=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD:NEW));
            var block=Objects.requireNonNull(task.getElements().getTypeElement(BLOCK));
            var vector=Objects.requireNonNull(task.getElements().getTypeElement(legacy
                ?"net.minecraft.util.math.Vec3i":"net.minecraft.util.math.vector.Vector3i"));
            check(trees.getPath(module)==null&&trees.getPath(block)==null&&trees.getPath(vector)==null);
            var edits=new ArrayList<Edit>();var ops=new ArrayList<String>();var binding=new ArrayList<String>();
            var local=new IdentityHashMap<Element,Tree>();
            var admitted=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var copySources=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            for(var unit:units)new TreePathScanner<Void,Void>() {
                private Tree enclosing(TreePath p) {
                    for(var q=p.getParentPath();q!=null;q=q.getParentPath()){
                        var t=q.getLeaf();
                        if(t instanceof LambdaExpressionTree||t instanceof ClassTree)return null;
                        if(t instanceof MethodTree)return t;
                    }
                    return null;
                }
                private boolean ints(ExecutableElement e,int n) {
                    return e.getParameters().size()==n&&e.getParameters().stream().allMatch(p->p.asType().getKind()==TypeKind.INT);
                }
                private void simpleEdit(Tree leaf){
                    admitted.add(leaf);
                    if(!legacy)return;
                    String previous="MutableBlockPos";
                    long end=trees.getSourcePositions().getEndPosition(unit,leaf);
                    long start=end-previous.length();
                    check(start>=trees.getSourcePositions().getStartPosition(unit,leaf)&&end<=raw.length()&&
                        raw.substring((int)start,(int)end).equals(previous));
                    edits.add(new Edit((int)start,(int)end,previous,"Mutable"));
                }
                private boolean own(TreePath p){return module.equals(trees.getElement(p));}
                @Override public Void visitImport(ImportTree t,Void x){
                    var q=child(getCurrentPath(),t.getQualifiedIdentifier());
                    if(own(q)||q.getLeaf().toString().equals(legacy?OLD:NEW)){
                        check(!t.isStatic()&&q.getLeaf().toString().equals(legacy?OLD:NEW));
                        simpleEdit(q.getLeaf());
                    }
                    return super.visitImport(t,x);
                }
                @Override public Void visitVariable(VariableTree t,Void x) {
                    var p=getCurrentPath();var v=trees.getElement(p);
                    if(v!=null&&v.asType().toString().equals(legacy?OLD:NEW)){
                        check(v.getKind()==ElementKind.LOCAL_VARIABLE&&t.getType()!=null&&t.getInitializer() instanceof NewClassTree);
                        var m=enclosing(p);check(m!=null&&own(child(p,t.getType())));
                        var init=(NewClassTree)t.getInitializer();var q=child(p,init);
                        var ex=trees.getElement(q);
                        check(ex instanceof ExecutableElement&&module.equals(ex.getEnclosingElement())&&
                            init.getClassBody()==null&&init.getEnclosingExpression()==null&&
                            init.getTypeArguments().isEmpty()&&own(child(q,init.getIdentifier())));
                        var e=(ExecutableElement)ex;
                        check(ints(e,0)||ints(e,3));
                        simpleEdit(t.getType());simpleEdit(init.getIdentifier());admitted.add(init);local.put(v,m);
                        ops.add("new:"+e.getParameters().size());
                    }
                    return super.visitVariable(t,x);
                }
                private void checkRef(Tree leaf) {
                    var p=getCurrentPath();var e=trees.getElement(p);
                    if(module.equals(e))check(admitted.contains(leaf));
                    if(e!=null&&local.containsKey(e)){
                        if(!(leaf instanceof IdentifierTree)||local.get(e)!=enclosing(p))throw reject();
                        if(copySources.contains(leaf))return;
                        var select=p.getParentPath();
                        var callPath=select.getParentPath();
                        check(select.getLeaf() instanceof MemberSelectTree s&&s.getExpression()==leaf&&callPath!=null&&
                            callPath.getLeaf() instanceof MethodInvocationTree c&&c.getMethodSelect()==s
                            &&admitted.contains(c));
                    }
                }
                @Override public Void visitLiteral(LiteralTree t,Void x){
                    if(t.getValue() instanceof String s)
                        check(!Set.of("MutableBlockPos",OLD,BLOCK+"$MutableBlockPos").contains(s));
                    return super.visitLiteral(t,x);
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void x){checkRef(t);return super.visitIdentifier(t,x);}
                @Override public Void visitMemberSelect(MemberSelectTree t,Void x){checkRef(t);return super.visitMemberSelect(t,x);}
                @Override public Void visitMemberReference(MemberReferenceTree t,Void x) {
                    var p=getCurrentPath();var m=trees.getElement(p);
                    check(m!=null&&!module.equals(m.getEnclosingElement()));
                    binding.add("reference:"+m.getEnclosingElement()+":"+m);
                    return super.visitMemberReference(t,x);
                }
                @Override public Void visitNewClass(NewClassTree t,Void x){
                    var e=trees.getElement(getCurrentPath());
                    check(e!=null);
                    if(module.equals(e.getEnclosingElement()))check(admitted.contains(t));
                    else binding.add("construct:"+e.getEnclosingElement()+":"+e);
                    return super.visitNewClass(t,x);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void x) {
                    var p=getCurrentPath();var e=trees.getElement(p);
                    check(e instanceof ExecutableElement);
                    var method=(ExecutableElement)e;
                    var owner=method.getEnclosingElement();
                    if(t.getMethodSelect() instanceof MemberSelectTree s) {
                        var rp=child(child(p,s),s.getExpression());var object=trees.getElement(rp);
                        if(object!=null&&local.containsKey(object)){
                            check(t.getTypeArguments().isEmpty()&&method.getModifiers().contains(Modifier.PUBLIC)&&
                                !method.getModifiers().contains(Modifier.STATIC));
                            String n=method.getSimpleName().toString();
                            var result=method.getReturnType();
                            if(n.equals("setPos")){
                                boolean integral=ints(method,3);
                                boolean floating=method.getParameters().size()==3&&method.getParameters().stream()
                                    .allMatch(arg->arg.asType().getKind()==TypeKind.DOUBLE);
                                boolean copy=method.getParameters().size()==1&&
                                    task.getTypes().isSameType(method.getParameters().get(0).asType(),vector.asType())&&
                                    t.getArguments().size()==1&&t.getArguments().get(0) instanceof IdentifierTree src&&
                                    local.get(trees.getElement(child(p,src)))!=null&&
                                    local.get(trees.getElement(child(p,src)))==enclosing(p);
                                check(owner.equals(module)&&(integral||floating||copy)&&result.toString().equals(legacy?OLD:NEW)&&
                                    p.getParentPath().getLeaf() instanceof ExpressionStatementTree es&&es.getExpression()==t);
                                if(copy)copySources.add(t.getArguments().get(0));
                                n+=integral?"(III)":floating?"(DDD)":"(local vector)";
                            }else if(Set.of("getX","getY","getZ").contains(n)) {
                                check(method.getParameters().isEmpty()&&result.getKind()==TypeKind.INT&&
                                    (owner.equals(module)||owner.equals(block)||owner.equals(vector)));
                            }else if(n.equals("toImmutable")){
                                check(owner.equals(module)&&method.getParameters().isEmpty()&&result.toString().equals(BLOCK));
                            }else throw reject();
                            admitted.add(t);ops.add(n);
                            return super.visitMethodInvocation(t,x);
                        }
                    }
                    check(!owner.equals(module));
                    binding.add("invoke:"+owner+":"+method+":"+method.getReturnType());
                    return super.visitMethodInvocation(t,x);
                }
            }.scan(unit,null);
            check(!local.isEmpty()&&ops.size()>local.size());
            return new Proof(List.copyOf(edits),List.copyOf(ops),List.copyOf(binding));
        }
    }

    private static TreePath child(TreePath p,Tree t){return new TreePath(p,t);}
    private static void check(boolean valid){if(!valid)throw reject();}
    private static IllegalArgumentException reject(){
        return new IllegalArgumentException("mutable position is not a closed exact local with exact int/double updates or owned vector copies or native read/snapshot consumers");
    }
}
