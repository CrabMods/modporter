package com.modporter.rules.forge1201tofabric1201;

import com.sun.source.tree.*;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;

import javax.lang.model.element.Element;
import javax.lang.model.element.Modifier;
import java.util.*;

import static com.modporter.rules.forge1201tofabric1201.JavaMigration.*;

/** Converts class-subscribed static handlers only. Method names never establish event ownership. */
final class SubscriberPass {
    static final String LIFECYCLE = "forge2fabric.lifecycle", TICK = "forge2fabric.tick";
    static final String INTERACTION = "forge2fabric.interaction", COMMAND = "forge2fabric.command";
    static final String KEY = "forge2fabric.keybinding", RENDER = "forge2fabric.render", TOOLTIP = "forge2fabric.tooltip";
    private static final String EVENT = "net.minecraftforge.event.";
    private static final String CLIENT = "net.minecraftforge.client.event.";
    private static final String SERVER = EVENT + "server.";
    private static final String TICKS = EVENT + "TickEvent.";
    private static final String API_ROOT = "net.fabricmc.fabric.api.";
    private static final String BLOCK = EVENT + "entity.player.PlayerInteractEvent.RightClickBlock";
    private static final String ITEM = EVENT + "entity.player.PlayerInteractEvent.RightClickItem";
    private static final String KEYS = CLIENT + "RegisterKeyMappingsEvent";
    private static final String RENDERERS = CLIENT + "EntityRenderersEvent.RegisterRenderers";
    private static final String HUD = CLIENT + "RenderGuiEvent.Post";
    private static final String TOOLTIPS = EVENT + "entity.player.ItemTooltipEvent";
    static final Set<String> EVENTS = Set.of(SERVER + "ServerStartedEvent", SERVER + "ServerStoppingEvent",
            SERVER + "ServerStoppedEvent", TICKS + "ServerTickEvent", TICKS + "ClientTickEvent",
            BLOCK, ITEM, EVENT + "RegisterCommandsEvent", KEYS, RENDERERS, HUD, TOOLTIPS);

    private final Unit unit;
    private final String bus;
    private final boolean client;
    private final JavaMigration migration;

    SubscriberPass(Unit unit, String bus, boolean client, JavaMigration migration) {
        this.unit = unit;
        this.bus = bus;
        this.client = client;
        this.migration = migration;
    }

    List<Initializer> convert() {
        var output = new ArrayList<Initializer>();
        for (Tree member : unit.type.getMembers()) {
            unit.require(!(member instanceof BlockTree block && !block.isStatic()) &&
                    !(member instanceof VariableTree field && field.getInitializer() != null &&
                            !field.getModifiers().getFlags().contains(Modifier.STATIC)),
                    API, member, "Static subscriber would run an instance initializer");
            if (!(member instanceof MethodTree method)) continue;
            if (method.getReturnType() == null) {
                unit.require(unit.end(method) < 0, API, method, "Subscriber constructor would acquire new side effects");
                continue;
            }
            var annotations = method.getModifiers().getAnnotations();
            if (annotations.stream().noneMatch(a -> SUBSCRIBE.equals(unit.typeName(a)))) continue;
            unit.require(annotations.size() == 1 && annotations.get(0).getArguments().isEmpty() &&
                    method.getModifiers().getFlags().equals(Set.of(Modifier.PUBLIC, Modifier.STATIC)) &&
                    method.getReturnType().toString().equals("void") && method.getParameters().size() == 1 &&
                    method.getTypeParameters().isEmpty() && method.getThrows().isEmpty() && method.getBody() != null,
                    API, method, "Expected public static void subscriber without priority, cancellation or overload policy");
            var parameter = method.getParameters().get(0);
            String event = unit.typeName(parameter.getType());
            unit.require(EVENTS.contains(event) && parameter.getModifiers().getAnnotations().isEmpty(),
                    API, method, "Unsupported event " + event);
            boolean modBus = event.equals(KEYS) || event.equals(RENDERERS);
            boolean clientEvent = modBus || event.equals(HUD) || event.equals(TOOLTIPS) ||
                    event.equals(TICKS + "ClientTickEvent");
            unit.require(bus.equals(modBus ? "MOD" : "FORGE") && client == clientEvent, API, method,
                    "Wrong distribution or event bus for " + event);
            var binding = handler(event, unit.symbol(parameter), method.getBody());
            output.add(binding);
            unit.replace(method, "", binding.rule());
        }
        unit.require(!output.isEmpty(), API, unit.type, "Subscriber has no supported methods");
        return output;
    }

    private Initializer handler(String event, Element parameter, BlockTree body) {
        String rule, callback, args;
        String phase = "";
        String direct = null;
        String suffix = "";
        Map<String, String> getters;
        if (event.startsWith(SERVER)) {
            rule = LIFECYCLE;
            callback = "event.lifecycle.v1.ServerLifecycleEvents." + switch (event) {
                case SERVER + "ServerStartedEvent" -> "SERVER_STARTED";
                case SERVER + "ServerStoppingEvent" -> "SERVER_STOPPING";
                case SERVER + "ServerStoppedEvent" -> "SERVER_STOPPED";
                default -> throw new IllegalStateException(event);
            };
            args = "_mpServer";
            getters = Map.of("getServer", args);
        } else if (event.startsWith(TICKS)) {
            rule = TICK;
            unit.require(body.getStatements().size() == 1 && body.getStatements().get(0) instanceof IfTree,
                    rule, body, "Expected one explicit tick phase guard");
            var branch = (IfTree) body.getStatements().get(0);
            ExpressionTree condition = branch.getCondition();
            while (condition instanceof ParenthesizedTree group) condition = group.getExpression();
            unit.require(branch.getElseStatement() == null && branch.getThenStatement() instanceof BlockTree &&
                    condition instanceof BinaryTree comparison && comparison.getKind() == Tree.Kind.EQUAL_TO &&
                    comparison.getLeftOperand() instanceof MemberSelectTree field &&
                    field.getIdentifier().contentEquals("phase") && field.getExpression() instanceof IdentifierTree &&
                    parameter.equals(unit.symbol(field.getExpression())), rule, branch, "Unproven phase owner or branch");
            phase = unit.enumValue(((BinaryTree) condition).getRightOperand(), TICKS + "Phase");
            unit.require(Set.of("START", "END").contains(phase), rule, branch, "Unsupported tick phase");
            body = (BlockTree) branch.getThenStatement();
            callback = client ? "client.event.lifecycle.v1.ClientTickEvents." + phase + "_CLIENT_TICK" :
                    "event.lifecycle.v1.ServerTickEvents." + phase + "_SERVER_TICK";
            args = client ? "_mpClient" : "_mpServer";
            getters = client ? Map.of() : Map.of("getServer", args);
        } else if (event.equals(BLOCK) || event.equals(ITEM)) {
            rule = INTERACTION;
            boolean block = event.equals(BLOCK);
            callback = "event.player." + (block ? "UseBlockCallback" : "UseItemCallback") + ".EVENT";
            args = "_mpPlayer, _mpWorld, _mpHand" + (block ? ", _mpHit" : "");
            getters = new HashMap<>(Map.of("getEntity", "_mpPlayer", "getLevel", "_mpWorld",
                    "getHand", "_mpHand", "getItemStack", "_mpPlayer.getStackInHand(_mpHand)"));
            if (block) getters.put("getHitVec", "_mpHit");
            suffix = block ? "return net.minecraft.util.ActionResult.PASS;" :
                    "return net.minecraft.util.TypedActionResult.pass(_mpPlayer.getStackInHand(_mpHand));";
        } else if (event.equals(EVENT + "RegisterCommandsEvent")) {
            rule = COMMAND;
            callback = "command.v2.CommandRegistrationCallback.EVENT";
            args = "_mpDispatcher, _mpRegistry, _mpEnvironment";
            getters = Map.of("getDispatcher", "_mpDispatcher", "getBuildContext", "_mpRegistry",
                    "getCommandSelection", "_mpEnvironment");
        } else if (event.equals(TOOLTIPS)) {
            rule = TOOLTIP;
            callback = "client.item.v1.ItemTooltipCallback.EVENT";
            args = "_mpStack, _mpContext, _mpLines";
            getters = Map.of("getItemStack", "_mpStack", "getFlags", "_mpContext", "getToolTip", "_mpLines");
        } else if (event.equals(HUD)) {
            rule = RENDER;
            callback = "client.rendering.v1.HudRenderCallback.EVENT";
            args = "_mpGraphics, _mpDelta";
            getters = Map.of("getGuiGraphics", "_mpGraphics", "getPartialTick", "_mpDelta");
        } else {
            boolean key = event.equals(KEYS);
            unit.require(key || event.equals(RENDERERS), API, body, "Unknown registration event");
            rule = key ? KEY : RENDER;
            callback = key ? "client.keybinding.v1.KeyBindingHelper.registerKeyBinding" :
                    "client.rendering.v1.EntityRendererRegistry.register";
            direct = key ? "register" : "registerEntityRenderer";
            args = "";
            getters = Map.of();
        }
        unit.require(migration.events.add(event + phase), rule, body, "Ambiguous callback ordering");
        var scanner = new EventUses(parameter, rule, getters, direct, API_ROOT + callback);
        scanner.scan(TreePath.getPath(unit.tree, body), null);
        unit.require(direct == null || (scanner.registrations > 0 &&
                scanner.registrations == body.getStatements().size() &&
                body.getStatements().stream().allMatch(s -> s instanceof ExpressionStatementTree)),
                rule, body, "Expected only direct event registrations");
        String code = unit.render(body);
        if (direct != null) return new Initializer(rule, code);
        if (!suffix.isEmpty()) code = code.substring(0, code.length() - 1) + "\n            " + suffix + "\n        }";
        return new Initializer(rule, API_ROOT + callback + ".register((" + args + ") -> " + code + ");");
    }

    private final class EventUses extends TreePathScanner<Void, Void> {
        final Element parameter;
        final String rule, direct, target;
        final Map<String, String> getters;
        int lambdas, registrations;

        EventUses(Element parameter, String rule, Map<String, String> getters, String direct, String target) {
            this.parameter = parameter;
            this.rule = rule;
            this.getters = getters;
            this.direct = direct;
            this.target = target;
        }

        @Override public Void visitLambdaExpression(LambdaExpressionTree node, Void p) {
            lambdas++;
            super.visitLambdaExpression(node, p);
            lambdas--;
            return null;
        }

        @Override public Void visitReturn(ReturnTree node, Void p) {
            unit.require(lambdas > 0 || (!rule.equals(INTERACTION) && direct == null), rule, node,
                    "Cannot preserve early return across callback boundary");
            return super.visitReturn(node, p);
        }

        @Override public Void visitIdentifier(IdentifierTree node, Void p) {
            unit.require(!parameter.equals(unit.trees.getElement(getCurrentPath())), SCOPE, node,
                    "Event escapes, is captured or has an unmapped use");
            return null;
        }

        @Override public Void visitMethodInvocation(MethodInvocationTree node, Void p) {
            if (node.getMethodSelect() instanceof MemberSelectTree sel &&
                    sel.getExpression() instanceof IdentifierTree receiver && parameter.equals(unit.symbol(receiver))) {
                unit.require(lambdas == 0 && node.getTypeArguments().isEmpty(), SCOPE, node, "Nested event capture");
                String name = sel.getIdentifier().toString();
                if (direct != null) {
                    unit.require(name.equals(direct) && getCurrentPath().getParentPath().getLeaf() instanceof ExpressionStatementTree &&
                            node.getArguments().size() == (rule.equals(KEY) ? 1 : 2), rule, node, "Unsupported registration");
                    unit.replace(sel, target, rule);
                    registrations++;
                    scan(node.getArguments(), p);
                } else {
                    unit.require(getters.containsKey(name) && node.getArguments().isEmpty(), rule, node,
                            "Unmapped or cancellable event API " + name);
                    unit.replace(node, getters.get(name), rule);
                }
                return null;
            }
            return super.visitMethodInvocation(node, p);
        }
    }
}
