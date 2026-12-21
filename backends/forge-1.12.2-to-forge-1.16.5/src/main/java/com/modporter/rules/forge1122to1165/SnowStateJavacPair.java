package com.modporter.rules.forge1122to1165;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.tools.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** One stock Snow block key, never a migration of arbitrary IProperty implementations. */
final class SnowStateJavacPair {
    static final String OLD_KEY_OWNER = "net.minecraft.block.BlockSnow";
    static final String OLD_BLOCKS = "net.minecraft.init.Blocks";
    private static final String NEW_KEY_OWNER = "net.minecraft.block.SnowBlock";
    private static final String NEW_BLOCKS = "net.minecraft.block.Blocks";
    record Patch(int start, int end, String expected, String replacement) {}
    record Proof(List<Patch> edits, List<String> unchangedCalls, List<String> nativeSites) {}

    static Proof inspect(List<Path> classpath, String filename, String raw, boolean legacy) throws Exception {
        return inspectObserved(classpath, Map.of(filename,raw), filename, legacy);
    }

    /** External snapshots are reserved for the current compiler observer, not user-provided files or receipts. */
    static Proof inspectObserved(List<Path> classpath, Map<String,String> snapshot, String selected, boolean legacy) throws Exception {
        return inspectLinked(classpath,snapshot,selected,legacy,null);
    }

    static Proof inspectLinked(List<Path> classpath, Map<String,String> snapshot, String selected, boolean legacy,
        ObservedCollectionSelector.LinkedSelector linked) throws Exception {
        require(snapshot.containsKey(selected) && !snapshot.isEmpty());
        String raw=snapshot.get(selected);
        var compiler = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler());
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        try (var fm = compiler.getStandardFileManager(diagnostics, Locale.ROOT, null)) {
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH, classpath);
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH, List.of());
            fm.setLocationFromPaths(StandardLocation.ANNOTATION_PROCESSOR_PATH, List.of());
            var sources = new ArrayList<JavaFileObject>();
            URI selectedUri=null;
            for(var entry:snapshot.entrySet().stream().sorted(Map.Entry.comparingByKey()).toList()) {
                String key=entry.getKey();
                Path rel=Path.of(key);
                require(!rel.isAbsolute() && rel.normalize().equals(rel) && !rel.startsWith("..") &&
                    key.endsWith(".java") && !key.contains("\\"));
                URI uri=new URI("string", null, "/"+key, null);
                if(key.equals(selected))selectedUri=uri;
                sources.add(new SimpleJavaFileObject(uri, JavaFileObject.Kind.SOURCE) {
                    @Override public CharSequence getCharContent(boolean ignore) { return entry.getValue(); }
                });
            }
            final URI chosen=Objects.requireNonNull(selectedUri);
            var javac = (JavacTask) compiler.getTask(null, fm, diagnostics,
                List.of("--release", "8", "-proc:none", "-implicit:none"), null, sources);
            var units = javac.parse();
            javac.analyze();
            for (var d : diagnostics.getDiagnostics()) {
                if (d.getKind() == Diagnostic.Kind.ERROR)
                    throw new IllegalArgumentException("Snow state attribution failed: " + d.getMessage(Locale.ROOT));
            }
            var keyOwner = legacy ? OLD_KEY_OWNER : NEW_KEY_OWNER;
            var blocks = legacy ? OLD_BLOCKS : NEW_BLOCKS;
            var field = legacy ? "SNOW_LAYER" : "SNOW";
            var property = legacy ? "net.minecraft.block.properties.PropertyInteger" : "net.minecraft.state.IntegerProperty";
            var owner = legacy ? "net.minecraft.block.state.IBlockState" : "net.minecraft.state.StateHolder";
            var set = legacy ? "withProperty" : "with";
            var read = legacy ? "getValue" : "get";
            var keyElem = Objects.requireNonNull(javac.getElements().getTypeElement(keyOwner));
            var blocksElem = Objects.requireNonNull(javac.getElements().getTypeElement(blocks));
            var trees = Trees.instance(javac);
            require(trees.getPath(keyElem) == null && trees.getPath(blocksElem) == null);
            var edits = new ArrayList<Patch>();
            var sites = new ArrayList<String>();
            var surrounding = new ArrayList<String>();
            var roots = new IdentityHashMap<Tree, Void>();
            var fields = Collections.newSetFromMap(new IdentityHashMap<Tree, Boolean>());
            var qualifiers = Collections.newSetFromMap(new IdentityHashMap<Tree, Boolean>());
            var linkedCalls=Collections.newSetFromMap(new IdentityHashMap<Tree,Boolean>());

            for (var unit : units) if(unit.getSourceFile().toUri().equals(chosen)) new TreePathScanner<Void,Void>() {
                private void edit(Tree tree, String expected, String replacement) {
                    if (!legacy) return;
                    int a = Math.toIntExact(trees.getSourcePositions().getStartPosition(unit, tree));
                    int b = Math.toIntExact(trees.getSourcePositions().getEndPosition(unit, tree));
                    require(a>=0 && b>a && b<=raw.length() && raw.substring(a,b).equals(expected));
                    edits.add(new Patch(a,b,expected,replacement));
                }
                private void name(MethodInvocationTree tree, String from, String to) {
                    if (!legacy) return;
                    int b=Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,tree.getMethodSelect()));
                    int a=b-from.length();
                    require(a>=0 && b>0 && b<=raw.length() && raw.substring(a,b).equals(from));
                    edits.add(new Patch(a,b,from,to));
                }
                private TreePath receiver(TreePath path, MethodInvocationTree call) {
                    require(call.getMethodSelect() instanceof MemberSelectTree && call.getTypeArguments().isEmpty());
                    var select=(MemberSelectTree)call.getMethodSelect();
                    return new TreePath(new TreePath(path,select),select.getExpression());
                }
                private boolean call(TreePath p, String wantedOwner, String expected, int n) {
                    return p.getLeaf() instanceof MethodInvocationTree mt &&
                        trees.getElement(p) instanceof ExecutableElement e &&
                        e.getEnclosingElement().toString().equals(wantedOwner) &&
                        e.getSimpleName().contentEquals(expected) && e.getParameters().size()==n &&
                        mt.getArguments().size()==n && e.getModifiers().contains(Modifier.PUBLIC) &&
                        !e.getModifiers().contains(Modifier.STATIC);
                }
                private void field(TreePath p, TypeElement declaring, String member, String fieldType, String before, String after) {
                    require(p.getLeaf() instanceof MemberSelectTree);
                    var select=(MemberSelectTree)p.getLeaf();
                    require(trees.getElement(p) instanceof VariableElement e && e.getEnclosingElement().equals(declaring)
                        && e.getSimpleName().contentEquals(member) && e.asType().toString().equals(fieldType)
                        && e.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL)));
                    require(trees.getElement(new TreePath(p,select.getExpression())).equals(declaring));
                    require(fields.add(select)); qualifiers.add(select.getExpression());
                    edit(select,before,after);
                }
                private void key(TreePath p) {
                    field(p,keyElem,"LAYERS",property,"BlockSnow.LAYERS","SnowBlock.LAYERS");
                }
                private boolean loopValue(TreePath p, TreePath anchor) {
                    if (p.getLeaf() instanceof LiteralTree literal && literal.getValue() instanceof Integer i)
                        return i>=1 && i<=8;
                    if (!(p.getLeaf() instanceof IdentifierTree) || !(trees.getElement(p) instanceof VariableElement v)
                        || !v.getModifiers().contains(Modifier.FINAL) || !v.asType().toString().equals("java.lang.Integer")) return false;
                    if(v.getKind()!=ElementKind.LOCAL_VARIABLE) return false;
                    var declaration=trees.getPath(v);
                    if(declaration!=null && declaration.getLeaf() instanceof VariableTree entry &&
                        entry.getInitializer() instanceof MethodInvocationTree invoke && invoke.getArguments().size()==1) {
                        var init=new TreePath(declaration,invoke);
                        var material=new TreePath(init,invoke.getArguments().get(0));
                        if(isNativeLayersCollection(material)) {
                            // The fact is local to the same immediate block; no deferred scopes or externally supplied value.
                            require(anchor.getParentPath()!=null && declaration.getParentPath()!=null);
                            Tree block=declaration.getParentPath().getLeaf();
                            boolean seen=false;
                            for(var parent=anchor.getParentPath();parent!=null;parent=parent.getParentPath()) {
                                if(parent.getLeaf() instanceof LambdaExpressionTree || parent.getLeaf() instanceof ClassTree)break;
                                if(parent.getLeaf() instanceof BlockTree){seen=parent.getLeaf()==block;break;}
                            }
                            require(seen);
                            certifyChooser(init,material.getLeaf());
                            return true;
                        }
                    }
                    for(var parent=anchor.getParentPath();parent!=null;parent=parent.getParentPath()) {
                        if (parent.getLeaf() instanceof LambdaExpressionTree || parent.getLeaf() instanceof ClassTree) break;
                        if (parent.getLeaf() instanceof EnhancedForLoopTree loop &&
                            trees.getElement(new TreePath(parent,loop.getVariable())).equals(v)) {
                            var source=new TreePath(parent,loop.getExpression());
                            return call(source,property,"getAllowedValues",0)
                                && trees.getElement(receiver(source,(MethodInvocationTree)source.getLeaf())) instanceof VariableElement field &&
                                field.getEnclosingElement().equals(keyElem) && field.getSimpleName().contentEquals("LAYERS");
                        }
                    }
                    return false;
                }
                private boolean isNativeLayersCollection(TreePath p) {
                    if(!call(p,property,"getAllowedValues",0))return false;
                    var e=trees.getElement(receiver(p,(MethodInvocationTree)p.getLeaf()));
                    return e instanceof VariableElement && e.getEnclosingElement().equals(keyElem) &&
                        e.getSimpleName().contentEquals("LAYERS");
                }
                private void certifyChooser(TreePath source,Tree collection) {
                    var e=trees.getElement(source);
                    if(e!=null && trees.getPath(e)!=null && linked==null) {
                        ObservedCollectionSelector.prove(trees,javac.getTypes(),source,collection);
                    } else {
                        try {
                            ObservedCollectionSelector.proveLinkedCall(trees,javac.getTypes(),fm,source,collection,linked);
                            linkedCalls.add(source.getLeaf());
                        } catch(Exception e2) {
                            throw new IllegalArgumentException("Native caller selector did not bind to the witnessed producer class",e2);
                        }
                    }
                }
                private boolean nativeOwner(Element e) {
                    return e != null && (e.equals(keyElem) || e.equals(blocksElem));
                }
                @Override public Void visitImport(ImportTree i,Void unused) {
                    var spelled=i.getQualifiedIdentifier().toString();
                    if (spelled.equals(keyOwner)||spelled.equals(blocks)) {
                        require(!i.isStatic());
                        edit(i.getQualifiedIdentifier(),spelled,spelled.equals(keyOwner)?NEW_KEY_OWNER:NEW_BLOCKS);
                    } else require(!spelled.startsWith(keyOwner+".")&&!spelled.startsWith(blocks+"."));
                    return null;
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree tree,Void v) {
                    var path=getCurrentPath();
                    if (roots.containsKey(tree)) return super.visitMethodInvocation(tree,v);
                    if(call(path,property,"getAllowedValues",0)) {
                        var parent=path.getParentPath();
                        require(trees.getTypeMirror(path).toString().equals("java.util.Collection<java.lang.Integer>"));
                        if(parent.getLeaf() instanceof EnhancedForLoopTree loop && loop.getExpression()==tree) {
                            sites.add("foreach<Integer>");
                        } else {
                            require(parent.getLeaf() instanceof MethodInvocationTree);
                            var varPath=parent.getParentPath();
                            require(varPath.getLeaf() instanceof VariableTree vb && vb.getInitializer()==parent.getLeaf() &&
                                trees.getElement(varPath) instanceof VariableElement ve && ve.getKind()==ElementKind.LOCAL_VARIABLE &&
                                ve.getModifiers().contains(Modifier.FINAL) && ve.asType().toString().equals("java.lang.Integer"));
                            certifyChooser(parent,tree);
                            sites.add("authored-chooser<Integer>");
                        }
                        key(receiver(path,tree));
                    } else if(call(path,owner,read,1)) {
                        var transition=receiver(path,tree);
                        require(call(transition,owner,set,2));
                        var t=(MethodInvocationTree)transition.getLeaf();
                        var base=receiver(transition,t);
                        require(call(base,"net.minecraft.block.Block","getDefaultState",0) &&
                            trees.getTypeMirror(base).toString().equals(legacy? "net.minecraft.block.state.IBlockState":"net.minecraft.block.BlockState"));
                        field(receiver(base,(MethodInvocationTree)base.getLeaf()),blocksElem,field,"net.minecraft.block.Block",
                            "Blocks.SNOW_LAYER","Blocks.SNOW");
                        key(new TreePath(transition,t.getArguments().get(0)));
                        key(new TreePath(path,tree.getArguments().get(0)));
                        require(loopValue(new TreePath(transition,t.getArguments().get(1)),path));
                        require(trees.getTypeMirror(path).toString().equals("java.lang.Integer"));
                        name(t,set,"with");
                        name(tree,read,"get");
                        roots.put(transition.getLeaf(),null); roots.put(base.getLeaf(),null);
                        sites.add("stock-snow-transition<Integer>");
                    } else {
                        var e=trees.getElement(path);
                        require(e instanceof ExecutableElement && !nativeOwner(e.getEnclosingElement()));
                        require(!call(path,owner,set,2)); // a state object must not escape the known readback
                        surrounding.add("call:"+e.getEnclosingElement()+"#"+e+":"+trees.getTypeMirror(path));
                    }
                    return super.visitMethodInvocation(tree,v);
                }
                @Override public Void visitMemberSelect(MemberSelectTree node,Void v) {
                    var e=trees.getElement(getCurrentPath());
                    if (e!=null && nativeOwner(e.getEnclosingElement())) require(fields.contains(node));
                    if (nativeOwner(e)) require(qualifiers.contains(node));
                    return super.visitMemberSelect(node,v);
                }
                @Override public Void visitIdentifier(IdentifierTree node,Void v) {
                    var e=trees.getElement(getCurrentPath());
                    if (nativeOwner(e)) require(qualifiers.contains(node));
                    if (e!=null && nativeOwner(e.getEnclosingElement())) require(false); // no static imports
                    return super.visitIdentifier(node,v);
                }
                @Override public Void visitNewClass(NewClassTree n,Void v) {
                    var e=trees.getElement(getCurrentPath());
                    require(e instanceof ExecutableElement && !nativeOwner(e.getEnclosingElement()));
                    surrounding.add("ctor:"+e.getEnclosingElement()+"#"+e+":"+trees.getTypeMirror(getCurrentPath()));
                    return super.visitNewClass(n,v);
                }
                @Override public Void visitMemberReference(MemberReferenceTree n,Void v) {
                    var e=trees.getElement(getCurrentPath());
                    require(e!=null && !nativeOwner(e.getEnclosingElement()) &&
                        !e.getEnclosingElement().toString().equals(owner) && !e.getEnclosingElement().toString().equals(property));
                    surrounding.add("ref:"+e.getEnclosingElement()+"#"+e+":"+trees.getTypeMirror(getCurrentPath()));
                    return super.visitMemberReference(n,v);
                }
            }.scan(unit,null);
            require(sites.contains("stock-snow-transition<Integer>") && (linked==null || linkedCalls.size()==1));
            return new Proof(List.copyOf(edits),List.copyOf(surrounding),List.copyOf(sites));
        }
    }

    private static void require(boolean b) {
        if (!b) throw new IllegalArgumentException("no closed native Snow state/collection binding");
    }
}
