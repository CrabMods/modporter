package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

final class NativePackedPositionJavacPair {
    private static final String BUFFER="net.minecraft.network.PacketBuffer", POS="net.minecraft.util.math.BlockPos";
    private static final String TEMP="__modporterPackedPosition", WORD="__modporterPackedWord";
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception{
        check(!legacy||(!raw.contains(TEMP)&&!raw.contains(WORD)));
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
            for(var diagnostic:diagnostics.getDiagnostics())if(diagnostic.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Native packed position attribution failed: "+diagnostic.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);var b=Objects.requireNonNull(task.getElements().getTypeElement(BUFFER));
            var pos=Objects.requireNonNull(task.getElements().getTypeElement(POS));
            check(trees.getPath(b)==null&&trees.getPath(pos)==null);
            var owned=new HashMap<Element,Element>();
            var used=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            for(var unit:units)new TreePathScanner<Void,Void>(){
                Element symbol(TreePath p){return trees.getElement(p);}
                ExecutableElement fn(TreePath p){var e=symbol(p);check(e instanceof ExecutableElement);return (ExecutableElement)e;}
                Element method(TreePath p){
                    for(var q=p;q!=null;q=q.getParentPath()){
                        if(q.getLeaf() instanceof MethodTree)return symbol(q);
                        if(q.getLeaf() instanceof ClassTree||q.getLeaf() instanceof LambdaExpressionTree)return null;
                    }
                    return null;
                }
                void ctor(TreePath p,Element owner,String... parameters){
                    check(p.getLeaf() instanceof NewClassTree);var n=(NewClassTree)p.getLeaf();var f=fn(p);
                    check(owner.equals(f.getEnclosingElement())&&owner.equals(symbol(child(p,n.getIdentifier())))&&
                        n.getClassBody()==null&&n.getEnclosingExpression()==null&&n.getTypeArguments().isEmpty()&&
                        f.getParameters().stream().map(v->v.asType().toString()).toList().equals(List.of(parameters)));
                }
                String span(Tree t){
                    int a=Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));
                    int z=Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));
                    check(a>=0&&z>a&&z<=raw.length());return raw.substring(a,z);
                }
                void replace(Tree t,String s){
                    String before=span(t);check(!before.contains("//")&&!before.contains("/*"));
                    int i=Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));
                    edits.add(new Edit(i,i+before.length(),before,s));
                }
                @Override public Void visitVariable(VariableTree t,Void v){
                    var p=getCurrentPath();var e=symbol(p);
                    if(e!=null&&e.getKind()==ElementKind.LOCAL_VARIABLE&&e.asType().toString().equals(BUFFER)){
                        check(t.getInitializer()!=null&&method(p)!=null);
                        ctor(child(p,t.getInitializer()),b,"io.netty.buffer.ByteBuf");
                        owned.put(e,method(p));
                    }
                    return super.visitVariable(t,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                    var p=getCurrentPath();var e=fn(p);String name=e.getSimpleName().toString();
                    if(b.equals(e.getEnclosingElement())&&Set.of("writeBlockPos","readBlockPos","writeLong","readLong").contains(name)){
                        check(t.getMethodSelect() instanceof MemberSelectTree&&t.getTypeArguments().isEmpty());
                        var selected=(MemberSelectTree)t.getMethodSelect();var r=child(child(p,selected),selected.getExpression());
                        var receiver=symbol(r);
                        check(r.getLeaf() instanceof IdentifierTree&&method(r)!=null&&method(r).equals(owned.get(receiver)));
                        used.add(r.getLeaf());String ref=span(r.getLeaf());
                        boolean write=name.startsWith("write");
                        var par=p.getParentPath().getLeaf();
                        check(e.getModifiers().contains(Modifier.PUBLIC)&&!e.getModifiers().contains(Modifier.STATIC));
                        if(legacy) {
                            check(name.endsWith("BlockPos"));
                            if(write) {
                                check(par instanceof ExpressionStatementTree&&e.getReturnType().toString().equals(BUFFER)&&t.getArguments().size()==1&&
                                    e.getParameters().get(0).asType().toString().equals(POS));
                                var value=t.getArguments().get(0);
                                ctor(child(p,value),pos,"int","int","int");
                                replace(par,"{ final "+POS+" "+TEMP+" = "+span(value)+"; "+ref+".writeLong((((long)"+TEMP+
                                    ".getX() & 0x3ffffffL) << 38) | (((long)"+TEMP+".getY() & 0xfffL) << 26) | ((long)"+TEMP+".getZ() & 0x3ffffffL)); }");
                            } else {
                                check(par instanceof ReturnTree&&e.getReturnType().toString().equals(POS)&&t.getArguments().isEmpty());
                                replace(par,"{ final long "+WORD+" = "+ref+".readLong(); return new "+POS+"((int)("+WORD+
                                    " >> 38), (int)("+WORD+" << 26 >> 52), (int)("+WORD+" << 38 >> 38)); }");
                            }
                        } else if(write) {
                            check(name.equals("writeLong")&&par instanceof ExpressionStatementTree&&
                                e.getParameters().size()==1&&e.getParameters().get(0).asType().getKind()==TypeKind.LONG&&
                                e.getReturnType().toString().equals("io.netty.buffer.ByteBuf"));
                        } else {
                            check(name.equals("readLong")&&par instanceof VariableTree&&
                                ((VariableTree)par).getName().contentEquals(WORD)&&e.getReturnType().getKind()==TypeKind.LONG&&t.getArguments().isEmpty());
                        }
                        sites.add(write?"write":"read");
                    } else if(!legacy&&name.matches("get[XYZ]")&&t.getMethodSelect() instanceof MemberSelectTree m&&
                        m.getExpression() instanceof IdentifierTree id&&id.getName().contentEquals(TEMP)){
                        var r=child(child(p,m),m.getExpression());var e0=symbol(r);
                        check(e0!=null&&e0.asType().toString().equals(POS)&&e.getReturnType().getKind()==TypeKind.INT&&
                            e.getParameters().isEmpty()&&Set.of(POS,"net.minecraft.util.math.vector.Vector3i").contains(e.getEnclosingElement().toString()));
                    } else {
                        surrounding.add("call:"+e.getEnclosingElement()+":"+e+":"+e.getReturnType());
                    }
                    return super.visitMethodInvocation(t,v);
                }
                @Override public Void visitNewClass(NewClassTree t,Void v){
                    var p=getCurrentPath();var e=fn(p);
                    // An emitted read adds one ordinary exact BlockPos(int,int,int).
                    boolean readResult=!legacy&&p.getParentPath().getLeaf() instanceof ReturnTree&&
                        t.getArguments().size()==3&&t.getArguments().stream().allMatch(a->a.toString().contains(WORD));
                    if(readResult)ctor(p,pos,"int","int","int");
                    else surrounding.add("new:"+e.getEnclosingElement()+":"+e);
                    return super.visitNewClass(t,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                    var e=fn(getCurrentPath());check(!b.equals(e.getEnclosingElement()));
                    surrounding.add("refer:"+e.getEnclosingElement()+":"+e);return super.visitMemberReference(t,v);
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void v){
                    if(owned.containsKey(symbol(getCurrentPath())))check(used.contains(t));
                    return super.visitIdentifier(t,v);
                }
            }.scan(unit,null);
            check(!sites.isEmpty());return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){check(t!=null);return new TreePath(p,t);}
    private static void check(boolean v){if(!v)throw new IllegalArgumentException("Packed position requires an exact fresh native buffer and unaliased constructor/return");}
}
