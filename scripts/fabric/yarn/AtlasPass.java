import com.google.gson.Gson;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.jar.JarFile;

import static javax.lang.model.element.Modifier.*;

/** Attributed old GUI cell families. Never infer texture intent from a field/owner spelling. */
public final class AtlasPass {
    private AtlasPass() {}
    static final String POLICY="fabric.yarn-hud-atlas.v1";
    static final String ID=YarnContract.ID;
    static final String GUI="net.minecraft.client.gui.DrawContext";
    static final String DRAW=GUI+"#drawTexture("+ID+",";
    static final String SHORT="int,int,int,int,int,int)";
    static final String LONG="int,int,int,float,float,int,int,int,int)";
    static final String BIND="net.minecraft.client.texture.TextureManager#bindTexture("+ID+")";
    static final String SHADER="com.mojang.blaze3d.systems.RenderSystem#setShaderTexture(int,"+ID+")";

    static final class Unsupported extends IllegalArgumentException {
        private static final long serialVersionUID=1L;
        Unsupported(String why) { super("unsupported HUD atlas: "+why); }
    }
    static void need(boolean ok,String why) { if(!ok) throw new Unsupported(why); }
    static String sha(String s) { return YarnContract.sha(s.getBytes(StandardCharsets.UTF_8)); }
    static boolean sheetArgs(List<? extends ExpressionTree> args) {
        var values=args.stream().map(YarnPass.Visit::literal).toList();
        return values.equals(List.of(AtlasCells.LEGACY))
                || values.equals(List.of("minecraft:"+AtlasCells.LEGACY)) || values.equals(List.of("minecraft",AtlasCells.LEGACY));
    }

    record Declaration(Scan scan,VariableElement symbol,VariableTree node) {}
    record Site(String path,long line,String caller,String source,String callSha256,List<Integer> cells) {}
    record Edit(int start,int end,String before,String replacement) {}
    record Report(String intent,List<Site> sites,String helper,String mixin,String getter,
                  List<YarnPass.Problem> targetErrors) {}

    static final class Scan extends YarnPass.Visit {
        final Graph graph;
        Scan(JavacTask task,CompilationUnitTree unit,String path,Graph graph) throws IOException {
            super(task,unit,path);
            this.graph=graph;
            need(!text.contains(graph.simple) && !text.contains(graph.accessorName) && !text.contains(graph.getter),
                    "source name collision");
        }
        MethodTree currentMethod(Tree ref) {
            for(var p=TreePath.getPath(unit,ref);p!=null;p=p.getParentPath()) {
                if(p.getLeaf() instanceof MethodTree m) return m;
                if(p.getLeaf() instanceof ClassTree || p.getLeaf() instanceof LambdaExpressionTree) return null;
            }
            return null;
        }
        @Override public Void visitNewClass(NewClassTree t,Void v) {
            if (resolved(t) instanceof ExecutableElement ctor && name(ctor.getEnclosingElement()).equals(ID)
                    && sheetArgs(t.getArguments())) {
                var parent=AtlasBounds.parent(this,t);
                need(parent instanceof VariableTree f && f.getInitializer()==t && resolved(f) instanceof VariableElement item
                                && item.getKind()==ElementKind.FIELD && item.getModifiers().containsAll(Set.of(STATIC,FINAL))
                                && item.asType().toString().equals(ID) && t.getClassBody()==null,
                        "expected stable Identifier field");
                var field=(VariableTree)parent;
                graph.defs.add(new Declaration(this,(VariableElement)resolved(field),field));
            }
            return super.visitNewClass(t,v);
        }

        void read(Tree ref) {
            if (trees.getElement(getCurrentPath()) instanceof VariableElement el)
                graph.reads.computeIfAbsent(el,k->new ArrayList<>()).add(new AtlasBounds.Read(this,ref,el));
        }
        @Override public Void visitIdentifier(IdentifierTree t,Void v) {
            read(t);
            return super.visitIdentifier(t,v);
        }
        @Override public Void visitMemberSelect(MemberSelectTree t,Void v) {
            read(t);
            return super.visitMemberSelect(t,v);
        }
        void write(Tree t,ExpressionTree lhs,ExpressionTree rhs) {
            ExpressionTree target=lhs;
            while(target instanceof ParenthesizedTree p) target=p.getExpression();
            if (resolved(target) instanceof VariableElement el)
                graph.writes.computeIfAbsent(el,k->new ArrayList<>()).add(new AtlasBounds.Write(this,t,lhs,rhs));
        }
        @Override public Void visitAssignment(AssignmentTree t,Void v) {
            write(t,t.getVariable(),t.getExpression());
            return super.visitAssignment(t,v);
        }
        @Override public Void visitCompoundAssignment(CompoundAssignmentTree t,Void v) {
            write(t,t.getVariable(),t.getExpression());
            return super.visitCompoundAssignment(t,v);
        }
        @Override public Void visitUnary(UnaryTree t,Void v) {
            switch(t.getKind()) {
                case PREFIX_INCREMENT,POSTFIX_INCREMENT,PREFIX_DECREMENT,POSTFIX_DECREMENT -> write(t,t.getExpression(),null);
                default -> { }
            }
            return super.visitUnary(t,v);
        }

        void site(Tree ref) {
            var use=AtlasBounds.parent(this,ref);
            var method=currentMethod(ref);
            need(use instanceof MethodInvocationTree && method!=null && resolved(method) instanceof ExecutableElement
                    && AtlasBounds.parent(this,use) instanceof ExpressionStatementTree,
                    "not a standalone draw or binding");
            var call=(MethodInvocationTree)use;
            var args=call.getArguments();
            need((ref instanceof IdentifierTree || ref instanceof MemberSelectTree field
                    && resolved(field.getExpression()) instanceof TypeElement)
                    && call.getTypeArguments().isEmpty()
                    && call.getMethodSelect() instanceof MemberSelectTree
                    && resolved(call) instanceof ExecutableElement f && f.getReturnType().getKind()==TypeKind.VOID,
                    "dynamic qualifier or unknown call");
            var sel=(MemberSelectTree)call.getMethodSelect();
            String source=key((ExecutableElement)resolved(call));
            String caller=key((ExecutableElement)resolved(method));
            List<Integer> covered=new ArrayList<>();
            int a=start(ref), b=end(ref);
            String replacement;
            if (source.equals(BIND) || source.equals(SHADER)) {
                need(args.getLast()==ref && (!source.equals(SHADER)
                        || resolved(sel.getExpression()) instanceof TypeElement
                        && args.getFirst() instanceof LiteralTree value && Integer.valueOf(0).equals(value.getValue())),
                        "unexpected bind form or shader channel");
                replacement=graph.helper+".sheet("+raw(ref)+")";
            } else {
                boolean z=source.equals(DRAW+LONG);
                var context=sel.getExpression();
                need((z || source.equals(DRAW+SHORT)) && args.getFirst()==ref && context instanceof IdentifierTree
                        && resolved(context) instanceof VariableElement c && c.asType().toString().equals(GUI)
                        && (c.getKind()==ElementKind.LOCAL_VARIABLE || c.getKind()==ElementKind.PARAMETER)
                        && raw(sel).equals(raw(context)+".drawTexture")
                        && text.substring(end(sel),a).matches("\\s*\\(\\s*"),"unknown consumer or decorated draw");
                var proof=new AtlasBounds.Domain(this);
                int n=z?4:3;
                var us=proof.value(args.get(n));
                var vs=proof.value(args.get(n+1));
                need(proof.value(args.get(n+2)).equals(Set.of(9)) && proof.value(args.get(n+3)).equals(Set.of(9))
                        && (!z || proof.value(args.get(n+4)).equals(Set.of(256))
                        && proof.value(args.get(n+5)).equals(Set.of(256))),"non-cell draw extent");
                for (int v:vs) for (int u:us) {
                    need(u>=0 && u<=247 && v>=0 && v<=247,"out of range");
                    int slot=u+256*v;
                    AtlasCells.base(slot);
                    covered.add(slot);
                    graph.slots.add(slot);
                }
                need(!covered.isEmpty(),"empty draw domain");
                a=start(call);
                b=start(ref);
                replacement=graph.helper+".draw("+raw(context)+", ";
            }
            // These method bodies must still be byte-identical in the upstream draft.
            var body=method.getBody();
            need(body!=null && a>=start(body) && b<=end(body),"not in method body");
            String target=graph.current.get(path);
            int at=target.indexOf(raw(body));
            need(at>=0 && at==target.lastIndexOf(raw(body)),"changed or ambiguous method body");
            int offset=at-start(body);
            var edit=new Edit(a+offset,b+offset,text.substring(a,b),replacement);
            graph.edits.computeIfAbsent(path,k->new ArrayList<>()).add(edit);
            graph.sites.add(new Site(path,line(start(call)),caller,source,sha(raw(call)),List.copyOf(covered)));
            graph.original.put(path,sha(text));
        }
    }

    static final class Graph {
        final Map<String,String> current=new TreeMap<>();
        final Map<String,String> original=new TreeMap<>();
        final Map<VariableElement,List<AtlasBounds.Read>> reads=new HashMap<>();
        final Map<VariableElement,List<AtlasBounds.Write>> writes=new HashMap<>();
        final List<Declaration> defs=new ArrayList<>();
        final List<Site> sites=new ArrayList<>();
        final Map<String,List<Edit>> edits=new TreeMap<>();
        final TreeSet<Integer> slots=new TreeSet<>();
        final List<YarnPass.Problem> errors=new ArrayList<>();
        final String pkg,mix,simple,accessorName,helper,accessor,getter,type,resource,namespace;
        final String bridgePath,accessPath;
        String field;

        Graph(List<String> settings) {
            need(settings.size()==6 && settings.stream().allMatch(s->s.matches("[a-zA-Z0-9_./-]+")
                    && !s.contains("..") && !s.startsWith("/") && s.length()<=384),"invalid owners");
            pkg=settings.get(0);
            mix=settings.get(1);
            namespace=settings.get(2);
            String suffix=settings.get(3);
            need(pkg.matches("[a-zA-Z_][a-zA-Z_0-9]*(?:\\.[a-zA-Z_][a-zA-Z_0-9]*)*") &&
                    mix.matches("[a-zA-Z_][a-zA-Z_0-9]*(?:\\.[a-zA-Z_][a-zA-Z_0-9]*)*")
                    && namespace.matches("[a-z][a-z0-9_-]{1,63}") && suffix.matches("[0-9a-f]{12}"),"unsafe names");
            simple="ModPorterHud"+suffix;
            accessorName="ModPorterHudPixels"+suffix;
            helper=pkg+"."+simple;
            accessor=mix+"."+accessorName;
            getter="modporter$"+suffix+"$atlasPixels";
            resource="modporter/hud_"+suffix;
            type=namespace+":"+resource;
            bridgePath=settings.get(4)+"/"+helper.replace('.','/')+".java";
            accessPath=settings.get(5)+"/"+accessor.replace('.','/')+".java";
        }

        void connect() {
            need(defs.size()==1,"requires unique legacy HUD source");
            var d=defs.getFirst();
            field=d.scan().name(d.symbol().getEnclosingElement())+"#"+d.symbol().getSimpleName();
            need(!writes.containsKey(d.symbol()),"rebound sheet");
            original.put(d.scan().path,sha(d.scan().text));
            var refs=reads.getOrDefault(d.symbol(),List.of());
            need(!refs.isEmpty() && refs.size()<=128,"missing or excessive sheet references");
            for (var ref:refs) ref.scan().site(ref.node());
            need(!slots.isEmpty() && sites.size()==refs.size(),"partial draw family");
            for (String n:current.keySet())
                need(!n.equalsIgnoreCase(bridgePath) && !n.equalsIgnoreCase(accessPath),"generated type collision");
        }

        String edit(String path) {
            String before=current.get(path);
            var changes=edits.getOrDefault(path,List.of());
            var out=new StringBuilder(before);
            int end=before.length();
            for (Edit e:changes.stream().sorted(Comparator.comparingInt(Edit::start).reversed()).toList()) {
                need(e.end()<=end && e.start()>=0 && before.substring(e.start(),e.end()).equals(e.before()),
                        "overlapping or stale call site");
                out.replace(e.start(),e.end(),e.replacement());
                end=e.start();
            }
            return out.toString();
        }

        String source(AtlasCells.Data data) {
            return data.source().replace("@PKG@",pkg).replace("@CLASS@",simple)
                    .replace("@ACCESS@",accessor).replace("@GET@",getter);
        }
        String access() {
            return """
                    package %s;

                    @org.spongepowered.asm.mixin.Mixin(net.minecraft.client.texture.SpriteContents.class)
                    public interface %s {
                        @org.spongepowered.asm.mixin.gen.Accessor("image")
                        net.minecraft.client.texture.NativeImage %s();
                    }
                    """.formatted(mix,accessorName,getter);
        }
        String review(AtlasCells.Data data,String basis) {
            var doc=new LinkedHashMap<String,Object>();
            doc.put("schema",1);doc.put("rule",POLICY);doc.put("basis_sha256",basis);
            doc.put("application_sources",original);doc.put("field",field);doc.put("sites",sites);
            doc.put("client_entrypoint",helper);doc.put("client_accessor",accessor+"#"+getter+"()");
            doc.put("gui_source",type);doc.put("template_result_sha256",sha(source(data)));
            doc.put("source_client_sha256",AtlasCells.OLD);doc.put("target_client_sha256",AtlasCells.NEW);
            doc.put("cells",data.cells());doc.put("variants",data.variants());
            doc.put("policy",List.of(
                    "Keep the original Identifier. Prefer an installed readable legacy HUD sheet and original UV calls.",
                    "Otherwise use native GUI sprites, including animation and GUI scaling. Bind the native GUI atlas.",
                    "Translate only known RGB keys on newly opened derived sprites. Preserve unknown colors and alpha.",
                    "Preserve order, dimensions, shader state and z at the affected draw sites. No copied game sprites."));
            doc.put("delta",List.of(
                    "Modern custom colors may change the visibility of cues; map frames before native interpolation.",
                    "Explicit filters, atlas replacements and third-party observers of old draw/bind behavior may differ."));
            doc.put("alternative","Hold the entire sheet family. Do not silently drop or flatten visual variants.");
            return new Gson().toJson(doc)+"\n";
        }
    }

    static final class Target extends YarnPass.Visit {
        final Graph graph;
        final List<Site> observed;
        Target(JavacTask task,CompilationUnitTree unit,String path,Graph graph,List<Site> observed) throws IOException {
            super(task,unit,path);
            this.graph=graph;
            this.observed=observed;
        }
        @Override public Void visitMethodInvocation(MethodInvocationTree t,Void ignored) {
            if (resolved(t) instanceof ExecutableElement callee && name(callee.getEnclosingElement()).equals(graph.helper)) {
                var p=getCurrentPath();
                while(p!=null && !(p.getLeaf() instanceof MethodTree))p=p.getParentPath();
                need(p!=null && trees.getElement(p) instanceof ExecutableElement,"not in an attributed method");
                String caller=key((ExecutableElement)trees.getElement(p));
                if(!name(((ExecutableElement)trees.getElement(p)).getEnclosingElement()).equals(graph.helper)) {
                    need(observed.size()<graph.sites.size(),"extra migrated reference");
                    var original=graph.sites.get(observed.size());
                    boolean draw=original.source().startsWith(DRAW);
                    String arg=draw?"draw("+GUI+","+ID+","+original.source().substring(DRAW.length()):"sheet("+ID+")";
                    Tree field=t.getArguments().get(draw?1:0);
                    need(original.caller().equals(caller) && original.path().equals(path)
                            && key(callee).equals(graph.helper+"#"+arg)
                            && resolved(field) instanceof VariableElement var
                            && graph.field.equals(name(var.getEnclosingElement())+"#"+var.getSimpleName()),
                            "projected GUI binding changed");
                    observed.add(original);
                }
            }
            return super.visitMethodInvocation(t,ignored);
        }
    }

    static void run(Graph graph,Path base,List<String> paths,String cp,boolean old) throws IOException {
        var compiler=ToolProvider.getSystemJavaCompiler();
        var diag=new DiagnosticCollector<JavaFileObject>();
        try (var fm=compiler.getStandardFileManager(diag,Locale.ROOT,StandardCharsets.UTF_8)) {
            var inputs=paths.stream().sorted().map(base::resolve).toList();
            var task=(JavacTask)compiler.getTask(null,fm,diag,List.of("--release",old?"17":"21","-proc:none",
                    "-implicit:none","-Xmaxerrs","512","-sourcepath","empty","-processorpath","empty","-classpath",cp),
                    null,fm.getJavaFileObjectsFromPaths(inputs));
            List<CompilationUnitTree> units=new ArrayList<>();
            task.parse().forEach(units::add);
            task.analyze();
            var errors=diag.getDiagnostics().stream().filter(d -> d.getKind()==Diagnostic.Kind.ERROR).toList();
            need(units.size()==paths.size() && errors.size()<512,"incomplete attribution");
            for (var d:errors) {
                String path=d.getSource()==null ? "" : YarnPass.name(base,d.getSource());
                need(!old && paths.contains(path) && !graph.original.containsKey(path)
                        && !path.equals(graph.bridgePath) && !path.equals(graph.accessPath),
                        "error in GUI graph: "+path+":"+d.getLineNumber()+" "+d.getMessage(Locale.ROOT));
                graph.errors.add(new YarnPass.Problem(path,d.getLineNumber(),d.getCode()));
            }
            var observed=new ArrayList<Site>();
            for (var unit:units) {
                String path=YarnPass.name(base,unit.getSourceFile());
                need(paths.contains(path),"unowned compilation unit");
                if(old)new Scan(task,unit,path,graph).scan(unit,null);
                else if(graph.edits.containsKey(path))new Target(task,unit,path,graph,observed).scan(unit,null);
            }
            if(old) graph.connect();
            else need(observed.equals(graph.sites),"missing migrated call");
        }
    }

    static void check(JarFile file,String owner,String sha) throws IOException {
        var e=file.getJarEntry(owner.replace('.','/')+".class");
        need(e!=null && e.getSize()>0 && e.getSize()<=4_000_000,"missing verified GUI owner: "+owner);
        try(var in=file.getInputStream(e)) {
            need(sha.equals(YarnContract.sha(in.readAllBytes())),"unreviewed GUI owner: "+owner);
        }
    }

    static void sdk(Path old,Path next) throws IOException {
        // Bodies, not just ABI: reload priority, metadata preservation, native pixel format and draw dispatch.
        try(var a=new JarFile(old.toFile());var b=new JarFile(next.toFile())){
            check(a,"net.minecraft.client.gui.DrawContext",
                    "47114d5ccdb3789b66c0c9daa5aa7630b4afdaf66128b22073bc622a5dbbb51e");
            check(a,"net.minecraft.client.texture.TextureManager",
                    "60104557b729b60f4aa0e11304a1857defb59cb99f6fc1a3c62b74d74f8dc368");
            check(a,"com.mojang.blaze3d.systems.RenderSystem",
                    "a1afc9c073bc159857638608f13e07f9664de32da5267d24d25995f7de15b154");
            check(b,"net.minecraft.client.gui.DrawContext",
                    "56d96af5f4a9e00799169ff0826799727440f367b692b8a824d8a46238d9dfcc");
            check(b,"net.minecraft.client.texture.TextureManager",
                    "f2a29b86b0437c71c2e8e7d9594d4f91ea701b70678bfb9b0419cb642904fe22");
            check(b,"com.mojang.blaze3d.systems.RenderSystem",
                    "34e91ada3e56412ff77d3898100b164756a3b00e5d1b5843628df959f481cb98");
            check(b,"net.minecraft.client.texture.SpriteContents",
                    "4dda01a272d844b2bf0676377af1a2ecee99819fa71c5b1fcf517413d633785f");
            check(b,"net.minecraft.client.texture.SpriteOpener",
                    "5e44c278ce88c37c2fe25a9f34a37f094cee07d7fb33bfa81071d3f0fe90a91e");
            check(b,"net.minecraft.client.texture.GuiAtlasManager",
                    "1c7c37b9d39e2a3e9446794e9ef738f82c3bbdb16fa0ef5faf8b3bf9f936f5bd");
            check(b,"net.minecraft.client.texture.NativeImage",
                    "bb225161b4e73e3ec52c2d72ac65c9a78d1499132a8f1d13059c019118ab0fbc");
            check(b,"net.minecraft.client.texture.SpriteLoader",
                    "5eacc7dc0e0b22a634066123e315847bbd4922b90a9a91059eddbfc6264a647e");
            check(b,"net.minecraft.client.texture.SpriteAtlasHolder",
                    "0b68ff09bec849f5e27a86c26912357e6dd153b4639e8ec3e37bd880dd11033e");
            check(b,"net.minecraft.client.texture.atlas.AtlasSource",
                    "fa28ea6b234e576ed3f53866a2d97ef4cf046fb4820af17f43870f71632849c2");
            check(b,"net.minecraft.client.texture.atlas.AtlasLoader",
                    "58203a460f94cfdaf1f9544b245eaaeaebf93db9debe490ba5f6edb298476635");
            check(b,"net.minecraft.client.texture.MissingSprite",
                    "309056167e7cfd6447c4be119efc6a004f2c69cedd7f6c5f98bc87dc21179e3a");
            check(b,"net.minecraft.client.texture.AbstractTexture",
                    "df1d1554d0c5c5ed40ab797024e6f965f5541d3951f98e1ab81cf30028f3f903");
            check(b,"net.minecraft.client.texture.SpriteAtlasTexture",
                    "35cc5243fbdec8d92c3a1241884ba127dbe4352724ae1051b7d4dfcd109b304e");
            check(b,"net.minecraft.client.texture.ResourceTexture",
                    "b0b1eb6f984f6dae86950ec75a1ebfbb4674e8eeae1a926f6e880509deed31c5");
            check(b,"net.minecraft.resource.NamespaceResourceManager",
                    "5fca99c1ecdef3844ed9bc56d163c16d46224ee72cba5bb2cc08c10ffa756c7f");
            check(b,"net.minecraft.resource.SynchronousResourceReloader",
                    "d62e897f16f96c922d9ba39a4ab3baf2f525d24040834e0f329188c91d130be0");
            check(b,"net.minecraft.resource.SimpleResourceReload",
                    "4974d67b363e646bb6056fe23e8d659a6398a50cf7518fd5999c951bc33ab4f2");
            check(b,"net.minecraft.resource.ReloadableResourceManagerImpl",
                    "05a558c4a336470a26ce74b0f88e55386a0dc9c1c2dea3c7af54160e7b7feae6");
            check(b,"net.fabricmc.fabric.api.client.rendering.v1.AtlasSourceTypeRegistry",
                    "d98176b5c2ea4754a6daa5d32ee2ea6c61280ef1d1364316f0731f379343e4d1");
            check(b,"net.fabricmc.fabric.impl.client.rendering.AtlasSourceTypeRegistryImpl",
                    "8eb3f38d56754e5a9fd1854f5b2f531e3412a2e9814ba9fe9c3453efd10aa3ff");
            check(b,"net.fabricmc.fabric.api.resource.ResourceManagerHelper",
                    "0849b6ada3706a6a1f6ce5cdcfb70f3ea433652f69965a9b3cb4a4ee3d7259de");
            check(b,"net.fabricmc.fabric.impl.resource.loader.ResourceManagerHelperImpl",
                    "75ae2db9798e34d525476b373083903837760e2b6ce22b3f33d40c7dc26e3553");
            check(b,"net.fabricmc.fabric.mixin.resource.loader.SimpleResourceReloadMixin",
                    "6969fcaa9feb1e0bd3f5904b3480ebc4a414e608f9c08c7fb2a1f15cba24b008");
        }
    }

    public static void main(String[] argv) throws IOException {
        need(argv.length==14 || argv.length==16,"expected source, draft, output, file lists, API, classpaths, basis, owner settings, client pair, template and optional intent");
        Path base=Path.of(argv[0]).toRealPath(),draft=Path.of(argv[1]).toRealPath();
        Path out=Path.of(argv[2]).toAbsolutePath().normalize();
        need(!out.startsWith(base) && !out.startsWith(draft) && !Files.exists(out,LinkOption.NOFOLLOW_LINKS)
                && argv[9].matches("[0-9a-f]{64}"),"independent output and pinned basis required");
        var before=FoodPass.paths(base,Path.of(argv[3]));
        var after=FoodPass.paths(draft,Path.of(argv[4]));
        need(after.containsAll(before),"missing source");
        var graph=new Graph(Files.readAllLines(Path.of(argv[10])));
        for (String name:after) graph.current.put(name,Files.readString(draft.resolve(name)));
        AtlasCells.Data data;
        try {
            run(graph,base,before,argv[7],true);
            sdk(Path.of(argv[5]),Path.of(argv[6]));
            data=AtlasCells.render(Path.of(argv[11]),Path.of(argv[12]),graph.slots,
                    Files.readString(Path.of(argv[13])),graph.namespace,graph.resource);
        } catch(Unsupported e) {
            if(argv.length!=14)throw e;
            System.out.println(new Gson().toJson(Map.of("held",e.getMessage())));
            return;
        }
        String intent=graph.review(data,argv[9]);
        if(argv.length==16) {
            byte[] supplied=Files.readAllBytes(Path.of(argv[14]));
            need(YarnContract.sha(supplied).equals(argv[15]) && Arrays.equals(supplied,intent.getBytes(StandardCharsets.UTF_8)),
                    "stale or ambiguous HUD atlas impact");
            Files.createDirectory(out);
            for(String name:after) {
                Path target=out.resolve(name);
                Files.createDirectories(target.getParent());
                Files.writeString(target,graph.edit(name),StandardOpenOption.CREATE_NEW);
            }
            for (String name:List.of(graph.bridgePath,graph.accessPath)) {
                Path file=out.resolve(name);
                Files.createDirectories(file.getParent());
                Files.writeString(file,name.equals(graph.bridgePath)?graph.source(data):graph.access(),
                        StandardOpenOption.CREATE_NEW);
                after.add(name);
            }
            run(graph,out,after,argv[8],false);
        }
        System.out.println(new Gson().toJson(new Report(intent,graph.sites,graph.helper,graph.accessor,graph.getter,graph.errors)));
    }
}
