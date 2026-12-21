package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Native dye metadata/RGB without migrating dye object identity, strings, arrays or registry state. */
final class NativeDyeNumericProjectionJavacPair {
    static final String OLD="net.minecraft.item.EnumDyeColor", NEW="net.minecraft.item.DyeColor";
    private static final Set<String> COLORS=Set.of("WHITE","ORANGE","MAGENTA","LIGHT_BLUE","YELLOW","LIME","PINK",
        "GRAY","SILVER","LIGHT_GRAY","CYAN","PURPLE","BLUE","BROWN","GREEN","RED","BLACK");
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> operations,List<String> surrounding) {}
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception{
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
                throw new IllegalArgumentException("dye numeric attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var type=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD:NEW));
            check(trees.getPath(type)==null);
            var accepted=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var vars=new IdentityHashMap<Element,MethodTree>();
            var ops=new ArrayList<String>();var bindings=new ArrayList<String>();var edits=new ArrayList<Edit>();
            for(var unit:units)new TreePathScanner<Void,Void>(){
                Element symbol(TreePath p){return trees.getElement(p);}
                ExecutableElement exec(TreePath p){var e=symbol(p);check(e instanceof ExecutableElement);return (ExecutableElement)e;}
                MethodTree method(TreePath p) {
                    for(var q=p.getParentPath();q!=null;q=q.getParentPath()){
                        var t=q.getLeaf();
                        if(t instanceof LambdaExpressionTree||t instanceof ClassTree)return null;
                        if(t instanceof MethodTree m)return m;
                    }
                    return null;
                }
                void token(Tree t,String from,String to){
                    if(!legacy)return;
                    int b=Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t)),a=b-from.length();
                    check(a>=trees.getSourcePositions().getStartPosition(unit,t)&&a>=0&&b<=raw.length()&&raw.substring(a,b).equals(from));
                    edits.add(new Edit(a,b,from,to));
                }
                boolean ordinary(TreePath p){
                    var m=method(p);return m!=null&&m.getReturnType()!=null;
                }
                void nominal(TreePath p){
                    check(type.equals(symbol(p)));
                    if(accepted.add(p.getLeaf()))token(p.getLeaf(),"EnumDyeColor","DyeColor");
                }
                TreePath select(TreePath p){return child(p,as(p,MethodInvocationTree.class).getMethodSelect());}
                TreePath receiver(TreePath p){var q=select(p);return child(q,as(q,MemberSelectTree.class).getExpression());}
                @Override public Void visitImport(ImportTree t,Void v){
                    var p=child(getCurrentPath(),t.getQualifiedIdentifier());
                    String s=p.getLeaf().toString(), name=legacy?OLD:NEW;
                    if(s.equals(name)){check(!t.isStatic());nominal(p);}
                    else check(!s.startsWith(name+"."));
                    return super.visitImport(t,v);
                }
                void freshValue(TreePath original){
                    var p=unparen(original);
                    if(p.getLeaf() instanceof MethodInvocationTree call){
                        var e=exec(p);var r=receiver(p);
                        check(call.getTypeArguments().isEmpty()&&call.getArguments().size()==1&&type.equals(e.getEnclosingElement())&&
                            e.getSimpleName().contentEquals(legacy?"byMetadata":"byId")&&e.getParameters().size()==1&&
                            e.getParameters().get(0).asType().getKind()==TypeKind.INT&&e.getReturnType().toString().equals(type.toString())&&
                            e.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.PUBLIC))&&
                            trees.getTypeMirror(child(p,call.getArguments().get(0))).getKind()==TypeKind.INT);
                        nominal(r);token(call.getMethodSelect(),"byMetadata","byId");accepted.add(call);ops.add("metadata-index-lookup");
                    }else {
                        var select=as(p,MemberSelectTree.class);var e=symbol(p);check(e!=null&&type.equals(e.getEnclosingElement())&&e.getKind()==ElementKind.ENUM_CONSTANT);
                        var name=e.getSimpleName().toString();check(COLORS.contains(name)&&!(legacy?name.equals("LIGHT_GRAY"):name.equals("SILVER")));
                        nominal(child(p,select.getExpression()));accepted.add(select);
                        if(name.equals("SILVER"))token(select,"SILVER","LIGHT_GRAY");
                        ops.add("constant:"+(name.equals("SILVER")?"LIGHT_GRAY":name));
                    }
                }
                void localUse(TreePath p){
                    var s=symbol(p);
                    check(p.getLeaf() instanceof IdentifierTree&&s!=null&&vars.get(s)==method(p)&&method(p)!=null);
                    accepted.add(p.getLeaf());
                }
                @Override public Void visitEnhancedForLoop(EnhancedForLoopTree t,Void v){
                    var p=getCurrentPath();var d=child(p,t.getVariable());var e=symbol(d);
                    if(e!=null&&e.asType().toString().equals(type.toString())) {
                        var m=method(p);check(ordinary(p)&&t.getVariable().getInitializer()==null);
                        nominal(child(d,t.getVariable().getType()));vars.put(e,m);
                        var iter=unparen(child(p,t.getExpression()));var c=as(iter,MethodInvocationTree.class);
                        var fn=exec(iter);
                        check(type.equals(fn.getEnclosingElement())&&fn.getSimpleName().contentEquals("values")&&
                            fn.getParameters().isEmpty()&&c.getArguments().isEmpty()&&c.getTypeArguments().isEmpty()&&fn.getReturnType().toString().equals(type+"[]")&&
                            fn.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC)));
                        nominal(receiver(iter));accepted.add(c);ops.add("ordered-constant-array-foreach");
                    }
                    return super.visitEnhancedForLoop(t,v);
                }
                @Override public Void visitVariable(VariableTree t,Void v){
                    var p=getCurrentPath();var e=symbol(p);
                    if(e!=null&&e.asType().toString().equals(type.toString())&&!vars.containsKey(e)){
                        check(e.getKind()==ElementKind.LOCAL_VARIABLE&&ordinary(p));
                        nominal(child(p,t.getType()));freshValue(child(p,t.getInitializer()));vars.put(e,method(p));
                    }
                    return super.visitVariable(t,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                    var p=getCurrentPath();var e=exec(p);var n=e.getSimpleName().toString();
                    if(accepted.contains(t))return super.visitMethodInvocation(t,v);
                    if(type.equals(e.getEnclosingElement())){
                        check(ordinary(p)&&Set.of(legacy?"getMetadata":"getId","getColorValue").contains(n)&&
                            e.getParameters().isEmpty()&&t.getArguments().isEmpty()&&t.getTypeArguments().isEmpty()&&
                            e.getReturnType().getKind()==TypeKind.INT&&e.getModifiers().contains(Modifier.PUBLIC)&&
                            !e.getModifiers().contains(Modifier.STATIC));
                        var r=unparen(receiver(p));
                        if(r.getLeaf() instanceof IdentifierTree)localUse(r);
                        else freshValue(r);
                        if(n.equals("getMetadata"))token(t.getMethodSelect(),"getMetadata","getId");
                        ops.add(n.equals("getColorValue")?"packed-rgb":"native-numeric-id");
                    }else bindings.add("call:"+e.getEnclosingElement()+":"+e+":"+e.getReturnType());
                    return super.visitMethodInvocation(t,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                    var e=exec(getCurrentPath());check(!type.equals(e.getEnclosingElement()));
                    bindings.add("reference:"+e.getEnclosingElement()+":"+e);return super.visitMemberReference(t,v);
                }
                @Override public Void visitNewClass(NewClassTree t,Void v){
                    var e=exec(getCurrentPath());check(!type.equals(e.getEnclosingElement()));
                    bindings.add("new:"+e.getEnclosingElement()+":"+e);return super.visitNewClass(t,v);
                }
                void reference(Tree t) {
                    var e=symbol(getCurrentPath());
                    if(e!=null&&(e.equals(type)||type.equals(e.getEnclosingElement())||vars.containsKey(e)))
                        check(accepted.contains(t));
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void v){reference(t);return super.visitIdentifier(t,v);}
                @Override public Void visitMemberSelect(MemberSelectTree t,Void v){
                    var parent=getCurrentPath().getParentPath();
                    if(parent!=null&&parent.getLeaf() instanceof MethodInvocationTree c&&c.getMethodSelect()==t){
                       var e=symbol(getCurrentPath());
                       if(e!=null&&type.equals(e.getEnclosingElement()))accepted.add(t);
                    }
                    reference(t);return super.visitMemberSelect(t,v);
                }
                @Override public Void visitLiteral(LiteralTree t,Void v){
                    if(t.getValue() instanceof String s)check(!Set.of(OLD,"EnumDyeColor").contains(s));
                    return super.visitLiteral(t,v);
                }
            }.scan(unit,null);
            check(ops.contains("packed-rgb")||ops.contains("native-numeric-id"));
            return new Proof(List.copyOf(edits),List.copyOf(ops),List.copyOf(bindings));
        }
    }
    private static TreePath child(TreePath p,Tree t){check(t!=null);return new TreePath(p,t);}
    private static TreePath unparen(TreePath p){while(p.getLeaf() instanceof ParenthesizedTree x)p=child(p,x.getExpression());return p;}
    private static <T>T as(TreePath p,Class<T> type){check(type.isInstance(p.getLeaf()));return type.cast(p.getLeaf());}
    private static void check(boolean v){if(!v)throw new IllegalArgumentException("native dye use is not a closed numeric metadata/RGB projection");}
}
