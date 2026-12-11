package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.tools.*;
import java.nio.file.Path;
import java.util.*;

/** Scope: closed stock integer cross results consumed solely through native primitive getters. */
final class NativeDirectionCrossJavacPair {
    private static final String OLD_VECTOR="net.minecraft.util.math.Vec3i",VECTOR="net.minecraft.util.math.vector.Vector3i";
    private static final String OLD_DIRECTION="net.minecraft.util.EnumFacing",DIRECTION="net.minecraft.util.Direction";
    private static final String STABLE="modporter$legacyStableDirectionVector";
    private static final String STABLE_BODY="private static "+VECTOR+" "+STABLE+"("+DIRECTION+" axis) {\n"
        +"        switch (axis) {\n"
        +"            case DOWN: return new "+VECTOR+"(0, -1, 0);\n"
        +"            case UP: return new "+VECTOR+"(0, 1, 0);\n"
        +"            case NORTH: return new "+VECTOR+"(0, 0, -1);\n"
        +"            case SOUTH: return new "+VECTOR+"(0, 0, 1);\n"
        +"            case WEST: return new "+VECTOR+"(-1, 0, 0);\n"
        +"            case EAST: return new "+VECTOR+"(1, 0, 0);\n"
        +"            default: throw new AssertionError(axis);\n"
        +"        }\n    }";
    record Edit(int start,int end,String expected,String replacement){}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding){}
    static Proof inspect(List<Path> cp,String filename,String source,boolean legacy)throws Exception{
        check(!legacy||!source.contains(STABLE));
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var errors=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(errors,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,cp);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var task=(JavacTask)compiler.getTask(null,fm,errors,List.of("--release","8","-proc:none","-implicit:none"),null,
                List.of(NativeRegistryCompilerCompanions.unit(filename,source)));
            var parsed=task.parse();task.analyze();
            for(var d:errors.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Native integer direction cross attribution failed: "+d.getMessage(Locale.ROOT));
            var t=Trees.instance(task);var u=parsed.iterator().next();
            var vec=task.getElements().getTypeElement(legacy?OLD_VECTOR:VECTOR);
            var dir=task.getElements().getTypeElement(legacy?OLD_DIRECTION:DIRECTION);
            check(vec!=null&&dir!=null&&t.getPath(vec)==null&&t.getPath(dir)==null);
            check(u.getTypeDecls().size()==1&&u.getTypeDecls().get(0) instanceof ClassTree top&&top.getKind()==Tree.Kind.CLASS);
            var author=t.getElement(TreePath.getPath(u,u.getTypeDecls().get(0)));
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            var marked=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var known=new HashMap<Element,ExecutableElement>();
            var localDirections=new HashMap<Element,ExecutableElement>();
            var used=new HashSet<Element>();var usedDirections=new HashSet<Element>();
            var crossCount=new int[1];var axisCount=new int[1];var dirCount=new int[1];var seenHelper=new boolean[1];
            class Scope extends TreePathScanner<Void,Void>{
                int start(Tree n){return Math.toIntExact(t.getSourcePositions().getStartPosition(u,n));}
                int end(Tree n){return Math.toIntExact(t.getSourcePositions().getEndPosition(u,n));}
                void replace(Tree n,TypeElement want,String replacement){
                    if(!marked.add(n))return;
                    if(legacy){
                        int a=start(n),b=end(n);check(a>=0&&b>a&&b<=source.length());
                        String s=source.substring(a,b);
                        check(s.equals(want.getQualifiedName().toString())||s.equals(want.getSimpleName().toString()));
                        edits.add(new Edit(a,b,s,replacement));
                    }
                }
                Element sym(TreePath p){return t.getElement(p);}
                ExecutableElement enclosing(TreePath p){
                    for(var f=p;f!=null;f=f.getParentPath()){
                        if(f.getLeaf() instanceof MethodTree)return (ExecutableElement)sym(f);
                        if(f.getLeaf() instanceof ClassTree||f.getLeaf() instanceof LambdaExpressionTree)return null;
                    }
                    return null;
                }
                boolean type(TypeMirror typ,TypeElement owner){return typ instanceof DeclaredType d&&d.asElement().equals(owner);}
                MethodInvocationTree exact(TreePath p,TypeElement owner,String name,int args){
                    check(p.getLeaf() instanceof MethodInvocationTree call&&sym(p) instanceof ExecutableElement method&&
                        method.getEnclosingElement().equals(owner)&&method.getSimpleName().contentEquals(name)&&
                        method.getModifiers().contains(Modifier.PUBLIC)&&!method.getModifiers().contains(Modifier.STATIC)&&
                        call.getArguments().size()==args&&method.getParameters().size()==args&&call.getTypeArguments().isEmpty()&&
                        call.getMethodSelect() instanceof MemberSelectTree);
                    return (MethodInvocationTree)p.getLeaf();
                }
                TreePath receiver(TreePath p,MethodInvocationTree call){
                    var s=(MemberSelectTree)call.getMethodSelect();return child(child(p,s),s.getExpression());
                }
                String text(Tree n){int a=start(n),b=end(n);check(a>=0&&b>a&&b<=source.length());return source.substring(a,b);}
                String direction(TreePath p){return direction(p,false);}
                String direction(TreePath p,boolean covered) {
                    var item=sym(p);var n=p.getLeaf();
                    if(localDirections.containsKey(item)){
                        check(n instanceof IdentifierTree&&localDirections.get(item).equals(enclosing(p)));
                        usedDirections.add(item);marked.add(n);sites.add("local-direction:"+item.getSimpleName());
                        return text(n);
                    }else if(n instanceof ParenthesizedTree grouped){
                        marked.add(n);return "("+direction(child(p,grouped.getExpression()),covered)+")";
                    }else if(n instanceof ConditionalExpressionTree branch){
                        String yes=direction(child(p,branch.getTrueExpression()),covered);
                        String no=direction(child(p,branch.getFalseExpression()),covered);
                        marked.add(n);return text(branch.getCondition())+" ? "+yes+" : "+no;
                    }else{
                        check(n instanceof MemberSelectTree&&item!=null&&item.getKind()==ElementKind.ENUM_CONSTANT&&item.getEnclosingElement().equals(dir));
                        var qualifier=((MemberSelectTree)n).getExpression();
                        check(dir.equals(sym(child(p,qualifier))));
                        marked.add(n);
                        if(covered)marked.add(qualifier);else replace(qualifier,dir,DIRECTION);
                        sites.add("native-direction:"+item.getSimpleName());
                        return DIRECTION+"."+item.getSimpleName();
                    }
                }
                void vector(TreePath p){
                    var item=sym(p);var n=p.getLeaf();
                    if(known.containsKey(item)){
                        check(n instanceof IdentifierTree&&known.get(item).equals(enclosing(p)));
                        used.add(item);marked.add(n);sites.add("vector-local:"+item.getSimpleName());return;
                    }
                    if(n instanceof NewClassTree made){
                        check(item instanceof ExecutableElement c&&c.getEnclosingElement().equals(vec)&&c.getKind()==ElementKind.CONSTRUCTOR&&
                            c.getParameters().size()==3&&c.getParameters().stream().allMatch(e->e.asType().getKind()==TypeKind.INT)&&
                            made.getClassBody()==null&&made.getEnclosingExpression()==null&&made.getTypeArguments().isEmpty()&&made.getArguments().size()==3);
                        replace(made.getIdentifier(),vec,VECTOR); marked.add(n);sites.add("native-int-constructor");return;
                    }
                    check(n instanceof MethodInvocationTree&&item instanceof ExecutableElement f&&type(f.getReturnType(),vec));
                    var call=(MethodInvocationTree)n;
                    String method=item.getSimpleName().toString();
                    if(legacy&&method.equals("getDirectionVec")){
                        exact(p,dir,method,0);
                        String operand=direction(receiver(p,call),true);
                        String raw=text(call);
                        check(!raw.contains("/*")&&!raw.contains("//"));
                        edits.add(new Edit(start(call),end(call),raw,STABLE+"("+operand+")"));
                        dirCount[0]++;sites.add("native-direction-vector");
                    }else if(!legacy&&method.equals(STABLE)){
                        var f=(ExecutableElement)item;
                        check(f.getEnclosingElement().equals(author)&&f.getModifiers().containsAll(Set.of(Modifier.PRIVATE,Modifier.STATIC))&&
                            f.getParameters().size()==1&&type(f.getParameters().get(0).asType(),dir)&&
                            call.getArguments().size()==1&&call.getMethodSelect() instanceof IdentifierTree);
                        direction(child(p,call.getArguments().get(0)));dirCount[0]++;sites.add("native-direction-vector");
                    }else{
                        check(method.equals("crossProduct")&&type(((ExecutableElement)item).getParameters().get(0).asType(),vec));
                        exact(p,vec,method,1);
                        vector(receiver(p,call));vector(child(p,call.getArguments().get(0)));
                        crossCount[0]++;sites.add("native-int-cross");
                    }
                    marked.add(n);marked.add(call.getMethodSelect());
                }
                @Override public Void visitImport(ImportTree n,Void x){
                    var p=child(getCurrentPath(),n.getQualifiedIdentifier());var e=sym(p);
                    if(vec.equals(e)||dir.equals(e)){
                        check(!n.isStatic());replace(n.getQualifiedIdentifier(),(TypeElement)e,vec.equals(e)?VECTOR:DIRECTION);
                        return null;
                    }
                    check(!n.isStatic()||!n.getQualifiedIdentifier().toString().startsWith(dir.toString()+"."));
                    return super.visitImport(n,x);
                }
                @Override public Void visitVariable(VariableTree n,Void x){
                    var p=getCurrentPath();var item=sym(p);
                    if(item instanceof VariableElement e&&type(e.asType(),vec)){
                        var m=enclosing(p);
                        check(m!=null&&m.getEnclosingElement().equals(author)&&e.getKind()==ElementKind.LOCAL_VARIABLE&&
                            p.getParentPath().getLeaf() instanceof BlockTree&&n.getInitializer()!=null&&n.getModifiers().getAnnotations().isEmpty());
                        replace(n.getType(),vec,VECTOR);vector(child(p,n.getInitializer()));known.put(e,m);
                    }else if(item instanceof VariableElement e&&type(e.asType(),dir)){
                        var m=enclosing(p);
                        check(m!=null&&m.getEnclosingElement().equals(author)&&e.getKind()==ElementKind.LOCAL_VARIABLE&&
                            p.getParentPath().getLeaf() instanceof BlockTree&&n.getInitializer()!=null&&n.getModifiers().getAnnotations().isEmpty());
                        replace(n.getType(),dir,DIRECTION);direction(child(p,n.getInitializer()));localDirections.put(e,m);
                    }
                    return super.visitVariable(n,x);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree n,Void x){
                    var p=getCurrentPath();var e=sym(p);
                    if(e instanceof ExecutableElement m&&m.getEnclosingElement().equals(vec)&&Set.of("getX","getY","getZ").contains(m.getSimpleName().toString())){
                        check(m.getReturnType().getKind()==TypeKind.INT);
                        exact(p,vec,m.getSimpleName().toString(),0);vector(receiver(p,n));
                        marked.add(n.getMethodSelect());axisCount[0]++;sites.add("axis:"+m.getSimpleName());
                    }else if(!marked.contains(n)&&e instanceof ExecutableElement m){
                        rejectReflection(m);
                        check(!m.getEnclosingElement().equals(vec)&&!m.getEnclosingElement().equals(dir)&&
                            !type(m.getReturnType(),vec)&&!type(m.getReturnType(),dir));
                        check(m.getParameters().stream().noneMatch(v->type(v.asType(),dir)||type(v.asType(),vec)));
                        surrounding.add(descriptor(m));
                    }
                    return super.visitMethodInvocation(n,x);
                }
                @Override public Void visitNewClass(NewClassTree n,Void x){
                    var e=sym(getCurrentPath());check(e!=null&&(!e.getEnclosingElement().equals(vec)||marked.contains(n)));
                    return super.visitNewClass(n,x);
                }
                @Override public Void visitMemberReference(MemberReferenceTree n,Void x){
                    throw new IllegalArgumentException("Referenced method or ABI is outside the closed direction scope");
                }
                @Override public Void visitMethod(MethodTree n,Void x){
                    var p=getCurrentPath();var e=(ExecutableElement)sym(p);
                    if(!legacy&&e.getEnclosingElement().equals(author)&&e.getSimpleName().contentEquals(STABLE)){
                        check(!seenHelper[0]&&text(n).equals(STABLE_BODY)&&
                            e.getModifiers().containsAll(Set.of(Modifier.PRIVATE,Modifier.STATIC))&&
                            e.getParameters().size()==1&&type(e.getParameters().get(0).asType(),dir)&&type(e.getReturnType(),vec));
                        var facts=new ArrayList<String>();
                        new TreePathScanner<Void,Void>(){
                            @Override public Void visitCase(CaseTree x,Void v){
                                if(x.getExpressions().isEmpty())facts.add("default");
                                else {
                                    var label=x.getExpressions().get(0);
                                    var token=sym(child(getCurrentPath(),label));
                                    check(token!=null&&token.getKind()==ElementKind.ENUM_CONSTANT&&token.getEnclosingElement().equals(dir));
                                    facts.add(token.getSimpleName().toString());
                                }
                                return super.visitCase(x,v);
                            }
                            @Override public Void visitNewClass(NewClassTree x,Void v){
                                var ctor=(ExecutableElement)sym(getCurrentPath());
                                if(ctor.getEnclosingElement().equals(vec)) {
                                    check(ctor.getParameters().size()==3&&ctor.getParameters().stream().allMatch(q->q.asType().getKind()==TypeKind.INT));
                                    facts.add("constructor");
                                }else check(ctor.getEnclosingElement().toString().equals("java.lang.AssertionError"));
                                return super.visitNewClass(x,v);
                            }
                        }.scan(child(p,n.getBody()),null);
                        check(facts.equals(List.of("DOWN","constructor","UP","constructor","NORTH","constructor","SOUTH","constructor",
                            "WEST","constructor","EAST","constructor","default")));
                        seenHelper[0]=true;return null;
                    }
                    check(!type(e.getReturnType(),dir)&&!type(e.getReturnType(),vec));surrounding.add(descriptor(e));
                    return super.visitMethod(n,x);
                }
                @Override public Void scan(Tree n,Void x){
                    if((n instanceof IdentifierTree||n instanceof MemberSelectTree)&&getCurrentPath()!=null){
                        var e=sym(child(getCurrentPath(),n));
                        if(e!=null&&(vec.equals(e)||dir.equals(e)||vec.equals(e.getEnclosingElement())||dir.equals(e.getEnclosingElement())||
                            type(e.asType(),vec)||type(e.asType(),dir)))check(marked.contains(n));
                    }
                    return super.scan(n,x);
                }
                void rejectReflection(ExecutableElement m){
                    var owner=m.getEnclosingElement().toString();check(!owner.startsWith("java.lang.reflect.")&&
                        !owner.startsWith("java.lang.invoke.")&&!owner.equals("java.lang.Class")&&
                        !m.getSimpleName().contentEquals("getClass"));
                }
                String descriptor(ExecutableElement f){
                    return (f.getEnclosingElement()+":"+f.getSimpleName()+":"+f.asType()).replace(OLD_DIRECTION,DIRECTION);
                }
            }
            new Scope().scan(u,null);
            check(crossCount[0]>0&&dirCount[0]>0&&axisCount[0]>0&&used.equals(known.keySet())&&usedDirections.equals(localDirections.keySet()));
            if(legacy){
                var top=u.getTypeDecls().get(0);int at=(int)t.getSourcePositions().getEndPosition(u,top)-1;
                check(at>=0&&source.charAt(at)=='}');
                edits.add(new Edit(at,at,"","\n    "+STABLE_BODY+"\n"));
            }else check(seenHelper[0]);
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree n){return new TreePath(p,Objects.requireNonNull(n));}
    private static void check(boolean c){if(!c)throw new IllegalArgumentException("Expected a closed native integer direction cross and scalar consumers");}
}
