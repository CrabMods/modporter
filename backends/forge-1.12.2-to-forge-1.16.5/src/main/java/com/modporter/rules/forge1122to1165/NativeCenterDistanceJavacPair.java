package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Keep the old +1/2 block-center calculation rather than the target corner overload. */
final class NativeCenterDistanceJavacPair {
    private static final String OLD="net.minecraft.util.math.Vec3i";
    private static final String TARGET="net.minecraft.util.math.vector.Vector3i";
    private static final String POS="net.minecraft.util.math.BlockPos";
    record Edit(int start,int end,String before,String after){}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding){}
    static Proof inspect(Path jar,String name,String text,boolean legacy)throws Exception{
        var javac=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=javac.getStandardFileManager(diagnostics,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,List.of(jar));
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var input=new SimpleJavaFileObject(new URI("string",null,"/"+name,null),JavaFileObject.Kind.SOURCE){
                @Override public CharSequence getCharContent(boolean ignored){return text;}
            };
            var task=(JavacTask)javac.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(input));
            var units=task.parse();task.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Block center-distance javac attribution: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var vector=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD:TARGET));
            var block=Objects.requireNonNull(task.getElements().getTypeElement(POS));
            check(trees.getPath(vector)==null&&trees.getPath(block)==null,"Coordinate ABI source shadow");
            var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();var edits=new ArrayList<Edit>();
            for(var unit:units){
                var writes=new HashSet<Element>();
                new TreePathScanner<Void,Void>(){
                    void record(ExpressionTree x){writes.add(trees.getElement(new TreePath(getCurrentPath(),x)));}
                    @Override public Void visitAssignment(AssignmentTree x,Void v){record(x.getVariable());return super.visitAssignment(x,v);}
                    @Override public Void visitCompoundAssignment(CompoundAssignmentTree x,Void v){record(x.getVariable());return super.visitCompoundAssignment(x,v);}
                    @Override public Void visitUnary(UnaryTree x,Void v){
                        if(Set.of(Tree.Kind.PREFIX_INCREMENT,Tree.Kind.PREFIX_DECREMENT,
                            Tree.Kind.POSTFIX_INCREMENT,Tree.Kind.POSTFIX_DECREMENT).contains(x.getKind()))record(x.getExpression());
                        return super.visitUnary(x,v);
                    }
                }.scan(unit,null);
                var localUses=new HashMap<Element,Set<Tree>>();
                var provedReceivers=new HashMap<Element,Set<Tree>>();
                class Scope extends TreePathScanner<Void,Void>{
                    TreePath path(Tree t){return TreePath.getPath(unit,t);}
                    Element elt(Tree t){return trees.getElement(path(t));}
                    int start(Tree t){return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));}
                    int end(Tree t){return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));}
                    String span(Tree t){return text.substring(start(t),end(t));}
                    String sig(ExecutableElement f){
                        var d=vector.equals(f.getEnclosingElement())?"stock integer coordinates":f.getEnclosingElement().toString();
                        return d+"."+f.getSimpleName()+f.getParameters().stream().map(x->x.asType().toString()).toList()+":"+f.getReturnType();
                    }
                    Element enclosingMethod(TreePath p){
                        for(var a=p;a!=null;a=a.getParentPath()){
                            if(a.getLeaf() instanceof MethodTree)return trees.getElement(a);
                            if(a.getLeaf() instanceof ClassTree||a.getLeaf() instanceof LambdaExpressionTree)return null;
                        }
                        return null;
                    }
                    boolean fresh(Tree t){
                        if(!(t instanceof NewClassTree n))return false;
                        var f=(ExecutableElement)elt(t);
                        return f.getEnclosingElement().equals(block)&&f.getModifiers().contains(Modifier.PUBLIC)
                            &&n.getClassBody()==null&&n.getEnclosingExpression()==null&&n.getTypeArguments().isEmpty()
                            &&f.getParameters().size()==3&&(f.getParameters().stream().allMatch(p->p.asType().getKind()==TypeKind.INT)
                                ||f.getParameters().stream().allMatch(p->p.asType().getKind()==TypeKind.DOUBLE));
                    }
                    void receiver(ExpressionTree t){
                        while(t instanceof ParenthesizedTree p)t=p.getExpression();
                        if(fresh(t))return;
                        var local=elt(t);
                        check(t instanceof IdentifierTree&&local!=null&&local.getKind()==ElementKind.LOCAL_VARIABLE
                            &&local.asType().toString().equals(POS)&&!writes.contains(local),"Borrowed or reassigned position may override native center distance");
                        var declaration=trees.getPath(local);
                        check(declaration!=null&&declaration.getLeaf() instanceof VariableTree v&&v.getInitializer()!=null
                            &&enclosingMethod(path(t))!=null&&enclosingMethod(path(t)).equals(enclosingMethod(declaration))
                            &&fresh(v.getInitializer()),"Exact fresh stock BlockPos receiver is not proved");
                        provedReceivers.computeIfAbsent(local,e->Collections.newSetFromMap(new IdentityHashMap<>())).add(t);
                    }
                    boolean center(ExecutableElement f){
                        return vector.equals(f.getEnclosingElement())
                            &&f.getSimpleName().contentEquals(legacy?"distanceSqToCenter":"distanceSq")
                            &&f.getParameters().size()==(legacy?3:4)
                            &&f.getParameters().subList(0,3).stream().allMatch(p->p.asType().getKind()==TypeKind.DOUBLE)
                            &&(legacy||f.getParameters().get(3).asType().getKind()==TypeKind.BOOLEAN)
                            &&f.getReturnType().getKind()==TypeKind.DOUBLE&&f.getModifiers().contains(Modifier.PUBLIC)
                            &&!f.getModifiers().contains(Modifier.STATIC);
                    }
                    @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                        var f=(ExecutableElement)elt(t);
                        if(center(f)){
                            check(t.getMethodSelect() instanceof MemberSelectTree&&t.getTypeArguments().isEmpty(),"Native selection is not explicit");
                            var s=(MemberSelectTree)t.getMethodSelect();
                            receiver(s.getExpression());
                            var args=t.getArguments();
                            check(args.size()==(legacy?3:4),"Native arity is not exact");
                            if(!legacy)check(args.get(3).getKind()==Tree.Kind.BOOLEAN_LITERAL&&span(args.get(3)).equals("true"),
                                "Native distance must use the center flag");
                            sites.add(span(s.getExpression())+":"+args.subList(0,3).stream().map(this::span).toList());
                            if(legacy){
                                var old="distanceSqToCenter";
                                int methodEnd=end(s),methodStart=methodEnd-old.length();
                                check(text.substring(methodStart,methodEnd).equals(old),"Native selector bytes differ");
                                int close=end(t)-1;
                                check(text.charAt(close)==')',"Native call end is ambiguous");
                                // Insert after the last argument, preserving intervening comments, whitespace and evaluation order.
                                int append=end(args.get(2));
                                check(append<=close,"Native argument boundary invalid");
                                edits.add(new Edit(methodStart,methodEnd,old,"distanceSq"));
                                edits.add(new Edit(append,append,"",", true"));
                            }
                        }else surrounding.add("call:"+sig(f));
                        return super.visitMethodInvocation(t,v);
                    }
                    @Override public Void visitIdentifier(IdentifierTree t,Void v){
                        var e=elt(t);
                        if(e!=null&&e.getKind()==ElementKind.LOCAL_VARIABLE&&e.asType().toString().equals(POS))
                            localUses.computeIfAbsent(e,key->Collections.newSetFromMap(new IdentityHashMap<>())).add(t);
                        return super.visitIdentifier(t,v);
                    }
                    @Override public Void visitMethod(MethodTree t,Void v) {
                        var f=(ExecutableElement)elt(t);
                        if(legacy&&f.getSimpleName().contentEquals("distanceSqToCenter")&&f.getEnclosingElement() instanceof TypeElement owner){
                            for(var m:vector.getEnclosedElements())if(m instanceof ExecutableElement e&&center(e))
                                check(!task.getElements().overrides(f,e,owner),"Author native center-distance override remains held");
                        }
                        return super.visitMethod(t,v);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                        var f=(ExecutableElement)elt(t);check(!center(f),"A virtual distance method reference is held");
                        surrounding.add("reference:"+sig(f));
                        return super.visitMemberReference(t,v);
                    }
                }
                new Scope().scan(unit,null);
                provedReceivers.forEach((e,known)->check(known.equals(localUses.get(e)),
                    "Fresh BlockPos local has additional uses or escapes"));
            }
            check(!sites.isEmpty(),"No true native fresh center-distance call was proved");
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static void check(boolean ok,String message){if(!ok)throw new IllegalArgumentException(message);}
}
