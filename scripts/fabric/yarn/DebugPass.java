import com.google.gson.Gson;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.jar.JarFile;
import java.util.stream.Collectors;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;


/** Keep raw debug mode observable even when the new renderer hides its HUD. */
public final class DebugPass {
    private DebugPass() {}
    static final String BASE="net.minecraft.client.";
    static final String CLIENT=BASE+"MinecraftClient";
    static final String DEBUG=BASE+"gui.hud.DebugHud";
    static final String OPTIONS=BASE+"option.GameOptions";
    static final String ACCESS="org.spongepowered.asm.mixin.gen.Accessor";
    static final String LIST="java.util.List";
    static final String POLICY="fabric.yarn-debug-raw-switch.v1";
    static final String PREFIX="ModPorterRawDebug";
    static final String CALLBACK="org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable";
    static final String VALUE=CALLBACK+"#getReturnValue()";

    static final class Unsupported extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
        Unsupported(String why) { super("unsupported debug scope: "+why); }
    }

    static void need(boolean ok,String why) {
        if (!ok) throw new Unsupported(why);
    }

    record Site(String path,long line,String method,String sha256) {}
    record Usage(Scan scan,MemberSelectTree node,String receiver,ExecutableElement method) {}
    record Call(Scan scan,MethodInvocationTree node,ExecutableElement callee,ExecutableElement method) {}
    record Hook(Scan scan,ExecutableElement method) {}
    record Report(String intent,String owner,String path,String mixin,String getter,List<YarnPass.Problem> targetErrors) {}

    static final class Graph {
        final List<Usage> usages=new ArrayList<>();
        final List<Call> calls=new ArrayList<>();
        final List<Hook> hooks=new ArrayList<>();
        final Set<String> clients;
        final List<YarnPass.Problem> errors=new ArrayList<>();
        Usage usage;
        Hook hook;
        String accessor, path, getter, owner;

        Graph(Set<String> clients) { this.clients=clients; }

        void connect() {
            need(usages.size()==1 && hooks.size()==1,"one raw read and one mandatory debug callback required");
            usage=usages.getFirst();
            hook=hooks.getFirst();
            owner=hook.scan().name(hook.method().getEnclosingElement());
            need(clients.contains(owner) && usage.scan()!=hook.scan(),"unregistered or inlined callback");
            var matches=calls.stream().filter(c -> c.callee().equals(usage.method())).toList();
            need(matches.size()==1 && matches.getFirst().scan()==hook.scan()
                    && hook.method().equals(matches.getFirst().method()),"unmatched or additional debug consumers");
            var arg=matches.getFirst().node().getArguments().getFirst();
            need(arg instanceof MethodInvocationTree read && read.getArguments().isEmpty()
                    && read.getMethodSelect() instanceof MemberSelectTree getterRef
                    && hook.scan().resolved(getterRef.getExpression()).equals(hook.method().getParameters().getFirst())
                    && hook.scan().resolved(read) instanceof ExecutableElement fn && hook.scan().key(fn).equals(VALUE),
                    "must pass the callback result directly");
            String packageName=hook.scan().unit.getPackageName().toString();
            String suffix=YarnContract.sha(owner.getBytes(StandardCharsets.UTF_8)).substring(0,12);
            String simple=PREFIX+suffix;
            accessor=packageName+"."+simple;
            getter="modporter$"+suffix+"$getShowDebugHud";
            path=hook.scan().path.substring(0,hook.scan().path.lastIndexOf('/')+1)+simple+".java";
        }

        String edited() {
            var scan=usage.scan();
            var t=usage.node();
            return scan.text.substring(0,scan.start(t))+"(("+accessor+") "+usage.receiver()
                    +".getDebugHud())."+getter+"()"+scan.text.substring(scan.end(t));
        }
        String source() {
            return """
                    package %s;

                    @org.spongepowered.asm.mixin.Mixin(net.minecraft.client.gui.hud.DebugHud.class)
                    public interface %s {
                        // shouldShowDebugHud also checks hudHidden. A direct caller
                        // previously observed the raw F3 switch instead.
                        @org.spongepowered.asm.mixin.gen.Accessor("showDebugHud")
                        boolean %s();
                    }
                    """.formatted(hook.scan().unit.getPackageName(),accessor.substring(accessor.lastIndexOf('.')+1),getter);
        }
        String intent(String basis) {
            var impact=new LinkedHashMap<String,Object>();
            impact.put("schema",1);
            impact.put("rule",POLICY);
            impact.put("basis_sha256",basis);
            impact.put("source_read",usage.scan().site(usage.method(),usage.node()));
            impact.put("source_hook",hook.scan().site(hook.method(),hook.scan().trees.getTree(hook.method())));
            impact.put("old",OPTIONS+"#debugEnabled:Z");
            impact.put("new",DEBUG+"#showDebugHud:Z");
            impact.put("target",DEBUG+"#getLeftText()Ljava/util/List;@RETURN");
            impact.put("client_mixin",owner);
            impact.put("client_accessor",accessor+"#"+getter+"()");
            impact.put("delta","Only when HUD is hidden, a screen is open and debug is on, follow native target rendering: no debug layer and no extra line for that frame.");
            impact.put("preserve",List.of("Raw debug toggle in the existing public handler, including direct calls",
                    "Same normal debug hook, guards, list identity, order and content",
                    "No new rendering or change to other HUD layers"));
            impact.put("alternative","Hold. Never replace the raw switch with shouldShowDebugHud or force an extra draw.");
            return new Gson().toJson(impact)+"\n";
        }
    }

    static final class Scan extends YarnPass.Visit {
        final Graph graph;
        ExecutableElement current;
        Scan(JavacTask task,CompilationUnitTree unit,String path,Graph graph) throws IOException {
            super(task,unit,path);
            this.graph=graph;
            need(!text.contains(PREFIX) && !text.contains("modporter$"),"generated accessor collision");
        }
        Site site(ExecutableElement method,Tree pos) {
            return new Site(path,line(start(pos)),key(method),YarnContract.sha(text.getBytes(StandardCharsets.UTF_8)));
        }
        @Override public Void visitMethod(MethodTree t,Void unused) {
            var outer=current;
            current=(ExecutableElement)trees.getElement(getCurrentPath());
            try {
                if (mixin().equals(DEBUG)) {
                    for (var ann:t.getModifiers().getAnnotations()) {
                        if (!annotation(ann).equals(YarnPass.INJECT)) continue;
                        var attr=values(ann);
                        if (!"getLeftText".equals(literal(attr.get("method")))) continue;
                        need(attr.keySet().equals(Set.of("method","at")) && at(attr).equals("RETURN")
                                && t.getModifiers().getAnnotations().size()==1 && current!=null
                                && !current.getModifiers().contains(Modifier.STATIC)
                                && current.getReturnType().getKind()==TypeKind.VOID
                                && current.getParameters().size()==1
                                && current.getParameters().getFirst().asType().toString().equals(
                                        CALLBACK+"<java.util.List<java.lang.String>>"),
                                "the existing debug injector must observe getLeftText returns");
                        graph.hooks.add(new Hook(this,current));
                    }
                }
                return super.visitMethod(t,unused);
            } finally { current=outer; }
        }
        @Override public Void visitMethodInvocation(MethodInvocationTree t,Void unused) {
            if (trees.getElement(getCurrentPath()) instanceof ExecutableElement invoked
                    && args(invoked).equals("("+LIST+")")) graph.calls.add(new Call(this,t,invoked,current));
            return super.visitMethodInvocation(t,unused);
        }
        @Override public Void visitMemberSelect(MemberSelectTree t,Void unused) {
            if (trees.getElement(getCurrentPath()) instanceof VariableElement field
                    && name(field.getEnclosingElement()).equals(OPTIONS)
                    && field.getSimpleName().contentEquals("debugEnabled")) read(t,field);
            return super.visitMemberSelect(t,unused);
        }
        void read(MemberSelectTree t,VariableElement field) {
            var p=getCurrentPath().getParentPath();
            if (current==null || !current.getModifiers().equals(Set.of(Modifier.PUBLIC))
                    || !args(current).equals("("+LIST+")") || current.getReturnType().getKind()!=TypeKind.VOID
                    || !current.getParameters().getFirst().asType().toString().equals("java.util.List<java.lang.String>")
                    || field.asType().getKind()!=TypeKind.BOOLEAN || !(t.getExpression() instanceof MemberSelectTree opts)
                    || !opts.getIdentifier().contentEquals("options") || !(resolved(opts) instanceof VariableElement option)
                    || !name(option.getEnclosingElement()).equals(CLIENT)
                    || !(opts.getExpression() instanceof IdentifierTree mc)
                    || !(resolved(mc) instanceof VariableElement value) || value.getKind()!=ElementKind.LOCAL_VARIABLE
                    || !value.asType().toString().equals(CLIENT) || !(trees.getTree(value) instanceof VariableTree local)
                    || !(local.getInitializer() instanceof MethodInvocationTree init)
                    || !(resolved(init) instanceof ExecutableElement acquire) || !key(acquire).equals(CLIENT+"#getInstance()")
                    || !raw(t).equals(raw(mc)+".options.debugEnabled")
                    || p.getLeaf().getKind()!=Tree.Kind.LOGICAL_COMPLEMENT
                    || !(p.getParentPath().getLeaf() instanceof ParenthesizedTree)
                    || !(p.getParentPath().getParentPath().getLeaf() instanceof IfTree branch)
                    || branch.getElseStatement()!=null || !(branch.getThenStatement() instanceof ReturnTree))
                throw new Unsupported("not a public raw-debug early return");
            graph.usages.add(new Usage(this,t,raw(mc),current));
        }
    }

    static final class Target extends YarnPass.Visit {
        final Map<String,Integer> counts;
        final Graph graph;
        Target(JavacTask task,CompilationUnitTree unit,String path,Map<String,Integer> counts,Graph graph)
                throws IOException {
            super(task,unit,path);
            this.counts=counts;
            this.graph=graph;
        }
        @Override public Void visitMethodInvocation(MethodInvocationTree t,Void unused) {
            if (trees.getElement(getCurrentPath()) instanceof ExecutableElement m)
                counts.merge(key(m),1,Integer::sum);
            return super.visitMethodInvocation(t,unused);
        }
        @Override public Void visitMethod(MethodTree t,Void unused) {
            if (path.equals(graph.path)) {
                need(trees.getElement(getCurrentPath()) instanceof ExecutableElement method
                        && key(method).equals(graph.accessor+"#"+graph.getter+"()")
                        && method.getReturnType().getKind()==TypeKind.BOOLEAN && mixin().equals(DEBUG)
                        && t.getModifiers().getAnnotations().size()==1,"unexpected accessor method");
                var annotation=t.getModifiers().getAnnotations().getFirst();
                need(annotation(annotation).equals(ACCESS) && "showDebugHud".equals(literal(values(annotation).get("value"))),
                        "accessor does not reference the raw debug field");
                counts.merge("accessor",1,Integer::sum);
            }
            return super.visitMethod(t,unused);
        }
    }
    static void sdk(Path old,Path fresh) throws IOException {
        try (var a=new JarFile(old.toFile(),false);var b=new JarFile(fresh.toFile(),false)) {
            PayloadPass.verifyClass(a,"net.minecraft.client.MinecraftClient",
                    "b169dfa22b13534a27b0f5bbc19a966ccbdb59c89cf84f7e02cbbb6e6547e71f");
            PayloadPass.verifyClass(a,"net.minecraft.client.gui.hud.InGameHud",
                    "40b69b99098256310be75362615111c8a2ea3bc7f18b5f2bd444776da50e6617");
            PayloadPass.verifyClass(a,"net.minecraft.client.gui.hud.DebugHud",
                    "7db934f2f55d5c595760b06d4c4baddf02f861cc3fcd66dc84444f0a21e91197");
            PayloadPass.verifyClass(a,"net.minecraft.client.option.GameOptions",
                    "fd2c419a4d1c9388f3a304149dbf01e5d0433b6ae76027b069f84821a977675f");
            PayloadPass.verifyClass(a,"net.minecraft.client.render.GameRenderer",
                    "bda0d28b63c1f1bbc52d2d8d43501756129c03072dbb175824c908eb173b91db");
            PayloadPass.verifyClass(b,"net.minecraft.client.MinecraftClient",
                    "0f949c4de827224311c918d83a912e21a7ad079663ba5bee8c77dba13522afdc");
            PayloadPass.verifyClass(b,"net.minecraft.client.gui.hud.InGameHud",
                    "c49911bc81fd8fec75939050deaf46f3a171f19c001e5a32de5d0475b4d71cff");
            PayloadPass.verifyClass(b,"net.minecraft.client.gui.hud.DebugHud",
                    "65705fb5cb927afe87df08f67634a5668e6df912d9ee62c061d165089e5c0873");
            PayloadPass.verifyClass(b,"net.minecraft.client.option.GameOptions",
                    "33ca2227a0505057972550ca510570bd6019effe18884673b51c6b2ed69a4251");
            PayloadPass.verifyClass(b,"net.minecraft.client.render.GameRenderer",
                    "134b992bfb5d067e468690d50fb42a4ebd6364bb4dc11c48578cc65f17a98c34");
            PayloadPass.verifyClass(b,"net.minecraft.client.gui.LayeredDrawer",
                    "e4f58c9cfa4a9114d0a013dfa9373e8e041d6bbe9df70c8a15f3354cb7b0789a");
        }
    }
    static void run(Graph graph,Path base,List<String> paths,String cp,boolean old) throws IOException {
        var compiler=ToolProvider.getSystemJavaCompiler();
        var diag=new DiagnosticCollector<JavaFileObject>();
        try (var fm=compiler.getStandardFileManager(diag,Locale.ROOT,StandardCharsets.UTF_8)) {
            var inputs=paths.stream().map(base::resolve).toList();
            var task=(JavacTask)compiler.getTask(null,fm,diag,List.of("--release",old?"17":"21","-proc:none",
                    "-implicit:none","-Xmaxerrs","512","-sourcepath","empty","-processorpath","empty","-classpath",cp),
                    null,fm.getJavaFileObjectsFromPaths(inputs));
            List<CompilationUnitTree> units=new ArrayList<>();
            task.parse().forEach(units::add);
            task.analyze();
            var errors=diag.getDiagnostics().stream().filter(d -> d.getKind()==Diagnostic.Kind.ERROR).toList();
            need(units.size()==paths.size() && errors.size()<512,"incomplete analysis");
            Set<String> checked=old?Set.of():Set.of(graph.usage.scan().path,graph.hook.scan().path,graph.path);
            for (var d:errors) {
                String path=d.getSource()==null ? "" : YarnPass.name(base,d.getSource());
                need(!old && paths.contains(path) && !checked.contains(path),"error in debug graph: "
                        +path+":"+d.getLineNumber()+" "+d.getMessage(Locale.ROOT));
                graph.errors.add(new YarnPass.Problem(path,d.getLineNumber(),d.getCode()));
            }
            var counts=new HashMap<String,Integer>();
            for (var unit:units) {
                String path=YarnPass.name(base,unit.getSourceFile());
                need(paths.contains(path),"unknown compilation unit");
                if (old) new Scan(task,unit,path,graph).scan(unit,null);
                else if (checked.contains(path)) new Target(task,unit,path,counts,graph).scan(unit,null);
            }
            if (old) graph.connect();
            else need(counts.getOrDefault(CLIENT+"#getDebugHud()",0)==1
                    && counts.getOrDefault(graph.accessor+"#"+graph.getter+"()",0)==1
                    && counts.getOrDefault("accessor",0)==1
                    && counts.getOrDefault(DEBUG+"#shouldShowDebugHud()",0)==0,"missing target raw get or accessor");
        }
    }

    public static void main(String[] argv) throws IOException {
        need(argv.length==11 || argv.length==13,"source, draft, output, lists, APIs, classpaths, basis and mixin owners");
        Path base=Path.of(argv[0]).toRealPath(), draft=Path.of(argv[1]).toRealPath();
        Path out=Path.of(argv[2]).toAbsolutePath().normalize();
        need(!out.startsWith(base) && !out.startsWith(draft) && !Files.exists(out,LinkOption.NOFOLLOW_LINKS)
                && argv[9].matches("[0-9a-f]{64}"),"independent output and pinned basis required");
        var before=FoodPass.paths(base,Path.of(argv[3]));
        var after=FoodPass.paths(draft,Path.of(argv[4]));
        need(after.containsAll(before),"missing source");
        var graph=new Graph(Set.copyOf(Files.readAllLines(Path.of(argv[10]))));
        try {
            run(graph,base,before,argv[7],true);
            for (Scan scan:List.of(graph.usage.scan(),graph.hook.scan())) {
                need(Files.readString(draft.resolve(scan.path)).equals(scan.text),"upstream changed debug family");
            }
            need(after.stream().noneMatch(n -> n.equalsIgnoreCase(graph.path)),"duplicate accessor");
        } catch (Unsupported e) {
            if (argv.length!=11) throw e;
            System.out.println(new Gson().toJson(Map.of("held",e.getMessage())));
            return;
        }
        sdk(Path.of(argv[5]),Path.of(argv[6]));
        String intent=graph.intent(argv[9]);
        if (argv.length==13) {
            byte[] supplied=Files.readAllBytes(Path.of(argv[11]));
            need(YarnContract.sha(supplied).equals(argv[12])
                    && Arrays.equals(supplied,intent.getBytes(StandardCharsets.UTF_8)),
                    "stale or ambiguous debug impact");
            Files.createDirectory(out);
            for (String name:after) {
                Path target=out.resolve(name);
                Files.createDirectories(target.getParent());
                if (!name.equals(graph.usage.scan().path)) Files.copy(draft.resolve(name),target);
                else Files.writeString(target,graph.edited(),StandardOpenOption.CREATE_NEW);
            }
            Files.writeString(out.resolve(graph.path),graph.source(),StandardOpenOption.CREATE_NEW);
            after.add(graph.path);
            run(graph,out,after,argv[8],false);
        }
        System.out.println(new Gson().toJson(new Report(intent,graph.owner,graph.path,graph.accessor,graph.getter,graph.errors)));
    }
}
