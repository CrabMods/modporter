import com.google.gson.Gson;
import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Collectors;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.*;

/**
 * Java source projection for a Mojang-named common + Fabric compilation.
 * No project class or project-provided compiler plugin runs here. Pin the
 * two named API inventories and the original source graph in the driver.
 */
public final class OfficialProjection {
    private OfficialProjection() {}
    static final String MC = "net.minecraft.";
    static final String RL = MC + "resources.ResourceLocation";
    static final String BLOCK = MC + "world.level.block.Block";
    static final String BEHAVIOR = MC + "world.level.block.state.BlockBehaviour";
    static final String STATE = MC + "world.level.block.state.BlockState";
    static final String ITEM = MC + "world.item.Item";
    static final String STACK = ITEM + "Stack";
    static final String EFFECT = MC + "world.effect.MobEffect";
    static final String NBT = MC + "nbt.CompoundTag";
    static final String CCA = "dev.onyxstudios.cca.api.v3.";
    static final String FRESH = "org.ladysnake.cca.api.v3.";
    static final String CONFIG = "com.illusivesoulworks.spectrelib.config.";
    static final String OLD_INIT = CONFIG + "SpectreLibInitializer";
    static final String NEW_INIT = CONFIG + "SpectreConfigInitializer";
    static final String REGISTRIES = MC + "core.registries.BuiltInRegistries";
    static final String LEVEL = MC + "world.level.Level";
    static final String HAND = MC + "world.InteractionHand";
    static final String RESULT = MC + "world.InteractionResult";
    static final String ITEM_RESULT = MC + "world.ItemInteractionResult";
    static final String USE = "(" + STATE + "," + LEVEL + "," + MC + "core.BlockPos," +
            MC + "world.entity.player.Player," + HAND + "," + MC + "world.phys.BlockHitResult)";
    static final String DESTROY = "(" + LEVEL + "," + MC + "core.BlockPos," + STATE + "," +
            MC + "world.entity.player.Player)";
    static final String HOVER = "(" + STACK + "," + LEVEL + ",java.util.List," + MC + "world.item.TooltipFlag)";
    static final Set<String> CCA_TYPES = Set.of("component.Component","component.ComponentKey",
            "component.ComponentRegistry","entity.EntityComponentFactoryRegistry",
            "entity.EntityComponentInitializer","entity.RespawnCopyStrategy");
    static final Set<String> SDK = Set.of("net.minecraft.", "net.fabricmc.", "org.spongepowered.",
            "org.ladysnake.", "dev.onyxstudios.cca.", "com.illusivesoulworks.spectrelib.", "org.joml.",
            "io.netty.", "com.mojang.", "com.google.", "javax.", "java.");
    static final String MAIN = "net.fabricmc.api.ModInitializer";
    static final String CLIENT = "net.fabricmc.api.ClientModInitializer";
    static final String APPLY = "@java.lang.Override\n  public ";
    record Site(String path, long line, String family, String source, String target) {}
    record Edit(int start, int end, String value) {}
    record Event(String owner, String name, String desc) {}
    record Proof(List<Site> sites, List<String> declarations, List<String> registryServices, int targetErrors, List<String> diagnostics) {}
    static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalArgumentException(reason);
    }
    static class Graph {
        final String main, client, config, entity;
        final List<Site> sites = new ArrayList<>();
        final Map<String,Set<String>> roles = new TreeMap<>();
        final Set<String> classes = new TreeSet<>();
        final Set<String> declarations = new TreeSet<>();
        final Set<Event> bridges = new HashSet<>();
        final Map<String,List<Edit>> edits = new TreeMap<>();
        final Map<String,String> original = new TreeMap<>();
        final Map<String,String> results = new TreeMap<>();
        final OfficialTransport.Family transport=new OfficialTransport.Family();
        final Set<String> required = new TreeSet<>();
        final Set<String> nonNullServiceCalls = new TreeSet<>();
        final Set<String> effectServices = new TreeSet<>();
        final Set<String> serviceBindings = new TreeSet<>();
        Graph(String[] args) { main=args[5]; client=args[6]; config=args[7]; entity=args[8]; }
        void role(String key,String expected,String seen) {
            require(seen.equals(expected),"unexpected "+key+" implementation "+seen);
            require(roles.computeIfAbsent(key,k->new TreeSet<>()).add(seen),"duplicate "+key);
        }
        void finish() {
            require(roles.keySet().equals(Set.of("main","client","config","entity")),"entrypoint mismatch");
            require(serviceBindings.containsAll(nonNullServiceCalls),"unbound effect service");
            require(!sites.isEmpty(), "no applicable named API transformation");
            for (String file:original.keySet()) {
                var sorted = new ArrayList<>(edits.getOrDefault(file,List.of()));
                sorted.sort(Comparator.comparingInt(Edit::start).thenComparingInt(Edit::end));
                String source=original.get(file);
                StringBuilder result=new StringBuilder();
                int cursor=0;
                for(Edit e:sorted) {
                    require(e.start()>=cursor&&e.end()>=e.start()&&e.end()<=source.length(),
                            "overlapping source edits "+file);
                    result.append(source,cursor,e.start()).append(e.value());
                    cursor=e.end();
                }
                results.put(file,result.append(source,cursor,source.length()).toString());
            }
        }
    }
    static class Visit extends TreePathScanner<Void, Void> {
        final Graph graph;
        final JavacTask task;
        final Trees trees;
        final CompilationUnitTree unit;
        final String path, source;
        Visit(Graph graph,JavacTask task,CompilationUnitTree unit,String path) throws IOException {
            this.graph=graph; this.task=task; this.trees=Trees.instance(task); this.unit=unit; this.path=path;
            this.source=unit.getSourceFile().getCharContent(true).toString();
            require(!source.contains("\\u")&&!source.contains("\r")&&!source.contains("\0"),
                    "ambiguous Java escapes or line endings "+path);
        }
        int start(Tree t) { return Math.toIntExact(trees.getSourcePositions().getStartPosition(unit,t)); }
        int end(Tree t) { return Math.toIntExact(trees.getSourcePositions().getEndPosition(unit,t)); }
        String raw(Tree t) { return source.substring(start(t),end(t)); }
        String owner(Element e) { return e instanceof TypeElement t?t.getQualifiedName().toString():""; }
        Element at(Tree t) { return trees.getElement(TreePath.getPath(unit,t)); }
        String signature(ExecutableElement m) {
            return m.getParameters().stream().map(v->task.getTypes().erasure(v.asType()).toString())
                    .collect(Collectors.joining(",","(",")"));
        }
        String name(ExecutableElement m) { return owner(m.getEnclosingElement())+"#"+m.getSimpleName()+signature(m); }
        String kind(Tree expr) { return task.getTypes().erasure(trees.getTypeMirror(TreePath.getPath(unit,expr))).toString(); }
        boolean is(Element e, String base) {
            var t=task.getElements().getTypeElement(base);
            return t!=null && task.getTypes().isSubtype(task.getTypes().erasure(e.asType()),task.getTypes().erasure(t.asType()));
        }
        boolean override(ExecutableElement m,String type) {
            TypeElement base=task.getElements().getTypeElement(type);
            if (base==null) return false;
            return base.getEnclosedElements().stream().anyMatch(e->e instanceof ExecutableElement k
                    && task.getElements().overrides(m,k,(TypeElement)m.getEnclosingElement()));
        }
        void edit(int a,int b,String value) {
            require(a>=0&&b>=a,"synthetic edit");
            String old = source.substring(a,b);
            require(!old.contains("/*")&&!old.contains("//"),"unreviewed trivia at "+path+":"+a);
            graph.edits.computeIfAbsent(path,p->new ArrayList<>()).add(new Edit(a,b,value));
        }
        void site(Tree tree,String family,String old,String replacement) {
            graph.sites.add(new Site(path,unit.getLineMap().getLineNumber(start(tree)),family,old,replacement));
        }
        void replace(Tree t,String value,String family,String old,String next) {
            edit(start(t),end(t),value);site(t,family,old,next);
        }
        boolean unused(Tree root,Element parameter) {
            var refs=new TreePathScanner<Void,Void>() {
                boolean found;
                @Override public Void visitIdentifier(IdentifierTree id,Void v) {
                    if (parameter.equals(trees.getElement(getCurrentPath())))found=true;
                    return null;
                }
            };
            refs.scan(TreePath.getPath(unit,root),null);
            return !refs.found;
        }
    }
    static final class Source extends Visit {
        Source(Graph g,JavacTask t,CompilationUnitTree u,String p) throws IOException {
            super(g,t,u,p);
            require(g.original.putIfAbsent(path,source)==null,"duplicate unit");
        }
        @Override public Void visitClass(ClassTree tree, Void v) {
            var elt=(TypeElement)trees.getElement(getCurrentPath());
            String id=owner(elt);
            if (elt.getNestingKind()==NestingKind.TOP_LEVEL) {
                require(!id.isEmpty() && SDK.stream().noneMatch(id::startsWith) && graph.classes.add(id),
                        "unowned SDK or duplicate source class "+id);
                require(path.endsWith("/"+id.replace('.','/')+".java"),"noncanonical declared class "+id);
                graph.declarations.add(id);
                if (is(elt,MAIN)) graph.role("main",graph.main,id);
                if (is(elt,CLIENT)) graph.role("client",graph.client,id);
                if (is(elt,OLD_INIT)) graph.role("config",graph.config,id);
                if (is(elt,CCA+"entity.EntityComponentInitializer")) graph.role("entity",graph.entity,id);
            }
            return super.visitClass(tree,v);
        }
        @Override public Void visitImport(ImportTree t, Void v) {
            String id=t.getQualifiedIdentifier().toString();
            if (id.startsWith(CCA)||id.equals(OLD_INIT)) {
                require(!t.isStatic()&&raw(t.getQualifiedIdentifier()).equals(id)
                    &&task.getElements().getTypeElement(id)!=null,"ambiguous dependency import "+id);
                String next;
                if(id.equals(OLD_INIT))next=NEW_INIT;
                else{
                    require(CCA_TYPES.contains(id.substring(CCA.length())),"unreviewed component "+id);
                    next=FRESH+id.substring(CCA.length());
                }
                replace(t.getQualifiedIdentifier(),next,"dependency-import",id,next);
                return null;
            }
            return super.visitImport(t,v);
        }
        @Override public Void visitIdentifier(IdentifierTree t, Void v) {
            if(owner(trees.getElement(getCurrentPath())).equals(OLD_INIT))
                replace(t,"SpectreConfigInitializer","configuration-abi",OLD_INIT,NEW_INIT);
            return super.visitIdentifier(t,v);
        }
        @Override public Void visitNewClass(NewClassTree t,Void v) {
            if(trees.getElement(getCurrentPath()) instanceof ExecutableElement m) {
                String cls=owner(m.getEnclosingElement());
                if(cls.equals(RL)){
                    String operation=switch(signature(m)) {
                        case "(java.lang.String)" -> "parse";
                        case "(java.lang.String,java.lang.String)" -> "fromNamespaceAndPath";
                        default -> throw new IllegalArgumentException("unsupported resource constructor");
                    };
                    require(t.getClassBody()==null&&t.getEnclosingExpression()==null&&t.getTypeArguments().isEmpty()
                            &&raw(t.getIdentifier()).matches("(net[.]minecraft[.]resources[.])?ResourceLocation"),
                            "unresolved resource construction");
                    edit(start(t),end(t.getIdentifier()),RL+"."+operation);
                    site(t,"resource-construction",name(m),RL+"#"+operation+signature(m));
                }
                if(cls.equals(EFFECT+"Instance") && signature(m).equals("("+EFFECT+",int,int)")){
                    ExpressionTree effect=t.getArguments().getFirst();
                    if(effect instanceof MethodInvocationTree call && at(call) instanceof ExecutableElement arg
                            && owner(arg.getEnclosingElement()).equals(EFFECT+"Instance")
                            && arg.getSimpleName().contentEquals("getEffect") && signature(arg).equals("()")) {
                        site(t,"effect-copy",name(arg),EFFECT+"Instance#getEffect():Holder");
                        return super.visitNewClass(t,v);
                    }
                    require(effect instanceof IdentifierTree && kind(effect).equals(EFFECT) && nonNullGuard(effect),
                            "effect requires guarded local before conversion");
                    replace(effect,REGISTRIES+".MOB_EFFECT.wrapAsHolder("+raw(effect)+")","registered-effect",
                            name(m),REGISTRIES+"#MOB_EFFECT.wrapAsHolder");
                }
            }
            return super.visitNewClass(t,v);
        }
        boolean nonNullGuard(Tree effect) {
            Element local=at(effect);
            if(local==null||local.getKind()!=ElementKind.LOCAL_VARIABLE)return false;
            TreePath before=getCurrentPath();
            while(before!=null&&!(before.getLeaf() instanceof StatementTree))before=before.getParentPath();
            if(before==null||!(before.getParentPath().getLeaf() instanceof BlockTree container))return false;
            var stmts=container.getStatements();
            int index=stmts.indexOf(before.getLeaf());
            for(int i=1;i<index;i++) {
                if(!(stmts.get(i) instanceof IfTree test)||test.getElseStatement()!=null||
                   !(test.getCondition() instanceof ParenthesizedTree p)||!(p.getExpression() instanceof BinaryTree b)
                   ||b.getKind()!=Tree.Kind.EQUAL_TO||!local.equals(at(b.getLeftOperand()))
                   ||b.getRightOperand().getKind()!=Tree.Kind.NULL_LITERAL||
                   !(test.getThenStatement() instanceof BlockTree block)||block.getStatements().size()!=1
                   ||!(block.getStatements().getFirst() instanceof ReturnTree ret)||ret.getExpression()!=null)continue;
                if(!(stmts.get(i-1) instanceof VariableTree decl)||!local.equals(at(decl)))continue;
                var writes=new TreePathScanner<Void,Void>() {
                    boolean found;
                    @Override public Void visitAssignment(AssignmentTree e,Void v) {
                        if(local.equals(at(e.getVariable())))found=true;
                        return super.visitAssignment(e,v);
                    }
                };
                writes.scan(TreePath.getPath(unit,container),null);
                if(!writes.found && decl.getInitializer() instanceof MethodInvocationTree lookup
                        && at(lookup) instanceof ExecutableElement api && signature(api).equals("("+RL+")")
                        && kind(lookup).equals(EFFECT) && api.getEnclosingElement().getKind()==ElementKind.INTERFACE) {
                    graph.nonNullServiceCalls.add(name(api));
                    return true;
                }
            }
            return false;
        }
        @Override public Void visitMethodInvocation(MethodInvocationTree t,Void v) {
            if(trees.getElement(getCurrentPath()) instanceof ExecutableElement m) {
                String cls=owner(m.getEnclosingElement()), op=m.getSimpleName().toString();
                if(cls.equals(RL)&&op.equals("isValidResourceLocation")&&signature(m).equals("(java.lang.String)")){
                    require(t.getMethodSelect() instanceof MemberSelectTree select &&
                            owner(at(select.getExpression())).equals(RL),"nonstatic resource validator");
                    replace(t,"("+RL+".tryParse("+raw(t.getArguments().getFirst())+") != null)",
                            "resource-validation",name(m),RL+"#tryParse!=null");
                }
                if(cls.equals(STACK)&&op.equals("hasCustomHoverName")&&signature(m).equals("()")){
                    require(t.getMethodSelect() instanceof MemberSelectTree,"ambiguous stack receiver");
                    replace(t.getMethodSelect(),raw(((MemberSelectTree)t.getMethodSelect()).getExpression())+".has",
                            "stack-custom-name",name(m),STACK+"#has(DataComponents.CUSTOM_NAME)");
                    edit(end(t)-1,end(t)-1,MC+"core.component.DataComponents.CUSTOM_NAME");
                }
            }
            return super.visitMethodInvocation(t,v);
        }
        void removeOverride(MethodTree t) {
            var annotations=t.getModifiers().getAnnotations().stream()
                    .filter(a->owner(at(a.getAnnotationType())).equals("java.lang.Override")).toList();
            require(annotations.size()==1,"expected explicit override");
            var a=annotations.getFirst();
            edit(start(a),end(a),"");
        }
        void bridge(MethodTree t, ExecutableElement m, String text, String family, String target) {
            require(t.getBody()!=null && t.getThrows().isEmpty() && t.getTypeParameters().isEmpty()
                    && !m.getModifiers().contains(Modifier.STATIC) && m.getModifiers().contains(Modifier.PUBLIC),
                    "unsupported callback modifiers");
            removeOverride(t);
            edit(end(t),end(t),"\n\n  "+text);
            site(t,family,name(m),target);
        }
        void interaction(MethodTree tree, ExecutableElement m) {
            require(kind(tree.getReturnType()).equals(RESULT) && is(m.getEnclosingElement(),MC+"world.level.block.BedBlock"),
                    "unsupported block interaction");
            var targets = new HashSet<String>();
            var check = new TreeScanner<Void,Void>(){
                @Override public Void visitLambdaExpression(LambdaExpressionTree t,Void v){return null;}
                @Override public Void visitClass(ClassTree t,Void v){return null;}
                @Override public Void visitReturn(ReturnTree t,Void v) {
                    Element value=at(t.getExpression());
                    require(value!=null&&value.getKind()==ElementKind.ENUM_CONSTANT&&
                            owner(value.getEnclosingElement()).equals(RESULT),"dynamic block return");
                    targets.add(value.getSimpleName().toString());
                    return null;
                }
            };
            check.scan(tree.getBody(),null);
            require(targets.equals(Set.of("SUCCESS","CONSUME"))&&unused(tree.getBody(),m.getParameters().get(4)),
                    "hand-dependent or non-consuming interaction");
            // Both hands, even when empty, enter useItemOn first. A consuming
            // result preserves the old ITEM_USED_ON_BLOCK trigger; using only
            // the no-item hook instead would skip offhand and change triggers.
            String player=MC+"world.entity.player.Player";
            String hit=MC+"world.phys.BlockHitResult";
            String args=STATE+" state, "+LEVEL+" level, "+MC+"core.BlockPos pos, "+player+" player, ";
            String body=APPLY+ITEM_RESULT+" useItemOn("+STACK+" stack, "+args+HAND+" hand, "+hit+" hit) {\n"+
                    "    return switch (this.use(state, level, pos, player, hand, hit)) {\n"+
                    "      case SUCCESS -> "+ITEM_RESULT+".SUCCESS;\n"+
                    "      case CONSUME -> "+ITEM_RESULT+".CONSUME;\n"+
                    "      default -> throw new IllegalStateException(\"Unexpected legacy interaction result\");\n"+
                    "    };\n  }\n\n  "+
                    APPLY+RESULT+" useWithoutItem("+args+hit+" hit) {\n"+
                    "    return this.use(state, level, pos, player, "+HAND+".MAIN_HAND, hit);\n  }";
            graph.required.add(owner(m.getEnclosingElement())+"#useItemOn");
            graph.required.add(owner(m.getEnclosingElement())+"#useWithoutItem");
            bridge(tree,m,body,"consuming-block",BEHAVIOR+"#useItemOn + useWithoutItem");
        }
        void destroy(MethodTree t, ExecutableElement m) {
            require(m.getReturnType().getKind()==TypeKind.VOID && t.getBody()!=null
                    && m.getModifiers().contains(Modifier.PUBLIC),"unsupported destroy override");
            var state=m.getParameters().get(2);
            String result="porterDestroyedState";
            require(!source.contains(result), "reserved destroy local");
            var scanner=new TreeScanner<Void,Void>() {
                boolean hasParent;
                @Override public Void visitReturn(ReturnTree r,Void v) {
                    throw new IllegalArgumentException("early destroy return");
                }
                @Override public Void visitAssignment(AssignmentTree a,Void v){
                    require(!state.equals(at(a.getVariable())),"destroy state reassigned");
                    return super.visitAssignment(a,v);
                }
                @Override public Void visitMethodInvocation(MethodInvocationTree c,Void v){
                    if(at(c) instanceof ExecutableElement sup && sup.getSimpleName().contentEquals("playerWillDestroy")
                            && signature(sup).equals(DESTROY)){
                        require(raw(c.getMethodSelect()).equals("super.playerWillDestroy") &&
                                state.equals(at(c.getArguments().get(2))),"nonlocal destroy chain");
                        require(!hasParent && t.getBody().getStatements().stream().anyMatch(s ->
                                s instanceof ExpressionStatementTree stmt && stmt.getExpression()==c),
                                "conditional or repeated destroy delegation");
                        hasParent=true;
                        edit(start(c),start(c),STATE+" "+result+" = ");
                        String base=owner(sup.getEnclosingElement());
                        if(!base.equals(BLOCK)) graph.bridges.add(new Event(base,"playerWillDestroy",DESTROY));
                    }
                    return super.visitMethodInvocation(c,v);
                }
            };
            scanner.scan(t.getBody(),null);
            replace(t.getReturnType(),STATE,"state-threaded-destroy",name(m),STATE);
            edit(end(t.getBody())-1,end(t.getBody())-1,"  return "+(scanner.hasParent?result:state.getSimpleName())+";\n  ");
            graph.declarations.add(owner(m.getEnclosingElement())+"#playerWillDestroy"+DESTROY);
        }
        @Override public Void visitMethod(MethodTree t,Void v){
            var m=(ExecutableElement)trees.getElement(getCurrentPath());
            String op=m.getSimpleName().toString();
            if(t.getBody()!=null && signature(m).equals("("+RL+")") && t.getReturnType()!=null && kind(t.getReturnType()).equals(EFFECT)
                    && t.getBody().getStatements().size()==1
                    && t.getBody().getStatements().getFirst() instanceof ReturnTree ret
                    && ret.getExpression() instanceof MethodInvocationTree call
                    && call.getMethodSelect() instanceof MemberSelectTree lookup
                    && at(lookup.getExpression()) instanceof VariableElement field
                    && owner(field.getEnclosingElement()).equals(REGISTRIES)
                    && field.getSimpleName().contentEquals("MOB_EFFECT") && lookup.getIdentifier().contentEquals("get")
                    && call.getArguments().size()==1 && m.getParameters().getFirst().equals(at(call.getArguments().getFirst()))) {
                var impl=(TypeElement)m.getEnclosingElement();
                for (var face:impl.getInterfaces()){
                    var iface=(TypeElement)task.getTypes().asElement(face);
                    for (var method:iface.getEnclosedElements()) {
                        if (method instanceof ExecutableElement api && task.getElements().overrides(m,api,impl)){
                            graph.serviceBindings.add(name(api));
                            graph.effectServices.add(owner(iface)+"="+owner(impl));
                        }
                    }
                }
            }
            if(op.equals("use") && signature(m).equals(USE) && override(m,BEHAVIOR))interaction(t,m);
            if(op.equals("playerWillDestroy")&&signature(m).equals(DESTROY)&&override(m,BLOCK))destroy(t,m);
            if(op.equals("appendHoverText")&&signature(m).equals(HOVER)&&override(m,ITEM)){
                require(t.getBody()!=null&&unused(t.getBody(),m.getParameters().get(1)),"level-dependent tooltip");
                String body=APPLY+"void appendHoverText("+STACK+" stack, "+ITEM+".TooltipContext context,\n"+
                        "      java.util.List<"+MC+"network.chat.Component> lines, "+MC+"world.item.TooltipFlag flag) {\n"+
                        "    this.appendHoverText(stack, ("+LEVEL+") null, lines, flag);\n  }";
                graph.required.add(owner(m.getEnclosingElement())+"#appendHoverText");
                bridge(t,m,body,"context-independent-tooltip",ITEM+"#appendHoverText(TooltipContext)");
            }
            if((op.equals("readFromNbt")||op.equals("writeToNbt"))&&signature(m).equals("("+NBT+")")
                    &&override(m,CCA+"component.Component")){
                String body=APPLY+"void "+op+"("+NBT+" tag, "+MC+"core.HolderLookup.Provider registries) {\n"+
                        "    this."+op+"(tag);\n  }";
                graph.required.add(owner(m.getEnclosingElement())+"#"+op);
                bridge(t,m,body,"component-nbt",FRESH+"component.Component#"+op);
            }
            return super.visitMethod(t,v);
        }
    }
    static final class Target extends Visit {
        final Map<String,Integer> bindings;
        Target(Graph g,JavacTask t,CompilationUnitTree u,String p,Map<String,Integer> bindings) throws IOException {
            super(g,t,u,p);
            this.bindings=bindings;
        }
        @Override public Void visitMethod(MethodTree tree,Void v) {
            if(trees.getElement(getCurrentPath()) instanceof ExecutableElement m) {
                String op=m.getSimpleName().toString();
                String cls=owner(m.getEnclosingElement());
                String key=cls+"#"+op;
                if(graph.required.contains(key)){
                    String sdk=switch(op){
                        case "appendHoverText"-> ITEM;
                        case "useItemOn","useWithoutItem"->BEHAVIOR;
                        case "readFromNbt","writeToNbt"->FRESH+"component.Component";
                        default->throw new IllegalArgumentException("unexpected callback "+key);
                    };
                    if(override(m,sdk))bindings.merge(key,1,Integer::sum);
                }
                if(op.equals("playerWillDestroy")&&signature(m).equals(DESTROY)
                        &&graph.declarations.contains(key+DESTROY)){
                    require(override(m,BLOCK)&&kind(tree.getReturnType()).equals(STATE),"invalid destroy chain");
                    bindings.merge(key+DESTROY,1,Integer::sum);
                }
            }
            return super.visitMethod(tree,v);
        }
    }
    static List<String> analyze(Graph graph,Path root,List<String> files, String cp, boolean source)
            throws IOException {
        var compiler=ToolProvider.getSystemJavaCompiler();
        var diagnostics=new DiagnosticCollector<JavaFileObject>();
        var bindings=new TreeMap<String,Integer>();
        var seen=new TreeSet<String>();
        try(var fm=compiler.getStandardFileManager(diagnostics,Locale.ROOT,StandardCharsets.UTF_8)){
            var opts=List.of("--release",source?"17":"21","-proc:none","-implicit:none","-Xmaxerrs","500",
                    "-encoding","UTF-8","-sourcepath","empty","-processorpath","empty","-classpath",cp);
            var task=(JavacTask)compiler.getTask(null,fm,diagnostics,opts,null,
                    fm.getJavaFileObjectsFromPaths(files.stream().map(root::resolve).toList()));
            var all=new ArrayList<CompilationUnitTree>();
            task.parse().forEach(all::add);
            task.analyze();
            var errors=diagnostics.getDiagnostics().stream().filter(e->e.getKind()==Diagnostic.Kind.ERROR)
                    .map(e->e.getCode()+":"+e.getLineNumber()+":"+e.getMessage(Locale.ROOT)).toList();
            require(!source||errors.isEmpty(),"unresolved source bindings "+errors.stream().limit(2).toList());
            for(var unit:all) {
                String file=root.relativize(Path.of(unit.getSourceFile().toUri())).toString().replace(File.separatorChar,'/');
                require(files.contains(file)&&seen.add(file),"unexpected compiler source");
                Visit visitor=source?new Source(graph,task,unit,file):new Target(graph,task,unit,file,bindings);
                visitor.scan(unit,null);
                new OfficialTransport(graph,task,unit,file,source).scan(unit,null);
            }
            require(seen.equals(new TreeSet<>(files)),"incomplete source analysis");
            if(!source) {
                var expected=new TreeSet<>(graph.required);
                for(String decl:graph.declarations) if(decl.contains("#playerWillDestroy"))expected.add(decl);
                require(bindings.keySet().equals(expected)&&bindings.values().stream().allMatch(n->n==1),
                        "incomplete target callback binding "+bindings);
            }
            return errors;
        }
    }
    public static void main(String[] args)throws IOException {
        require(args.length==9,"roles");
        var graph=new Graph(args);
        Path in=Path.of(args[0]), out=Path.of(args[1]);
        var paths=Files.readAllLines(Path.of(args[2]));
        analyze(graph,in,paths,args[3],true);
        for(var event:graph.bridges)require(graph.declarations.contains(event.owner()+"#"+event.name()+event.desc()),
                "unreviewed parent destroy result");
        graph.transport.complete(graph.main);
        graph.finish();
        Files.createDirectory(out);
        for(var entry:graph.results.entrySet()) {
            Path target=out.resolve(entry.getKey());
            Files.createDirectories(target.getParent());
            Files.writeString(target,entry.getValue(),StandardOpenOption.CREATE_NEW);
        }
        var errors=analyze(graph,out,paths,args[4],false);
        require(graph.transport.expected.equals(graph.transport.target),"payload rebinding "+graph.transport.target+" errors="+errors.stream().limit(2).toList());
        System.out.println(new Gson().toJson(new Proof(graph.sites,List.copyOf(graph.declarations),List.copyOf(graph.effectServices),
                errors.size(),errors.stream().limit(8).toList())));
    }
}
