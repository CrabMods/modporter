package com.modporter.rules.forge1165tofabric1165;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;

import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.VariableElement;
import java.util.*;

import static com.modporter.rules.forge1165tofabric1165.JavaMigration.*;

/** One explicitly bound vanilla registry and straight-line factories per entrypoint. */
final class RegistryPass {
    private static final String DEFERRED = "net.minecraftforge.registries.DeferredRegister";
    static final String OBJECT = "net.minecraftforge.fml.RegistryObject";
    private static final String REGISTRIES = "net.minecraftforge.registries.ForgeRegistries";
    private static final String BUS = "net.minecraftforge.eventbus.api.IEventBus";
    private static final String CONTEXT = "net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext";
    static final String COMMON_SETUP = "net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent";
    static final Set<String> OWNERS = Set.of(DEFERRED, OBJECT, REGISTRIES, BUS, CONTEXT, COMMON_SETUP);

    private final Unit unit;
    private final String id;
    private final List<String> matches;
    private final Set<String> keys = new HashSet<>();
    private final StringBuilder registrations = new StringBuilder();
    private Element registry;
    private String sourceType, kind;

    RegistryPass(Unit unit, String id, List<String> matches) {
        this.unit = unit;
        this.id = id;
        this.matches = matches;
    }

    String convert() {
        MethodTree constructor = null;
        for (var member : unit.type.getMembers()) {
            if (member instanceof VariableTree field && field.getType() instanceof ParameterizedTypeTree generic) {
                String owner = unit.typeName(generic.getType());
                if (DEFERRED.equals(owner) || OBJECT.equals(owner)) {
                    require(field.getModifiers().getAnnotations().isEmpty() &&
                            field.getModifiers().getFlags().containsAll(Set.of(Modifier.STATIC, Modifier.FINAL)) &&
                            generic.getTypeArguments().size() == 1 && field.getInitializer() instanceof MethodInvocationTree,
                            field, "Expected a single static final registry field");
                    var call = (MethodInvocationTree) field.getInitializer();
                    var type = unit.typeName(generic.getTypeArguments().get(0));
                    if (DEFERRED.equals(owner)) bind(field, type, call);
                    else register(field, type, call);
                    unit.claim(field);
                }
            } else if (member instanceof MethodTree m && m.getReturnType() == null && unit.end(m) >= 0) {
                require(constructor == null && m.getParameters().isEmpty() && m.getThrows().isEmpty() &&
                        m.getModifiers().getFlags().equals(Set.of(Modifier.PUBLIC)) &&
                        m.getModifiers().getAnnotations().isEmpty() && m.getTypeParameters().isEmpty(),
                        m, "Expected one public no-argument constructor");
                constructor = m;
            }
        }
        if (constructor == null) {
            require(registry == null, unit.type, "Missing registry bus binding");
            return "";
        }
        // Fabric constructs the main initializer. Keep an ordinary constructor in place,
        // or lower a direct unused FMLCommonSetupEvent mod-bus listener into onInitialize().
        if (registry == null) return convertCommonSetupListener(constructor);
        for (var member : unit.type.getMembers()) {
            require(!(member instanceof BlockTree), member, "Initializer ordering relative to registry binding");
            if (member instanceof VariableTree field && !(unit.symbol(field) instanceof VariableElement v
                    && v.getConstantValue() != null)) {
                require(field.getType() instanceof ParameterizedTypeTree t &&
                        Set.of(DEFERRED, OBJECT).contains(unit.typeName(t.getType())), field,
                        "Cannot move registry binding past another field initializer");
            }
        }
        Element bus = null;
        boolean bound = false;
        for (var statement : constructor.getBody().getStatements()) {
            if (unit.end(statement) < 0) continue; // javac-inserted super()
            if (statement instanceof VariableTree local) {
                require(bus == null && !bound && BUS.equals(unit.typeName(local.getType())) &&
                        local.getModifiers().getAnnotations().isEmpty() && isModBus(local.getInitializer()), local,
                        "Expected IEventBus from FMLJavaModLoadingContext");
                bus = unit.symbol(local);
            } else {
                require(!bound && !keys.isEmpty() && statement instanceof ExpressionStatementTree expr &&
                        expr.getExpression() instanceof MethodInvocationTree call &&
                        call.getMethodSelect() instanceof MemberSelectTree sel &&
                        sel.getIdentifier().contentEquals("register") && sel.getExpression() instanceof IdentifierTree &&
                        registry.equals(unit.symbol(sel.getExpression())) && call.getArguments().size() == 1 &&
                        (bus == null ? isModBus(call.getArguments().get(0)) :
                                call.getArguments().get(0) instanceof IdentifierTree &&
                                bus.equals(unit.symbol(call.getArguments().get(0)))),
                        statement, "Unproven or repeated registry bus registration");
                bound = true;
            }
        }
        require(bound, constructor, "Missing registry bus registration");
        unit.claim(constructor);
        unit.replace(constructor, "", REGISTRY);
        return registrations.toString();
    }

    private boolean isModBus(ExpressionTree value) {
        return value instanceof MethodInvocationTree outer && outer.getArguments().isEmpty() &&
                outer.getMethodSelect() instanceof MemberSelectTree bus && bus.getIdentifier().contentEquals("getModEventBus") &&
                bus.getExpression() instanceof MethodInvocationTree inner && inner.getArguments().isEmpty() &&
                inner.getMethodSelect() instanceof MemberSelectTree get && get.getIdentifier().contentEquals("get") &&
                CONTEXT.equals(unit.typeName(get.getExpression()));
    }

    private void bind(VariableTree field, String type, MethodInvocationTree call) {
        require(registry == null && field.getModifiers().getFlags().contains(Modifier.PRIVATE) &&
                call.getMethodSelect() instanceof MemberSelectTree sel &&
                DEFERRED.equals(unit.typeName(sel.getExpression())) && sel.getIdentifier().contentEquals("create") &&
                call.getArguments().size() == 2 && id.equals(unit.constant(call.getArguments().get(1))) &&
                call.getArguments().get(0) instanceof MemberSelectTree key &&
                REGISTRIES.equals(unit.typeName(key.getExpression())), field, "Unproven DeferredRegister owner or namespace");
        var key = (MemberSelectTree) call.getArguments().get(0);
        require((key.getIdentifier().contentEquals("ITEMS") && type.equals("net.minecraft.item.Item")) ||
                (key.getIdentifier().contentEquals("BLOCKS") && type.equals("net.minecraft.block.Block")),
                key, "Only vanilla item or block registries are supported");
        registry = unit.symbol(field);
        sourceType = type;
        kind = key.getIdentifier().contentEquals("ITEMS") ? "ITEM" : "BLOCK";
        unit.replace(field, "", REGISTRY);
    }

    private void register(VariableTree field, String type, MethodInvocationTree call) {
        require(registry != null && sourceType.equals(type) && call.getMethodSelect() instanceof MemberSelectTree sel &&
                sel.getIdentifier().contentEquals("register") && sel.getExpression() instanceof IdentifierTree &&
                registry.equals(unit.symbol(sel.getExpression())) && call.getArguments().size() == 2 &&
                call.getArguments().get(0) instanceof LiteralTree && call.getArguments().get(1) instanceof LambdaExpressionTree,
                field, "Unproven RegistryObject factory or registry identity");
        Object value = unit.constant(call.getArguments().get(0));
        require(value instanceof String key && key.matches("[a-z0-9_.-]+(?:/[a-z0-9_.-]+)*") &&
                Arrays.stream(key.split("/")).noneMatch(part -> part.equals(".") || part.equals("..")) &&
                keys.add(key), field, "Invalid or duplicate registry path");
        var factory = (LambdaExpressionTree) call.getArguments().get(1);
        require(factory.getParameters().isEmpty() && factory.getBody() instanceof NewClassTree creation &&
                sourceType.equals(unit.typeName(creation.getIdentifier())) && creation.getArguments().size() == 1,
                factory, "Expected a direct vanilla constructor factory");
        var creation = (NewClassTree) factory.getBody();
        var arg = creation.getArguments().get(0);
        String expression;
        if (kind.equals("ITEM")) {
            require(arg instanceof NewClassTree settings && settings.getArguments().isEmpty() &&
                    unit.typeName(settings.getIdentifier()).equals("net.minecraft.item.Item.Properties"),
                    arg, "Unproven item settings");
            expression = unit.render(creation);
        } else {
            require(arg instanceof MethodInvocationTree settings && settings.getArguments().size() == 1 &&
                    settings.getMethodSelect() instanceof MemberSelectTree sel && sel.getIdentifier().contentEquals("create") &&
                    unit.typeName(sel.getExpression()).equals("net.minecraft.block.AbstractBlock.Properties") &&
                    settings.getArguments().get(0) instanceof MemberSelectTree material &&
                    unit.typeName(material.getExpression()).equals("net.minecraft.block.material.Material") &&
                    material.getIdentifier().contentEquals("ROCK"), arg, "Unproven block settings or material");
            expression = "new net.minecraft.block.Block(net.minecraft.block.AbstractBlock.Settings.of(net.minecraft.block.Material.STONE))";
        }
        var flags = field.getModifiers().getFlags();
        require(flags.stream().allMatch(f -> Set.of(Modifier.STATIC, Modifier.FINAL, Modifier.PUBLIC, Modifier.PRIVATE)
                .contains(f)), field, "Unsupported handle visibility or modifiers");
        String visibility = flags.contains(Modifier.PUBLIC) ? "public " : flags.contains(Modifier.PRIVATE) ? "private " : "";
        String slot = "_mpStored_" + field.getName();
        // The handle stays lazy. The constructor runs once, at the proven bus-binding site.
        unit.replace(field, "private static " + sourceType + " " + slot + ";\n    " + visibility +
                "static final java.util.function.Supplier<" + sourceType + "> " + field.getName() +
                " = () -> java.util.Objects.requireNonNull(" + slot + ");", REGISTRY);
        matches.add(REGISTRY);
        registrations.append("        ").append(slot).append(" = net.minecraft.util.registry.Registry.register(")
                .append("net.minecraft.util.registry.Registry.").append(kind)
                .append(", new net.minecraft.util.Identifier(\"").append(id).append("\", \"")
                .append(value).append("\"), ").append(expression).append(");\n");
    }

    private String convertCommonSetupListener(MethodTree constructor) {
        List<StatementTree> stmts = new ArrayList<>();
        for (var st : constructor.getBody().getStatements()) {
            if (unit.end(st) >= 0) stmts.add(st);
        }
        if (stmts.size() != 1) return "";
        StatementTree st = stmts.get(0);
        if (!(st instanceof ExpressionStatementTree expr &&
                expr.getExpression() instanceof MethodInvocationTree call &&
                call.getTypeArguments().isEmpty() && call.getArguments().size() == 1 &&
                call.getMethodSelect() instanceof MemberSelectTree sel &&
                sel.getIdentifier().contentEquals("addListener") &&
                isModBus(sel.getExpression()))) {
            return "";
        }
        var arg = call.getArguments().get(0);
        unit.require(arg instanceof MemberReferenceTree ref &&
                ref.getMode() == MemberReferenceTree.ReferenceMode.INVOKE &&
                ref.getQualifierExpression() instanceof IdentifierTree recv &&
                recv.getName().contentEquals("this") &&
                unit.symbol(ref) instanceof ExecutableElement target,
                SubscriberPass.LIFECYCLE, arg, "Expected this::setup FMLCommonSetupEvent listener");
        ExecutableElement target = (ExecutableElement) unit.symbol(arg);
        MethodTree method = unit.trees.getTree(target);
        unit.require(target.getEnclosingElement().equals(unit.symbol(unit.type)) &&
                !target.getModifiers().contains(Modifier.STATIC) &&
                !target.getModifiers().contains(Modifier.ABSTRACT) &&
                target.getTypeParameters().isEmpty() &&
                target.getThrownTypes().isEmpty() &&
                target.getAnnotationMirrors().isEmpty() &&
                target.getParameters().size() == 1 &&
                method != null &&
                method.getReturnType() != null &&
                method.getReturnType().toString().equals("void") &&
                method.getBody() != null,
                SubscriberPass.LIFECYCLE, arg, "Unsupported FMLCommonSetupEvent listener signature");
        VariableTree param = method.getParameters().get(0);
        unit.require(COMMON_SETUP.equals(unit.typeName(param.getType())) &&
                param.getModifiers().getAnnotations().isEmpty(),
                SubscriberPass.LIFECYCLE, param, "Only FMLCommonSetupEvent addListener is supported");
        unit.require(unit.type.getMembers().stream().noneMatch(other -> other != method &&
                other instanceof MethodTree m && m.getName().contentEquals(method.getName())),
                SubscriberPass.LIFECYCLE, method, "Overloaded FMLCommonSetupEvent listener");
        Element paramElement = unit.symbol(param);
        new TreePathScanner<Void, Void>() {
            @Override public Void visitIdentifier(IdentifierTree use, Void unused) {
                unit.require(!paramElement.equals(unit.trees.getElement(getCurrentPath())),
                        SubscriberPass.LIFECYCLE, use, "FMLCommonSetupEvent parameter use requires explicit mapping");
                return null;
            }
        }.scan(TreePath.getPath(unit.tree, method.getBody()), null);
        unit.claim(st);
        unit.claim(param);
        unit.replace(st, "", SubscriberPass.LIFECYCLE);
        unit.replace(param, "", SubscriberPass.LIFECYCLE);
        matches.add(SubscriberPass.LIFECYCLE);
        return "        this." + target.getSimpleName() + "();\n";
    }

    private void require(boolean ok, Tree node, String reason) {
        unit.require(ok, REGISTRY, node, reason);
    }
}
