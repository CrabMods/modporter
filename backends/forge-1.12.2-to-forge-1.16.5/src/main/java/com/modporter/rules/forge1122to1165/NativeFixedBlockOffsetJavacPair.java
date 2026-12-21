package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Exact old three-axis step: the newer Direction's shared vector is not a stable unit source. */
final class NativeFixedBlockOffsetJavacPair {
    private static final String OLD="net.minecraft.util.EnumFacing", NEW="net.minecraft.util.Direction";
    private static final String BLOCK="net.minecraft.util.math.BlockPos";
    private static final String HELPER="modporter$legacyFixedBlockStep";
    private static final Set<String> LABELS=Set.of("DOWN","UP","NORTH","SOUTH","WEST","EAST");
    private static final String BODY="private static "+BLOCK+" "+HELPER+"("+BLOCK+" p, "+NEW+" d, int n) {\n"
        +"        if (n == 0) return p;\n"
        +"        return new "+BLOCK+"(p.getX() + n * (d == "+NEW+".EAST ? 1 : d == "+NEW+".WEST ? -1 : 0),\n"
        +"            p.getY() + n * (d == "+NEW+".UP ? 1 : d == "+NEW+".DOWN ? -1 : 0),\n"
        +"            p.getZ() + n * (d == "+NEW+".SOUTH ? 1 : d == "+NEW+".NORTH ? -1 : 0));\n    }";
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}

    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception {
        check(!legacy||!raw.contains(HELPER));
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,libs);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var source=new SimpleJavaFileObject(new URI("string",null,"/"+filename,null),JavaFileObject.Kind.SOURCE){
                @Override public CharSequence getCharContent(boolean ignored){return raw;}
            };
            var task=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(source));
            var units=task.parse();task.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Native BlockPos offset attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var dir=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD:NEW));
            var block=Objects.requireNonNull(task.getElements().getTypeElement(BLOCK));
            check(trees.getPath(dir)==null&&trees.getPath(block)==null&&dir.getKind()==ElementKind.ENUM);
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            for(var unit:units){
                check(unit.getTypeDecls().size()==1&&unit.getTypeDecls().get(0) instanceof ClassTree top&&top.getKind()==Tree.Kind.CLASS);
                var top=(ClassTree)unit.getTypeDecls().get(0);var author=trees.getElement(TreePath.getPath(unit,top));
                var locals=new IdentityHashMap<Element,Tree>();
                var allowed=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
                var used=Collections.newSetFromMap(new IdentityHashMap<Element,Boolean>());
                var helpers=new int[1];
                new TreePathScanner<Void,Void>() {
                    Element sym(TreePath p){return trees.getElement(p);}
                    int start(Tree t){return (int)trees.getSourcePositions().getStartPosition(unit,t);}
                    int end(Tree t){return (int)trees.getSourcePositions().getEndPosition(unit,t);}
                    String span(Tree t){int a=start(t),b=end(t);check(a>=0&&b>a&&b<=raw.length());return raw.substring(a,b);}
                    boolean exact(String t,Element e){return e!=null&&e.asType().toString().equals(t);}
                    Tree method(TreePath p){
                        for(var q=p.getParentPath();q!=null;q=q.getParentPath()){
                            if(q.getLeaf() instanceof ClassTree||q.getLeaf() instanceof LambdaExpressionTree)return null;
                            if(q.getLeaf() instanceof MethodTree)return q.getLeaf();
                        }
                        return null;
                    }
                    boolean stockCtor(TreePath p){
                        return p.getLeaf() instanceof NewClassTree n&&n.getClassBody()==null&&n.getEnclosingExpression()==null&&
                            n.getTypeArguments().isEmpty()&&n.getArguments().size()==3&&sym(p) instanceof ExecutableElement e&&
                            block.equals(e.getEnclosingElement())&&e.getModifiers().contains(Modifier.PUBLIC)&&
                            e.getParameters().size()==3&&Set.of(TypeKind.INT,TypeKind.DOUBLE).stream().anyMatch(k->
                                e.getParameters().stream().allMatch(arg->arg.asType().getKind()==k));
                    }
                    boolean helper(ExecutableElement e){
                        var a=e.getParameters();
                        return author.equals(e.getEnclosingElement())&&e.getSimpleName().contentEquals(HELPER)&&
                            e.getModifiers().containsAll(Set.of(Modifier.PRIVATE,Modifier.STATIC))&&e.getReturnType().toString().equals(BLOCK)&&
                            a.size()==3&&exact(BLOCK,a.get(0))&&exact(NEW,a.get(1))&&a.get(2).asType().getKind()==TypeKind.INT;
                    }
                    boolean isOffset(TreePath p){
                        if(!(p.getLeaf() instanceof MethodInvocationTree)||!(sym(p) instanceof ExecutableElement e))return false;
                        return legacy?block.equals(e.getEnclosingElement())&&e.getSimpleName().contentEquals("offset")&&
                            !e.getParameters().isEmpty()&&exact(OLD,e.getParameters().get(0)):helper(e);
                    }
                    String direction(TreePath p){
                        check(p.getLeaf() instanceof MemberSelectTree s&&sym(p) instanceof VariableElement f&&
                            dir.equals(f.getEnclosingElement())&&f.getKind()==ElementKind.ENUM_CONSTANT&&
                            LABELS.contains(f.getSimpleName().toString())&&dir.equals(sym(child(p,s.getExpression()))));
                        var s=(MemberSelectTree)p.getLeaf();
                        allowed.add(s);allowed.add(s.getExpression());return s.getIdentifier().toString();
                    }
                    void use(TreePath p){
                        var t=p.getLeaf();var e=sym(p);
                        if(dir.equals(e)||(e!=null&&dir.equals(e.getEnclosingElement())&&e.getKind()==ElementKind.ENUM_CONSTANT))
                            check(allowed.contains(t));
                        if(locals.containsKey(e))check(locals.get(e)==method(p)&&allowed.contains(t));
                    }
                    @Override public Void visitImport(ImportTree t,Void v){
                        if(dir.equals(sym(child(getCurrentPath(),t.getQualifiedIdentifier())))){
                            check(!t.isStatic());
                            if(legacy)edits.add(new Edit(start(t),end(t),span(t),"import "+NEW+";"));
                            return null;
                        }
                        return super.visitImport(t,v);
                    }
                    @Override public Void visitVariable(VariableTree t,Void v){
                        var p=getCurrentPath();var e=sym(p);
                        if(e!=null&&e.getKind()==ElementKind.LOCAL_VARIABLE&&method(p)!=null&&t.getInitializer()!=null&&
                            exact(BLOCK,e)&&stockCtor(child(p,t.getInitializer())))locals.put(e,method(p));
                        if(e!=null)check(!exact(legacy?OLD:NEW,e));
                        return super.visitVariable(t,v);
                    }
                    @Override public Void visitBinary(BinaryTree t,Void v){
                        if(t.getKind()==Tree.Kind.EQUAL_TO||t.getKind()==Tree.Kind.NOT_EQUAL_TO){
                            var p=getCurrentPath();var a=child(p,t.getLeftOperand());var b=child(p,t.getRightOperand());
                            if(a.getLeaf() instanceof IdentifierTree&&locals.containsKey(sym(a))&&isOffset(b))allowed.add(a.getLeaf());
                            if(b.getLeaf() instanceof IdentifierTree&&locals.containsKey(sym(b))&&isOffset(a))allowed.add(b.getLeaf());
                        }
                        return super.visitBinary(t,v);
                    }
                    @Override public Void visitIdentifier(IdentifierTree t,Void v){use(getCurrentPath());return super.visitIdentifier(t,v);}
                    @Override public Void visitMemberSelect(MemberSelectTree t,Void v){use(getCurrentPath());return super.visitMemberSelect(t,v);}
                    @Override public Void visitLiteral(LiteralTree t,Void v){
                        if(t.getValue() instanceof String s)check(!Set.of(OLD,NEW,HELPER,"EnumFacing").contains(s));
                        return super.visitLiteral(t,v);
                    }
                    void rejectReflection(ExecutableElement e){
                        var decl=e.getEnclosingElement().toString();
                        check(!decl.equals("java.lang.Class")&&!decl.startsWith("java.lang.reflect.")
                            &&!decl.startsWith("java.lang.invoke.")&&
                            (!decl.equals("java.lang.Object")||!e.getSimpleName().contentEquals("getClass")));
                    }
                    @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                        var p=getCurrentPath();var resolved=sym(p);check(resolved instanceof ExecutableElement);
                        var e=(ExecutableElement)resolved;rejectReflection(e);
                        if(isOffset(p)){
                            var args=t.getArguments();TreePath receiver;TreePath dirPath;String n;
                            if(legacy){
                                check(t.getMethodSelect() instanceof MemberSelectTree&&t.getTypeArguments().isEmpty()&&
                                    e.getModifiers().contains(Modifier.PUBLIC)&&!e.getModifiers().contains(Modifier.STATIC)&&e.getReturnType().toString().equals(BLOCK)&&
                                    args.size()==e.getParameters().size()&&(args.size()==1||args.size()==2&&e.getParameters().get(1).asType().getKind()==TypeKind.INT));
                                var s=(MemberSelectTree)t.getMethodSelect();receiver=child(child(p,s),s.getExpression());
                                dirPath=child(p,args.get(0));n=args.size()==1?"1":span(args.get(1));
                            }else{
                                check(t.getMethodSelect() instanceof IdentifierTree&&args.size()==3&&t.getTypeArguments().isEmpty());
                                receiver=child(p,args.get(0));dirPath=child(p,args.get(1));n=span(args.get(2));
                            }
                            if(receiver.getLeaf() instanceof IdentifierTree&&locals.containsKey(sym(receiver))){
                                check(locals.get(sym(receiver))==method(receiver));
                                allowed.add(receiver.getLeaf());used.add(sym(receiver));
                            }else check(stockCtor(receiver));
                            var axis=direction(dirPath);
                            var argsRaw=span(t);check(!argsRaw.contains("/*")&&!argsRaw.contains("//"));
                            if(legacy)edits.add(new Edit(start(t),end(t),argsRaw,
                                HELPER+"("+span(receiver.getLeaf())+", "+NEW+"."+axis+", "+n+")"));
                            sites.add("offset:"+span(receiver.getLeaf())+":"+axis+":"+n);
                        }else surrounding.add("call:"+e.getEnclosingElement()+":"+e+":"+e.asType());
                        return super.visitMethodInvocation(t,v);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                        var e=sym(getCurrentPath());check(e!=null);
                        if(e instanceof ExecutableElement f)rejectReflection(f);
                        if(e instanceof ExecutableElement f&&block.equals(f.getEnclosingElement())&&f.getSimpleName().contentEquals("offset"))
                            check(f.getParameters().isEmpty()||!exact(legacy?OLD:NEW,f.getParameters().get(0)));
                        surrounding.add("ref:"+e.getEnclosingElement()+":"+e+":"+e.asType());
                        return super.visitMemberReference(t,v);
                    }
                    @Override public Void visitMethod(MethodTree t,Void v){
                        var path=getCurrentPath();
                        if(!legacy&&sym(path) instanceof ExecutableElement e&&helper(e)){
                            check(++helpers[0]==1&&span(t).equals(BODY));var binding=new ArrayList<String>();
                            new TreePathScanner<Void,Void>(){
                                @Override public Void visitMethodInvocation(MethodInvocationTree x,Void ignored){
                                    var s=sym(getCurrentPath());
                                    check(s instanceof ExecutableElement f&&f.getParameters().isEmpty()&&
                                        f.getReturnType().getKind()==TypeKind.INT&&
                                        Set.of(BLOCK,"net.minecraft.util.math.vector.Vector3i").contains(f.getEnclosingElement().toString()));
                                    binding.add(s.getSimpleName().toString());return super.visitMethodInvocation(x,ignored);
                                }
                                @Override public Void visitMemberSelect(MemberSelectTree x,Void ignored){
                                    var s=sym(getCurrentPath());
                                    if(s!=null&&s.getKind()==ElementKind.ENUM_CONSTANT){
                                        check(dir.equals(s.getEnclosingElement()));binding.add(s.getSimpleName().toString());
                                    }
                                    return super.visitMemberSelect(x,ignored);
                                }
                                @Override public Void visitNewClass(NewClassTree x,Void ignored){
                                    check(stockCtor(getCurrentPath())&&((ExecutableElement)sym(getCurrentPath())).getParameters()
                                        .stream().allMatch(arg->arg.asType().getKind()==TypeKind.INT));
                                    binding.add("ctor");return super.visitNewClass(x,ignored);
                                }
                            }.scan(child(path,t.getBody()),null);
                            check(binding.equals(List.of("ctor","getX","EAST","WEST","getY","UP","DOWN","getZ","SOUTH","NORTH")));
                            return null;
                        }
                        return super.visitMethod(t,v);
                    }
                    @Override public Void visitNewClass(NewClassTree t,Void v){
                        var e=sym(getCurrentPath());check(e!=null);
                        surrounding.add("new:"+e.getEnclosingElement()+":"+e+":"+e.asType());
                        return super.visitNewClass(t,v);
                    }
                }.scan(unit,null);
                check(!sites.isEmpty()&&used.equals(locals.keySet()));
                if(legacy){
                    int at=(int)trees.getSourcePositions().getEndPosition(unit,top)-1;
                    check(at>=0&&raw.charAt(at)=='}');
                    edits.add(new Edit(at,at,"","\n    "+BODY+"\n"));
                }else check(helpers[0]==1);
            }
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,t);}
    private static void check(boolean truth){
        if(!truth)throw new IllegalArgumentException("BlockPos offset not confined to an exact fresh receiver and native fixed direction");
    }
}
