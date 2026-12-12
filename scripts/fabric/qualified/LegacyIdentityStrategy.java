/*
 * Narrow official→official H1 source pass. Run with the JDK 21 compiler API and
 * trusted old classpath; never runs an author processor, build, or class.
 */
import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.lang.model.util.*;
import javax.tools.*;

public final class LegacyIdentityStrategy {
    private static final String UTIL = "net.minecraft.Util";
    private static final String FACTORY = "identityStrategy";
    private static final String FAST = "it.unimi.dsi.fastutil.";
    private static final String MAP = FAST + "objects.Object2ObjectOpenCustomHashMap";
    private static final String STRATEGY = FAST + "Hash.Strategy";
    private static final String HELPER = "ModPorterIdentityStrategy";
    private static final String BODY = """
                // The old game returned a shared enum, not an ordinary equals-based map.
                private enum ModPorterIdentityStrategy implements it.unimi.dsi.fastutil.Hash.Strategy<Object> {
                    INSTANCE;
                    @Override public int hashCode(Object key) { return java.lang.System.identityHashCode(key); }
                    @Override public boolean equals(Object left, Object right) { return left == right; }
                }
            """;
    record Edit(int start, int end, String replacement) {}
    record Result(Path source, String previous, String next) {}
    static void require(boolean b, String why) {
        if (!b) throw new IllegalArgumentException(why);
    }
    static String hash(String s) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
            .digest(s.getBytes(StandardCharsets.UTF_8)));
    }
    static final class Pass extends TreePathScanner<Void,Void> {
        final Trees trees;
        final Types types;
        final CompilationUnitTree unit;
        final SourcePositions positions;
        final String input;
        final List<Edit> edits = new ArrayList<>();
        final Set<ClassTree> owners = Collections.newSetFromMap(new IdentityHashMap<>());
        Pass(JavacTask task, CompilationUnitTree unit, String input) {
            this.trees = Trees.instance(task);
            this.types = task.getTypes();
            this.unit = unit;
            this.positions = trees.getSourcePositions();
            this.input = input;
        }
        int start(Tree t) { return Math.toIntExact(positions.getStartPosition(unit, t)); }
        int end(Tree t) { return Math.toIntExact(positions.getEndPosition(unit, t)); }
        String erased(TypeMirror t) { return types.erasure(t).toString(); }
        boolean factory(Element element) {
            return element instanceof ExecutableElement m
                && m.getSimpleName().contentEquals(FACTORY)
                && m.getEnclosingElement() instanceof TypeElement type
                && type.getQualifiedName().contentEquals(UTIL);
        }
        // The map is private, but its strategy is still observable if an alias,
        // a method reference or the map itself escapes. Attribute every use in
        // its nest (including named and anonymous nested classes), not just
        // identifiers that happen to follow the declaration in source order.
        void requireConfined(VariableElement field) {
            var uses = new ArrayList<TreePath>();
            new TreePathScanner<Void,Void>() {
                void record() {
                    if (field.equals(trees.getElement(getCurrentPath()))) uses.add(getCurrentPath());
                }
                @Override public Void visitIdentifier(IdentifierTree t,Void p) {
                    record();
                    return super.visitIdentifier(t,p);
                }
                @Override public Void visitMemberSelect(MemberSelectTree t,Void p) {
                    record();
                    return super.visitMemberSelect(t,p);
                }
            }.scan(unit,null);
            require(uses.size()==2 && field.getAnnotationMirrors().isEmpty(),"unreviewed identity cache alias");
            SynchronizedTree locked=null;
            BlockTree consumer=null;
            for (TreePath use : uses) {
                require(use.getLeaf() instanceof IdentifierTree, "qualified identity cache access");
                TreePath up=use.getParentPath(), outer=up.getParentPath();
                if (up.getLeaf() instanceof ParenthesizedTree par) {
                    require(par.getExpression()==use.getLeaf() && outer.getLeaf() instanceof SynchronizedTree mutex
                        && mutex.getExpression()==par && locked==null, "unexpected identity cache lock");
                    locked=(SynchronizedTree)outer.getLeaf();
                    continue;
                }
                TreePath local=outer.getParentPath(), block=local.getParentPath();
                require(up.getLeaf() instanceof MemberSelectTree sel && sel.getExpression()==use.getLeaf()
                    && outer.getLeaf() instanceof MethodInvocationTree call && call.getMethodSelect()==sel
                    && trees.getElement(outer) instanceof ExecutableElement m
                    && m.getSimpleName().contentEquals("computeIfAbsent") && m.getParameters().size()==2
                    && m.getEnclosingElement() instanceof TypeElement owner && owner.getQualifiedName().contentEquals("java.util.Map")
                    && local.getLeaf() instanceof VariableTree v && v.getInitializer()==call
                    && block.getLeaf() instanceof BlockTree && consumer==null, "identity cache has an exposed consumer");
                consumer=(BlockTree)block.getLeaf();
            }
            require(locked!=null && consumer==locked.getBlock(), "identity cache consumer is outside the original lock");
        }
        @Override public Void visitMemberReference(MemberReferenceTree call, Void p) {
            require(!factory(trees.getElement(getCurrentPath())), "identity strategy method reference escapes");
            return super.visitMemberReference(call,p);
        }
        @Override public Void visitMethodInvocation(MethodInvocationTree call, Void p) {
            TreePath here = getCurrentPath();
            Element e = trees.getElement(here);
            if (!factory(e)) return super.visitMethodInvocation(call,p);
            ExecutableElement m = (ExecutableElement)e;
            require(m.getModifiers().containsAll(Set.of(Modifier.PUBLIC,Modifier.STATIC))
                && m.getParameters().isEmpty() && m.getTypeParameters().size()==1
                && erased(m.getReturnType()).equals(STRATEGY), "unsupported game method ABI");
            require(call.getTypeArguments().isEmpty() && call.getArguments().isEmpty()
                && call.getMethodSelect() instanceof MemberSelectTree sel
                && trees.getElement(new TreePath(new TreePath(here,sel),sel.getExpression()))
                    .equals(m.getEnclosingElement()), "non-type receiver or type argument");
            String old = input.substring(start(call),end(call));
            require(old.equals("Util.identityStrategy()") || old.equals("net.minecraft.Util.identityStrategy()"),
                    "unreviewed call trivia or hidden receiver evaluation");
            TreePath cp = here.getParentPath();
            require(cp.getLeaf() instanceof NewClassTree init && init.getArguments().size()==1
                && init.getArguments().get(0)==call && init.getClassBody()==null
                && init.getEnclosingExpression()==null, "strategy escapes through non-direct constructor use");
            require(trees.getElement(cp) instanceof ExecutableElement ctor
                && ctor.getKind()==ElementKind.CONSTRUCTOR && ctor.getEnclosingElement() instanceof TypeElement type
                && type.getQualifiedName().contentEquals(MAP) && ctor.getParameters().size()==1
                && erased(ctor.getParameters().get(0).asType()).equals(STRATEGY), "unreviewed strategy consumer");
            TreePath fp = cp.getParentPath();
            require(fp.getLeaf() instanceof VariableTree var && var.getInitializer()==cp.getLeaf()
                && trees.getElement(fp) instanceof VariableElement field && field.getKind()==ElementKind.FIELD
                && field.getModifiers().equals(Set.of(Modifier.PRIVATE,Modifier.STATIC,Modifier.FINAL))
                && erased(field.asType()).equals("java.util.Map"), "non-private or exposed custom hash map");
            requireConfined((VariableElement)trees.getElement(fp));
            TreePath op = fp.getParentPath();
            require(op.getLeaf() instanceof ClassTree owner && owner.getKind()==Tree.Kind.CLASS
                && op.getParentPath().getLeaf()==unit && owner.getModifiers().getAnnotations().isEmpty(),
                "only ordinary unannotated top-level classes are supported");
            require(!input.contains(HELPER) && !input.contains("\\u") && (!input.contains("\r\n") || !input.replace("\r\n","").contains("\n"))
                && !input.replace("\r\n","").contains("\r"), "helper collision, escaped identifier or invalid line ending");
            ClassTree owner = (ClassTree)op.getLeaf();
            require(owners.add(owner) && owners.size()==1, "multiple factory sites in one file require shared ownership review");
            int close = end(owner)-1;
            require(close>0 && input.charAt(close)=='}', "cannot locate class end");
            String nl = input.contains("\r\n") ? "\r\n" : "\n";
            edits.add(new Edit(start(call),end(call),HELPER+".INSTANCE"));
            edits.add(new Edit(close,close,nl+BODY.replace("\n",nl)));
            return super.visitMethodInvocation(call,p);
        }
        String project() {
            scan(unit,null);
            StringBuilder out = new StringBuilder(input);
            edits.sort(Comparator.comparingInt(Edit::start).reversed());
            for (Edit e:edits) out.replace(e.start(),e.end(),e.replacement());
            return out.toString();
        }
    }
    public static void main(String[] args) throws Exception {
        require(args.length==4,"expected SOURCE_ROOT INPUT_LIST OLD_CLASSPATH NEW_OVERLAY");
        Path root=Path.of(args[0]).toRealPath(), dest=Path.of(args[3]).toAbsolutePath().normalize();
        require(!Files.exists(dest,LinkOption.NOFOLLOW_LINKS) && dest.getParent().toRealPath().equals(dest.getParent())
            && !dest.startsWith(root) && !root.startsWith(dest), "use a new, independent overlay");
        var files = new LinkedHashSet<Path>();
        for (String line:Files.readAllLines(Path.of(args[1]))) {
            Path filepath=Path.of(line);
            require(filepath.isAbsolute() && filepath.toRealPath().equals(filepath) && filepath.startsWith(root)
                && Files.isRegularFile(filepath,LinkOption.NOFOLLOW_LINKS) && filepath.toString().endsWith(".java")
                && Files.size(filepath)<=2_000_000 && files.add(filepath), "unreviewed Java input");
        }
        require(!files.isEmpty() && files.size()<=10000,"unbounded source set");
        var compiler=ToolProvider.getSystemJavaCompiler();
        var diag=new DiagnosticCollector<JavaFileObject>();
        var results = new ArrayList<Result>();
        try (var fm=compiler.getStandardFileManager(diag,Locale.ROOT,StandardCharsets.UTF_8)) {
            var task=(JavacTask)compiler.getTask(null,fm,diag,List.of("--release","17","-proc:none",
                "-implicit:none","-sourcepath","","-classpath",args[2]),null,fm.getJavaFileObjectsFromPaths(files));
            var units = new ArrayList<CompilationUnitTree>();
            task.parse().forEach(units::add);
            task.analyze();
            for(var d:diag.getDiagnostics()) if(d.getKind()==Diagnostic.Kind.ERROR)
                throw new IllegalArgumentException("old classpath could not attribute source: "+d);
            for (var u:units) {
                Path name=Path.of(u.getSourceFile().toUri());
                require(files.contains(name),"unknown attributed file");
                String input=u.getSourceFile().getCharContent(false).toString();
                var result=new Pass(task,u,input).project();
                if(!input.equals(result))results.add(new Result(name,input,result));
            }
        }
        require(results.size()==1, "expected exactly one owned identity consumer within this source set");
        for (var r:results) require(Files.readString(r.source()).equals(r.previous()),"source changed");
        Files.createDirectory(dest);
        for (var result:results) {
            Path path=root.relativize(result.source());
            Path file=dest.resolve(path);
            Files.createDirectories(file.getParent());
            Files.writeString(file,result.next(),StandardOpenOption.CREATE_NEW);
            System.out.println("CALLSITE "+path+" "+hash(result.previous())+" "+hash(result.next()));
        }
    }
}
