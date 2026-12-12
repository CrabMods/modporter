package com.modporter.runtime.forge1122.labels.boot;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/** Check both genuine named handoffs. Bind only the Block virtual call to the 2859 SRG name. */
public final class Verify implements Opcodes {
    private static final String OWNER = "com/modporter/runtime/forge1122/labels/NativeLabels";
    private static final String BLOCK = "net/minecraft/block/Block";
    private static final String NAME = "getUnlocalizedName";
    private static final String SRG = "func_149739_a";

    public static void main(String[] args) throws Exception {
        byte[] old = Files.readAllBytes(Paths.get(args[0]));
        byte[] named = Files.readAllBytes(Paths.get(args[1]));
        Patch.checkOld(old);
        byte[] revised = Patch.restore(named, true);
        for (byte[] wrong : new byte[][] {old, revised, new byte[0], null}) {
            try {
                Patch.restore(wrong, true);
                throw new AssertionError("accepted wrong or already modified class");
            } catch (LinkageError e) {
                if (!e.getMessage().startsWith("MODPORTER_LANGUAGE_HOLD:")) throw e;
            }
        }
        try {
            Patch.restore(named, false);
            throw new AssertionError("named runtime class accepted");
        } catch (LinkageError e) {
            if (!e.getMessage().startsWith("MODPORTER_LANGUAGE_HOLD:")) throw e;
        }
        Path labels = Paths.get(args[2]);
        byte[] source = Files.readAllBytes(labels);
        ClassNode node = tree(source);
        reference(node, NAME).name = SRG;
        byte[] runtime = write(node);
        ClassNode rebound = tree(runtime);
        reference(rebound, SRG).name = NAME;
        if (!Arrays.equals(write(tree(source)), write(rebound))) {
            throw new AssertionError("unrelated bridge changes");
        }
        Files.write(labels, runtime);
        System.out.println("VERIFIED_LABEL_SLOT " + BLOCK + "." + NAME + " -> " + SRG);
    }

    private static MethodInsnNode reference(ClassNode owner, String slot) {
        MethodInsnNode result = null;
        for (MethodNode m : owner.methods) {
            for (AbstractInsnNode i : m.instructions.toArray()) {
                if (!(i instanceof MethodInsnNode)) continue;
                MethodInsnNode call = (MethodInsnNode) i;
                if (!call.owner.startsWith("net/minecraft/")) continue;
                if (result != null || !"addName".equals(m.name) || !BLOCK.equals(call.owner)
                        || !slot.equals(call.name) || !"()Ljava/lang/String;".equals(call.desc)
                        || call.getOpcode() != INVOKEVIRTUAL || call.itf) {
                    throw new AssertionError("unknown, repeated or altered game reference");
                }
                result = call;
            }
        }
        if (result == null) throw new AssertionError("missing Block virtual call");
        return result;
    }

    private static ClassNode tree(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        if (!OWNER.equals(node.name)) throw new AssertionError("wrong bridge");
        return node;
    }

    private static byte[] write(ClassNode node) {
        ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        return writer.toByteArray();
    }
}
