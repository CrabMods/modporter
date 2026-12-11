package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** This contract is specific to original mutable iteration; it does not duplicate the immutable box rule. */
final class NativeMutableBoxJavacPair {
    private static final String POS="net.minecraft.util.math.BlockPos";
    private static final String MUTABLE=POS+".Mutable";
    private static final String OLD_AXES="net.minecraft.util.math.Vec3i", NEW_AXES="net.minecraft.util.math.vector.Vector3i";
    private static final String OLD="getAllInBoxMutable", HELPER="modporter$legacyMutableBox";
    private static final String BASE_ITER="java.lang.Iterable<"+POS+">";
    private static final String ENDPOINTS="""
        private static java.lang.Iterable<net.minecraft.util.math.BlockPos> modporter$legacyMutableBox(net.minecraft.util.math.BlockPos a, net.minecraft.util.math.BlockPos b) {
            return modporter$legacyMutableBox(java.lang.Math.min(a.getX(), b.getX()), java.lang.Math.min(a.getY(), b.getY()), java.lang.Math.min(a.getZ(), b.getZ()),
                    java.lang.Math.max(a.getX(), b.getX()), java.lang.Math.max(a.getY(), b.getY()), java.lang.Math.max(a.getZ(), b.getZ()));
        }""";
    private static final String STEPS="""
        private static java.lang.Iterable<net.minecraft.util.math.BlockPos> modporter$legacyMutableBox(int x, int y, int z, int endX, int endY, int endZ) {
            return () -> new java.util.Iterator<net.minecraft.util.math.BlockPos>() {
                private net.minecraft.util.math.BlockPos.Mutable current;
                private int state;
                public boolean hasNext() {
                    if (state == 1) return true;
                    if (state == 2) return false;
                    if (state == 3) throw new java.lang.IllegalStateException();
                    state = 3;
                    if (current == null) current = new net.minecraft.util.math.BlockPos.Mutable(x, y, z);
                    else {
                        int a = current.getX(), b = current.getY(), c = current.getZ();
                        if (a == endX && b == endY && c == endZ) { state = 2; return false; }
                        if (a < endX) current.setPos(a + 1, b, c);
                        else if (b < endY) current.setPos(x, b + 1, c);
                        else if (c < endZ) current.setPos(x, y, c + 1);
                    }
                    state = 1;
                    return true;
                }
                public net.minecraft.util.math.BlockPos next() {
                    if (!hasNext()) throw new java.util.NoSuchElementException();
                    state = 0;
                    return current;
                }
            };
        }""";

    record Edit(int start,int end,String expected,String replacement) {}
    record Proof(List<Edit> edits,List<String> sites,List<String> surrounding) {}
    static Proof inspect(List<Path> cp,String file,String raw,boolean source)throws Exception {
        check(!source||!raw.contains(HELPER),"Compatibility cursor helper name already present");
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var notes=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(notes,Locale.ROOT,null)) {
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,cp);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var input=new SimpleJavaFileObject(new URI("string",null,"/"+file,null),JavaFileObject.Kind.SOURCE) {
                @Override public CharSequence getCharContent(boolean ignored){return raw;}
            };
            var task=(JavacTask)compiler.getTask(null,fm,notes,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(input));
            var units=task.parse();task.analyze();
            for(var d:notes.getDiagnostics())if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("Legacy mutable cursor attribution failed: "+d.getMessage(Locale.ROOT));
            var trees=Trees.instance(task);
            var pos=Objects.requireNonNull(task.getElements().getTypeElement(POS));
            var axes=Objects.requireNonNull(task.getElements().getTypeElement(source?OLD_AXES:NEW_AXES));
            check(trees.getPath(pos)==null&&trees.getPath(axes)==null,"Source shadows pinned position classes");
            var edits=new ArrayList<Edit>();var sites=new ArrayList<String>();var surrounding=new ArrayList<String>();
            for(var unit:units) {
                check(unit.getTypeDecls().size()==1 && unit.getTypeDecls().get(0) instanceof ClassTree,"Requires a single top-level class");
                var cls=(ClassTree)unit.getTypeDecls().get(0);
                check(cls.getKind()==Tree.Kind.CLASS,"Requires concrete enclosing class");
                var author=trees.getElement(TreePath.getPath(unit,cls));
                var directLoops=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
                var reads=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
                var cursors=new HashMap<Element,TreePath>();
                var seen=new HashSet<Integer>();var wanted=new HashSet<Integer>();
                new TreePathScanner<Void,Void>(){
                    Element sym(TreePath p){return trees.getElement(p);}
                    ExecutableElement fn(TreePath p){
                        var e=sym(p);check(e instanceof ExecutableElement,"Unattributed callable");return (ExecutableElement)e;
                    }
                    int start(Tree t){return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t));}
                    int end(Tree t){return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t));}
                    String span(Tree t){int a=start(t),b=end(t);check(a>=0&&b>a&&b<=raw.length(),"Unstable scope span");return raw.substring(a,b);}
                    boolean position(TreePath p){
                        var type=trees.getTypeMirror(p);
                        return type!=null && task.getTypes().isSameType(type,pos.asType());
                    }
                    boolean iteratorMethod(ExecutableElement e){
                        return (source?pos:author).equals(e.getEnclosingElement())
                            && e.getSimpleName().contentEquals(source?OLD:HELPER);
                    }
                    boolean axis(ExecutableElement e){
                        return axes.equals(e.getEnclosingElement()) && e.getModifiers().contains(Modifier.PUBLIC)
                            && !e.getModifiers().contains(Modifier.STATIC)
                            && e.getParameters().isEmpty() && e.getReturnType().getKind()==TypeKind.INT
                            && Set.of("getX","getY","getZ").contains(e.getSimpleName().toString());
                    }
                    @Override public Void visitEnhancedForLoop(EnhancedForLoopTree loop,Void ignored) {
                        var path=getCurrentPath();
                        var iterator=child(path,loop.getExpression());
                        if(iterator.getLeaf() instanceof MethodInvocationTree call&&iteratorMethod(fn(iterator))){
                            var e=fn(iterator);int arity=e.getParameters().size();
                            check(e.getModifiers().contains(Modifier.STATIC)&&call.getTypeArguments().isEmpty()
                                  &&call.getArguments().size()==arity&&(arity==2||arity==6),"Unproved mutable cursor overload");
                            check(task.getTypes().erasure(e.getReturnType()).toString().equals("java.lang.Iterable"),"Unproved iterable ABI");
                            if(!source)check(e.getReturnType().toString().equals(BASE_ITER),"Target cursor alias generic changed");
                            String expected=arity==2?POS:"int";
                            check(e.getParameters().stream().allMatch(p->p.asType().toString().equals(expected)),"Mixed cursor coordinate overload");
                            TreePath enclosing=path;
                            while(enclosing!=null && !(enclosing.getLeaf() instanceof ClassTree))enclosing=enclosing.getParentPath();
                            check(enclosing!=null&&enclosing.getLeaf()==cls,"Nested cursor owner is held");
                            var local=child(path,loop.getVariable());
                            var v=sym(local);
                            check(v instanceof VariableElement&&v.getKind()==ElementKind.LOCAL_VARIABLE&&task.getTypes().isSameType(v.asType(),pos.asType())
                                 &&pos.equals(sym(child(local,loop.getVariable().getType()))),"Unproved cursor variable type");
                            cursors.put(v,path);directLoops.add(call);wanted.add(arity);wanted.add(6);
                            var sel=call.getMethodSelect();var spelling=span(sel);
                            if(source){
                                check(sel instanceof MemberSelectTree m&&pos.equals(sym(child(child(iterator,sel),m.getExpression()))),
                                      "Value-qualified or static-import cursor held");
                                check(spelling.equals("BlockPos."+OLD)||spelling.equals(POS+"."+OLD),"Unstable legacy iterator qualifier");
                                edits.add(new Edit(start(sel),end(sel),spelling,HELPER));
                            }else check(spelling.equals(HELPER),"Generated mutable loop bound to wrong helper");
                            sites.add("loop:"+arity);
                            for(var x:call.getArguments())sites.add(span(x));
                        }
                        return super.visitEnhancedForLoop(loop,ignored);
                    }
                    @Override public Void visitMethodInvocation(MethodInvocationTree t,Void ignored) {
                        var path=getCurrentPath();var e=fn(path);
                        if(iteratorMethod(e)){
                            check(directLoops.contains(t),"Iterable, iterator or cursor escape outside direct enhanced for");
                            return super.visitMethodInvocation(t,ignored);
                        }
                        if(axis(e)&&t.getMethodSelect() instanceof MemberSelectTree m){
                            var recv=child(child(path,m),m.getExpression());
                            // Exact nominal position access on either pinned side preserves the callback, not only its name.
                            if(position(recv)){
                                var v=sym(recv);
                                if(cursors.containsKey(v)){
                                    check(recv.getLeaf() instanceof IdentifierTree,"Nontrivial cursor alias");
                                    for(var p=path;p!=null;p=p.getParentPath()){
                                        if(p.getLeaf()==cursors.get(v).getLeaf())break;
                                        check(!(p.getLeaf() instanceof ClassTree||p.getLeaf() instanceof LambdaExpressionTree),"Cursor closure escape");
                                    }
                                    reads.add(recv.getLeaf());sites.add("cursor:"+e.getSimpleName());
                                }else surrounding.add("exact position axis:"+e.getSimpleName());
                                return super.visitMethodInvocation(t,ignored);
                            }
                        }
                        surrounding.add("call:"+e.getEnclosingElement()+"#"+e+":"+e.getReturnType());
                        return super.visitMethodInvocation(t,ignored);
                    }
                    @Override public Void visitIdentifier(IdentifierTree t,Void ignored) {
                        if(cursors.containsKey(sym(getCurrentPath())))check(reads.contains(t),"Borrowed cursor flows outside proven scalar axis access");
                        return super.visitIdentifier(t,ignored);
                    }
                    @Override public Void visitMemberReference(MemberReferenceTree t,Void ignored){
                        var e=fn(getCurrentPath());check(!iteratorMethod(e),"Legacy mutable box method reference is held");
                        surrounding.add("ref:"+e.getEnclosingElement()+"#"+e);return super.visitMemberReference(t,ignored);
                    }
                    @Override public Void visitNewClass(NewClassTree t,Void ignored){
                        var e=fn(getCurrentPath());surrounding.add("new:"+e.getEnclosingElement()+"#"+e);return super.visitNewClass(t,ignored);
                    }
                    @Override public Void visitMethod(MethodTree m,Void ignored){
                        var p=getCurrentPath();var e=fn(p);
                        if(!source&&iteratorMethod(e)){
                            int arity=e.getParameters().size();
                            check((arity==2||arity==6)&&span(m).equals(arity==2?ENDPOINTS:STEPS)&&seen.add(arity),
                                  "Unexpected generated legacy iterator implementation");
                            check(e.getModifiers().containsAll(Set.of(Modifier.PRIVATE,Modifier.STATIC))
                                  &&e.getReturnType().toString().equals(BASE_ITER),
                                  "Unexpected generated iterator ABI");
                            inspectHelper(p,m,arity);
                            return null;
                        }
                        surrounding.add("decl:"+e.getEnclosingElement()+"#"+e+":"+e.getReturnType());return super.visitMethod(m,ignored);
                    }
                    void inspectHelper(TreePath path,MethodTree m,int arity){
                        var visited=new ArrayList<String>();
                        new TreePathScanner<Void,Void>(){
                            @Override public Void visitMethodInvocation(MethodInvocationTree t,Void ignored){
                                var f=fn(getCurrentPath());
                                String owner=f.getEnclosingElement().toString();
                                if(axis(f))visited.add(f.getSimpleName().toString());
                                else if(owner.equals("java.lang.Math"))visited.add(f.toString());
                                else if(author.equals(f.getEnclosingElement())&&iteratorMethod(f)&&f.getParameters().size()==6)visited.add("six");
                                else if(owner.equals(MUTABLE)&&f.toString().equals("setPos(int,int,int)"))visited.add("set");
                                else if(f.toString().equals("hasNext()")&&f.getEnclosingElement().getKind()==ElementKind.CLASS
                                        &&trees.getPath(f.getEnclosingElement())!=null)visited.add("internal hasNext");
                                else if(f.toString().equals("Object()")&&owner.equals("java.lang.Object")){ /* synthetic constructor */ }
                                else throw new IllegalArgumentException("Generated iterator call outside fixed ABI");
                                return super.visitMethodInvocation(t,ignored);
                            }
                            @Override public Void visitNewClass(NewClassTree t,Void ignored){
                                var f=fn(getCurrentPath());String ctor=f.getEnclosingElement().toString();
                                if(t.getClassBody()!=null && t.getIdentifier().toString().equals("java.util.Iterator<"+POS+">"))visited.add("iterator");
                                else if(ctor.equals(MUTABLE)&&f.toString().equals("Mutable(int,int,int)"))visited.add("mutable");
                                else if(Set.of("java.lang.IllegalStateException","java.util.NoSuchElementException").contains(ctor))visited.add(ctor);
                                else throw new IllegalArgumentException("Unproved generated iterator allocation");
                                return super.visitNewClass(t,ignored);
                            }
                        }.scan(child(path,m.getBody()),null);
                        var expected=arity==2
                            ?List.of("six","min(int,int)","getX","getX","min(int,int)","getY","getY","min(int,int)","getZ","getZ",
                                     "max(int,int)","getX","getX","max(int,int)","getY","getY","max(int,int)","getZ","getZ")
                            :List.of("iterator","java.lang.IllegalStateException","mutable","getX","getY","getZ","set","set","set",
                                     "internal hasNext","java.util.NoSuchElementException");
                        check(visited.equals(expected),"Generated native cursor arithmetic ABI differs: "+visited);
                    }
                }.scan(unit,null);
                check(!directLoops.isEmpty(),"No proven direct mutable enhanced-for loops");
                if(source){
                    int at=Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,cls))-1;
                    check(at>0&&raw.charAt(at)=='}',"Missing author class closure");
                    edits.add(new Edit(at,at,"","\n    "+STEPS+(wanted.contains(2)?"\n\n    "+ENDPOINTS:"")+"\n"));
                }else check(seen.equals(wanted),"Missing required cursor helper overloads");
            }
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }
    private static TreePath child(TreePath p,Tree t){return new TreePath(p,Objects.requireNonNull(t));}
    private static void check(boolean ok,String message){if(!ok)throw new IllegalArgumentException(message);}
}
