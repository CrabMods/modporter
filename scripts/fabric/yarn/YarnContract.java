import java.io.IOException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.JarFile;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.*;

/** Signatures alone cannot distinguish the two Identifier.of contracts. */
final class YarnContract {
    private YarnContract() {}

    static final String TEXT = "net.minecraft.text.Text";
    static final String CONTENT = "net.minecraft.text.TextContent";
    static final String PLAIN = "net.minecraft.text.PlainTextContent";
    static final String ID = "net.minecraft.util.Identifier";
    static final String DATA = "net.minecraft.client.item.TooltipData";
    static final String TARGET_DATA = "net.minecraft.item.tooltip.TooltipData";
    static final String CONTEXT = "net.minecraft.client.item.TooltipContext";
    static final String TYPE = "net.minecraft.item.tooltip.TooltipType";
    static final String COMPONENT = "net.minecraft.client.gui.tooltip.TooltipComponent";
    static final String MANAGER = "net.minecraft.server.PlayerManager";
    static final String STACK = "net.minecraft.item.ItemStack";
    static final String CLIENT = "net.minecraft.server.network.ConnectedClientData";
    static final String CONNECT = "onPlayerConnect(Lnet/minecraft/network/ClientConnection;"
            + "Lnet/minecraft/server/network/ServerPlayerEntity;";
    static final String TOOLTIP = "getTooltip(Lnet/minecraft/entity/player/PlayerEntity;"
            + "Lnet/minecraft/client/item/TooltipContext;)Ljava/util/List;";
    static final String CONVERT = "of(Lnet/minecraft/client/item/TooltipData;)"
            + "Lnet/minecraft/client/gui/tooltip/TooltipComponent;";
    static final String NEXT_CONVERT = CONVERT.replace("client/item/", "item/tooltip/");
    static final String STR = "Ljava/lang/String;";
    static final String ONE = "(" + STR + ")";
    static final String TWO = "(" + STR + STR + ")";
    static final String RESOURCE = "Lnet/minecraft/util/Identifier;";

    static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalArgumentException(reason);
    }

    static String sha(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    static ClassNode owner(JarFile jar, String name, String digest) throws IOException {
        String internal = name.replace('.', '/');
        var entry = jar.getJarEntry(internal + ".class");
        require(entry != null && entry.getSize() <= 4_000_000, "missing or oversized " + name);
        byte[] bytes;
        try (var stream = jar.getInputStream(entry)) {
            bytes = stream.readAllBytes();
        }
        if (digest != null) require(sha(bytes).equals(digest), "unreviewed game body: " + name);
        var node = new ClassNode();
        new ClassReader(bytes).accept(node, ClassReader.SKIP_FRAMES | ClassReader.SKIP_DEBUG);
        require(node.name.equals(internal) && (node.access & Opcodes.ACC_PUBLIC) != 0,
                "invalid API owner " + name);
        return node;
    }

    static MethodNode method(ClassNode owner, String selector, boolean isStatic) {
        var found = owner.methods.stream().filter(m -> (m.name + m.desc).equals(selector)).toList();
        require(found.size() == 1, "missing or ambiguous game member " + selector);
        var m = found.getFirst();
        int mask = Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_STATIC
                | Opcodes.ACC_NATIVE | Opcodes.ACC_BRIDGE;
        require((m.access & mask) == (Opcodes.ACC_PUBLIC | (isStatic ? Opcodes.ACC_STATIC : 0)),
                "unsupported ABI " + selector);
        return m;
    }


    static final String NEXT_TOOLTIP = "getTooltip(Lnet/minecraft/item/Item$TooltipContext;"
            + "Lnet/minecraft/entity/player/PlayerEntity;Lnet/minecraft/item/tooltip/TooltipType;)Ljava/util/List;";
    static final String HIDDEN_GUARD = "!TooltipType.isCreative() && stack.contains(DataComponentTypes.HIDE_TOOLTIP)";
    static final String SCOPE = "fabric.yarn-tooltip-mutable-tail.v1";

    static void tooltip(JarFile jar, boolean target) throws IOException {
        // Counts alone would not establish list identity or the early-return condition.
        // Pin the entire reviewed implementations as well as checking the control flow.
        var api = owner(jar, STACK, target
                ? "ca6e0f189445a51a357953461503548050fa00bb817a14635a6fa4eb0cb15b6e"
                : "37bd264f1dee80a471d58f6e50721c312748dfb4dd68b3a5c82df05a395c7f9d");
        var m = method(api, target ? NEXT_TOOLTIP : TOOLTIP, false);
        var code = Arrays.stream(m.instructions.toArray()).filter(i -> i.getOpcode() >= 0).toList();
        var branch = target ? 9 : 0;
        int slot = target ? 4 : 3;
        require(code.size() > branch+3 && (target ? m.tryCatchBlocks.isEmpty()
                : m.tryCatchBlocks.size() == 1 && "java/lang/Exception".equals(m.tryCatchBlocks.getFirst().type)),
                "unexpected tooltip control flow");
        if (target) {
            require(load(code.get(0),3)
                    && call(code.get(1), Opcodes.INVOKEINTERFACE, TYPE, "isCreative", "()Z")
                    && jumpsTo(code.get(2),Opcodes.IFNE,code.get(branch)) && load(code.get(3),0)
                    && code.get(4) instanceof FieldInsnNode f && f.getOpcode() == Opcodes.GETSTATIC
                    && f.owner.equals("net/minecraft/component/DataComponentTypes") && f.name.equals("HIDE_TOOLTIP")
                    && f.desc.equals("Lnet/minecraft/component/ComponentType;")
                    && call(code.get(5),Opcodes.INVOKEVIRTUAL,STACK,"contains",
                            "(Lnet/minecraft/component/ComponentType;)Z")
                    && jumpsTo(code.get(6),Opcodes.IFEQ,code.get(branch))
                    && call(code.get(7),Opcodes.INVOKESTATIC,"java.util.List","of","()Ljava/util/List;")
                    && code.get(8).getOpcode() == Opcodes.ARETURN, "unexpected hidden tooltip branch");
        }
        require(call(code.get(branch),Opcodes.INVOKESTATIC,"com.google.common.collect.Lists",
                     "newArrayList","()Ljava/util/ArrayList;")
                && code.get(branch+1) instanceof VarInsnNode v && v.getOpcode() == Opcodes.ASTORE && v.var == slot
                && code.stream().filter(i -> i instanceof VarInsnNode a
                        && a.getOpcode() == Opcodes.ASTORE && a.var == slot).count() == 1
                && code.stream().filter(i -> i.getOpcode() == Opcodes.ARETURN).count() == (target ? 2 : 1)
                && load(code.get(code.size()-2),slot)
                && code.getLast().getOpcode() == Opcodes.ARETURN, "not the single mutable tooltip tail");
    }

    private static boolean load(AbstractInsnNode i, int slot) {
        return i instanceof VarInsnNode v && v.getOpcode() == Opcodes.ALOAD && v.var == slot;
    }

    private static boolean call(AbstractInsnNode i, int op, String owner, String name, String desc) {
        return i instanceof MethodInsnNode m && m.getOpcode() == op && m.owner.equals(owner.replace('.','/'))
                && m.name.equals(name) && m.desc.equals(desc);
    }

    private static boolean jumpsTo(AbstractInsnNode i, int op, AbstractInsnNode target) {
        if (!(i instanceof JumpInsnNode j) || j.getOpcode() != op) return false;
        AbstractInsnNode next = j.label;
        while (next != null && next.getOpcode() < 0) next = next.getNext();
        return target == next;
    }

    static void verify(Path api, boolean target) throws IOException {
        try (var jar = new JarFile(api.toFile(), false)) {
            // Entire reviewed class, including both validators, split/default namespace,
            // construction, nullable factory and exception paths. Never infer semantics
            // from the unchanged spelling of .of(String,String).
            var id = owner(jar, ID, target
                    ? "0db4599efa8047c9e5ac4d0ccb0f1d9d50ec30bde20028f3ac61bc607443aa92"
                    : "3ab3d4e4e4f2e257bb0ad9896bf74e4899624368658953180a645cf5e9652257");
            for (String arity : List.of(ONE, TWO)) {
                method(id, target ? "of" + arity + RESOURCE : "<init>" + arity + "V", target);
            }
            method(id, (target ? "tryParse" : "of") + TWO + RESOURCE, true);

            var marker = owner(jar, target ? TARGET_DATA : DATA, null);
            require((marker.access & Opcodes.ACC_INTERFACE) != 0 && marker.methods.isEmpty()
                    && marker.fields.isEmpty() && marker.interfaces.isEmpty(), "changed tooltip marker");
            var type = owner(jar, target ? TYPE : CONTEXT, null);
            require((type.access & Opcodes.ACC_INTERFACE) != 0 && type.interfaces.isEmpty()
                    && type.methods.size() == 3 && type.fields.size() == 2, "changed tooltip type");
            for (String side : List.of("isAdvanced", "isCreative")) {
                require(type.methods.stream().filter(m -> m.name.equals(side) && m.desc.equals("()Z")
                        && (m.access & (Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT))
                        == (Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT)).count() == 1, "tooltip predicate");
            }
            for (String field : List.of("BASIC", "ADVANCED")) {
                require(type.fields.stream().filter(f -> f.name.equals(field)
                        && f.desc.equals("L" + type.name + "$Default;")
                        && f.access == (Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL))
                        .count() == 1, "tooltip constants");
            }
            method(owner(jar, COMPONENT, null), target ? NEXT_CONVERT : CONVERT, true);
            // Text.empty() constructs MutableText from the exact singleton; a
            // fresh MutableText, a Literal("") or null would not preserve identity.
            var content = owner(jar,target ? PLAIN : CONTENT,target
                    ? "1a4264e688111d4f21d3a0dc125f5c6ed33bc6d10a949015396cf4196ffacd73"
                    : "920cfbfec7dbfdc9b4f96bc7a198974d2d5354a0eb64ab55a00a943cec753ea7");
            require(content.fields.stream().filter(f -> f.name.equals("EMPTY")
                    && f.desc.equals("L" + content.name + ";")
                    && f.access == (Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL)).count() == 1,
                    "missing text singleton");
            var empty = method(owner(jar,TEXT,null),"empty()Lnet/minecraft/text/MutableText;",true);
            var ins = Arrays.stream(empty.instructions.toArray()).filter(i -> i.getOpcode() >= 0).toList();
            require(ins.size() == 3 && ins.get(0) instanceof FieldInsnNode f && f.getOpcode() == Opcodes.GETSTATIC
                    && f.name.equals("EMPTY") && f.owner.equals(content.name) && f.desc.equals("L"+content.name+";")
                    && call(ins.get(1),Opcodes.INVOKESTATIC,"net.minecraft.text.MutableText","of",
                            "(Lnet/minecraft/text/TextContent;)Lnet/minecraft/text/MutableText;")
                    && ins.get(2).getOpcode() == Opcodes.ARETURN, "not the target's canonical empty content");
            tooltip(jar, target);
            var player = owner(jar, MANAGER, null);
            require(player.methods.stream().filter(m -> m.name.equals("onPlayerConnect")).count() == 1,
                    "bare onPlayerConnect is ambiguous");
            var connect = method(player, CONNECT + (target ? "Lnet/minecraft/server/network/ConnectedClientData;" : "")
                    + ")V", false);
            require(Arrays.stream(connect.instructions.toArray())
                    .filter(i -> i.getOpcode() == Opcodes.RETURN).count() == 1, "connection tail changed");
        }
    }
}
