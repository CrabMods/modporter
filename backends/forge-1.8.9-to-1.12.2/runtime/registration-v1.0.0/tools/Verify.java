package com.modporter.runtime.forge1122.registration.boot;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/** Bind exactly one inherited Item slot. No game class is rewritten at runtime. */
public final class Verify implements Opcodes {
    private static final String OWNER = "com/modporter/runtime/forge1122/registration/NativeBlockRegistration";
    private static final String PREFIX = "net/minecraft/item/";
    private static final String ITEM = PREFIX + "Item";
    private static final String BLOCK = "net/minecraft/block/Block";
    private static final String DESC = "(Z)L" + ITEM + ";";
    private static final String NAME = "setHasSubtypes";
    private static final String SRG = "func_77627_a";

    public static void main(String[] args) throws Exception {
        for (int i = 0; i < 2; i++) {
            ClassNode item = tree(Files.readAllBytes(Paths.get(args[i])), ITEM);
            int count = 0;
            for (MethodNode m : item.methods) {
                if (m.access == ACC_PUBLIC && NAME.equals(m.name) && DESC.equals(m.desc)) count++;
            }
            if (count != 1) throw new AssertionError("wrong Item declaration");
        }
        Path bridge = Paths.get(args[2]);
        byte[] source = Files.readAllBytes(bridge);
        ClassNode node = tree(source, OWNER);
        reference(node, NAME).name = SRG;
        byte[] runtime = write(node);
        ClassNode rebound = tree(runtime, OWNER);
        reference(rebound, SRG).name = NAME;
        if (!Arrays.equals(write(tree(source, OWNER)), write(rebound))) {
            throw new AssertionError("unrelated bridge changes");
        }
        Files.write(bridge, runtime);
        System.out.println("VERIFIED_REGISTRATION_SLOT " + ITEM + "." + NAME + " -> " + SRG);
    }

    private static MethodInsnNode reference(ClassNode owner, String slot) {
        MethodInsnNode result = null;
        Set<String> constructors = new HashSet<>(Arrays.asList(
                "ItemBlock", "ItemAnvilBlock", "ItemLilyPad", "ItemCloth", "ItemPiston", "ItemSnow"));
        for (MethodNode m : owner.methods) {
            for (AbstractInsnNode i : m.instructions.toArray()) {
                if (!(i instanceof MethodInsnNode)) continue;
                MethodInsnNode c = (MethodInsnNode) i;
                if (!c.owner.startsWith("net/minecraft/")) continue;
                if (c.owner.startsWith(PREFIX) && "<init>".equals(c.name) &&
                        ("(L" + BLOCK + ";)V").equals(c.desc) && "construct".equals(m.name) &&
                        c.getOpcode() == INVOKESPECIAL && constructors.remove(c.owner.substring(PREFIX.length()))) continue;
                if ("net/minecraft/util/ResourceLocation".equals(c.owner) && "<init>".equals(c.name) &&
                        "(Ljava/lang/String;Ljava/lang/String;)V".equals(c.desc) &&
                        c.getOpcode() == INVOKESPECIAL && "submit".equals(m.name)) continue;
                if ((BLOCK.equals(c.owner) || (ITEM + "Block").equals(c.owner)) &&
                        c.getOpcode() == INVOKEVIRTUAL && "submit".equals(m.name)) {
                    if ("getRegistryName".equals(c.name) &&
                            "()Lnet/minecraft/util/ResourceLocation;".equals(c.desc)) continue;
                    if ("setRegistryName".equals(c.name) &&
                            "(Lnet/minecraft/util/ResourceLocation;)Lnet/minecraftforge/registries/IForgeRegistryEntry;".equals(c.desc)) continue;
                }
                if (result != null || !"construct".equals(m.name) || !ITEM.equals(c.owner) ||
                        !slot.equals(c.name) || !DESC.equals(c.desc) || c.getOpcode() != INVOKEVIRTUAL || c.itf) {
                    throw new AssertionError("altered game reference: " + c.owner + "." + c.name + c.desc);
                }
                result = c;
            }
        }
        if (result == null || !constructors.isEmpty()) throw new AssertionError("incomplete constructor proof");
        return result;
    }

    private static ClassNode tree(byte[] bytes, String expected) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        if (!expected.equals(node.name)) throw new AssertionError("wrong class");
        return node;
    }

    private static byte[] write(ClassNode node) {
        ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        return writer.toByteArray();
    }
}
