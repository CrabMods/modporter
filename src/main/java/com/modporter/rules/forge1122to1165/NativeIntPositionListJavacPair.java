package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Exact source-closed three-integer list construction and coordinate read; no codec format change. */
final class NativeIntPositionListJavacPair {
    private static final String POS="net.minecraft.util.math.BlockPos";
    private static final String OLD_LIST="net.minecraft.nbt.NBTTagList", NEW_LIST="net.minecraft.nbt.ListNBT";
    private static final String OLD_INT="net.minecraft.nbt.NBTTagInt", NEW_INT="net.minecraft.nbt.IntNBT";
    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}

    static Proof inspect(List<Path> libs,String filename,String raw,boolean legacy) throws Exception {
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
                throw new IllegalArgumentException("integer-list coordinate attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            String listName=legacy?OLD_LIST:NEW_LIST, intName=legacy?OLD_INT:NEW_INT;
            var list=Objects.requireNonNull(task.getElements().getTypeElement(listName));
            var number=Objects.requireNonNull(task.getElements().getTypeElement(intName));
            var position=Objects.requireNonNull(task.getElements().getTypeElement(POS));
            var absList=Objects.requireNonNull(task.getElements().getTypeElement("java.util.AbstractList"));
            check(trees.getPath(list)==null&&trees.getPath(number)==null&&trees.getPath(position)==null&&trees.getPath(absList)==null);
            var admitted=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var bindings=new ArrayList<String>();
            var locals=Collections.newSetFromMap(new IdentityHashMap<Element,Boolean>());
            for(var unit:units)new TreePathScanner<Void,Void>() {
                Element symbol(TreePath p){return trees.getElement(p);}
                boolean is(TreePath p,Element e){return e.equals(symbol(p));}
                ExecutableElement executable(TreePath p){
                    var e=symbol(p);check(e instanceof ExecutableElement);return (ExecutableElement)e;
                }
                boolean primitiveInts(ExecutableElement e,int n) {
                    return e.getParameters().size()==n&&e.getParameters().stream().allMatch(x->x.asType().getKind()==TypeKind.INT);
                }
                int start(Tree t){return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));}
                int end(Tree t){return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));}
                void edit(int a,int b,String from,String to){
                    if(!legacy)return;
                    check(a>=0&&a<b&&b<=raw.length()&&raw.substring(a,b).equals(from));
                    edits.add(new Edit(a,b,from,to));
                }
                void type(Tree t,String before,String after){
                    admitted.add(t);
                    if(!legacy)return;
                    var name=t.toString();
                    check(name.equals(before)||name.equals("net.minecraft.nbt."+before));
                    edit(end(t)-before.length(),end(t),before,after);
                }
                TreePath selected(TreePath p) {
                    return child(p,shape(p,MethodInvocationTree.class).getMethodSelect());
                }
                TreePath receiver(TreePath p) {
                    var selected=selected(p);
                    return child(selected,shape(selected,MemberSelectTree.class).getExpression());
                }
                MethodInvocationTree call(TreePath p,int n){
                    var t=shape(p,MethodInvocationTree.class);
                    check(t.getTypeArguments().isEmpty()&&t.getArguments().size()==n);
                    return t;
                }
                TreePath arg(TreePath p,MethodInvocationTree t,int n){return child(p,t.getArguments().get(n));}
                void rename(TreePath p,String before,String after){
                    if(!legacy)return;
                    int e=end(selected(p).getLeaf());
                    edit(e-before.length(),e,before,after);
                }
                void append(TreePath p,Element local){
                    var c=call(p,1);
                    var e=executable(p);
                    var r=receiver(p);
                    check(is(r,local)&&r.getLeaf() instanceof IdentifierTree&&e.getModifiers().contains(Modifier.PUBLIC)&&
                        !e.getModifiers().contains(Modifier.STATIC)&&e.getSimpleName().contentEquals(legacy?"appendTag":"add")&&
                        e.getEnclosingElement().equals(legacy?list:absList)&&e.getParameters().size()==1&&
                        e.getParameters().get(0).asType().toString().equals(legacy?"net.minecraft.nbt.NBTBase":"E")&&
                        e.getReturnType().getKind()==(legacy?TypeKind.VOID:TypeKind.BOOLEAN));
                    admitted.add(c);admitted.add(r.getLeaf());
                    rename(p,"appendTag","add");
                    var val=arg(p,c,0);var v=executable(val);
                    check(v.getEnclosingElement().equals(number)&&primitiveInts(v,1)&&v.getModifiers().contains(Modifier.PUBLIC));
                    if(legacy) {
                        var n=shape(val,NewClassTree.class);
                        var identifier=child(val,n.getIdentifier());
                        check(n.getClassBody()==null&&n.getEnclosingExpression()==null&&n.getTypeArguments().isEmpty()&&is(identifier,number));
                        String before=n.getIdentifier().toString();
                        check(before.equals("NBTTagInt")||before.equals(OLD_INT));
                        String after=before.equals(OLD_INT)?NEW_INT:"IntNBT";
                        edit(start(n),end(n.getIdentifier()),"new "+before,after+".valueOf");
                        admitted.add(n.getIdentifier());
                    } else {
                        call(val,1);
                        var owner=receiver(val);
                        check(is(owner,number)&&v.getModifiers().contains(Modifier.STATIC)&&v.getSimpleName().contentEquals("valueOf")&&
                            v.getReturnType().toString().equals(intName));
                        admitted.add(owner.getLeaf());
                    }
                    admitted.add(val.getLeaf());
                }
                void coordinate(TreePath p,Element local,int index){
                    var c=call(p,1);
                    var method=executable(p);
                    var receiver=receiver(p);
                    check(is(receiver,local)&&receiver.getLeaf() instanceof IdentifierTree&&
                        method.getEnclosingElement().equals(list)&&method.getModifiers().contains(Modifier.PUBLIC)&&
                        !method.getModifiers().contains(Modifier.STATIC)&&primitiveInts(method,1)&&
                        method.getSimpleName().contentEquals(legacy?"getIntAt":"getInt")&&method.getReturnType().getKind()==TypeKind.INT);
                    var i=shape(arg(p,c,0),LiteralTree.class);
                    check(Integer.valueOf(index).equals(i.getValue())&&raw.substring(start(i),end(i)).equals(Integer.toString(index)));
                    admitted.add(receiver.getLeaf());admitted.add(c);
                    rename(p,"getIntAt","getInt");
                }
                @Override public Void visitMethod(MethodTree t,Void v){
                    if(t.getBody()==null)return super.visitMethod(t,v);
                    var st=t.getBody().getStatements();if(st.isEmpty())return super.visitMethod(t,v);
                    var path=child(getCurrentPath(),t.getBody());
                    if(st.get(0) instanceof VariableTree var && symbol(child(path,var)) instanceof VariableElement vo &&
                        vo.asType().toString().equals(listName)) {
                        check(st.size()==5&&vo.getKind()==ElementKind.LOCAL_VARIABLE&&
                            executable(getCurrentPath()).getReturnType().toString().equals(POS));
                        var decl=child(path,var);var declared=child(decl,var.getType());
                        check(is(declared,list));
                        type(declared.getLeaf(),"NBTTagList","ListNBT");
                        var init=child(decl,var.getInitializer());var newList=shape(init,NewClassTree.class);var ctor=executable(init);
                        check(ctor.getEnclosingElement().equals(list)&&primitiveInts(ctor,0)&&newList.getClassBody()==null&&
                            newList.getEnclosingExpression()==null&&newList.getTypeArguments().isEmpty()&&is(child(init,newList.getIdentifier()),list));
                        type(newList.getIdentifier(),"NBTTagList","ListNBT");admitted.add(newList);locals.add(vo);
                        for(int i=1;i<=3;i++){
                            var stmt=child(path,st.get(i));append(child(stmt,shape(stmt,ExpressionStatementTree.class).getExpression()),vo);
                        }
                        var ret=child(path,st.get(4));var pos=child(ret,shape(ret,ReturnTree.class).getExpression());
                        var make=shape(pos,NewClassTree.class);var pc=executable(pos);
                        check(pc.getEnclosingElement().equals(position)&&primitiveInts(pc,3)&&make.getClassBody()==null&&
                            make.getEnclosingExpression()==null&&make.getArguments().size()==3&&make.getTypeArguments().isEmpty());
                        for(int axis=0;axis<3;axis++)coordinate(child(pos,make.getArguments().get(axis)),vo,axis);
                        sites.add("ordered local TAG_List(TAG_Int) x,y,z");
                    }
                    return super.visitMethod(t,v);
                }
                @Override public Void visitImport(ImportTree t,Void v){
                    var q=child(getCurrentPath(),t.getQualifiedIdentifier());
                    var n=q.getLeaf().toString();
                    if(n.equals(listName)||n.equals(intName)){
                        check(!t.isStatic());
                        if(n.equals(listName))type(q.getLeaf(),"NBTTagList","ListNBT");
                        else type(q.getLeaf(),"NBTTagInt","IntNBT");
                    }
                    return super.visitImport(t,v);
                }
                void reference(Tree t){
                    var e=symbol(getCurrentPath());
                    if(list.equals(e)||number.equals(e)||locals.contains(e))check(admitted.contains(t));
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void v){reference(t);return super.visitIdentifier(t,v);}
                @Override public Void visitMemberSelect(MemberSelectTree t,Void v){reference(t);return super.visitMemberSelect(t,v);}
                @Override public Void visitNewClass(NewClassTree t,Void v){
                    var e=executable(getCurrentPath());
                    if(!admitted.contains(t)){check(!list.equals(e.getEnclosingElement())&&!number.equals(e.getEnclosingElement()));bindings.add("new:"+e.getEnclosingElement()+":"+e);}
                    return super.visitNewClass(t,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v){
                    var e=executable(getCurrentPath());
                    if(!admitted.contains(t)){check(!list.equals(e.getEnclosingElement())&&!number.equals(e.getEnclosingElement()));bindings.add("call:"+e.getEnclosingElement()+":"+e+":"+e.getReturnType());}
                    return super.visitMethodInvocation(t,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree t,Void v){
                    var e=executable(getCurrentPath());check(!list.equals(e.getEnclosingElement())&&!number.equals(e.getEnclosingElement()));
                    bindings.add("reference:"+e.getEnclosingElement()+":"+e);
                    return super.visitMemberReference(t,v);
                }
                @Override public Void visitLiteral(LiteralTree t,Void v){
                    if(t.getValue() instanceof String x)
                        check(!Set.of(OLD_LIST,OLD_INT,"NBTTagList","NBTTagInt").contains(x));
                    return super.visitLiteral(t,v);
                }
            }.scan(unit,null);
            check(!sites.isEmpty());
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(bindings));
        }
    }
    private static <T> T shape(TreePath p,Class<T> type){check(type.isInstance(p.getLeaf()));return type.cast(p.getLeaf());}
    private static TreePath child(TreePath p,Tree t){check(t!=null);return new TreePath(p,t);}
    private static void check(boolean valid) {
        if(!valid)throw new IllegalArgumentException("No closed ordered three-integer native position-list codec");
    }
}
