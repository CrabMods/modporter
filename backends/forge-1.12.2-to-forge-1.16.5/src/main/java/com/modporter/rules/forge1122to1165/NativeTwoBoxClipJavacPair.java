package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Scoped legacy scalar clipping; never replaces collision queries or VoxelShape behavior. */
final class NativeTwoBoxClipJavacPair {
    private static final String BOX="net.minecraft.util.math.AxisAlignedBB";
    private static final String PREFIX="modporter$legacyTwoBoxClip";
    private static final Set<String> AXES=Set.of("X","Y","Z");
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}
    private static String body(String axis){
        var other=new TreeSet<>(AXES);other.remove(axis);
        var it=other.iterator();String u=it.next(),v=it.next();
        return "private static double "+PREFIX+axis+"("+BOX+" a, "+BOX+" b, double n) {\n"
            +"        if (b.max"+u+" <= a.min"+u+" || b.min"+u+" >= a.max"+u+" || b.max"+v+" <= a.min"+v+" || b.min"+v+" >= a.max"+v+") return n;\n"
            +"        if (n > 0.0D && b.max"+axis+" <= a.min"+axis+") {\n"
            +"            double gap = a.min"+axis+" - b.max"+axis+";\n"
            +"            if (gap < n) n = gap;\n"
            +"        } else if (n < 0.0D && b.min"+axis+" >= a.max"+axis+") {\n"
            +"            double gap = a.max"+axis+" - b.min"+axis+";\n"
            +"            if (gap > n) n = gap;\n"
            +"        }\n        return n;\n    }";
    }
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception {
        check(!legacy||!raw.contains(PREFIX));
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
                throw new IllegalArgumentException("Owned box clip attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var box=Objects.requireNonNull(task.getElements().getTypeElement(BOX));check(trees.getPath(box)==null);
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            for(var unit:units){
                check(unit.getTypeDecls().size()==1&&unit.getTypeDecls().get(0) instanceof ClassTree top&&top.getKind()==Tree.Kind.CLASS);
                var top=(ClassTree)unit.getTypeDecls().get(0);var author=trees.getElement(TreePath.getPath(unit,top));
                var locals=new IdentityHashMap<Element,Tree>();
                var admitted=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
                var axisUses=new TreeSet<String>();var helpers=new TreeSet<String>();
                new TreePathScanner<Void,Void>() {
                    Element sym(TreePath p){return trees.getElement(p);}
                    int start(Tree t){return (int)trees.getSourcePositions().getStartPosition(unit,t);}
                    int end(Tree t){return (int)trees.getSourcePositions().getEndPosition(unit,t);}
                    String span(Tree t){int a=start(t),b=end(t);check(a>=0&&b>a&&b<=raw.length());return raw.substring(a,b);}
                    boolean exact(Element e){return e!=null&&task.getTypes().isSameType(e.asType(),box.asType());}
                    Tree method(TreePath p){
                        for(var q=p.getParentPath();q!=null;q=q.getParentPath()){
                            if(q.getLeaf() instanceof ClassTree||q.getLeaf() instanceof LambdaExpressionTree)return null;
                            if(q.getLeaf() instanceof MethodTree)return q.getLeaf();
                        }
                        return null;
                    }
                    boolean ctor(TreePath p){
                        return p.getLeaf() instanceof NewClassTree n&&n.getClassBody()==null&&n.getEnclosingExpression()==null&&
                            n.getTypeArguments().isEmpty()&&n.getArguments().size()==6&&sym(p) instanceof ExecutableElement e&&
                            box.equals(e.getEnclosingElement())&&e.getModifiers().contains(Modifier.PUBLIC)&&e.getParameters().size()==6&&
                            e.getParameters().stream().allMatch(arg->arg.asType().getKind()==TypeKind.DOUBLE);
                    }
                    void owns(TreePath p){
                        if(p.getLeaf() instanceof IdentifierTree&&locals.containsKey(sym(p))){
                            check(locals.get(sym(p))==method(p));admitted.add(p.getLeaf());
                        }else check(ctor(p));
                    }
                    String oldAxis(ExecutableElement e){
                        if(!box.equals(e.getEnclosingElement())||e.getReturnType().getKind()!=TypeKind.DOUBLE)return null;
                        var name=e.getSimpleName().toString();
                        for(var a:AXES)if(name.equals("calculate"+a+"Offset"))return a;
                        return null;
                    }
                    String helperAxis(ExecutableElement e){
                        var n=e.getSimpleName().toString();var a=e.getParameters();
                        if(!author.equals(e.getEnclosingElement())||!n.startsWith(PREFIX)||!AXES.contains(n.substring(PREFIX.length()))||
                            !e.getModifiers().containsAll(Set.of(Modifier.PRIVATE,Modifier.STATIC))||e.getReturnType().getKind()!=TypeKind.DOUBLE||
                            a.size()!=3||!exact(a.get(0))||!exact(a.get(1))||a.get(2).asType().getKind()!=TypeKind.DOUBLE)return null;
                        return n.substring(PREFIX.length());
                    }
                    void rejectReflection(ExecutableElement e){
                        var d=e.getEnclosingElement().toString();
                        check(!d.equals("java.lang.Class")&&!d.startsWith("java.lang.reflect.")&&!d.startsWith("java.lang.invoke.")&&
                            (!d.equals("java.lang.Object")||!e.getSimpleName().contentEquals("getClass")));
                    }
                    void use(TreePath p){
                        var t=p.getLeaf();var e=sym(p);
                        if(locals.containsKey(e))check(locals.get(e)==method(p)&&admitted.contains(t));
                    }
                    @Override public Void visitVariable(VariableTree t,Void v){
                        var p=getCurrentPath();var e=sym(p);
                        if(e!=null&&e.getKind()==ElementKind.LOCAL_VARIABLE&&method(p)!=null&&exact(e)&&
                            t.getInitializer()!=null&&ctor(child(p,t.getInitializer())))locals.put(e,method(p));
                        return super.visitVariable(t,v);
                    }
                    @Override public Void visitIdentifier(IdentifierTree t,Void v){use(getCurrentPath());return super.visitIdentifier(t,v);}
                    @Override public Void visitMemberSelect(MemberSelectTree t,Void v){use(getCurrentPath());return super.visitMemberSelect(t,v);}
                    @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                        var p=getCurrentPath();var resolved=sym(p);check(resolved instanceof ExecutableElement);
                        var e=(ExecutableElement)resolved;rejectReflection(e);
                        String axis=legacy?oldAxis(e):helperAxis(e);
                        if(axis!=null){
                            TreePath a,b;var args=t.getArguments();String n;
                            if(legacy){
                                check(t.getMethodSelect() instanceof MemberSelectTree&&t.getTypeArguments().isEmpty()&&args.size()==2&&
                                    e.getParameters().size()==2&&exact(e.getParameters().get(0))&&
                                    e.getParameters().get(1).asType().getKind()==TypeKind.DOUBLE&&
                                    e.getModifiers().contains(Modifier.PUBLIC)&&!e.getModifiers().contains(Modifier.STATIC));
                                var s=(MemberSelectTree)t.getMethodSelect();a=child(child(p,s),s.getExpression());b=child(p,args.get(0));n=span(args.get(1));
                            }else{
                                check(t.getMethodSelect() instanceof IdentifierTree&&args.size()==3&&t.getTypeArguments().isEmpty());
                                a=child(p,args.get(0));b=child(p,args.get(1));n=span(args.get(2));
                            }
                            owns(a);owns(b);String aText=span(a.getLeaf()),bText=span(b.getLeaf());
                            String text=span(t);check(!text.contains("/*")&&!text.contains("//"));
                            if(legacy)edits.add(new Edit(start(t),end(t),text,PREFIX+axis+"("+aText+", "+bText+", "+n+")"));
                            axisUses.add(axis);sites.add("axis:"+axis+":"+aText+":"+bText+":"+n);
                        }else surrounding.add("call:"+e.getEnclosingElement()+":"+e+":"+e.asType());
                        return super.visitMethodInvocation(t,v);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                        var s=sym(getCurrentPath());check(s instanceof ExecutableElement);
                        var e=(ExecutableElement)s;rejectReflection(e);check(oldAxis(e)==null&&helperAxis(e)==null);
                        surrounding.add("ref:"+e.getEnclosingElement()+":"+e+":"+e.asType());
                        return super.visitMemberReference(t,v);
                    }
                    @Override public Void visitMethod(MethodTree t,Void v){
                        var path=getCurrentPath();
                        if(!legacy&&sym(path) instanceof ExecutableElement e&&helperAxis(e)!=null){
                            var axis=helperAxis(e);check(helpers.add(axis)&&span(t).equals(body(axis)));
                            var count=new int[1];
                            new TreePathScanner<Void,Void>(){
                                @Override public Void visitMemberSelect(MemberSelectTree x,Void ignored){
                                    var s=sym(getCurrentPath());
                                    if(s!=null&&s.getKind()==ElementKind.FIELD){
                                        check(box.equals(s.getEnclosingElement())&&s.asType().getKind()==TypeKind.DOUBLE&&
                                            s.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.FINAL))&&!s.getModifiers().contains(Modifier.STATIC)&&
                                            s.getSimpleName().toString().matches("(min|max)[XYZ]"));
                                        count[0]++;
                                    }
                                    return super.visitMemberSelect(x,ignored);
                                }
                            }.scan(child(path,t.getBody()),null);
                            check(count[0]==16);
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
                check(!axisUses.isEmpty());
                if(legacy){
                    int at=(int)trees.getSourcePositions().getEndPosition(unit,top)-1;
                    check(at>=0&&raw.charAt(at)=='}');
                    edits.add(new Edit(at,at,"","\n    "+String.join("\n    ",axisUses.stream().map(NativeTwoBoxClipJavacPair::body).toList())+"\n"));
                }else check(helpers.equals(axisUses));
            }
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,t);}
    private static void check(boolean truth){
        if(!truth)throw new IllegalArgumentException("Collision offset is not confined to two exact freshly owned stock boxes");
    }
}
