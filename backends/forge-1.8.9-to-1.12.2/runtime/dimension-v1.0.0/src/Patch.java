package com.modporter.runtime.forge1122.dimension.boot;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Locale;
import net.minecraft.launchwrapper.IClassTransformer;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * Restore the 1.8.9 public getDimensionId()I slot and protected raw dimensionId:I slot
 * on the real provider. Do not intercept getDimension(), setDimension() or any subclass.
 */
public final class Patch implements IClassTransformer, Opcodes {
    private static final String OWNER = "net/minecraft/world/WorldProvider";
    private static final String FIELD = "dimensionId";
    private static final String LEGACY = "getDimensionId";
    private static final String SERVER = "8a30c917f6ba9282330008160c14e320365fd009a8aee1bc1d5f7d375609967e";
    private static final String CLIENT = "2539bb77630895ecc05a75052af8533bc9cad68ce31f551f547cfab1afa0edb6";
    private static final String NAMED = "02fc3cce37c2f1ff433ddb6ac3e6732a6d38d6dc3d23c8e95e3cb37039e25a84";
    private static final String ORIGINAL = "c529771db9298c77af3c2eb26ecb21f07d25f118f52dec0a9b3478ca1029a784";

    @Override public byte[] transform(String name, String mapped, byte[] bytes) {
        if (!"net.minecraft.world.WorldProvider".equals(mapped)) return bytes;
        return restore(bytes, false);
    }

    static void checkOld(byte[] input) {
        require(ORIGINAL.equals(hash(input)), "unverified old provider");
        ClassNode old = tree(input);
        field(old, ACC_PROTECTED);
        requireRaw(old, LEGACY, false);
        requireRaw(old, "setDimension", true);
    }

    static byte[] restore(byte[] input, boolean compileOnly) {
        require(input != null, "missing provider");
        String sha = hash(input);
        require(compileOnly ? sha.equals(NAMED) : sha.equals(SERVER) || sha.equals(CLIENT),
                "unverified WorldProvider preimage: " + sha);
        ClassNode node = tree(input);
        for (MethodNode m : node.methods) require(!LEGACY.equals(m.name), "duplicate legacy method");
        requireRaw(node, "getDimension", false);
        requireRaw(node, "setDimension", true);
        // Preserve both legacy subclasses reading the field and super.getDimensionId().
        field(node, ACC_PRIVATE).access = ACC_PROTECTED;
        MethodNode old = new MethodNode(ACC_PUBLIC, LEGACY, "()I", null, null);
        old.instructions.add(new VarInsnNode(ALOAD, 0));
        old.instructions.add(new FieldInsnNode(GETFIELD, OWNER, FIELD, "I"));
        old.instructions.add(new InsnNode(IRETURN));
        old.maxStack = 1;
        old.maxLocals = 1;
        node.methods.add(old);
        byte[] result = write(node);
        // Remove both changes, then compare the complete normalized class against the input.
        ClassNode check = tree(result);
        MethodNode added = requireRaw(check, LEGACY, false);
        check.methods.remove(added);
        field(check, ACC_PROTECTED).access = ACC_PRIVATE;
        require(Arrays.equals(write(check), write(tree(input))), "unrelated provider change");
        System.out.println("MODPORTER_PROVIDER_SLOT " + sha + " -> " + hash(result));
        return result;
    }

    private static ClassNode tree(byte[] data) {
        ClassNode node = new ClassNode();
        new ClassReader(data).accept(node, 0);
        require(OWNER.equals(node.name), "wrong provider");
        return node;
    }

    private static byte[] write(ClassNode node) {
        ClassWriter out = new ClassWriter(0);
        node.accept(out);
        return out.toByteArray();
    }

    private static FieldNode field(ClassNode node, int access) {
        FieldNode result = null;
        for (FieldNode f : node.fields) if (FIELD.equals(f.name)) {
            require(result == null && f.access == access && "I".equals(f.desc), "wrong dimension storage");
            result = f;
        }
        require(result != null, "missing dimension storage");
        return result;
    }

    private static MethodNode requireRaw(ClassNode node, String name, boolean setter) {
        MethodNode result = null;
        int[] opcodes = setter ? new int[]{ALOAD, ILOAD, PUTFIELD, RETURN} : new int[]{ALOAD, GETFIELD, IRETURN};
        for (MethodNode m : node.methods) if (m.name.equals(name)) {
            require(result == null && m.access == ACC_PUBLIC && (setter ? "(I)V" : "()I").equals(m.desc)
                    && m.tryCatchBlocks.isEmpty(), "wrong dimension method: " + name);
            int i = 0;
            for (AbstractInsnNode insn : m.instructions.toArray()) {
                if (insn.getOpcode() < 0) continue;
                require(i < opcodes.length && insn.getOpcode() == opcodes[i], "wrong body: " + name);
                if (insn instanceof VarInsnNode) require(((VarInsnNode) insn).var == i, "wrong local");
                if (insn instanceof FieldInsnNode) {
                    FieldInsnNode ref = (FieldInsnNode) insn;
                    require(OWNER.equals(ref.owner) && FIELD.equals(ref.name) && "I".equals(ref.desc), "wrong slot");
                }
                i++;
            }
            require(i == opcodes.length, "incomplete body: " + name);
            result = m;
        }
        require(result != null, "missing dimension method: " + name);
        return result;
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
        if (!valid) throw new LinkageError("MODPORTER_PROVIDER_HOLD: " + reason);
    }
}
