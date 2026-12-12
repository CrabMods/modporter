import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.lang.model.util.*;
import javax.tools.*;

/**
 * Qualified H1 source projection for the official-mappings state-key transition.
 * Source-side edits are selected by attributed owner, exact declaration,
 * annotations, use graph and return value shape. Never execute author code.
 * Do not enable a route from source match alone: check the pass contract
 * against both genuine game classpaths, AP descriptors and real callbacks.
 */
public final class StatePropertyRules {
    static final String STATE = "net.minecraft.world.level.block.state.";
    static final String HOLDER = STATE + "StateHolder";
    static final String PROPERTY = STATE + "properties.Property";
    static final String MIXIN = "org.spongepowered.asm.mixin.";
    static final String IM = "com.google.common.collect.ImmutableMap";
    static final String VALUES = "<" + PROPERTY + "<?>,java.lang.Comparable<?>>";
    static final String MAP = "it.unimi.dsi.fastutil.objects.Reference2ObjectArrayMap";
    static final String PAIR = "org.apache.commons.lang3.tuple.Pair";
    static final String PRED = "java.util.function.Predicate<"+STATE+"BlockState>";
    static final String KEY = "ModPorterPropertyKey";
    static final String KEY_SOURCE = """
                // Each target definition owns the canonical property it will query by reference.
                private record ModPorterPropertyKey(
                        net.minecraft.world.level.block.state.properties.Property<?> getLeft,
                        java.lang.Comparable<?> getRight) {
                    @Override public boolean equals(Object obj) {
                        return obj instanceof ModPorterPropertyKey key
                                && getLeft == key.getLeft && java.util.Objects.equals(getRight, key.getRight);
                    }
                    @Override public int hashCode() {
                        return java.lang.System.identityHashCode(getLeft) ^ java.util.Objects.hashCode(getRight);
                    }
                }
            """;
    record Edit(int start, int end, String replacement) {}
    record Result(Path source, String previous, String next) {}
    static void require(boolean b, String msg) { if(!b) throw new IllegalArgumentException(msg); }
    static String hash(String s) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
    }
    static final class Pass extends TreePathScanner<Void,Void> {
        final JavacTask task;
        final Trees trees;
        final Types types;
        final CompilationUnitTree unit;
        final SourcePositions positions;
        final String input;
        final Path file;
        final List<Edit> edits = new ArrayList<>();
        final List<Result> extras = new ArrayList<>();
        final String bridge;
        final Set<Element> wanted = new HashSet<>();
        final Map<Element,List<TreePath>> uses = new HashMap<>();
        int shadows, caches;
        Pass(JavacTask task,CompilationUnitTree unit, String input,String bridge){
            this.task=task;this.unit=unit;this.input=input;this.bridge=bridge;
            this.trees=Trees.instance(task);this.types=task.getTypes();this.positions=trees.getSourcePositions();
            this.file=Path.of(unit.getSourceFile().toUri());
        }
        int start(Tree t) {return Math.toIntExact(positions.getStartPosition(unit,t));}
        int end(Tree t) {return Math.toIntExact(positions.getEndPosition(unit,t));}
        String text(Tree t){return input.substring(start(t),end(t));}
        void edit(Tree t,String replacement){
            require(!text(t).contains("/")&&!text(t).contains("\\u"),"edited expression contains comments or escapes");
            edits.add(new Edit(start(t),end(t),replacement));
        }
        Element element(Tree t){return trees.getElement(TreePath.getPath(unit,t));}
        String erased(TypeMirror t){return types.erasure(t).toString();}
        String type(Tree t){return trees.getTypeMirror(TreePath.getPath(unit,t)).toString();}
        static Set<String> annotations(Element e){
            Set<String> a=new HashSet<>();
            for(var n:e.getAnnotationMirrors()){
                require(n.getElementValues().isEmpty(), "non-default annotation attributes");
                a.add(n.getAnnotationType().toString());
            }
            return a;
        }
        static boolean gameMixin(TypeElement e) {
            for(var a:e.getAnnotationMirrors())if(a.getAnnotationType().toString().equals(MIXIN+"Mixin")){
                var p=a.getElementValues();
                if (p.size()!=1)continue;
                var v=p.entrySet().iterator().next();
                if (!v.getKey().getSimpleName().contentEquals("value"))continue;
                if(v.getValue().getValue() instanceof List<?> list&&list.size()==1&&list.get(0) instanceof AnnotationValue av
                        && av.getValue() instanceof TypeMirror target && target.toString().equals(HOLDER))return true;
            }
            return false;
        }
        @Override public Void visitVariable(VariableTree node,Void p){
            var e=trees.getElement(getCurrentPath());
            if(e instanceof VariableElement f && f.getKind()==ElementKind.FIELD &&
                    f.getEnclosingElement() instanceof TypeElement owner){
                if(gameMixin(owner) && f.getSimpleName().contentEquals("values")
                        || f.asType().toString().equals("java.util.Map<"+PAIR+VALUES+","+PRED+">"))wanted.add(f);
            }
            return super.visitVariable(node,p);
        }
        void usage(){
            var e=trees.getElement(getCurrentPath());
            if(e!=null&&e.getKind()==ElementKind.FIELD)uses.computeIfAbsent(e,x->new ArrayList<>()).add(getCurrentPath());
        }
        @Override public Void visitIdentifier(IdentifierTree node,Void p){usage();return super.visitIdentifier(node,p);}
        @Override public Void visitMemberSelect(MemberSelectTree node,Void p){usage();return super.visitMemberSelect(node,p);}
        static TreePath up(TreePath p,int n){for(int i=0;i<n;i++)p=p.getParentPath();return p;}
        static boolean same(Tree a,Tree b){return a==b;}
        String helper(VariableElement field){
            var pkg=unit.getPackageName().toString();
            String[] parts=pkg.split("\\.");
            int i=Arrays.asList(parts).indexOf("mixin");
            require(i>=2 && i<parts.length-1 && i==Arrays.asList(parts).lastIndexOf("mixin"),"cannot prove a separate non-mixin package");
            Path base=file.getParent();
            for(int j=parts.length-1;j>=0;j--){
                require(base.getFileName().toString().equals(parts[j]),"source layout mismatch");
                base=base.getParent();
            }
            require(base.endsWith("src/main/java"),"unsupported source ownership");
            String target=String.join(".",Arrays.copyOf(parts,i))+".modporter.compat";
            Path out=base.resolve(target.replace('.','/')).resolve("ImmutableReferenceView.java");
            require(!Files.exists(out,LinkOption.NOFOLLOW_LINKS)&&bridge.startsWith("package testbridge;\n"),"new helper overlap or wrong template");
            extras.add(new Result(out,null,"package "+target+";"+bridge.substring("package testbridge;".length())));
            return target+".ImmutableReferenceView";
        }
        void shadow(VariableElement f,VariableTree node,List<TreePath> refs){
            require(f.asType().toString().equals(IM+VALUES)&&f.getModifiers().equals(Set.of(Modifier.PRIVATE))
                    && annotations(f).equals(Set.of(MIXIN+"Shadow",MIXIN+"Mutable",MIXIN+"Final"))
                    && node.getInitializer()==null && refs.size()==2 && ++shadows==1,"unreviewed property shadow ABI");
            System.out.println("SHADOW "+((TypeElement)f.getEnclosingElement()).getQualifiedName().toString().replace('.','/'));
            String adapter=helper(f);
            require(node.getType() instanceof ParameterizedTypeTree pt&&type(pt.getType()).equals(IM),"shadow not parameterized");
            edit(((ParameterizedTypeTree)node.getType()).getType(),MAP);
            int get=0,set=0;
            for(var ref:refs){
                require(ref.getLeaf() instanceof IdentifierTree,"nonlocal property receiver");
                Tree parent=up(ref,1).getLeaf();
                int count = parent instanceof ReturnTree ? 3 : 4;
                TreePath method=up(ref,count);
                require(method.getLeaf() instanceof MethodTree mt && mt.getBody()!=null
                        && mt.getBody().getStatements().size()==1
                        && mt.getModifiers().getFlags().equals(Set.of(Modifier.PUBLIC))
                        && mt.getTypeParameters().isEmpty() && mt.getThrows().isEmpty()
                        && annotations(trees.getElement(method)).equals(Set.of("java.lang.Override"))
                        && trees.getElement(method).getEnclosingElement().equals(f.getEnclosingElement()),"nontrivial getter/setter");
                MethodTree mt=(MethodTree)method.getLeaf();
                if(parent instanceof ReturnTree ret){
                    require(same(ret.getExpression(),ref.getLeaf()) && mt.getParameters().isEmpty()
                            && type(mt.getReturnType()).equals(IM+VALUES)&&++get==1,"property getter escapes");
                    edit(ref.getLeaf(),adapter+".unwrap("+text(ref.getLeaf())+")");
                }else{
                    require(parent instanceof AssignmentTree a&&same(a.getVariable(),ref.getLeaf())
                            &&a.getExpression() instanceof IdentifierTree &&mt.getParameters().size()==1
                            &&type(mt.getReturnType()).equals("void")
                            &&type(mt.getParameters().get(0)).equals(IM+VALUES)
                            &&element(mt.getParameters().get(0)).equals(element(a.getExpression()))
                            &&up(ref,2).getLeaf() instanceof ExpressionStatementTree expr&&same(expr.getExpression(),a)
                            &&++set==1,"property assignment is not a plain forwarded parameter");
                    Tree arg=((AssignmentTree)parent).getExpression();
                    edit(arg,adapter+".wrap("+text(arg)+")");
                }
            }
            require(get==1&&set==1,"shadow requires exactly one getter and setter");
        }
        boolean method(MethodInvocationTree call,String owner,String name){
            return element(call) instanceof ExecutableElement m && m.getSimpleName().contentEquals(name)
                    && ((TypeElement)m.getEnclosingElement()).getQualifiedName().contentEquals(owner);
        }
        static ExpressionTree receiver(MethodInvocationTree call){
            require(call.getMethodSelect() instanceof MemberSelectTree,"implicit receiver");
            return ((MemberSelectTree)call.getMethodSelect()).getExpression();
        }
        void cache(VariableElement f,VariableTree node,List<TreePath> refs){
            require(f.getModifiers().equals(Set.of(Modifier.PRIVATE,Modifier.STATIC,Modifier.FINAL))
                    && annotations(f).isEmpty() && node.getInitializer() instanceof NewClassTree nc&&nc.getClassBody()==null
                    &&nc.getArguments().isEmpty()&&type(nc).equals("java.util.concurrent.ConcurrentHashMap<"+PAIR+VALUES+","+PRED+">")
                    && refs.size()==1 && ++caches==1,"unreviewed private property cache");
            TreePath ref=refs.get(0);
            require(ref.getLeaf() instanceof IdentifierTree && up(ref,2).getLeaf() instanceof MethodInvocationTree c
                    &&method(c,"java.util.Map","computeIfAbsent")&&receiver(c)==ref.getLeaf()
                    && c.getArguments().size()==2&& c.getArguments().get(0) instanceof MethodInvocationTree pair
                    && method(pair,PAIR,"of")&&pair.getArguments().size()==2&&pair.getTypeArguments().isEmpty()
                    &&element(receiver(pair)) instanceof TypeElement && pair.getArguments().get(0) instanceof IdentifierTree pr
                    &&erased(element(pr).asType()).equals(PROPERTY)&&pair.getArguments().get(1) instanceof IdentifierTree
                    && c.getArguments().get(1) instanceof LambdaExpressionTree lambda
                    &&lambda.getParameters().size()==1&&lambda.getBody() instanceof BlockTree
                    &&up(ref,3).getLeaf() instanceof ReturnTree ret&&ret.getExpression()==c,"cache use is not a direct computeIfAbsent");
            var call=(MethodInvocationTree)up(ref,2).getLeaf();
            var pair=(MethodInvocationTree)call.getArguments().get(0);
            var fn=(LambdaExpressionTree)call.getArguments().get(1);
            var arg=fn.getParameters().get(0);
            require(start(arg)>=0 && text(arg).equals(arg.getName().toString()),"explicit cache lambda type");
            var body=((BlockTree)fn.getBody()).getStatements();
            require(body.size()==3 && body.get(0) instanceof VariableTree value
                    && value.getInitializer() instanceof MethodInvocationTree right && method(right,PAIR,"getRight")
                    && element(receiver(right)).equals(element(arg)) && body.get(1) instanceof VariableTree prop
                    && prop.getInitializer() instanceof MethodInvocationTree left && method(left,PAIR,"getLeft")
                    && element(receiver(left)).equals(element(arg))
                    && body.get(2) instanceof ReturnTree ret && ret.getExpression() instanceof LambdaExpressionTree lambda
                    && lambda.getParameters().size()==1&&lambda.getBody() instanceof MethodInvocationTree equals
                    && method(equals,"java.lang.Object","equals")&& equals.getArguments().size()==1
                    && element(equals.getArguments().get(0)).equals(element(value))
                    && receiver(equals) instanceof MethodInvocationTree get && method(get,HOLDER,"getValue")
                    && element(receiver(get)).equals(element(lambda.getParameters().get(0)))
                    && get.getArguments().size()==1&&element(get.getArguments().get(0)).equals(element(prop)),
                    "cache lambda is not exclusively an identity-sensitive getValue predicate");
            ClassTree owner=(ClassTree)trees.getTree(f.getEnclosingElement());
            require(owner.getKind()==Tree.Kind.CLASS && owner.getModifiers().getAnnotations().isEmpty()
                    && unit.getTypeDecls().contains(owner) && !input.contains(KEY) && up(ref,4).getParentPath()!=null,
                    "unreviewed cache owner or helper collision");
            edit(((ParameterizedTypeTree)node.getType()).getTypeArguments().get(0),KEY);
            edit(pair.getMethodSelect(),"new "+KEY);
            int close=end(owner)-1;
            String nl=input.contains("\r\n")?"\r\n":"\n";
            require(close>0&&input.charAt(close)=='}',"cannot locate class end");
            edits.add(new Edit(close,close,nl+KEY_SOURCE.replace("\n",nl)));
        }
        String project(){
            scan(unit,null);
            if(wanted.isEmpty())return input;
            require(!input.contains("\\u")&&!input.replace("\r\n","").contains("\r")&&(!input.contains("\r\n")||!input.replace("\r\n","").contains("\n")),"source escapes or mixed endings");
            for(Element e:wanted){
                var field=(VariableElement)e;
                var declaration=(VariableTree)trees.getTree(e);
                List<TreePath> refs=uses.getOrDefault(e,List.of());
                if(gameMixin((TypeElement)e.getEnclosingElement()))shadow(field,declaration,refs);
                else cache(field,declaration,refs);
            }
            StringBuilder out=new StringBuilder(input);
            edits.sort(Comparator.comparingInt(Edit::start).reversed());
            int limit=out.length();
            for(var ed:edits){
                require(ed.end()<=limit&&ed.start()>=0&&ed.end()>=ed.start(),"conflicting edits");
                out.replace(ed.start(),ed.end(),ed.replacement());
                limit=ed.start();
            }
            return out.toString();
        }
    }
    public static void main(String[] args) throws Exception {
        require(args.length==5,"expected SOURCE_ROOT INPUT_LIST OLD_CLASSPATH NEW_OVERLAY BRIDGE_TEMPLATE");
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
                var pass=new Pass(task,u,input,Files.readString(Path.of(args[4])));
                var result=pass.project();
                results.addAll(pass.extras);
                if(!input.equals(result))results.add(new Result(name,input,result));
            }
        }
        require(results.stream().filter(r->r.previous()==null).count()==1
                && results.size()==3, "need exactly one property shadow, bridge and bound predicate cache");
        for (var r:results) require(r.previous()==null?!Files.exists(r.source(),LinkOption.NOFOLLOW_LINKS):Files.readString(r.source()).equals(r.previous()),"source changed");
        Files.createDirectory(dest);
        for (var result:results) {
            Path path=root.relativize(result.source());
            Path file=dest.resolve(path);
            Files.createDirectories(file.getParent());
            Files.writeString(file,result.next(),StandardOpenOption.CREATE_NEW);
            System.out.println("CALLSITE "+path+" "+(result.previous()==null?"NEW":hash(result.previous()))+" "+hash(result.next()));
        }
    }
}
