package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Closed primitive-array NBT plan with exact binary receiver, array overload and no compound escape. */
final class NativePrimitiveArrayNbtJavacPair {
    static final String OLD="net.minecraft.nbt.NBTTagCompound", NEW="net.minecraft.nbt.CompoundNBT";
    private static final String[] TYPES={"int[]","byte[]"};
    private static final Map<String,String> WRITES=Map.of("setIntArray","putIntArray","setByteArray","putByteArray");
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
                throw new IllegalArgumentException("primitive-array NBT source attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var module=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD:NEW));
            check(trees.getPath(module)==null);
            var edits=new ArrayList<Edit>();var ops=new ArrayList<String>();var binding=new ArrayList<String>();
            var local=new IdentityHashMap<Element,Tree>();
            var admitted=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            for(var unit:units)new TreePathScanner<Void,Void>() {
                private Tree enclosing(TreePath p) {
                    for(var q=p.getParentPath();q!=null;q=q.getParentPath()){
                        var t=q.getLeaf();
                        if(t instanceof LambdaExpressionTree||t instanceof ClassTree)return null;
                        if(t instanceof MethodTree)return t;
                    }
                    return null;
                }
                private void simpleEdit(Tree leaf){
                    admitted.add(leaf);
                    if(!legacy)return;
                    String previous="NBTTagCompound";
                    long end=trees.getSourcePositions().getEndPosition(unit,leaf);
                    long start=end-previous.length();
                    check(start>=trees.getSourcePositions().getStartPosition(unit,leaf)&&end<=raw.length()&&
                        raw.substring((int)start,(int)end).equals(previous));
                    edits.add(new Edit((int)start,(int)end,previous,"CompoundNBT"));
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
                        check(e.getParameters().isEmpty());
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
                        var select=p.getParentPath();
                        var callPath=select.getParentPath();
                        check(select.getLeaf() instanceof MemberSelectTree s&&s.getExpression()==leaf&&callPath!=null&&
                            callPath.getLeaf() instanceof MethodInvocationTree c&&c.getMethodSelect()==s
                            &&admitted.contains(c));
                    }
                }
                @Override public Void visitLiteral(LiteralTree t,Void x){
                    if(t.getValue() instanceof String s)
                        check(!Set.of("NBTTagCompound",OLD,"setByteArray","setIntArray").contains(s));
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
                            boolean set=legacy?WRITES.containsKey(n):WRITES.containsValue(n);
                            String stable=legacy&&set?WRITES.get(n):n;
                            check(owner.equals(module));
                            String required = stable.endsWith("IntArray")?TYPES[0]:TYPES[1];
                            if(set){
                                check(method.getParameters().size()==2&&t.getArguments().size()==2&&
                                    method.getParameters().get(0).asType().toString().equals("java.lang.String")&&
                                    method.getParameters().get(1).asType().toString().equals(required)&&
                                    // Distinguish the new List<Integer> overload; never accept bare/poly null by inference.
                                    trees.getTypeMirror(child(p,t.getArguments().get(1))).toString().equals(required)&&
                                    result.getKind()==TypeKind.VOID&&p.getParentPath().getLeaf() instanceof ExpressionStatementTree st&&st.getExpression()==t);
                                if(legacy){
                                    int end=Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,s));
                                    int start=end-n.length();
                                    check(start>=0&&end<=raw.length()&&raw.substring(start,end).equals(n));
                                    edits.add(new Edit(start,end,n,stable));
                                }
                            }else{
                                check(Set.of("getIntArray","getByteArray").contains(n)&&
                                    method.getParameters().size()==1&&method.getParameters().get(0).asType().toString().equals("java.lang.String")&&
                                    result.toString().equals(required));
                            }
                            admitted.add(t);ops.add(stable);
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
        return new IllegalArgumentException("primitive-array NBT is not a closed exact compound with typed writes or reads");
    }
}
