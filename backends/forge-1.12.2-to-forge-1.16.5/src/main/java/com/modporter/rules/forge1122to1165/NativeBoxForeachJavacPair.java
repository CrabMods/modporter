package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** Direct old immutable region foreach only; stock target raw Stream reuses its mutable position. */
final class NativeBoxForeachJavacPair {
    static final String OWNER="net.minecraft.util.math.BlockPos";
    private static final String ITERABLE="java.lang.Iterable<"+OWNER+">";
    private static final String STREAM="java.util.stream.Stream<"+OWNER+">";
    private static final String NAME="getAllInBox";
    record Edit(int start,int end,String original,String replacement) {}
    record Site(List<Integer> lower,List<Integer> upper,boolean pointForm) {}
    record Proof(List<Edit> edits,List<Site> sites,List<String> surrounding) {}

    static Proof inspect(List<Path> library,String filename,String source,boolean old) throws Exception {
        var compiler=Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var notes=new DiagnosticCollector<JavaFileObject>();
        try(var fm=compiler.getStandardFileManager(notes,Locale.ROOT,null)) {
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,library);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH,List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH,List.of());
            var file=new SimpleJavaFileObject(new URI("string",null,"/"+filename,null),JavaFileObject.Kind.SOURCE){
                @Override public CharSequence getCharContent(boolean ignore){return source;}
            };
            var javac=(JavacTask)compiler.getTask(null,fm,notes,List.of("--release","8","-proc:none","-implicit:none"),null,List.of(file));
            var units=javac.parse();javac.analyze();
            for(var message:notes.getDiagnostics())if(message.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("native box caller attribution failed: "+message.getMessage(Locale.ROOT));
            var trees=Trees.instance(javac);
            var owner=Objects.requireNonNull(javac.getElements().getTypeElement(OWNER));
            require(trees.getPath(owner)==null);
            var handled=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());
            var iterationVariables=Collections.newSetFromMap(new IdentityHashMap<Element,Boolean>());
            var edits=new ArrayList<Edit>();
            var sites=new ArrayList<Site>();
            var surrounding=new ArrayList<String>();
            for(var unit:units)new TreePathScanner<Void,Void>(){
                private TreePath receiver(TreePath call){
                    var select=path(call,as(call,MethodInvocationTree.class).getMethodSelect());
                    return path(select,as(select,MemberSelectTree.class).getExpression());
                }
                private ExecutableElement resolved(TreePath p){
                    var e=trees.getElement(p);require(e instanceof ExecutableElement);return (ExecutableElement)e;
                }
                private String expected(TreePath p){return trees.getTypeMirror(p).toString();}
                private boolean isBox(TreePath p) {
                    var e=trees.getElement(p);
                    return p.getLeaf() instanceof MethodInvocationTree && e instanceof ExecutableElement &&
                        e.getEnclosingElement().equals(owner) && e.getSimpleName().contentEquals(NAME);
                }
                private int constant(TreePath p) {
                    require(trees.getTypeMirror(p).getKind()==TypeKind.INT);
                    if(p.getLeaf() instanceof ParenthesizedTree x)return constant(path(p,x.getExpression()));
                    if(p.getLeaf() instanceof LiteralTree t && t.getValue() instanceof Integer i)return i;
                    if(p.getLeaf() instanceof UnaryTree t) {
                        require(t.getKind()==Tree.Kind.UNARY_MINUS || t.getKind()==Tree.Kind.UNARY_PLUS);
                        var n=constant(path(p,t.getExpression()));return t.getKind()==Tree.Kind.UNARY_MINUS?-n:n;
                    }
                    var v=trees.getElement(p);
                    require(v instanceof VariableElement && ((VariableElement)v).getConstantValue() instanceof Integer);
                    if(p.getLeaf() instanceof MemberSelectTree m) {
                        require(v.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.FINAL)) &&
                            trees.getElement(path(p,m.getExpression())) instanceof TypeElement);
                    } else require(p.getLeaf() instanceof IdentifierTree);
                    return (Integer)((VariableElement)v).getConstantValue();
                }
                private int[] literalPoint(TreePath p){
                    var n=as(p,NewClassTree.class);var e=resolved(p);
                    require(e.getEnclosingElement().equals(owner) && n.getClassBody()==null && n.getArguments().size()==3 &&
                        e.getParameters().stream().allMatch(v->v.asType().getKind()==TypeKind.INT));
                    return n.getArguments().stream().mapToInt(arg->constant(path(p,arg))).toArray();
                }
                private void box(TreePath p){
                    var call=as(p,MethodInvocationTree.class); var method=resolved(p);
                    require(isBox(p) && method.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC)) &&
                        call.getTypeArguments().isEmpty() && Objects.equals(trees.getElement(receiver(p)),owner) &&
                        expected(p).equals(old?ITERABLE:STREAM) && method.getReturnType().toString().equals(old?ITERABLE:STREAM));
                    var args=call.getArguments();
                    final int[] low,high;
                    boolean fromPoints=args.size()==2;
                    if(fromPoints){
                        require(method.getParameters().stream().allMatch(v->v.asType().toString().equals(OWNER)));
                        var first=literalPoint(path(p,args.get(0)));
                        var second=literalPoint(path(p,args.get(1)));
                        low=new int[3];high=new int[3];
                        for(int i=0;i<3;i++){low[i]=Math.min(first[i],second[i]);high[i]=Math.max(first[i],second[i]);}
                    }else{
                        require(args.size()==6 && method.getParameters().stream().allMatch(v->v.asType().getKind()==TypeKind.INT));
                        low=new int[3];high=new int[3];
                        for(int i=0;i<3;i++){low[i]=constant(path(p,args.get(i)));high[i]=constant(path(p,args.get(i+3)));}
                    }
                    long product=1;
                    for(int i=0;i<3;i++){
                        long axis=(long)high[i]-(long)low[i]+1;
                        require(axis>0 && axis<=Integer.MAX_VALUE/product);
                        product*=axis;
                    }
                    sites.add(new Site(List.of(low[0],low[1],low[2]),List.of(high[0],high[1],high[2]),fromPoints));
                    handled.add(p.getLeaf());
                }
                @Override public Void visitEnhancedForLoop(EnhancedForLoopTree loop,Void v){
                    var loopPath=getCurrentPath();
                    var payload=path(loopPath,loop.getExpression());
                    if(old && isBox(payload)){
                        require(expected(path(loopPath,loop.getVariable())).equals(OWNER));
                        iterationVariables.add(Objects.requireNonNull(trees.getElement(path(loopPath,loop.getVariable()))));
                        box(payload);
                        int a=Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,payload.getLeaf()));
                        int b=Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,payload.getLeaf()));
                        require(a>=0 && b>a && b<=source.length());
                        var before=source.substring(a,b);
                        edits.add(new Edit(a,b,before,"(("+ITERABLE+") "+before+".map("+OWNER+"::toImmutable)::iterator)"));
                    } else if(!old) {
                        var ext=payload;
                        while(ext.getLeaf() instanceof ParenthesizedTree q)ext=path(ext,q.getExpression());
                        if(ext.getLeaf() instanceof TypeCastTree tc && expected(path(ext,tc.getType())).equals(ITERABLE)){
                            var ref=path(ext,tc.getExpression());
                            if(ref.getLeaf() instanceof MemberReferenceTree itr && itr.getName().contentEquals("iterator")){
                                var select=path(ref,itr.getQualifierExpression());
                                if(select.getLeaf() instanceof MethodInvocationTree mapper && mapper.getArguments().size()==1 &&
                                    mapper.getMethodSelect() instanceof MemberSelectTree selectName && selectName.getIdentifier().contentEquals("map")) {
                                    var input=receiver(select);
                                    if(isBox(input)){
                                        require(expected(path(loopPath,loop.getVariable())).equals(OWNER));
                                        var boundIter=resolved(ref);var boundMap=resolved(select);
                                        require(boundIter.getEnclosingElement().toString().equals("java.util.stream.BaseStream") &&
                                            boundIter.getSimpleName().contentEquals("iterator") && boundIter.getParameters().isEmpty() &&
                                            boundMap.getEnclosingElement().toString().equals("java.util.stream.Stream") &&
                                            boundMap.getSimpleName().contentEquals("map") && expected(select).equals(STREAM));
                                        var immutable=path(select,mapper.getArguments().get(0));
                                        var imm=as(immutable,MemberReferenceTree.class);var nativeCopy=resolved(immutable);
                                        require(nativeCopy.getEnclosingElement().equals(owner) &&
                                            nativeCopy.getSimpleName().contentEquals("toImmutable") &&
                                            nativeCopy.getReturnType().toString().equals(OWNER) && nativeCopy.getParameters().isEmpty() &&
                                            Objects.equals(trees.getElement(path(immutable,imm.getQualifierExpression())),owner));
                                        handled.add(ref.getLeaf());handled.add(select.getLeaf());handled.add(immutable.getLeaf());
                                        iterationVariables.add(Objects.requireNonNull(trees.getElement(path(loopPath,loop.getVariable()))));
                                        box(input);
                                    }
                                }
                            }
                        }
                    }
                    return super.visitEnhancedForLoop(loop,v);
                }
                private void keep(TreePath p,String label){
                    var e=resolved(p);
                    require(!(e.getEnclosingElement().equals(owner) &&
                        Set.of(NAME,"getAllInBoxMutable").contains(e.getSimpleName().toString())));
                    var vector=old?"net.minecraft.util.math.Vec3i":"net.minecraft.util.math.vector.Vector3i";
                    if(p.getLeaf() instanceof MethodInvocationTree call && call.getMethodSelect() instanceof MemberSelectTree &&
                        e.getEnclosingElement().toString().equals(vector) && trees.getPath(e.getEnclosingElement())==null &&
                        Set.of("getX","getY","getZ").contains(e.getSimpleName().toString()) && e.getParameters().isEmpty() &&
                        e.getReturnType().getKind()==TypeKind.INT && !e.getModifiers().contains(Modifier.STATIC) &&
                        receiver(p).getLeaf() instanceof IdentifierTree &&
                        iterationVariables.contains(trees.getElement(receiver(p)))) {
                        surrounding.add("immutable-box-coordinate:"+e.getSimpleName());
                    } else surrounding.add(label+e.getEnclosingElement()+"#"+e+":"+expected(p));
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree n,Void v){
                    if(!handled.contains(n))keep(getCurrentPath(),"call:");
                    return super.visitMethodInvocation(n,v);
                }
                @Override public Void visitAssignment(AssignmentTree n,Void v) {
                    require(!iterationVariables.contains(trees.getElement(path(getCurrentPath(),n.getVariable()))));
                    return super.visitAssignment(n,v);
                }
                @Override public Void visitNewClass(NewClassTree n,Void v){
                    keep(getCurrentPath(),"ctor:");
                    return super.visitNewClass(n,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree n,Void v){
                    if(!handled.contains(n))keep(getCurrentPath(),"ref:");
                    return super.visitMemberReference(n,v);
                }
            }.scan(unit,null);
            require(!sites.isEmpty());
            return new Proof(List.copyOf(edits),List.copyOf(sites),List.copyOf(surrounding));
        }
    }

    private static TreePath path(TreePath p,Tree t){require(t!=null);return new TreePath(p,t);}
    private static <T extends Tree> T as(TreePath p,Class<T> c){require(c.isInstance(p.getLeaf()));return c.cast(p.getLeaf());}
    private static void require(boolean v){if(!v)throw new IllegalArgumentException("no bounded closed immutable BlockPos box foreach");}
}
