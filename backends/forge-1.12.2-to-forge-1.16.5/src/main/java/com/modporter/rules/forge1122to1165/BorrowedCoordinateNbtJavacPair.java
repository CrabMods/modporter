package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Borrowed read only: never replace ItemStack.setTagCompound, attach a tag, or mutate an alias. */
final class BorrowedCoordinateNbtJavacPair {
    private static final String STACK="net.minecraft.item.ItemStack";
    private static final String UTIL="net.minecraft.nbt.NBTUtil";
    private static final String POS="net.minecraft.util.math.BlockPos";
    private static final String CONSTANTS="net.minecraftforge.common.util.Constants.NBT";
    record Edit(int start,int end,String original,String replacement) {}
    record Site(String enclosing,String name,String tagKey) {}
    record Proof(List<Edit> edits,List<Site> sites,List<String> unchanged) {}

    static Proof inspect(List<Path> classpath,String file,String image,boolean old) throws Exception {
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,null)) {
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,classpath);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var input=new SimpleJavaFileObject(new URI("string",null,"/"+file,null),JavaFileObject.Kind.SOURCE) {
                @Override public CharSequence getCharContent(boolean ignored){return image;}
            };
            var task=(JavacTask)compiler.getTask(null,fm,diagnostics,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(input));
            var units=task.parse();
            task.analyze();
            for(var d:diagnostics.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("borrowed native coordinate attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            String tagName=old?"net.minecraft.nbt.NBTTagCompound":"net.minecraft.nbt.CompoundNBT";
            String tagShort=old?"NBTTagCompound":"CompoundNBT";
            String readStack=old?"getTagCompound":"getTag";
            String hasTag=old?"hasKey":"contains";
            String readTag=old?"getCompoundTag":"getCompound";
            String readPos=old?"getPosFromTag":"readBlockPos";
            var tag=task.getElements().getTypeElement(tagName);
            var stack=task.getElements().getTypeElement(STACK);
            var nbt=task.getElements().getTypeElement(UTIL);
            var pos=task.getElements().getTypeElement(POS);
            for(var owner:List.of(tag,stack,nbt,pos)) require(trees.getPath(owner)==null);
            var edits=new ArrayList<Edit>();
            var sites=new ArrayList<Site>();
            var unchanged=new ArrayList<String>();
            var permitted=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            for(var unit:units) new TreePathScanner<Void,Void>() {
                private void edit(Tree t,String from,String to) {
                    if(!old)return;
                    int a=Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));
                    int b=Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));
                    add(a,b,from,to);
                }
                private void add(int a,int b,String from,String to) {
                    require(a>=0 && b>a && b<=image.length() && image.substring(a,b).equals(from));
                    edits.add(new Edit(a,b,from,to));
                }
                private void rename(TreePath call,String from,String to) {
                    if(!old)return;
                    var node=shape(call,MethodInvocationTree.class);
                    int b=Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,node.getMethodSelect()));
                    add(b-from.length(),b,from,to);
                }
                private ExecutableElement nativeCall(TreePath p,TypeElement owner,String name,boolean stat,String returnFqn,String... args) {
                    var invocation=shape(p,MethodInvocationTree.class);
                    var element=trees.getElement(p);
                    require(element instanceof ExecutableElement);
                    var e=(ExecutableElement)element;
                    require(e.getEnclosingElement().equals(owner) && e.getSimpleName().contentEquals(name) &&
                        e.getModifiers().contains(Modifier.PUBLIC) && e.getModifiers().contains(Modifier.STATIC)==stat &&
                        e.getReturnType().toString().equals(returnFqn) && invocation.getTypeArguments().isEmpty() &&
                        e.getParameters().size()==args.length && invocation.getArguments().size()==args.length);
                    for(int i=0;i<args.length;i++) require(e.getParameters().get(i).asType().toString().equals(args[i]));
                    permitted.add(p.getLeaf());
                    return e;
                }
                private TreePath receiver(TreePath p) {
                    var sel=child(p,shape(p,MethodInvocationTree.class).getMethodSelect());
                    return child(sel,shape(sel,MemberSelectTree.class).getExpression());
                }
                private TreePath arg(TreePath p,int i) {
                    return child(p,shape(p,MethodInvocationTree.class).getArguments().get(i));
                }
                private String key(TreePath p) {
                    var token=shape(p,LiteralTree.class).getValue();
                    require(token instanceof String);
                    return (String)token;
                }
                private void typeTen(TreePath assertion) {
                    var p=unparen(assertion);
                    if(p.getLeaf() instanceof LiteralTree lit) {require(Integer.valueOf(10).equals(lit.getValue()));return;}
                    var s=shape(p,MemberSelectTree.class);
                    var e=trees.getElement(p);
                    require(e instanceof VariableElement v && Integer.valueOf(10).equals(v.getConstantValue()) &&
                        e.getEnclosingElement().toString().equals(CONSTANTS) && e.getSimpleName().contentEquals("TAG_COMPOUND") &&
                        e.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.FINAL,Modifier.PUBLIC)) &&
                        trees.getPath(e.getEnclosingElement())==null &&
                        Objects.equals(trees.getElement(child(p,s.getExpression())),e.getEnclosingElement()));
                }
                private void closedLocal(TreePath p,VariableElement local) {
                    require(p.getLeaf() instanceof IdentifierTree && Objects.equals(trees.getElement(p),local));
                    permitted.add(p.getLeaf());
                }
                private TreePath returned(TreePath p) {
                    if(p.getLeaf() instanceof BlockTree b) {require(b.getStatements().size()==1);p=child(p,b.getStatements().get(0));}
                    return child(p,shape(p,ReturnTree.class).getExpression());
                }
                @Override public Void visitImport(ImportTree t,Void v) {
                    var n=t.getQualifiedIdentifier().toString();
                    if(n.equals(tagName)) {
                        require(!t.isStatic());
                        edit(t.getQualifiedIdentifier(),tagName,"net.minecraft.nbt.CompoundNBT");
                    }
                    require(!t.isStatic() || !n.startsWith(UTIL+"."));
                    return null;
                }
                @Override public Void visitMethod(MethodTree t,Void v) {
                    var p=getCurrentPath();var e=trees.getElement(p);
                    if(t.getBody()!=null && e instanceof ExecutableElement &&
                        ((ExecutableElement)e).getReturnType().toString().equals(POS) &&
                        t.getBody().getStatements().size()==3 && t.getBody().getStatements().get(0) instanceof VariableTree first &&
                        first.getInitializer() instanceof MethodInvocationTree) {
                        var body=child(p,t.getBody());
                        var init=child(child(body,first),first.getInitializer());
                        var opening=trees.getElement(init);
                        if(opening instanceof ExecutableElement bound && bound.getEnclosingElement().equals(stack) &&
                            bound.getSimpleName().contentEquals(readStack)) {
                            var local=trees.getElement(child(body,first));
                            require(local instanceof VariableElement && local.getKind()==ElementKind.LOCAL_VARIABLE && local.asType().toString().equals(tagName));
                            var type=child(child(body,first),first.getType());
                            require(Objects.equals(trees.getElement(type),tag));
                            permitted.add(type.getLeaf()); edit(type.getLeaf(),tagShort,"CompoundNBT");
                            nativeCall(init,stack,readStack,false,tagName);
                            var receiver=receiver(init);
                            var param=trees.getElement(receiver);
                            require(receiver.getLeaf() instanceof IdentifierTree && param instanceof VariableElement &&
                                param.getKind()==ElementKind.PARAMETER && param.getEnclosingElement().equals(e) && param.asType().toString().equals(STACK));
                            rename(init,readStack,"getTag");

                            var guard=child(body,t.getBody().getStatements().get(1));var ifNode=shape(guard,IfTree.class);
                            require(ifNode.getElseStatement()==null && returned(child(guard,ifNode.getThenStatement())).getLeaf().getKind()==Tree.Kind.NULL_LITERAL);
                            var cond=unparen(child(guard,ifNode.getCondition()));var or=shape(cond,BinaryTree.class);
                            require(or.getKind()==Tree.Kind.CONDITIONAL_OR);
                            var left=unparen(child(cond,or.getLeftOperand()));var eq=shape(left,BinaryTree.class);
                            require(eq.getKind()==Tree.Kind.EQUAL_TO && unparen(child(left,eq.getRightOperand())).getLeaf().getKind()==Tree.Kind.NULL_LITERAL);
                            closedLocal(unparen(child(left,eq.getLeftOperand())),(VariableElement)local);
                            var right=unparen(child(cond,or.getRightOperand()));var neg=shape(right,UnaryTree.class);
                            require(neg.getKind()==Tree.Kind.LOGICAL_COMPLEMENT);
                            var exists=unparen(child(right,neg.getExpression()));
                            nativeCall(exists,tag,hasTag,false,"boolean","java.lang.String","int");
                            closedLocal(receiver(exists),(VariableElement)local);
                            String guardKey=key(arg(exists,0));typeTen(arg(exists,1));
                            rename(exists,hasTag,"contains");

                            var result=returned(child(body,t.getBody().getStatements().get(2)));
                            nativeCall(result,nbt,readPos,true,POS,tagName);
                            var qualifier=receiver(result);require(Objects.equals(trees.getElement(qualifier),nbt));
                            permitted.add(qualifier.getLeaf());
                            rename(result,readPos,"readBlockPos");
                            var stored=arg(result,0);
                            nativeCall(stored,tag,readTag,false,tagName,"java.lang.String");
                            require(key(arg(stored,0)).equals(guardKey));
                            closedLocal(receiver(stored),(VariableElement)local);
                            rename(stored,readTag,"getCompound");
                            sites.add(new Site(e.getEnclosingElement().toString(),e.getSimpleName().toString(),guardKey));
                        }
                    }
                    return super.visitMethod(t,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree n,Void v) {
                    var p=getCurrentPath();var e=trees.getElement(p);
                    require(e instanceof ExecutableElement);
                    if(permitted.contains(n))return super.visitMethodInvocation(n,v);
                    var owner=e.getEnclosingElement();
                    require(!owner.equals(tag) && !owner.equals(nbt) && !(owner.equals(stack) &&
                        Set.of("getTagCompound","getTag","setTagCompound","setTag","getOrCreateTag").contains(e.getSimpleName().toString())));
                    unchanged.add("call:"+owner+"#"+e+":"+trees.getTypeMirror(p));
                    return super.visitMethodInvocation(n,v);
                }
                @Override public Void visitNewClass(NewClassTree n,Void v) {
                    var e=trees.getElement(getCurrentPath());
                    require(e instanceof ExecutableElement && !e.getEnclosingElement().equals(tag));
                    unchanged.add("ctor:"+e.getEnclosingElement()+"#"+e+":"+trees.getTypeMirror(getCurrentPath()));
                    return super.visitNewClass(n,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree n,Void v) {
                    var e=trees.getElement(getCurrentPath());
                    require(e instanceof ExecutableElement && !Set.of(nbt,tag,stack).contains(e.getEnclosingElement()));
                    unchanged.add("ref:"+e.getEnclosingElement()+"#"+e+":"+trees.getTypeMirror(getCurrentPath()));
                    return super.visitMemberReference(n,v);
                }
                private void checkOwnerUse(Tree n) {
                    var e=trees.getElement(getCurrentPath());
                    if(e!=null&&(e.equals(nbt)||e.equals(tag)||e instanceof VariableElement ve && ve.asType().toString().equals(tagName)))
                        require(permitted.contains(n));
                }
                @Override public Void visitIdentifier(IdentifierTree n,Void v) {checkOwnerUse(n);return super.visitIdentifier(n,v);}
                @Override public Void visitMemberSelect(MemberSelectTree n,Void v) {checkOwnerUse(n);return super.visitMemberSelect(n,v);}
                @Override public Void visitLiteral(LiteralTree n,Void v) {
                    if(n.getValue() instanceof String s)
                        require(!Set.of(UTIL,"getTagCompound","getPosFromTag","net.minecraft.nbt.NBTTagCompound").contains(s));
                    return super.visitLiteral(n,v);
                }
            }.scan(unit,null);
            require(!sites.isEmpty());
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(unchanged));
        }
    }

    private static TreePath child(TreePath p,Tree t) { require(t!=null);return new TreePath(p,t); }
    private static TreePath unparen(TreePath p) {
        while(p.getLeaf() instanceof ParenthesizedTree n)p=child(p,n.getExpression());
        return p;
    }
    private static <T extends Tree>T shape(TreePath p,Class<T> kind) {require(kind.isInstance(p.getLeaf()));return kind.cast(p.getLeaf());}
    private static void require(boolean v) {
        if(!v)throw new IllegalArgumentException("no closed borrowed ItemStack coordinate read");
    }
}
