package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;

/**
 * Operator-selected stock ForgeHooks.onRightClickBlock scope. The event is constructed by the
 * admitted publisher. The actor is deliberately NOT assumed to be the stock Player class.
 */
final class TypedNativeInteraction {
    private static final String PLAYER = "net.minecraftforge.event.entity.player.PlayerEvent";
    private static final String BASE = "net.minecraftforge.event.entity.player.PlayerInteractEvent";
    private static final String CLICK = BASE + ".RightClickBlock";
    private static final String MOD = "net.minecraftforge.fml.common.Mod";
    private static final String SUB = MOD + ".EventBusSubscriber";
    private static final String BUS = "net.minecraftforge.eventbus.api.";
    private static final String LEVEL = "net.minecraft.world.level.Level";
    private static final String BLOCK = "net.minecraft.world.level.block.Block";
    private static final String BLOCKS = "net.minecraft.world.level.block.Blocks";
    private static final String POS = "net.minecraft.core.BlockPos";
    private static final String REGISTRY = "net.minecraftforge.registries.RegistryObject";
    private static final String RESULT = BUS+"Event.Result";
    private static final String ACTOR = "net.minecraft.world.entity.player.Player";
    private static final String ACTOR_PARENT = "net.minecraft.world.entity.Entity";

    record Binding(String mod, String type, String method, String priority, boolean receiveCanceled,
                   String operator, String reference, List<String> actions) {}
    record Plan(List<TypedNativeDataSchedule.Edit> edits, List<Binding> bindings,
                Set<String> affected, Map<String,String> sources) {}

    /** A shared old attribution and a shared target rebinding, never a mixture of two classpaths. */
    record Bundle(TypedNativeDataSchedule.Plan data, Plan clicks, TypedServerBlockNotice.Plan notices) {
        static Bundle inspect(List<HistoricJavaAttribution.Unit> units,boolean target,boolean schedule,boolean interaction) {
            return inspect(units,target,schedule,interaction,false);
        }
        static Bundle inspect(List<HistoricJavaAttribution.Unit> units,boolean target,boolean schedule,
                              boolean interaction,boolean messages) {
            require(schedule || interaction || messages,"No native publisher role selected");
            var d = schedule ? TypedNativeDataSchedule.inspect(units,target) : null;
            var r = interaction ? TypedNativeInteraction.inspect(units,target) : null;
            require(d==null || r==null || d.sources().equals(r.sources()), "Inconsistent publisher graph");
            var n = messages ? TypedServerBlockNotice.inspect(units,target) : null;
            require(n==null || (d==null || n.sources().equals(d.sources())) &&
                (r==null || n.sources().equals(r.sources())),"Inconsistent notice graph");
            return new Bundle(d,r,n);
        }
        Map<String,String> sources() { return notices!=null ? notices.sources() : data==null ? clicks.sources() : data.sources(); }
        List<TypedNativeDataSchedule.Edit> edits() {
            var result=new ArrayList<TypedNativeDataSchedule.Edit>();
            if(data!=null)result.addAll(data.edits());
            if(clicks!=null)result.addAll(clicks.edits());
            if(notices!=null)result.addAll(notices.edits());
            return List.copyOf(result);
        }
        Set<String> affected() {
            var paths=new TreeSet<String>();
            if(data!=null)paths.addAll(data.affected());
            if(clicks!=null)paths.addAll(clicks.affected());
            if(notices!=null)paths.addAll(notices.affected());
            return Set.copyOf(paths);
        }
        void verify(List<HistoricJavaAttribution.Unit> units) {
            var next=inspect(units,true,data!=null,clicks!=null,notices!=null);
            require(next.edits().isEmpty() && next.affected().equals(affected()) &&
                (data==null || data.bindings().equals(next.data().bindings())) &&
                (clicks==null || clicks.bindings().equals(next.clicks().bindings())) &&
                (notices==null || notices.bindings().equals(next.notices().bindings())),
                "Native subscriber, actor, world, branch, provider or action changed");
        }
    }
    private final Set<String> roots = new HashSet<>(), affected = new TreeSet<>();
    private final Map<String,String> sources = new TreeMap<>();
    private final List<TypedNativeDataSchedule.Edit> edits = new ArrayList<>();
    private final List<Binding> bindings = new ArrayList<>();
    private final Set<ExecutableElement> users = new HashSet<>(), callbacks = new HashSet<>();
    private final Set<Tree> calls = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Tree> checked = Collections.newSetFromMap(new IdentityHashMap<>());
    private final boolean target;

    private TypedNativeInteraction(boolean target) { this.target = target; }

    static Plan inspect(List<HistoricJavaAttribution.Unit> units, boolean target) {
        var x = new TypedNativeInteraction(target);
        for (var u:units) {
            String prefix = u.tree().getPackageName()+".";
            for (String group:List.of("java.","javax.","net.minecraft.","net.minecraftforge.","com.mojang.",
                    "mezz.jei.","com.blamejared.","org.openzen."))
                require(!prefix.startsWith(group),"Source shadows platform or vendor role");
            x.sources.put(u.relativePath(),u.source());
            x.scan(u);
        }
        require(!x.bindings.isEmpty() && x.roots.size()==1 &&
            x.bindings.stream().allMatch(b -> x.roots.contains(b.mod())), "Need a matching native interaction mod root");
        require(Collections.disjoint(x.users,x.callbacks),"An authored callback caller can inject non-stock events");
        require(x.calls.equals(x.checked),"An additional player interaction world read is not covered by the stock hook");
        return new Plan(List.copyOf(x.edits), List.copyOf(x.bindings), Set.copyOf(x.affected), Map.copyOf(x.sources));
    }

    private void scan(HistoricJavaAttribution.Unit u) {
        new TreePathScanner<Void,Void>() {
            @Override public Void visitClass(ClassTree tree, Void ignored) {
                if (u.trees().getElement(getCurrentPath()) instanceof TypeElement t) {
                    require(!owner(t.getSuperclass()).equals(CLICK),"Custom interaction event subtype");
                    for (var a:t.getAnnotationMirrors()) if(owner(a.getAnnotationType()).equals(MOD))
                        require(roots.add(attr(a,"value","")), "Duplicate native mod roots");
                }
                return super.visitClass(tree,ignored);
            }
            @Override public Void visitMethod(MethodTree tree, Void ignored) {
                if (u.trees().getElement(getCurrentPath()) instanceof ExecutableElement m &&
                    m.getParameters().stream().anyMatch(p -> owner(p.asType()).equals(CLICK))) {
                    require(callbacks.add(m),"Competing interaction subscriber");
                    subscriber(u,tree,m);
                }
                return super.visitMethod(tree,ignored);
            }
            private void record(Tree tree) {
                if (!(u.trees().getElement(getCurrentPath()) instanceof ExecutableElement e)) return;
                users.add(e);
                String host=qn(e.getEnclosingElement()), method=e.getSimpleName().toString();
                require(!(host.equals(CLICK) && e.getKind()==ElementKind.CONSTRUCTOR) &&
                    !(host.equals(BUS+"IEventBus") && method.equals("post")), "Authored event creation or publication");
                if(host.equals(BASE) && Set.of("getWorld","getLevel").contains(method) ||
                    host.equals(PLAYER) && Set.of("getPlayer","getEntity").contains(method))calls.add(tree);
            }
            @Override public Void visitMethodInvocation(MethodInvocationTree tree,Void x) {
                record(tree); return super.visitMethodInvocation(tree,x);
            }
            @Override public Void visitMemberReference(MemberReferenceTree tree,Void x) {
                record(tree); return super.visitMemberReference(tree,x);
            }
            @Override public Void visitNewClass(NewClassTree tree,Void x) {
                record(tree); return super.visitNewClass(tree,x);
            }
        }.scan(u.tree(),null);
    }

    private void subscriber(HistoricJavaAttribution.Unit u,MethodTree method,ExecutableElement m) {
        require(m.getKind()==ElementKind.METHOD && m.getParameters().size()==1 && m.getTypeParameters().isEmpty() &&
            m.getThrownTypes().isEmpty() && m.getReturnType().getKind()==TypeKind.VOID &&
            m.getModifiers().equals(Set.of(Modifier.PUBLIC,Modifier.STATIC)) && m.getAnnotationMirrors().size()==1 &&
            method.getBody()!=null, "Need a direct public static interaction subscriber");
        var ann=m.getAnnotationMirrors().get(0);
        require(owner(ann.getAnnotationType()).equals(BUS+"SubscribeEvent"),"Unbound interaction subscriber annotation");
        String priority=attr(ann,"priority","NORMAL");
        String receive=attr(ann,"receiveCanceled","false");
        require(Set.of("HIGHEST","HIGH","NORMAL","LOW","LOWEST").contains(priority) &&
            Set.of("true","false").contains(receive), "Unproved event priority or cancellation");
        var host=(TypeElement)m.getEnclosingElement();
        require(host.getKind()==ElementKind.CLASS && host.getNestingKind()==NestingKind.TOP_LEVEL &&
            host.getModifiers().contains(Modifier.PUBLIC) && host.getTypeParameters().isEmpty() &&
            host.getInterfaces().isEmpty() && owner(host.getSuperclass()).equals("java.lang.Object"),
            "Indirect interaction subscriber owner");
        var subscribers=host.getAnnotationMirrors().stream().filter(a -> owner(a.getAnnotationType()).equals(SUB)).toList();
        require(subscribers.size()==1,"Not an automatic event subscriber");
        var tag=subscribers.get(0);
        String mod=attr(tag,"modid","");
        require(tag.getElementValues().size()==2 && attr(tag,"bus","").equals("FORGE") &&
            mod.matches("[a-z][a-z0-9_]{1,63}"), "Explicit FORGE bus and matching mod identity required");

        var rows=method.getBody().getStatements();
        require(rows.size()==1 && rows.get(0) instanceof IfTree, "Only a single direct interaction branch is supported");
        var branch=(IfTree)rows.get(0);
        var guard=unwrap(branch.getCondition());
        require(branch.getElseStatement()==null && branch.getThenStatement() instanceof BlockTree &&
            guard instanceof BinaryTree && (guard.getKind()==Tree.Kind.EQUAL_TO || guard.getKind()==Tree.Kind.NOT_EQUAL_TO),
            "Expected an exact block identity guard");
        var test=(BinaryTree)guard;
        var param=m.getParameters().get(0);
        var base=call(u,test.getLeftOperand(),"net.minecraft.world.level.block.state.BlockBehaviour.BlockStateBase","getBlock");
        var state=call(u,base.getExpression(),LEVEL,"getBlockState",POS);
        var pos=((MethodInvocationTree)base.getExpression()).getArguments().get(0);
        direct(u,call(u,pos,BASE,"getPos"),param);
        var world=state.getExpression();
        if(target) {
            var virtual=call(u,world,ACTOR_PARENT,"getCommandSenderWorld");
            var actor=virtual.getExpression();
            direct(u,call(u,actor,PLAYER,"getEntity"),param);
            require(type(u,actor).equals(ACTOR),"Actor getter does not resolve to Player");
            checked.add(actor);
        } else {
            var getter=call(u,world,BASE,"getWorld");
            direct(u,getter,param);
            checked.add(world);
            long end=u.trees().getSourcePositions().getEndPosition(u.tree(),getter);
            int start=(int)end-"getWorld".length();
            require(start>=0 && end<=u.source().length() && u.source().startsWith("getWorld",start),
                "Unstable token coordinates for the world getter");
            edits.add(new TypedNativeDataSchedule.Edit(u.relativePath(),u.sourceSha(),u.source(),
                (int)u.tree().getLineMap().getLineNumber(start),start,(int)end,"getEntity().getCommandSenderWorld"));
        }
        require(type(u,world).equals(LEVEL),"World result is not the stock Level return type");
        String reference=reference(u,test.getRightOperand());
        var actions=new ArrayList<String>();
        for (var row:((BlockTree)branch.getThenStatement()).getStatements()) {
            require(row instanceof ExpressionStatementTree statement &&
                statement.getExpression() instanceof MethodInvocationTree,"Unproven interaction action");
            var invoke=(MethodInvocationTree)((ExpressionStatementTree)row).getExpression();
            require(symbol(u,invoke) instanceof ExecutableElement,"Missing interaction action");
            String name=symbol(u,invoke).getSimpleName().toString();
            boolean cancel=name.equals("setCanceled");
            require(cancel || name.equals("setUseBlock") || name.equals("setUseItem"),"Non-stock interaction setter");
            direct(u,call(u,invoke,CLICK,name,cancel?"boolean":RESULT),param);
            var arg=invoke.getArguments().get(0);
            if (cancel) require(arg instanceof LiteralTree lit && lit.getValue() instanceof Boolean, "Dynamic cancellation value");
            else require(arg instanceof MemberSelectTree s && qn(symbol(u,s.getExpression())).equals(RESULT) &&
                symbol(u,arg) instanceof VariableElement e && e.getKind()==ElementKind.ENUM_CONSTANT &&
                qn(e.getEnclosingElement()).equals(RESULT), "Dynamic item or block result");
            actions.add(name+"="+(cancel ? arg.toString() : symbol(u,arg).getSimpleName().toString()));
        }
        require(!actions.isEmpty(),"Empty interaction branch");
        bindings.add(new Binding(mod,qn(host),m.getSimpleName().toString(),priority,Boolean.parseBoolean(receive),
            test.getKind().name(),reference,List.copyOf(actions)));
        affected.add(u.relativePath());
    }

    private static String reference(HistoricJavaAttribution.Unit u,ExpressionTree x) {
        boolean deferred=x instanceof MethodInvocationTree;
        var field=deferred ? call(u,x,REGISTRY,"get").getExpression() : x;
        require(field instanceof MemberSelectTree s && symbol(u,field) instanceof VariableElement f &&
            f.getKind()==ElementKind.FIELD && f.getModifiers().contains(Modifier.STATIC) &&
            symbol(u,s.getExpression()) instanceof TypeElement t && f.getEnclosingElement().equals(t),
            "Require a direct field on its declaring type");
        var f=(VariableElement)symbol(u,field);
        if(deferred) {
            require(owner(f.asType()).equals(REGISTRY) && type(u,x).equals(BLOCK) &&
                f.asType() instanceof DeclaredType d && d.getTypeArguments().size()==1 &&
                owner(d.getTypeArguments().get(0)).equals(BLOCK) && u.trees().getPath(f)!=null,
                "Need the original authored RegistryObject<Block> read");
        } else require(qn(f.getEnclosingElement()).equals(BLOCKS) && owner(f.asType()).equals(BLOCK) &&
            f.getModifiers().contains(Modifier.FINAL) && u.trees().getPath(f)==null,"Unknown stock block constant");
        return qn(f.getEnclosingElement())+"#"+f.getSimpleName()+(deferred ? ".get()" : "");
    }
    private static MemberSelectTree call(HistoricJavaAttribution.Unit u,ExpressionTree x,String host,String name,
                                         String...parameters) {
        require(x instanceof MethodInvocationTree t && t.getTypeArguments().isEmpty() &&
            t.getMethodSelect() instanceof MemberSelectTree && t.getArguments().size()==parameters.length &&
            symbol(u,t) instanceof ExecutableElement e && e.getSimpleName().contentEquals(name) &&
            qn(e.getEnclosingElement()).equals(host) && !e.getModifiers().contains(Modifier.STATIC) &&
            u.trees().getPath(e)==null &&
            e.getParameters().stream().map(p->u.types().erasure(p.asType()).toString()).toList().equals(List.of(parameters)),
            "Unbound interaction call: "+host+"."+name);
        return (MemberSelectTree)((MethodInvocationTree)x).getMethodSelect();
    }
    private static void direct(HistoricJavaAttribution.Unit u,MemberSelectTree select,Element p) {
        require(select.getExpression() instanceof IdentifierTree && p.equals(symbol(u,select.getExpression())),
            "The event receiver must be the unmodified subscriber parameter");
    }
    private static String attr(AnnotationMirror a,String name,String fallback) {
        return a.getElementValues().entrySet().stream().filter(e->e.getKey().getSimpleName().contentEquals(name))
            .map(e->e.getValue().getValue().toString()).findFirst().orElse(fallback);
    }
    private static ExpressionTree unwrap(ExpressionTree expr) {
        while (expr instanceof ParenthesizedTree p) expr=p.getExpression();
        return expr;
    }
    private static Element symbol(HistoricJavaAttribution.Unit u,Tree t) {
        var path=TreePath.getPath(u.tree(),t);
        return path==null?null:u.trees().getElement(path);
    }
    private static String type(HistoricJavaAttribution.Unit u,Tree t) {
        return owner(u.trees().getTypeMirror(TreePath.getPath(u.tree(),t)));
    }
    private static String owner(TypeMirror type) {
        return type instanceof DeclaredType declared && type.getKind()==TypeKind.DECLARED ?
            qn(declared.asElement()) : "";
    }
    private static String qn(Element e) { return e instanceof TypeElement t ? t.getQualifiedName().toString() : ""; }
    private static void require(boolean ok,String reason) {
        if (!ok) throw new IllegalArgumentException(reason);
    }
}

