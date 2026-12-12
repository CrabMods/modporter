package com.modporter.runtime.forge1122.blockread.boot;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Locale;
import net.minecraft.launchwrapper.IClassTransformer;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.*;

/** Add one scoped entry to the approved vanilla body. No subclass is transformed. */
public final class Patch implements IClassTransformer, Opcodes {
    private static final String OWNER = "net/minecraft/world/World";
    private static final String POSITION = "Lnet/minecraft/util/math/BlockPos;";
    private static final String STATE = "Lnet/minecraft/block/state/IBlockState;";
    private static final String PAIR = "(L" + OWNER + ";" + POSITION + ")";
    private static final String BRIDGE = "com/modporter/runtime/forge1122/blockread/NativeBlockRead";
    private static final String MARKER = BRIDGE + "$Installed";
    private static final String SERVER = "5deb85ca3424a85c32b132c763e774a419e32676c8d520ef2677fa7bc695858a";
    private static final String CLIENT = "8949748f84772a29f8686b56bbd66a12fda15c264e299ce31e2ea50e40c2f080";

    @Override public byte[] transform(String raw, String name, byte[] input) {
        if (!"net.minecraft.world.World".equals(name)) return input;
        require(input != null, "missing World");
        String digest = hash(input);
        require(SERVER.equals(digest) || CLIENT.equals(digest), "unverified World preimage: " + digest);
        ClassNode node = tree(input);
        require(!node.interfaces.contains(MARKER), "duplicate installation");
        MethodNode read = slot(node);
        require(read.maxStack >= 2 && read.maxLocals >= 2 && read.tryCatchBlocks.isEmpty(), "wrong World read shape");

        // Keep the original method body, slot and every native instruction intact.
        // The branch target has the original entry's empty stack and two locals.
        LabelNode nativeBody = new LabelNode();
        InsnList prologue = new InsnList();
        prologue.add(new VarInsnNode(ALOAD, 0));
        prologue.add(new VarInsnNode(ALOAD, 1));
        prologue.add(new MethodInsnNode(INVOKESTATIC, BRIDGE, "requested", PAIR + "Z", false));
        prologue.add(new JumpInsnNode(IFEQ, nativeBody));
        prologue.add(new VarInsnNode(ALOAD, 0));
        prologue.add(new VarInsnNode(ALOAD, 1));
        prologue.add(new MethodInsnNode(INVOKESTATIC, BRIDGE, "base", PAIR + STATE, false));
        prologue.add(new InsnNode(ARETURN));
        prologue.add(nativeBody);
        prologue.add(new FrameNode(F_SAME, 0, null, 0, null));
        read.instructions.insert(prologue);
        node.interfaces.add(MARKER);

        byte[] output = write(node);
        ClassNode check = tree(output);
        require(check.interfaces.remove(MARKER), "missing installation marker");
        InsnList body = slot(check).instructions;
        int[] shape = {ALOAD, ALOAD, INVOKESTATIC, IFEQ, ALOAD, ALOAD, INVOKESTATIC, ARETURN};
        for (int opcode : shape) {
            require(body.getFirst().getOpcode() == opcode, "entry mismatch");
            body.remove(body.getFirst());
        }
        // The original local-variable and line table may already own this label.
        AbstractInsnNode label = body.getFirst();
        require(label instanceof LabelNode, "missing original entry");
        AbstractInsnNode frame = label.getNext();
        if (frame instanceof LineNumberNode) frame = frame.getNext();
        require(frame instanceof FrameNode && ((FrameNode)frame).type == F_SAME, "wrong entry frame");
        body.remove(frame);
        require(Arrays.equals(write(check), write(tree(input))), "unrelated World change");
        System.out.println("MODPORTER_BLOCKREAD_WORLD " + digest + " -> " + hash(output));
        return output;
    }

    private static MethodNode slot(ClassNode node) {
        MethodNode found = null;
        for (MethodNode m : node.methods) {
            if ("func_180495_p".equals(m.name) && ("(" + POSITION + ")" + STATE).equals(m.desc)) {
                require(found == null && m.access == ACC_PUBLIC, "wrong World slot");
                found = m;
            }
        }
        require(found != null, "missing World slot");
        return found;
    }

    private static ClassNode tree(byte[] data) {
        ClassNode node = new ClassNode();
        new ClassReader(data).accept(node, 0);
        require(OWNER.equals(node.name), "wrong World owner");
        return node;
    }

    private static byte[] write(ClassNode node) {
        ClassWriter out = new ClassWriter(0);
        node.accept(out);
        return out.toByteArray();
    }

    private static String hash(byte[] data) {
        try {
            StringBuilder result = new StringBuilder();
            for (byte b : MessageDigest.getInstance("SHA-256").digest(data)) {
                result.append(String.format(Locale.ROOT, "%02x", b & 255));
            }
            return result.toString();
        } catch (NoSuchAlgorithmException missing) {
            throw new AssertionError(missing);
        }
    }

    private static void require(boolean valid, String reason) {
        if (!valid) throw new LinkageError("MODPORTER_BLOCKREAD_HOLD: " + reason);
    }
}
