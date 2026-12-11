package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Only exact stock lists whose stored tags are known strings; never the other-tag SNBT fallback. */
final class NativeNbtStringListJavacPair {
    private static final String OLD="net.minecraft.nbt.NBTTagList", NEW="net.minecraft.nbt.ListNBT";
    private static final String OLD_STRING="net.minecraft.nbt.NBTTagString", NEW_STRING="net.minecraft.nbt.StringNBT";
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}
    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy)throws Exception {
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
                throw new IllegalArgumentException("Stock NBT string-list attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var list=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD:NEW));
            var string=Objects.requireNonNull(task.getElements().getTypeElement(legacy?OLD_STRING:NEW_STRING));
            check(trees.getPath(list)==null&&trees.getPath(string)==null);
            var edits=new LinkedHashSet<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            var locals=new IdentityHashMap<Element,Tree>();
            var admitted=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            for(var unit:units)new TreePathScanner<Void,Void>() {
                Element sym(TreePath p){return trees.getElement(p);}
                int start(Tree t){return (int)trees.getSourcePositions().getStartPosition(unit,t);}
                int end(Tree t){return (int)trees.getSourcePositions().getEndPosition(unit,t);}
                String span(Tree t){int a=start(t),b=end(t);check(a>=0&&b>a&&b<=raw.length());return raw.substring(a,b);}
                void edit(Tree t,String replacement){if(legacy)edits.add(new Edit(start(t),end(t),span(t),replacement));}
                void nominal(TreePath p,TypeElement owner,boolean replace){
                    var n=p.getLeaf();check(owner.equals(sym(p)));admitted.add(n);
                    if(legacy&&replace){
                        String actual=span(n);
                        if(owner.equals(list)){check(Set.of(OLD,"NBTTagList").contains(actual));edit(n,NEW);}
                        else {check(Set.of(OLD_STRING,"NBTTagString").contains(actual));edit(n,NEW_STRING);}
                    }
                }
                Tree method(TreePath p){
                    for(var q=p.getParentPath();q!=null;q=q.getParentPath()){
                        if(q.getLeaf() instanceof ClassTree||q.getLeaf() instanceof LambdaExpressionTree)return null;
                        if(q.getLeaf() instanceof MethodTree)return q.getLeaf();
                    }
                    return null;
                }
                void stringTag(TreePath p){
                    var s=sym(p);check(s instanceof ExecutableElement);
                    var e=(ExecutableElement)s;check(string.equals(e.getEnclosingElement())&&e.getModifiers().contains(Modifier.PUBLIC)&&
                        e.getParameters().size()==1&&e.getParameters().get(0).asType().toString().equals("java.lang.String"));
                    ExpressionTree input;
                    if(legacy){
                        check(p.getLeaf() instanceof NewClassTree n&&n.getArguments().size()==1&&n.getEnclosingExpression()==null&&
                            n.getClassBody()==null&&n.getTypeArguments().isEmpty()&&e.getKind()==ElementKind.CONSTRUCTOR);
                        var n=(NewClassTree)p.getLeaf();nominal(child(p,n.getIdentifier()),string,false);input=n.getArguments().get(0);
                        String before=span(n);check(!before.contains("/*")&&!before.contains("//"));edit(n,NEW_STRING+".valueOf("+span(input)+")");
                    }else{
                        check(p.getLeaf() instanceof MethodInvocationTree n&&n.getArguments().size()==1&&n.getTypeArguments().isEmpty()&&
                            n.getMethodSelect() instanceof MemberSelectTree&&e.getModifiers().contains(Modifier.STATIC)&&
                            e.getSimpleName().contentEquals("valueOf")&&task.getTypes().isSameType(e.getReturnType(),string.asType()));
                        var n=(MethodInvocationTree)p.getLeaf();var sel=(MemberSelectTree)n.getMethodSelect();
                        nominal(child(child(p,sel),sel.getExpression()),string,false);input=n.getArguments().get(0);
                    }
                    check(input instanceof LiteralTree lit&&lit.getValue() instanceof String);
                    admitted.add(p.getLeaf());sites.add("literal:"+span(input));
                }
                void use(TreePath p){
                    var t=p.getLeaf();var e=sym(p);
                    if(list.equals(e)||string.equals(e)||locals.containsKey(e))check(admitted.contains(t));
                    if(locals.containsKey(e))check(locals.get(e)==method(p));
                }
                @Override public Void visitImport(ImportTree t,Void v){
                    var p=child(getCurrentPath(),t.getQualifiedIdentifier());var s=sym(p);
                    if(list.equals(s)||string.equals(s)){check(!t.isStatic());nominal(p,(TypeElement)s,true);}
                    return super.visitImport(t,v);
                }
                @Override public Void visitVariable(VariableTree t,Void v){
                    var p=getCurrentPath();var e=sym(p);
                    if(e!=null&&task.getTypes().isSameType(e.asType(),list.asType())){
                        check(e.getKind()==ElementKind.LOCAL_VARIABLE&&method(p)!=null&&t.getInitializer() instanceof NewClassTree);
                        var n=(NewClassTree)t.getInitializer();var np=child(p,n);var ctor=sym(np);
                        check(ctor instanceof ExecutableElement c&&list.equals(c.getEnclosingElement())&&
                            c.getParameters().isEmpty()&&c.getModifiers().contains(Modifier.PUBLIC)&&
                            n.getArguments().isEmpty()&&n.getTypeArguments().isEmpty()&&n.getEnclosingExpression()==null&&n.getClassBody()==null);
                        nominal(child(p,t.getType()),list,true);nominal(child(np,n.getIdentifier()),list,true);
                        admitted.add(n);locals.put(e,method(p));sites.add("empty stock list");
                    }
                    return super.visitVariable(t,v);
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void v){use(getCurrentPath());return super.visitIdentifier(t,v);}
                @Override public Void visitMemberSelect(MemberSelectTree t,Void v){use(getCurrentPath());return super.visitMemberSelect(t,v);}
                @Override public Void visitNewClass(NewClassTree t,Void v){
                    var e=sym(getCurrentPath());check(e!=null);
                    if(list.equals(e.getEnclosingElement())||string.equals(e.getEnclosingElement()))check(admitted.contains(t));
                    else surrounding.add("new:"+e.getEnclosingElement()+":"+e+":"+e.asType());
                    return super.visitNewClass(t,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                    var p=getCurrentPath();var resolved=sym(p);check(resolved instanceof ExecutableElement);
                    var e=(ExecutableElement)resolved;
                    if(string.equals(e.getEnclosingElement())){check(admitted.contains(t));return super.visitMethodInvocation(t,v);}
                    if(t.getMethodSelect() instanceof MemberSelectTree s){
                        var receiver=child(child(p,s),s.getExpression());
                        if(receiver.getLeaf() instanceof IdentifierTree&&locals.containsKey(sym(receiver))){
                            check(locals.get(sym(receiver))==method(receiver)&&t.getTypeArguments().isEmpty()&&
                                e.getModifiers().contains(Modifier.PUBLIC)&&!e.getModifiers().contains(Modifier.STATIC));
                            var n=e.getSimpleName().toString();String replacement;
                            var args=t.getArguments();var psize=e.getParameters().size();var kind=e.getReturnType().getKind();
                            if(n.equals(legacy?"appendTag":"add")){
                                check(args.size()==1&&psize==1&&p.getParentPath().getLeaf() instanceof ExpressionStatementTree st&&st.getExpression()==t);
                                if(legacy)check(list.equals(e.getEnclosingElement())&&kind==TypeKind.VOID&&
                                    e.getParameters().get(0).asType().toString().equals("net.minecraft.nbt.NBTBase"));
                                else{
                                    var signature=trees.getTypeMirror(child(p,s));check(signature instanceof ExecutableType);
                                    var types=(ExecutableType)signature;
                                    check(Set.of("java.util.AbstractList","net.minecraft.nbt.ListNBT","net.minecraft.nbt.CollectionNBT").contains(e.getEnclosingElement().toString())&&
                                        kind==TypeKind.BOOLEAN&&types.getParameterTypes().size()==1&&types.getParameterTypes().get(0).toString().equals("net.minecraft.nbt.INBT"));
                                }
                                stringTag(child(p,args.get(0)));replacement="add";
                            }else if(n.equals(legacy?"tagCount":"size")){
                                check(list.equals(e.getEnclosingElement())&&args.isEmpty()&&psize==0&&kind==TypeKind.INT);replacement="size";
                            }else {
                                check(list.equals(e.getEnclosingElement())&&n.equals(legacy?"getStringTagAt":"getString")&&
                                    args.size()==1&&psize==1&&e.getParameters().get(0).asType().getKind()==TypeKind.INT&&
                                    e.getReturnType().toString().equals("java.lang.String"));replacement="getString";
                            }
                            if(legacy){
                                int b=end(s);check(raw.substring(b-n.length(),b).equals(n));
                                edits.add(new Edit(b-n.length(),b,n,replacement));
                            }
                            admitted.add(receiver.getLeaf());sites.add(replacement);
                            return super.visitMethodInvocation(t,v);
                        }
                    }
                    check(!list.equals(e.getEnclosingElement()));
                    surrounding.add("call:"+e.getEnclosingElement()+":"+e+":"+e.asType());
                    return super.visitMethodInvocation(t,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                    var e=sym(getCurrentPath());check(e!=null&&!list.equals(e.getEnclosingElement())&&!string.equals(e.getEnclosingElement()));
                    surrounding.add("ref:"+e.getEnclosingElement()+":"+e+":"+e.asType());
                    return super.visitMemberReference(t,v);
                }
            }.scan(unit,null);
            check(sites.contains("getString"));
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,t);}
    private static void check(boolean truth){
        if(!truth)throw new IllegalArgumentException("NBT string consumer is not a provably stock owned homogeneous string list");
    }
}
