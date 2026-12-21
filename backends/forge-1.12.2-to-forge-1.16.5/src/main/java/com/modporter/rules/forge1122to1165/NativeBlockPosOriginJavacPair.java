package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** The native static identity is retained, not replaced by new BlockPos(0,0,0). */
final class NativeBlockPosOriginJavacPair {
    private static final String POS="net.minecraft.util.math.BlockPos";
    private static final String OLD_AXES="net.minecraft.util.math.Vec3i", NEW_AXES="net.minecraft.util.math.vector.Vector3i";
    private static final String OLD="ORIGIN", NEW="ZERO";
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}

    static Proof inspect(List<Path> cp,String file,String raw,boolean legacy)throws Exception {
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var notes=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(notes,Locale.ROOT,null)) {
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,cp);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var input=new SimpleJavaFileObject(new URI("string",null,"/"+file,null),JavaFileObject.Kind.SOURCE) {
                @Override public CharSequence getCharContent(boolean ignored){return raw;}
            };
            var task=(JavacTask)compiler.getTask(null,fm,notes,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(input));
            var units=task.parse();task.analyze();
            for(var d:notes.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Origin singleton attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var pos=Objects.requireNonNull(task.getElements().getTypeElement(POS));
            var vec=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD_AXES:NEW_AXES));
            require(trees.getPath(pos)==null&&trees.getPath(vec)==null,"Source shadows native BlockPos owner");
            String name=legacy?OLD:NEW;
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            for(var unit:units)new TreePathScanner<Void,Void>(){
                Element sym(TreePath p){return trees.getElement(p);}
                boolean samePos(TreePath p){var t=trees.getTypeMirror(p);return t!=null&&task.getTypes().isSameType(t,pos.asType());}
                boolean singleton(Element e){
                    return e instanceof VariableElement f&&f.getKind()==ElementKind.FIELD&&name.contentEquals(f.getSimpleName())&&
                       pos.equals(f.getEnclosingElement())&&task.getTypes().isSameType(f.asType(),pos.asType())&&
                       f.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL))&&f.getConstantValue()==null;
                }
                String span(Tree t){int a=begin(t),b=end(t);require(a>=0&&a<b&&b<=raw.length(),"Unstable origin selector text");return raw.substring(a,b);}
                int begin(Tree t){return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));}
                int end(Tree t){return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));}
                boolean axis(TreePath p){
                    var e=sym(p);
                    return e instanceof ExecutableElement f&&vec.equals(f.getEnclosingElement())&&
                        Set.of("getX","getY","getZ").contains(f.getSimpleName().toString())&&
                        f.getModifiers().contains(Modifier.PUBLIC)&&!f.getModifiers().contains(Modifier.STATIC)&&
                        f.getParameters().isEmpty()&&f.getReturnType().getKind()==TypeKind.INT&&
                        p.getLeaf() instanceof MethodInvocationTree t&&t.getArguments().isEmpty()&&t.getTypeArguments().isEmpty();
                }
                String consumer(TreePath p){
                    Tree node=p.getLeaf();
                    var parent=p.getParentPath();
                    while(parent!=null&&parent.getLeaf() instanceof ParenthesizedTree t&&t.getExpression()==node){
                        node=parent.getLeaf();parent=parent.getParentPath();
                    }
                    require(parent!=null,"Missing origin singleton consumer");
                    var u=parent.getLeaf();
                    if(u instanceof VariableTree decl&&decl.getInitializer()==node&&sym(parent) instanceof VariableElement v
                         &&task.getTypes().isSameType(v.asType(),pos.asType()))return "exact nominal initializer";
                    if(u instanceof AssignmentTree a&&a.getExpression()==node&&sym(child(parent,a.getVariable())) instanceof VariableElement v
                         &&task.getTypes().isSameType(v.asType(),pos.asType()))return "exact nominal assignment";
                    if(u instanceof ReturnTree r&&r.getExpression()==node){
                        for(var q=parent.getParentPath();q!=null;q=q.getParentPath()){
                            if(q.getLeaf() instanceof ClassTree||q.getLeaf() instanceof LambdaExpressionTree)break;
                            if(q.getLeaf() instanceof MethodTree&&sym(q) instanceof ExecutableElement f){
                                require(task.getTypes().isSameType(f.getReturnType(),pos.asType()),"Widened origin result is held");
                                return "exact nominal method result";
                            }
                        }
                    }
                    if(u instanceof BinaryTree b&&Set.of(Tree.Kind.EQUAL_TO,Tree.Kind.NOT_EQUAL_TO).contains(b.getKind())){
                        var other=b.getLeftOperand()==node?b.getRightOperand():b.getLeftOperand();
                        require((b.getLeftOperand()==node||b.getRightOperand()==node)&&samePos(child(parent,other)),"Non-native identity sink held");
                        return "identity:"+b.getKind();
                    }
                    if(u instanceof MemberSelectTree m&&m.getExpression()==node){
                        var call=parent.getParentPath();
                        require(call!=null&&call.getLeaf() instanceof MethodInvocationTree c&&c.getMethodSelect()==u&&axis(call),"Unproved origin member receiver");
                        return "axis:"+sym(call).getSimpleName();
                    }
                    throw new IllegalArgumentException("Origin singleton escapes the certified nominal, identity or scalar consumer");
                }
                @Override public Void visitImport(ImportTree t,Void ignored){
                    require(!t.isStatic()||!t.getQualifiedIdentifier().toString().equals(POS+"."+OLD),"Static origin imports are held");
                    return super.visitImport(t,ignored);
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void ignored){
                    require(!singleton(sym(getCurrentPath())),"Unqualified origin imports are held");
                    return super.visitIdentifier(t,ignored);
                }
                @Override public Void visitMemberSelect(MemberSelectTree t,Void ignored){
                    var p=getCurrentPath();
                    if(singleton(sym(p))){
                        require(pos.equals(sym(child(p,t.getExpression()))),"Value-qualified origin access is held");
                        var spelling=span(t);
                        require(spelling.equals("BlockPos."+name)||spelling.equals(POS+"."+name),"Noncanonical native origin selector");
                        sites.add(consumer(p));
                        if(legacy){int b=end(t);edits.add(new Edit(b-OLD.length(),b,OLD,NEW));}
                    }
                    return super.visitMemberSelect(t,ignored);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void ignored){
                    var e=sym(getCurrentPath());
                    require(e instanceof ExecutableElement,"Unattributed origin caller");
                    if(axis(getCurrentPath())){
                        // Normalize the declaring owner only for accessors directly bound to the proven singleton.
                        var select=t.getMethodSelect();
                        if(select instanceof MemberSelectTree m){
                            var expression=m.getExpression();var target=child(child(getCurrentPath(),select),expression);
                            while(target.getLeaf() instanceof ParenthesizedTree q)target=child(target,q.getExpression());
                            if(singleton(sym(target)))return super.visitMethodInvocation(t,ignored);
                        }
                    }
                    surrounding.add("call:"+e.getEnclosingElement()+"#"+e+":"+((ExecutableElement)e).getReturnType());
                    return super.visitMethodInvocation(t,ignored);
                }
                @Override public Void visitNewClass(NewClassTree t,Void ignored){
                    var e=sym(getCurrentPath());require(e instanceof ExecutableElement,"Unattributed caller constructor");
                    surrounding.add("new:"+e.getEnclosingElement()+"#"+e);return super.visitNewClass(t,ignored);
                }
                @Override public Void visitMethod(MethodTree t,Void ignored){
                    var e=sym(getCurrentPath());require(e instanceof ExecutableElement,"Unattributed caller declaration");
                    surrounding.add("decl:"+e.getEnclosingElement()+"#"+e+":"+((ExecutableElement)e).getReturnType());return super.visitMethod(t,ignored);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void ignored){
                    var e=sym(getCurrentPath());require(e instanceof ExecutableElement,"Unattributed caller reference");
                    surrounding.add("ref:"+e.getEnclosingElement()+"#"+e);return super.visitMemberReference(t,ignored);
                }
            }.scan(unit,null);
            require(!sites.isEmpty(),"No exact native origin singleton references");
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
    private static void require(boolean v,String msg){if(!v)throw new IllegalArgumentException(msg);}
}
