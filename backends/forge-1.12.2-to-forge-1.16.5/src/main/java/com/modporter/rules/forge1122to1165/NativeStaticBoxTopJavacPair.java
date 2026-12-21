package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** A closed static wall collision table and its adjacent derived top table. */
final class NativeStaticBoxTopJavacPair {
    private static final String BOX="net.minecraft.util.math.AxisAlignedBB", HELPER="modporter$legacyStaticBoxTop";
    private static final String BODY="private static "+BOX+" "+HELPER+"("+BOX+" box, double top) {\n"
        +"        return new "+BOX+"(box.minX, box.minY, box.minZ, box.maxX, top, box.maxZ);\n"
        +"    }";
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception {
        check(!legacy || !raw.contains(HELPER));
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
                throw new IllegalArgumentException("Native static box top attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var box=Objects.requireNonNull(task.getElements().getTypeElement(BOX));
            check(trees.getPath(box)==null);
            var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();var edits=new ArrayList<Edit>();
            for(var unit:units){
                check(unit.getTypeDecls().size()==1 && unit.getTypeDecls().get(0) instanceof ClassTree);
                var top=(ClassTree)unit.getTypeDecls().get(0);
                check(top.getKind()==Tree.Kind.CLASS);
                var topPath=TreePath.getPath(unit,top);
                var author=trees.getElement(topPath);
                var covered=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
                boolean[] helper={false};
                class Supported extends TreePathScanner<Void,Void>{
                    Element symbol(TreePath p){return trees.getElement(p);}
                    ExecutableElement fn(TreePath p){var e=symbol(p);check(e instanceof ExecutableElement);return (ExecutableElement)e;}
                    int start(Tree t){return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));}
                    int end(Tree t){return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));}
                    String span(Tree t){int a=start(t),b=end(t);check(a>=0&&b>a&&b<=raw.length());return raw.substring(a,b);}
                    boolean constant(Tree t){
                        if(t instanceof LiteralTree x)return x.getValue() instanceof Number n&&Double.isFinite(n.doubleValue());
                        if(t instanceof UnaryTree x && Set.of(Tree.Kind.UNARY_MINUS,Tree.Kind.UNARY_PLUS).contains(t.getKind()))
                            return x.getExpression() instanceof LiteralTree && constant(x.getExpression());
                        return false;
                    }
                    boolean ctor(TreePath p){
                        if(!(p.getLeaf() instanceof NewClassTree t))return false;
                        var e=fn(p);
                        return box.equals(e.getEnclosingElement())&&e.getModifiers().contains(Modifier.PUBLIC)
                            &&t.getClassBody()==null&&t.getTypeArguments().isEmpty()&&t.getEnclosingExpression()==null
                            &&e.getParameters().size()==6&&e.getParameters().stream().allMatch(x->x.asType().getKind()==TypeKind.DOUBLE);
                    }
                    boolean admittedField(Tree member){
                        if(!(member instanceof VariableTree v))return false;
                        var e=symbol(child(topPath,v));
                        return e!=null&&author.equals(e.getEnclosingElement())&&e.getKind()==ElementKind.FIELD
                            &&e.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.FINAL))
                            &&e.asType().toString().equals(BOX+"[]")&&v.getModifiers().getAnnotations().isEmpty()
                            &&v.getInitializer() instanceof NewArrayTree array && array.getInitializers()!=null
                            &&array.getDimensions().isEmpty();
                    }
                    boolean name(MethodInvocationTree call,String expected){
                        if(call.getMethodSelect() instanceof IdentifierTree x)return x.getName().contentEquals(expected);
                        return call.getMethodSelect() instanceof MemberSelectTree x&&x.getIdentifier().contentEquals(expected);
                    }
                    void tables(){
                        var members=top.getMembers();
                        for(int i=1;i<members.size();i++){
                            if(!admittedField(members.get(i))|| !admittedField(members.get(i-1)))continue;
                            var base=(VariableTree)members.get(i-1);var clip=(VariableTree)members.get(i);
                            var oldList=(NewArrayTree)base.getInitializer();var newList=(NewArrayTree)clip.getInitializer();
                            if(newList.getInitializers().stream().noneMatch(x->x instanceof MethodInvocationTree call
                                    &&name(call,legacy?"setMaxY":HELPER)))continue;
                            var p=child(child(topPath,base),oldList);
                            for(var x:oldList.getInitializers()){
                                check(ctor(child(p,x))&&((NewClassTree)x).getArguments().stream().allMatch(this::constant));
                            }
                            var cp=child(child(topPath,clip),newList);
                            var nativeBase=symbol(child(topPath,base));
                            for(var x:newList.getInitializers()){
                                check(x instanceof MethodInvocationTree);
                                var call=(MethodInvocationTree)x;var q=child(cp,x);var f=fn(q);
                                check(call.getTypeArguments().isEmpty()&&f.getReturnType().toString().equals(BOX));
                                TreePath arrayAccess; ExpressionTree y;
                                if(legacy){
                                    check(box.equals(f.getEnclosingElement())&&f.getSimpleName().contentEquals("setMaxY")
                                        &&f.getModifiers().contains(Modifier.PUBLIC)&&!f.getModifiers().contains(Modifier.STATIC)
                                        &&f.getParameters().size()==1&&f.getParameters().get(0).asType().getKind()==TypeKind.DOUBLE
                                        &&call.getArguments().size()==1&&call.getMethodSelect() instanceof MemberSelectTree);
                                    var s=(MemberSelectTree)call.getMethodSelect();
                                    arrayAccess=child(child(q,s),s.getExpression());y=call.getArguments().get(0);
                                }else{
                                    check(author.equals(f.getEnclosingElement())&&f.getSimpleName().contentEquals(HELPER)
                                        &&f.getModifiers().containsAll(Set.of(Modifier.PRIVATE,Modifier.STATIC))
                                        &&call.getArguments().size()==2&&call.getMethodSelect() instanceof IdentifierTree);
                                    arrayAccess=child(q,call.getArguments().get(0));y=call.getArguments().get(1);
                                }
                                check(constant(y)&&arrayAccess.getLeaf() instanceof ArrayAccessTree);
                                var access=(ArrayAccessTree)arrayAccess.getLeaf();
                                check(access.getExpression() instanceof IdentifierTree&&nativeBase.equals(symbol(child(arrayAccess,access.getExpression())))
                                    &&access.getIndex() instanceof LiteralTree lit&&lit.getValue() instanceof Integer index
                                    &&index>=0&&index<oldList.getInitializers().size());
                                var r=span(access);var arg=span(y);
                                sites.add(base.getName()+":"+clip.getName()+":"+r+":"+arg);covered.add(x);
                                if(legacy){
                                    String old=span(x);check(!old.contains("/*")&&!old.contains("//"));
                                    edits.add(new Edit(start(x),end(x),old,HELPER+"("+r+", "+arg+")"));
                                }
                            }
                        }
                    }
                    String signature(ExecutableElement e){return e.getEnclosingElement()+":"+e+":"+e.getReturnType();}
                    @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                        var e=fn(getCurrentPath());
                        if((legacy&&box.equals(e.getEnclosingElement())&&e.getSimpleName().contentEquals("setMaxY"))
                            ||(!legacy&&author.equals(e.getEnclosingElement())&&e.getSimpleName().contentEquals(HELPER)))
                            check(covered.contains(t));
                        else surrounding.add("call:"+signature(e)+":"+trees.getTypeMirror(getCurrentPath()));
                        return super.visitMethodInvocation(t,v);
                    }
                    @Override public Void visitNewClass(NewClassTree t,Void v){
                        surrounding.add("new:"+signature(fn(getCurrentPath())));
                        return super.visitNewClass(t,v);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                        var e=fn(getCurrentPath());
                        check(!box.equals(e.getEnclosingElement())||!e.getSimpleName().contentEquals("setMaxY"));
                        surrounding.add("reference:"+signature(e));return super.visitMemberReference(t,v);
                    }
                    @Override public Void visitMethod(MethodTree t,Void v){
                        var p=getCurrentPath();var e=fn(p);
                        if(!legacy&&author.equals(e.getEnclosingElement())&&e.getSimpleName().contentEquals(HELPER)){
                            check(!helper[0]&&span(t).equals(BODY));helper[0]=true;
                            var seen=new ArrayList<String>();
                            new TreePathScanner<Void,Void>(){
                                @Override public Void visitNewClass(NewClassTree x,Void q){
                                    check(ctor(getCurrentPath()));seen.add("new");
                                    return super.visitNewClass(x,q);
                                }
                                @Override public Void visitMemberSelect(MemberSelectTree s,Void q){
                                    var m=symbol(getCurrentPath());
                                    if(m!=null&&m.getKind()==ElementKind.FIELD){
                                        check(box.equals(m.getEnclosingElement())&&m.asType().getKind()==TypeKind.DOUBLE
                                            &&m.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.FINAL))
                                            &&!m.getModifiers().contains(Modifier.STATIC));
                                        seen.add(m.getSimpleName().toString());
                                    }
                                    return super.visitMemberSelect(s,q);
                                }
                            }.scan(child(p,t.getBody()),null);
                            check(seen.equals(List.of("new","minX","minY","minZ","maxX","maxZ")));
                            return null;
                        }
                        if(legacy&&e.getSimpleName().contentEquals("setMaxY")&&e.getEnclosingElement() instanceof TypeElement declaring){
                            for(var nativeMethod:box.getEnclosedElements())
                                if(nativeMethod instanceof ExecutableElement n&&n.getSimpleName().contentEquals("setMaxY"))
                                    check(!task.getElements().overrides(e,n,declaring));
                        }
                        surrounding.add("decl:"+signature(e));return super.visitMethod(t,v);
                    }
                }
                var scan=new Supported();scan.tables();scan.scan(unit,null);
                if(legacy){
                    int at=Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,top))-1;
                    check(at>0&&raw.charAt(at)=='}');
                    edits.add(new Edit(at,at,"","\n    "+BODY+"\n"));
                }else check(helper[0]);
            }
            check(!sites.isEmpty());
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
    private static void check(boolean v){if(!v)throw new IllegalArgumentException("Expected closed adjacent fresh stock collision tables");}
}
