package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Closed three-int coordinate compounds, not packed BlockPos, arbitrary NBT, or world data. */
final class NbtPositionJavacPair {
    static final String UTILITY="net.minecraft.nbt.NBTUtil";
    private static final String POS="net.minecraft.util.math.BlockPos";
    record Edit(int start,int end,String original,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}

    static Proof inspect(List<Path> libraries,String file,String raw,boolean old) throws Exception {
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var notes=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(notes,Locale.ROOT,null)){
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,libraries);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var input=new SimpleJavaFileObject(new URI("string",null,"/"+file,null),JavaFileObject.Kind.SOURCE){
                @Override public CharSequence getCharContent(boolean ignore){return raw;}
            };
            var task=(JavacTask)compiler.getTask(null,fm,notes,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(input));
            var units=task.parse();
            task.analyze();
            for(var d:notes.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("NBT position caller attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            String compound=old?"net.minecraft.nbt.NBTTagCompound":"net.minecraft.nbt.CompoundNBT";
            String shortTag=old?"NBTTagCompound":"CompoundNBT";
            String read=old?"getPosFromTag":"readBlockPos",write=old?"createPosTag":"writeBlockPos";
            String set=old?"setTag":"put",get=old?"getCompoundTag":"getCompound";
            var tagOwner=Objects.requireNonNull(task.getElements().getTypeElement(compound));
            var api=Objects.requireNonNull(task.getElements().getTypeElement(UTILITY));
            var pos=Objects.requireNonNull(task.getElements().getTypeElement(POS));
            require(trees.getPath(tagOwner)==null && trees.getPath(api)==null && trees.getPath(pos)==null);
            var edits=new ArrayList<Edit>();
            var sites=new ArrayList<String>();
            var surrounding=new ArrayList<String>();
            var accepted=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            for(var unit:units)new TreePathScanner<Void,Void>() {
                private TreePath child(TreePath p,Tree n) { require(n!=null);return new TreePath(p,n); }
                private TreePath parent(TreePath p) { require(p.getParentPath()!=null);return p.getParentPath(); }
                private Element symbol(TreePath p) {return trees.getElement(p);}
                private boolean same(TreePath p,Element e) {return Objects.equals(symbol(p),e);}
                private boolean method(TreePath p,Element owner,String name,int n,boolean stat) {
                    return p.getLeaf() instanceof MethodInvocationTree t && t.getTypeArguments().isEmpty() &&
                        symbol(p) instanceof ExecutableElement e && e.getEnclosingElement().equals(owner) &&
                        e.getModifiers().contains(Modifier.PUBLIC) && e.getModifiers().contains(Modifier.STATIC)==stat &&
                        e.getSimpleName().contentEquals(name) && e.getParameters().size()==n && t.getArguments().size()==n;
                }
                private TreePath arg(TreePath p,int i) {
                    return child(p,((MethodInvocationTree)p.getLeaf()).getArguments().get(i));
                }
                private TreePath receiver(TreePath p) {
                    var call=(MethodInvocationTree)p.getLeaf();
                    require(call.getMethodSelect() instanceof MemberSelectTree);
                    var sel=(MemberSelectTree)call.getMethodSelect();
                    return child(child(p,sel),sel.getExpression());
                }
                private void edit(Tree t,String before,String after) {
                    if(!old)return;
                    int a=Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));
                    int b=Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));
                    require(a>=0 && b>a && b<=raw.length() && raw.substring(a,b).equals(before));
                    edits.add(new Edit(a,b,before,after));
                }
                private void rename(MethodInvocationTree t,String before,String after) {
                    if(!old)return;
                    int b=Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t.getMethodSelect()));
                    int a=b-before.length();
                    require(a>=0 && b>0 && b<=raw.length() && raw.substring(a,b).equals(before));
                    edits.add(new Edit(a,b,before,after));
                }
                private void qualifier(TreePath p) {
                    var q=receiver(p);
                    require(same(q,api)); // static expression qualifiers could have visible evaluation
                    accepted.add(q.getLeaf());
                }
                private void ensureTag(TreePath p) {
                    require(trees.getTypeMirror(p).toString().equals(compound));
                }
                private void ensurePos(TreePath p) {
                    require(task.getTypes().isAssignable(trees.getTypeMirror(p),pos.asType()));
                }
                private void checkCompoundDeclaration(TreePath path,VariableTree decl,VariableElement v) {
                    require(v.getKind()==ElementKind.LOCAL_VARIABLE && v.getModifiers().contains(Modifier.FINAL) &&
                        v.asType().toString().equals(compound) && same(child(path,decl.getType()),tagOwner));
                    require(decl.getInitializer() instanceof NewClassTree);
                    var ctor=(NewClassTree)decl.getInitializer();
                    require(ctor.getClassBody()==null && ctor.getArguments().isEmpty() &&
                        same(child(child(path,ctor),ctor.getIdentifier()),tagOwner));
                    ensureTag(child(path,ctor));
                }
                private void localReceiver(TreePath p) {
                    var instance=receiver(p);
                    require(instance.getLeaf() instanceof IdentifierTree && symbol(instance) instanceof VariableElement);
                    var v=(VariableElement)symbol(instance);
                    var original=trees.getPath(v);
                    require(original!=null && original.getLeaf() instanceof VariableTree);
                    checkCompoundDeclaration(original,(VariableTree)original.getLeaf(),v);
                    for(var at=parent(p);at!=null;at=at.getParentPath()) {
                        require(!(at.getLeaf() instanceof LambdaExpressionTree) && !(at.getLeaf() instanceof ClassTree));
                        if(at.getLeaf() instanceof BlockTree) {
                            require(at.getLeaf()==parent(original).getLeaf());
                            accepted.add(instance.getLeaf());
                            return;
                        }
                    }
                    require(false);
                }
                private void key(TreePath p) {
                    require(p.getLeaf() instanceof LiteralTree literal && literal.getValue() instanceof String);
                }
                @Override public Void visitImport(ImportTree t,Void v) {
                    var written=t.getQualifiedIdentifier().toString();
                    if(written.equals(compound)) {
                        require(!t.isStatic());
                        edit(t.getQualifiedIdentifier(),compound,"net.minecraft.nbt.CompoundNBT");
                    }
                    require(!t.isStatic() || !written.startsWith(UTILITY+"."));
                    return null;
                }
                @Override public Void visitVariable(VariableTree t,Void v) {
                    var p=getCurrentPath();var e=symbol(p);
                    if(e instanceof VariableElement ve && ve.asType().toString().equals(compound)){
                        checkCompoundDeclaration(p,t,ve);
                        accepted.add(t.getType());
                        edit(t.getType(),shortTag,"CompoundNBT");
                    }
                    return super.visitVariable(t,v);
                }
                @Override public Void visitNewClass(NewClassTree t,Void v) {
                    var p=getCurrentPath();var e=symbol(p);
                    require(e instanceof ExecutableElement);
                    if(e.getEnclosingElement().equals(tagOwner)){
                        var up=parent(p);
                        require(up.getLeaf() instanceof VariableTree d && d.getInitializer()==t && symbol(up) instanceof VariableElement);
                        checkCompoundDeclaration(up,(VariableTree)up.getLeaf(),(VariableElement)symbol(up));
                        accepted.add(t.getIdentifier());
                        edit(t.getIdentifier(),shortTag,"CompoundNBT");
                    } else surrounding.add("ctor:"+e.getEnclosingElement()+"#"+e+":"+trees.getTypeMirror(p));
                    return super.visitNewClass(t,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v) {
                    var p=getCurrentPath();var e=symbol(p);
                    require(e instanceof ExecutableElement);
                    if(method(p,api,read,1,true)){
                        qualifier(p);
                        var in=arg(p,0); ensureTag(in);
                        require(method(in,api,write,1,true) || method(in,tagOwner,get,1,false));
                        require(trees.getTypeMirror(p).toString().equals(POS));
                        rename(t,read,"readBlockPos");sites.add("read-coordinate");
                    } else if(method(p,api,write,1,true)){
                        qualifier(p);
                        var up=parent(p);ensureTag(p);ensurePos(arg(p,0));
                        require(method(up,api,read,1,true)&&arg(up,0).getLeaf()==t ||
                            method(up,tagOwner,set,2,false)&&arg(up,1).getLeaf()==t);
                        rename(t,write,"writeBlockPos");sites.add("write-coordinate");
                    } else if(method(p,tagOwner,set,2,false)){
                        require(parent(p).getLeaf() instanceof ExpressionStatementTree &&
                            method(arg(p,1),api,write,1,true));
                        localReceiver(p);key(arg(p,0));
                        rename(t,set,"put");sites.add("fresh-sibling-put");
                    } else if(method(p,tagOwner,get,1,false)){
                        require(method(parent(p),api,read,1,true) && arg(parent(p),0).getLeaf()==t);
                        localReceiver(p);key(arg(p,0));
                        rename(t,get,"getCompound");sites.add("fresh-sibling-get");
                    } else {
                        require(!e.getEnclosingElement().equals(tagOwner) && !e.getEnclosingElement().equals(api));
                        surrounding.add("call:"+e.getEnclosingElement()+"#"+e+":"+trees.getTypeMirror(p));
                    }
                    return super.visitMethodInvocation(t,v);
                }
                @Override public Void visitIdentifier(IdentifierTree n,Void v) {
                    var e=symbol(getCurrentPath());
                    if(e!=null&&(e.equals(tagOwner)||e.equals(api)||
                        e instanceof VariableElement && e.asType().toString().equals(compound)))
                        require(accepted.contains(n));
                    return super.visitIdentifier(n,v);
                }
                @Override public Void visitMemberSelect(MemberSelectTree n,Void v) {
                    var e=symbol(getCurrentPath());
                    if(e!=null&&(e.equals(tagOwner)||e.equals(api)||
                        e instanceof VariableElement && e.asType().toString().equals(compound)))
                        require(accepted.contains(n));
                    return super.visitMemberSelect(n,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree n,Void v) {
                    var e=symbol(getCurrentPath());
                    require(e instanceof ExecutableElement && !e.getEnclosingElement().equals(api) &&
                        !e.getEnclosingElement().equals(tagOwner));
                    surrounding.add("ref:"+e.getEnclosingElement()+"#"+e+":"+trees.getTypeMirror(getCurrentPath()));
                    return super.visitMemberReference(n,v);
                }
                @Override public Void visitLiteral(LiteralTree n,Void v) {
                    if(n.getValue() instanceof String s)
                        require(!Set.of(UTILITY,"getPosFromTag","createPosTag","net.minecraft.nbt.NBTTagCompound").contains(s));
                    return super.visitLiteral(n,v);
                }
            }.scan(unit,null);
            require(sites.contains("read-coordinate") && sites.contains("write-coordinate"));
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }

    private static void require(boolean ok) {
        if(!ok)throw new IllegalArgumentException("no exact closed three-key native position codec");
    }
}
