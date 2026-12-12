package com.modporter.rules.forge1182to1192;

import com.sun.source.tree.*;
import com.sun.source.util.*;
import java.util.*;
import javax.lang.model.element.*;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;

/**
 * Explicit stock Forge data-launcher scope only. The native lifecycle creates its own concrete
 * generator. Neither a user-posted event nor an arbitrary Java caller is part of this contract.
 */
final class TypedNativeDataSchedule {
    private static final String OLD = "net.minecraftforge.forge.event.lifecycle.GatherDataEvent";
    private static final String NEW = "net.minecraftforge.data.event.GatherDataEvent";
    private static final String GENERATOR = "net.minecraft.data.DataGenerator";
    private static final String PROVIDER = "net.minecraft.data.DataProvider";
    private static final String LOADER = "net.minecraftforge.data.loading.DatagenModLoader";
    private static final String FILES = "net.minecraftforge.common.data.ExistingFileHelper";
    private static final String MOD = "net.minecraftforge.fml.common.Mod";
    private static final String SUBSCRIBER = MOD + ".EventBusSubscriber";
    private static final String SUBSCRIBE = "net.minecraftforge.eventbus.api.SubscribeEvent";
    private static final String BLOCK = "net.minecraftforge.client.model.generators.BlockStateProvider";
    private static final String ITEM = "net.minecraftforge.client.model.generators.ItemModelProvider";
    private static final String LOOT = "net.minecraft.data.loot.LootTableProvider";
    private static final String RECIPE = "net.minecraft.data.recipes.RecipeProvider";

    record Edit(String path, String sha, String original, int line, int start, int end, String text) {}
    record Binding(String mod, String callbackOwner, String method, String side, String provider, String base) {}
    record Plan(List<Edit> edits, List<Binding> bindings, Set<String> affected, Map<String,String> sources) {}

    private final List<Edit> edits = new ArrayList<>();
    private final List<Binding> bindings = new ArrayList<>();
    private final Map<String,String> sources = new TreeMap<>();
    private final Map<CompilationUnitTree,HistoricJavaAttribution.Unit> byUnit = new IdentityHashMap<>();
    private final Set<String> affected = new TreeSet<>(), roots = new HashSet<>(), nativeNames = new HashSet<>();
    private final Set<Element> uses = new HashSet<>();
    private final Set<Tree> calls = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Tree> scheduled = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Tree> eventUses = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Tree> eventSites = Collections.newSetFromMap(new IdentityHashMap<>());
    private final String event;
    private final boolean target;
    private ExecutableElement callback;

    private TypedNativeDataSchedule(boolean target) {
        this.target = target;
        event = target ? NEW : OLD;
    }
    static Plan inspect(List<HistoricJavaAttribution.Unit> units, boolean target) {
        var proof = new TypedNativeDataSchedule(target);
        for (var u : units) {
            String ns = u.tree().getPackageName() + ".";
            for (String prefix : List.of("java.","javax.","net.minecraft.","net.minecraftforge.","com.mojang.",
                    "mezz.jei.","com.blamejared.","org.openzen."))
                check(!ns.startsWith(prefix), "Authored platform or vendor namespace");
            proof.byUnit.put(u.tree(),u);
            proof.sources.put(u.relativePath(),u.source());
        }
        for (var u : units) proof.scan(u);
        check(proof.callback != null && !proof.bindings.isEmpty(), "No original stock datagen subscriber");
        check(proof.roots.equals(Set.of(proof.bindings.get(0).mod())), "Need one matching native mod root");
        check(!proof.uses.contains(proof.callback), "An authored caller can supply a non-stock event");
        check(proof.eventUses.equals(proof.eventSites), "The event import also controls another type use");
        check(proof.calls.equals(proof.scheduled), "Non-cohort data scheduling or generator escape");
        for (var edit : proof.edits) proof.affected.add(edit.path());
        return new Plan(List.copyOf(proof.edits), List.copyOf(proof.bindings), Set.copyOf(proof.affected),
            Map.copyOf(proof.sources));
    }

    private void scan(HistoricJavaAttribution.Unit u) {
        new TreePathScanner<Void,Void>() {
            private void eventUse(Tree t) {
                if (t instanceof IdentifierTree i && !i.getName().contentEquals("GatherDataEvent") ||
                    t instanceof MemberSelectTree m && !m.getIdentifier().contentEquals("GatherDataEvent")) return;
                if (qn(u.trees().getElement(getCurrentPath())).equals(event)) eventUses.add(t);
            }
            @Override public Void visitIdentifier(IdentifierTree t, Void x) {
                eventUse(t); return super.visitIdentifier(t,x);
            }
            @Override public Void visitMemberSelect(MemberSelectTree t, Void x) {
                eventUse(t); return super.visitMemberSelect(t,x);
            }
            @Override public Void visitClass(ClassTree t, Void ignored) {
                if (u.trees().getElement(getCurrentPath()) instanceof TypeElement type) {
                    String parent = owner(type.getSuperclass());
                    check(!Set.of(GENERATOR, OLD, NEW).contains(parent), "Authored generator or event subclass");
                    for (var a : type.getAnnotationMirrors()) if (owner(a.getAnnotationType()).equals(MOD))
                        check(roots.add(attribute(a, "value")), "Competing mod roots");
                }
                return super.visitClass(t, ignored);
            }
            @Override public Void visitMethod(MethodTree t, Void ignored) {
                if (u.trees().getElement(getCurrentPath()) instanceof ExecutableElement m &&
                    m.getParameters().stream().anyMatch(p -> owner(p.asType()).equals(event))) {
                    check(callback == null, "Competing or escaped data callback");
                    callback = m;
                    subscriber(u, t, m);
                }
                return super.visitMethod(t, ignored);
            }
            private void record(Tree tree) {
                var e = u.trees().getElement(getCurrentPath());
                if (!(e instanceof ExecutableElement m)) return;
                uses.add(m);
                String name = m.getSimpleName().toString(), host = qn(m.getEnclosingElement());
                if (host.equals(GENERATOR) && name.equals("addProvider") ||
                    host.equals(event) && name.equals("getGenerator")) calls.add(tree);
                check(!host.equals(event) || m.getKind()!=ElementKind.CONSTRUCTOR, "Authored data event construction");
            }
            @Override public Void visitMethodInvocation(MethodInvocationTree t, Void x) {
                record(t); return super.visitMethodInvocation(t, x);
            }
            @Override public Void visitMemberReference(MemberReferenceTree t, Void x) {
                record(t); return super.visitMemberReference(t, x);
            }
            @Override public Void visitNewClass(NewClassTree t, Void x) {
                record(t); return super.visitNewClass(t, x);
            }
        }.scan(u.tree(), null);
    }

    private void subscriber(HistoricJavaAttribution.Unit u, MethodTree t, ExecutableElement m) {
        check(m.getReturnType().getKind()==TypeKind.VOID && m.getKind()==ElementKind.METHOD &&
            m.getModifiers().equals(Set.of(Modifier.PUBLIC,Modifier.STATIC)) && m.getParameters().size()==1 &&
            m.getTypeParameters().isEmpty() && m.getThrownTypes().isEmpty() && t.getBody()!=null &&
            m.getAnnotationMirrors().size()==1 && m.getEnclosingElement() instanceof TypeElement,
            "Only a direct public static event subscriber is supported");
        var sub = m.getAnnotationMirrors().get(0);
        check(owner(sub.getAnnotationType()).equals(SUBSCRIBE) && sub.getElementValues().isEmpty(),
            "Only the unmodified native subscriber annotation is admitted");
        var host = (TypeElement)m.getEnclosingElement();
        check(host.getNestingKind()==NestingKind.TOP_LEVEL && host.getKind()==ElementKind.CLASS &&
            owner(host.getSuperclass()).equals("java.lang.Object") && host.getInterfaces().isEmpty() &&
            host.getTypeParameters().isEmpty() && host.getModifiers().contains(Modifier.PUBLIC), "Indirect subscriber owner");
        var annotations = host.getAnnotationMirrors().stream().filter(a ->
            owner(a.getAnnotationType()).equals(SUBSCRIBER)).toList();
        check(annotations.size()==1, "Missing automatic Forge subscriber registration");
        var a = annotations.get(0);
        String mod = attribute(a,"modid");
        check(a.getElementValues().size()==2 && attribute(a,"bus").equals("MOD") &&
            mod.matches("[a-z][a-z0-9_]{1,63}"), "A matching MOD bus and explicit literal mod identity are required");

        var imports = u.tree().getImports().stream().filter(i -> !i.isStatic() &&
            i.getQualifiedIdentifier().toString().equals(event)).toList();
        check(imports.size()==1, "One direct external GatherDataEvent import is required");
        var imp = imports.get(0).getQualifiedIdentifier();
        check(text(u,imp).equals(event) && t.getParameters().get(0).getType() instanceof IdentifierTree &&
            text(u,t.getParameters().get(0).getType()).equals("GatherDataEvent"), "Unstable event spelling");
        eventSites.add(imp);
        eventSites.add(t.getParameters().get(0).getType());
        if (!target) edit(u,imp,NEW,false);
        affected.add(u.relativePath());
        var rows = t.getBody().getStatements();
        check(rows.size()==3 || rows.size()==4, "Only the stock run guard, alias and side arms are supported");
        check(rows.get(0) instanceof IfTree, "The source must check DatagenModLoader.isRunningDataGen()");
        var guard = (IfTree)rows.get(0);
        var condition = unwrap(guard.getCondition());
        check(guard.getElseStatement()==null && guard.getThenStatement() instanceof ReturnTree ret &&
            ret.getExpression()==null && condition instanceof UnaryTree test && test.getKind()==Tree.Kind.LOGICAL_COMPLEMENT &&
            unwrap(test.getExpression()) instanceof MethodInvocationTree invoke &&
            invoke.getMethodSelect() instanceof MemberSelectTree origin &&
            qn(symbol(u,origin.getExpression())).equals(LOADER) && method(u,invoke,LOADER,"isRunningDataGen",true,List.of()),
            "The exact source loader check must dominate scheduling");
        var eventParam=m.getParameters().get(0);
        check(rows.get(1) instanceof VariableTree, "Need an unescaped local generator");
        var local=(VariableTree)rows.get(1);
        var gen=symbol(u,local);
        check(gen instanceof VariableElement && owner(gen.asType()).equals(GENERATOR) &&
            local.getInitializer() instanceof MethodInvocationTree start &&
            eventCall(u,start,eventParam,"getGenerator"), "Unverified data generator origin");
        scheduled.add(local.getInitializer());
        var sides = new HashSet<String>();
        for (int i=2;i<rows.size();i++) {
            check(rows.get(i) instanceof IfTree, "Independent side arms are required");
            var branch=(IfTree)rows.get(i);
            check(branch.getElseStatement()==null && branch.getThenStatement() instanceof BlockTree &&
                unwrap(branch.getCondition()) instanceof MethodInvocationTree, "Unproved data side condition");
            var included=(MethodInvocationTree)unwrap(branch.getCondition());
            String side=eventCall(u,included,eventParam,"includeServer") ? "server" :
                eventCall(u,included,eventParam,"includeClient") ? "client" : "";
            check(!side.isEmpty() && sides.add(side), "Unknown or repeated generation side");
            var statements=((BlockTree)branch.getThenStatement()).getStatements();
            check(!statements.isEmpty(), "Empty generation arm");
            for (var row:statements) {
                check(row instanceof ExpressionStatementTree statement &&
                    statement.getExpression() instanceof MethodInvocationTree, "Provider construction must stay at the call");
                var call=(MethodInvocationTree)((ExpressionStatementTree)row).getExpression();
                check(call.getMethodSelect() instanceof MemberSelectTree select && direct(u,select.getExpression(),gen) &&
                    method(u,call,GENERATOR,"addProvider",false,target ? List.of("boolean",PROVIDER) : List.of(PROVIDER)),
                    "A direct local generator and exact stock overload are required");
                if (target) check(call.getArguments().get(0) instanceof LiteralTree yes &&
                    Boolean.TRUE.equals(yes.getValue()), "The selected provider must stay enabled");
                var value=call.getArguments().get(target ? 1 : 0);
                check(value instanceof NewClassTree, "Need a fresh provider at the original site");
                var b=provider(u,(NewClassTree)value,gen,eventParam,mod,side);
                check(nativeNames.add(b.base()), "A provider name would be reused in this generator");
                bindings.add(b);
                scheduled.add(call);
                if(!target) edit(u,value,"true, ",true);
            }
        }
    }

    private Binding provider(HistoricJavaAttribution.Unit at, NewClassTree tree, Element gen, Element eventParam,
                             String mod, String side) {
        check(tree.getClassBody()==null && tree.getEnclosingExpression()==null && tree.getTypeArguments().isEmpty() &&
            symbol(at,tree) instanceof ExecutableElement, "Anonymous, nested or unresolved provider");
        var constructor=(ExecutableElement)symbol(at,tree);
        var type=(TypeElement)constructor.getEnclosingElement();
        String base=owner(type.getSuperclass());
        check(type.getKind()==ElementKind.CLASS && type.getNestingKind()==NestingKind.TOP_LEVEL &&
            type.getInterfaces().isEmpty() && type.getTypeParameters().isEmpty() &&
            Set.of(ITEM,BLOCK,LOOT,RECIPE).contains(base), "Only direct stock named providers are supported");
        boolean model=base.equals(ITEM)||base.equals(BLOCK);
        var args=tree.getArguments();
        check(args.size()==(model?2:1) && direct(at,args.get(0),gen) &&
            (!model || args.get(1) instanceof MethodInvocationTree helper &&
                eventCall(at,helper,eventParam,"getExistingFileHelper")), "Constructor arguments do not preserve the event aliases");
        var declaration=at.trees().getPath(constructor);
        check(declaration!=null && declaration.getLeaf() instanceof MethodTree, "Provider is not an original Java declaration");
        var u=byUnit.get(declaration.getCompilationUnit());
        check(u!=null, "Provider is outside the source closure");
        affected.add(u.relativePath());
        var constructorSource=(MethodTree)declaration.getLeaf();
        var params=constructor.getParameters();
        check(params.size()==args.size() && owner(params.get(0).asType()).equals(GENERATOR) &&
            (!model || owner(params.get(1).asType()).equals(FILES)) &&
            constructor.getTypeParameters().isEmpty() && constructor.getThrownTypes().isEmpty() &&
            constructorSource.getBody()!=null, "Unexpected provider constructor signature");
        var body=constructorSource.getBody().getStatements();
        check(body.size()==1 && body.get(0) instanceof ExpressionStatementTree s &&
            s.getExpression() instanceof MethodInvocationTree, "The provider must only forward its constructor");
        var sup=(MethodInvocationTree)((ExpressionStatementTree)body.get(0)).getExpression();
        var actual=sup.getArguments();
        check(sup.getMethodSelect() instanceof IdentifierTree id && id.getName().contentEquals("super") &&
            method(u,sup,base,"<init>",false,model?List.of(GENERATOR,"java.lang.String",FILES):List.of(GENERATOR)) &&
            direct(u,actual.get(0),params.get(0)) &&
            (!model || direct(u,actual.get(2),params.get(1)) && constant(u,actual.get(1),mod)),
            "The native provider constructor, namespace or file helper changed");
        var names=u.elements().getAllMembers(type).stream().filter(x -> x instanceof ExecutableElement m &&
            m.getSimpleName().contentEquals("getName") && m.getParameters().isEmpty()).toList();
        check(names.size()==1 && qn(names.get(0).getEnclosingElement()).equals(base) && u.trees().getPath(names.get(0))==null,
            "The provider must inherit the exact native name; effects in name reads are observable");
        var declared = u.trees().getTree(type);
        check(declared!=null && declared.getMembers().stream().noneMatch(member ->
            member instanceof BlockTree || member instanceof VariableTree), "Provider initializers are not transparent");
        for (var member:type.getEnclosedElements()) {
            if (member instanceof ExecutableElement m && m.getKind()==ElementKind.METHOD)
                check(!Set.of("run","getName","getProviders").contains(m.getSimpleName().toString()),
                    "Unproved provider lifecycle override");
            check(member.getKind()!=ElementKind.INSTANCE_INIT && member.getKind()!=ElementKind.STATIC_INIT &&
                member.getKind()!=ElementKind.FIELD, "Provider storage and initializers require a separate proof");
        }
        return new Binding(mod,qn(callback.getEnclosingElement()),callback.getSimpleName().toString(),side,qn(type),base);
    }
    private void edit(HistoricJavaAttribution.Unit u, Tree t, String replacement, boolean insert) {
        long begin=u.trees().getSourcePositions().getStartPosition(u.tree(),t);
        long stop=u.trees().getSourcePositions().getEndPosition(u.tree(),t);
        check(begin>=0 && stop>begin && stop<=u.source().length(), "No attributed scheduling token");
        if (insert) check(u.source().startsWith("new", (int)begin), "Escaped provider creation");
        edits.add(new Edit(u.relativePath(),u.sourceSha(),u.source(),
            (int)u.tree().getLineMap().getLineNumber(begin),(int)begin,(int)(insert?begin:stop),replacement));
    }
    private boolean eventCall(HistoricJavaAttribution.Unit u, MethodInvocationTree call, Element arg, String name) {
        return call.getMethodSelect() instanceof MemberSelectTree m && direct(u,m.getExpression(),arg) &&
            method(u,call,event,name,false,List.of());
    }
    private static boolean method(HistoricJavaAttribution.Unit u, MethodInvocationTree call, String host, String name,
                                  boolean statik, List<String> parameters) {
        return call.getTypeArguments().isEmpty() && call.getArguments().size()==parameters.size() &&
            symbol(u,call) instanceof ExecutableElement method && method.getSimpleName().contentEquals(name) &&
            qn(method.getEnclosingElement()).equals(host) && u.trees().getPath(method)==null &&
            method.getModifiers().contains(Modifier.STATIC)==statik &&
            method.getParameters().stream().map(e->u.types().erasure(e.asType()).toString()).toList().equals(parameters);
    }
    private static boolean constant(HistoricJavaAttribution.Unit u, ExpressionTree expr, String mod) {
        if (expr instanceof LiteralTree c) return mod.equals(c.getValue());
        return symbol(u,expr) instanceof VariableElement field && field.getKind()==ElementKind.FIELD &&
            field.getModifiers().containsAll(Set.of(Modifier.STATIC,Modifier.FINAL)) && mod.equals(field.getConstantValue()) &&
            (expr instanceof IdentifierTree || expr instanceof MemberSelectTree member &&
             field.getEnclosingElement().equals(symbol(u,member.getExpression())));
    }
    private static String attribute(AnnotationMirror a, String key) {
        return a.getElementValues().entrySet().stream().filter(e->e.getKey().getSimpleName().contentEquals(key))
            .map(e->e.getValue().getValue().toString()).findFirst().orElse("");
    }
    private static ExpressionTree unwrap(ExpressionTree expr) {
        while (expr instanceof ParenthesizedTree p) expr=p.getExpression();
        return expr;
    }
    private static boolean direct(HistoricJavaAttribution.Unit u, ExpressionTree expr, Element expected) {
        return expr instanceof IdentifierTree && expected.equals(symbol(u,expr));
    }
    private static Element symbol(HistoricJavaAttribution.Unit u, Tree tree) {
        var p=TreePath.getPath(u.tree(),tree);
        return p==null?null:u.trees().getElement(p);
    }
    private static String text(HistoricJavaAttribution.Unit u, Tree tree) {
        var positions=u.trees().getSourcePositions();
        int start=(int)positions.getStartPosition(u.tree(),tree), end=(int)positions.getEndPosition(u.tree(),tree);
        check(start>=0 && end>start && end<=u.source().length(), "Unattributed event import or parameter");
        return u.source().substring(start,end);
    }
    private static String owner(TypeMirror t) {
        return t.getKind()==TypeKind.DECLARED && t instanceof DeclaredType d ? qn(d.asElement()) : "";
    }
    private static String qn(Element e) { return e instanceof TypeElement t ? t.getQualifiedName().toString() : ""; }
    private static void check(boolean ok, String reason) { if (!ok) throw new IllegalArgumentException(reason); }
}

