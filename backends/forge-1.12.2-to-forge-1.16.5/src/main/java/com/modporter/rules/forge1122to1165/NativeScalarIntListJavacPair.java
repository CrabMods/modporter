package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** A fresh homogeneous NBT integer list whose only observations are native scalar reads. */
final class NativeScalarIntListJavacPair {
    private static final String PREFIX="net.minecraft.nbt.";
    private static final String OLD_LIST=PREFIX+"NBTTagList", NEXT_LIST=PREFIX+"ListNBT";
    private static final String OLD_INT=PREFIX+"NBTTagInt", NEXT_INT=PREFIX+"IntNBT";

    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}

    static Proof inspect(List<Path> classpath,String filename,String input,boolean old)throws Exception {
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,classpath);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var source=new SimpleJavaFileObject(new URI("string",null,"/"+filename,null),JavaFileObject.Kind.SOURCE){
                @Override public CharSequence getCharContent(boolean ignored){return input;}
            };
            var task=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(source));
            var units=task.parse();task.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Legacy scalar integer list attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var list=Objects.requireNonNull(task.getElements().getTypeElement(old?OLD_LIST:NEXT_LIST));
            var integer=Objects.requireNonNull(task.getElements().getTypeElement(old?OLD_INT:NEXT_INT));
            for(var e:List.of(list,integer))check(trees.getPath(e)==null,"Source shadows pinned NBT owner");
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            var allowed=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var owned=new HashMap<Element,Element>();
            var read=new HashSet<Element>();
            for(var unit:units)new TreePathScanner<Void,Void>(){
                Element sym(TreePath p){return trees.getElement(p);}
                ExecutableElement fn(TreePath p){
                    var e=sym(p);check(e instanceof ExecutableElement,"Unresolved Java callable");return (ExecutableElement)e;
                }
                int start(Tree t){return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));}
                int end(Tree t){return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));}
                String span(Tree t){
                    int a=start(t),b=end(t);check(a>=0&&b>a&&b<=input.length(),"Unstable literal scalar integer list source span");
                    return input.substring(a,b);
                }
                void rewrite(Tree t,String dst){if(old)edits.add(new Edit(start(t),end(t),span(t),dst));}
                void replaceType(TreePath path,TypeElement exact,String newType){
                    check(exact.equals(sym(path)),"Wrong NBT type symbol");
                    var t=path.getLeaf();var or=span(t);
                    check(or.equals(exact.toString())||or.equals(exact.getSimpleName().toString()),"Unexpected NBT type spelling");
                    String dst=or.contains(".")?newType:newType.substring(newType.lastIndexOf('.')+1);
                    allowed.add(t);rewrite(t,dst);
                }
                boolean type(TreePath p,TypeElement type){
                    var e=trees.getTypeMirror(p);return e!=null&&task.getTypes().isSameType(e,type.asType());
                }
                boolean call(TreePath p,String declaring,String name,boolean stat,String... parameters){
                    if(!(p.getLeaf() instanceof MethodInvocationTree t))return false;
                    var e=fn(p);
                    if(!e.getEnclosingElement().toString().equals(declaring)||!e.getSimpleName().contentEquals(name)
                       ||e.getModifiers().contains(Modifier.STATIC)!=stat||!t.getTypeArguments().isEmpty()
                       ||t.getArguments().size()!=parameters.length||e.getParameters().size()!=parameters.length)return false;
                    for(int i=0;i<parameters.length;i++)
                        if(!parameters[i].equals(e.getParameters().get(i).asType().toString()))return false;
                    return true;
                }
                TreePath arg(TreePath p,int i){return child(p,((MethodInvocationTree)p.getLeaf()).getArguments().get(i));}
                TreePath receiver(TreePath p){
                    var s=((MethodInvocationTree)p.getLeaf()).getMethodSelect();
                    check(s instanceof MemberSelectTree,"Expected exact qualified list method");
                    return child(child(p,s),((MemberSelectTree)s).getExpression());
                }
                void nodeLocal(TreePath p,Element e){
                    check(p.getLeaf() instanceof IdentifierTree&&Objects.equals(sym(p),e),"Alias of fresh list is held");
                    allowed.add(p.getLeaf());
                }
                void memberRename(TreePath p,String newName){
                    if(!old)return;
                    var s=((MethodInvocationTree)p.getLeaf()).getMethodSelect();
                    var selector=(MemberSelectTree)s;
                    String oldName=selector.getIdentifier().toString();
                    int b=end(s);check(input.substring(b-oldName.length(),b).equals(oldName),"Unexpected NBT member spelling");
                    edits.add(new Edit(b-oldName.length(),b,oldName,newName));
                }
                VariableElement allocate(TreePath path,TypeElement owner,String newType){
                    check(path.getLeaf() instanceof VariableTree,"Requires fresh local NBT list");
                    var t=(VariableTree)path.getLeaf();var v=sym(path);
                    check(v instanceof VariableElement&&v.getKind()==ElementKind.LOCAL_VARIABLE
                            &&task.getTypes().isSameType(v.asType(),owner.asType())
                            &&t.getModifiers().getAnnotations().isEmpty(),"Unproved list declaration");
                    replaceType(child(path,t.getType()),owner,newType);
                    var init=child(path,t.getInitializer());
                    check(init.getLeaf() instanceof NewClassTree,"Borrowed list held");
                    var ctor=(NewClassTree)init.getLeaf();var e=fn(init);
                    check(e.getEnclosingElement().equals(owner)&&e.getParameters().isEmpty()
                          &&ctor.getArguments().isEmpty()&&ctor.getClassBody()==null&&ctor.getEnclosingExpression()==null&&type(init,owner),
                          "Custom list held");
                    allowed.add(ctor);replaceType(child(init,ctor.getIdentifier()),owner,newType);
                    return (VariableElement)v;
                }
                Element method(TreePath p){
                    for(var q=p;q!=null;q=q.getParentPath()){
                        if(q.getLeaf() instanceof MethodTree)return sym(q);
                        if(q.getLeaf() instanceof LambdaExpressionTree||q.getLeaf() instanceof ClassTree)return null;
                    }
                    return null;
                }
                @Override public Void visitImport(ImportTree t,Void v){
                    var id=t.getQualifiedIdentifier();
                    var name=id.toString();
                    if(old&&name.equals(OLD_LIST))rewrite(id,NEXT_LIST);
                    if(old&&name.equals(OLD_INT)){
                        check(!t.isStatic()&&span(t).equals("import "+OLD_INT+";"),"Unproved numeric tag import");
                        rewrite(t,"");
                    }
                    return null;
                }
                @Override public Void visitVariable(VariableTree t,Void v){
                    var p=getCurrentPath();var e=sym(p);
                    if(e!=null&&task.getTypes().isSameType(e.asType(),list.asType())){
                        var m=method(p);
                        check(m!=null&&p.getParentPath().getLeaf() instanceof BlockTree,"Only an owned fresh method-local list is supported");
                        owned.put(allocate(p,list,NEXT_LIST),m);
                    }
                    return super.visitVariable(t,v);
                }
                Element verifyReceiver(TreePath p){
                    var value=receiver(p);var e=sym(value);var m=method(p);
                    check(m!=null&&m.equals(owned.get(e)),"Non-owned list/escape/inherited operation");
                    nodeLocal(value,e);return e;
                }
                String indexShape(TreePath p){
                    var out=new StringBuilder(span(p.getLeaf()));var names=new ArrayList<Edit>();
                    int offset=start(p.getLeaf());
                    new TreePathScanner<Void,Void>(){
                        @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                            var q=getCurrentPath();
                            if(call(q,list.toString(),old?"tagCount":"size",false)){
                                var id=(MemberSelectTree)t.getMethodSelect();
                                var name=id.getIdentifier().toString();int b=end(id)-offset;
                                names.add(new Edit(b-name.length(),b,name,"size"));
                            }
                            return super.visitMethodInvocation(t,v);
                        }
                    }.scan(p,null);
                    names.sort(Comparator.comparingInt(Edit::start).reversed());
                    for(var e:names){
                        check(out.substring(e.start(),e.end()).equals(e.expected()),"Unexpected scalar index spelling");
                        out.replace(e.start(),e.end(),e.replacement());
                    }
                    return out.toString();
                }
                void append(TreePath p){
                    check(p.getParentPath().getLeaf() instanceof ExpressionStatementTree,"Used result of list append");
                    verifyReceiver(p);memberRename(p,"add");allowed.add(p.getLeaf());
                    var inner=arg(p,0);
                    TreePath value;
                    if(old){
                        check(inner.getLeaf() instanceof NewClassTree,"Unproved stock integer producer");
                        var ctor=(NewClassTree)inner.getLeaf();var e=fn(inner);
                        check(integer.equals(e.getEnclosingElement())&&e.getParameters().size()==1
                            &&e.getParameters().get(0).asType().toString().equals("int")&&ctor.getArguments().size()==1
                            &&ctor.getClassBody()==null&&ctor.getEnclosingExpression()==null&&ctor.getTypeArguments().isEmpty(),
                            "Non-native int tag constructor");
                        var id=child(inner,ctor.getIdentifier());
                        check(integer.equals(sym(id))&&Set.of(OLD_INT,"NBTTagInt").contains(span(id.getLeaf())),"Unproved integer owner");
                        check(!span(ctor).contains("/*")&&!span(ctor).contains("//"),"Preserve integer tag constructor comments");
                        allowed.add(id.getLeaf());
                        value=child(inner,ctor.getArguments().get(0));
                        rewrite(ctor,NEXT_INT+".valueOf("+span(value.getLeaf())+")");
                    }else{
                        check(call(inner,NEXT_INT,"valueOf",true,"int")&&integer.equals(sym(receiver(inner)))&&type(inner,integer),
                            "Unproved target stock NBT int factory");
                        allowed.add(receiver(inner).getLeaf());
                        value=arg(inner,0);
                    }
                    allowed.add(inner.getLeaf());sites.add("append:"+span(value.getLeaf()));
                }
                @Override public Void visitMethod(MethodTree t,Void v){
                    var p=getCurrentPath();var e=fn(p);
                    surrounding.add("decl:"+e.getEnclosingElement()+"#"+e+":"+e.getReturnType());
                    return super.visitMethod(t,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void ignored){
                    var p=getCurrentPath();var e=fn(p);var owner=e.getEnclosingElement();
                    if(old&&call(p,list.toString(),"appendTag",false,PREFIX+"NBTBase")
                        || !old&&t.getArguments().size()==1&&t.getTypeArguments().isEmpty()
                            &&owner.toString().equals("java.util.AbstractList")&&e.getSimpleName().contentEquals("add")
                            &&e.getParameters().size()==1&&e.getReturnType().toString().equals("boolean")
                            &&!e.getModifiers().contains(Modifier.STATIC)&&t.getMethodSelect() instanceof MemberSelectTree
                            &&type(receiver(p),list)){
                        append(p);
                    }else if(call(p,list.toString(),old?"getIntAt":"getInt",false,"int")){
                        check(e.getReturnType().toString().equals("int"),"Unexpected scalar result type");
                        read.add(verifyReceiver(p));memberRename(p,"getInt");sites.add("getInt:"+indexShape(arg(p,0)));
                    }else if(call(p,list.toString(),old?"tagCount":"size",false)){
                        check(e.getReturnType().toString().equals("int"),"Unexpected size result type");
                        verifyReceiver(p);memberRename(p,"size");sites.add("size");
                    }else if(!allowed.contains(t)){
                        check(!Set.of(list,integer).contains(owner),"Unproved list operation or numeric factory");
                        String wrapper=owner.toString();
                        if(wrapper.equals(old?"net.minecraft.util.math.Vec3i":"net.minecraft.util.math.vector.Vector3i")
                            &&Set.of("getX","getY","getZ").contains(e.getSimpleName().toString())
                            &&e.getParameters().isEmpty()&&e.getReturnType().toString().equals("int")
                            &&!e.getModifiers().contains(Modifier.STATIC)&&t.getMethodSelect() instanceof MemberSelectTree
                            &&trees.getTypeMirror(receiver(p)).toString().equals("net.minecraft.util.math.BlockPos")){
                            check(trees.getPath(owner)==null,"Shadowed position getter");
                            wrapper="native BlockPos XYZ accessor";
                        }
                        surrounding.add("call:"+wrapper+"#"+e+":"+e.getReturnType()+":"+trees.getTypeMirror(p));
                    }
                    return super.visitMethodInvocation(t,ignored);
                }
                @Override public Void visitNewClass(NewClassTree t,Void ignored){
                    var e=fn(getCurrentPath());var owner=e.getEnclosingElement();
                    if(!allowed.contains(t)){
                        check(!Set.of(list,integer).contains(owner),"Unowned NBT node or reference escape");
                        surrounding.add("new:"+owner+"#"+e);
                    }
                    return super.visitNewClass(t,ignored);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void ignored){
                    var e=fn(getCurrentPath());
                    check(!Set.of(list,integer).contains(e.getEnclosingElement()),"Unproved list method reference");
                    surrounding.add("ref:"+e.getEnclosingElement()+"#"+e);return super.visitMemberReference(t,ignored);
                }
                void checkUse(Tree t){
                    var x=sym(getCurrentPath());
                    if(x!=null&&(Set.of(list,integer).contains(x)||x instanceof VariableElement v&&
                         Set.of(list.toString(),integer.toString()).contains(v.asType().toString())))
                        check(allowed.contains(t),"NBT object escapes the owned scalar list scope");
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void ignored){checkUse(t);return super.visitIdentifier(t,ignored);}
                @Override public Void visitMemberSelect(MemberSelectTree t,Void ignored){checkUse(t);return super.visitMemberSelect(t,ignored);}
            }.scan(unit,null);
            check(!owned.isEmpty()&&read.equals(owned.keySet()),"No closed scalar integer read for every owned list");
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){check(t!=null,"Missing list source node");return new TreePath(p,t);}
    private static void check(boolean ok,String msg){if(!ok)throw new IllegalArgumentException(msg);}
}
