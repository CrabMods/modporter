package com.modporter.rules.forge1182tofabric1182;

import com.sun.source.tree.*;

import javax.lang.model.element.Element;
import javax.lang.model.element.Modifier;
import java.util.*;

import static com.modporter.rules.forge1182tofabric1182.JavaMigration.*;

/** One explicitly bound vanilla registry and straight-line factories per entrypoint. */
final class RegistryPass {
    private static final String DEFERRED = "net.minecraftforge.registries.DeferredRegister";
    private static final String OBJECT = "net.minecraftforge.registries.RegistryObject";
    private static final String REGISTRIES = "net.minecraftforge.registries.ForgeRegistries";
    private static final String BUS = "net.minecraftforge.eventbus.api.IEventBus";
    private static final String CONTEXT = "net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext";
    static final Set<String> OWNERS = Set.of(DEFERRED, OBJECT, REGISTRIES, BUS, CONTEXT);

    private final Unit unit;
    private final String id;
    private final Set<String> matches;
    private final Set<String> keys = new HashSet<>();
    private final StringBuilder registrations = new StringBuilder();
    private Element registry;
    private String sourceType, targetType, kind;

    RegistryPass(Unit unit, String id, Set<String> matches) {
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
                    require(unit.text.charAt(unit.end(field) - 1) == ';' && field.getModifiers().getAnnotations().isEmpty() &&
                            field.getModifiers().getFlags().containsAll(Set.of(Modifier.STATIC, Modifier.FINAL)) &&
                            generic.getTypeArguments().size() == 1 && field.getInitializer() instanceof MethodInvocationTree,
                            field, "Expected a single static final registry field");
                    var call = (MethodInvocationTree) field.getInitializer();
                    var type = unit.typeName(generic.getTypeArguments().get(0));
                    if (DEFERRED.equals(owner)) bind(field, type, call);
                    else register(field, type, call);
                    unit.consume(field);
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
        if (registry == null) {
            // Preserve the block as a unit. Multi-variable declarations have overlapping javac spans.
            String init = "        " + unit.render(constructor.getBody()) + "\n";
            unit.replace(constructor, "");
            return init;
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
                matches.add(REGISTRY);
            }
        }
        require(bound, constructor, "Missing registry bus registration");
        unit.consume(constructor);
        unit.replace(constructor, "");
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
        require(registry == null && call.getMethodSelect() instanceof MemberSelectTree sel &&
                DEFERRED.equals(unit.typeName(sel.getExpression())) && sel.getIdentifier().contentEquals("create") &&
                call.getArguments().size() == 2 && id.equals(unit.constant(call.getArguments().get(1))) &&
                call.getArguments().get(0) instanceof MemberSelectTree key &&
                REGISTRIES.equals(unit.typeName(key.getExpression())), field, "Unproven DeferredRegister owner or namespace");
        var key = (MemberSelectTree) call.getArguments().get(0);
        require((key.getIdentifier().contentEquals("ITEMS") && type.equals("net.minecraft.world.item.Item")) ||
                (key.getIdentifier().contentEquals("BLOCKS") && type.equals("net.minecraft.world.level.block.Block")),
                key, "Only vanilla item or block registries are supported");
        registry = unit.symbol(field);
        sourceType = type;
        kind = key.getIdentifier().contentEquals("ITEMS") ? "ITEM" : "BLOCK";
        targetType = kind.equals("ITEM") ? "net.minecraft.item.Item" : "net.minecraft.block.Block";
        unit.replace(field, "");
    }

    private void register(VariableTree field, String type, MethodInvocationTree call) {
        require(registry != null && sourceType.equals(type) && call.getMethodSelect() instanceof MemberSelectTree sel &&
                sel.getIdentifier().contentEquals("register") && sel.getExpression() instanceof IdentifierTree &&
                registry.equals(unit.symbol(sel.getExpression())) && call.getArguments().size() == 2 &&
                call.getArguments().get(0) instanceof LiteralTree && call.getArguments().get(1) instanceof LambdaExpressionTree,
                field, "Unproven RegistryObject factory or registry identity");
        Object value = unit.constant(call.getArguments().get(0));
        require(value instanceof String key && key.matches("[a-z0-9_.-]+(?:/[a-z0-9_.-]+)*") &&
                keys.add(key), field, "Invalid or duplicate registry path");
        var factory = (LambdaExpressionTree) call.getArguments().get(1);
        require(factory.getParameters().isEmpty() && factory.getBody() instanceof NewClassTree creation &&
                sourceType.equals(unit.typeName(creation.getIdentifier())) && creation.getArguments().size() == 1,
                factory, "Expected a direct vanilla constructor factory");
        var creation = (NewClassTree) factory.getBody();
        var arg = creation.getArguments().get(0);
        if (kind.equals("ITEM")) {
            require(arg instanceof NewClassTree settings && settings.getArguments().isEmpty() &&
                    unit.typeName(settings.getIdentifier()).equals("net.minecraft.world.item.Item.Properties"),
                    arg, "Unproven item settings");
        } else {
            require(arg instanceof MethodInvocationTree settings && settings.getArguments().size() == 1 &&
                    settings.getMethodSelect() instanceof MemberSelectTree sel && sel.getIdentifier().contentEquals("of") &&
                    unit.typeName(sel.getExpression()).equals("net.minecraft.world.level.block.state.BlockBehaviour.Properties") &&
                    settings.getArguments().get(0) instanceof MemberSelectTree material &&
                    unit.typeName(material.getExpression()).equals("net.minecraft.world.level.material.Material") &&
                    material.getIdentifier().contentEquals("STONE"),
                    arg, "Unproven block settings");
        }
        String expression = unit.render(creation);
        var flags = field.getModifiers().getFlags();
        require(flags.stream().allMatch(f -> Set.of(Modifier.STATIC, Modifier.FINAL, Modifier.PUBLIC, Modifier.PRIVATE)
                .contains(f)), field, "Unsupported handle visibility or modifiers");
        String visibility = flags.contains(Modifier.PUBLIC) ? "public " : flags.contains(Modifier.PRIVATE) ? "private " : "";
        String slot = "_mpStored_" + field.getName();
        // The handle stays lazy. The constructor runs once, at the proven bus-binding site.
        unit.replace(field, "private static " + targetType + " " + slot + ";\n    " + visibility +
                "static final java.util.function.Supplier<" + targetType + "> " + field.getName() +
                " = () -> java.util.Objects.requireNonNull(" + slot + ");");
        registrations.append("        ").append(slot).append(" = net.minecraft.util.registry.Registry.register(")
                .append("net.minecraft.util.registry.Registry.").append(kind)
                .append(", new net.minecraft.util.Identifier(\"").append(id).append("\", \"")
                .append(value).append("\"), ").append(expression).append(");\n");
    }

    private void require(boolean ok, Tree node, String reason) {
        unit.require(ok, REGISTRY, node, reason);
    }
}
