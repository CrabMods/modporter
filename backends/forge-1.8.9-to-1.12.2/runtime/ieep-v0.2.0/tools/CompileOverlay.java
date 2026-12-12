package com.modporter.runtime.forge1122.ieep.boot;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.Set;
import java.util.jar.JarFile;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodNode;

/** Local-only compiler view. This class and the output are never packaged in the mod. */
public final class CompileOverlay implements Opcodes {
    private static final String OWNER = "net/minecraft/entity/Entity";
    private static final String PROPERTY = "modporter$ieepV2$properties";

    public static void main(String[] args) throws Exception {
        byte[] input;
        try (JarFile jar = new JarFile(args[0]);
             InputStream src = jar.getInputStream(jar.getJarEntry(OWNER + ".class"))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] block = new byte[8192];
            for (int n; (n = src.read(block)) != -1;) out.write(block, 0, n);
            input = out.toByteArray();
        }
        byte[] output = Patch.instrument(input, true);
        byte[] modified = input.clone();
        modified[modified.length - 1] ^= 1;
        for (byte[] bad : new byte[][] {output, modified}) {
            try {
                Patch.instrument(bad, true);
                throw new AssertionError("accepted duplicate or modified named bytes");
            } catch (IllegalArgumentException expected) {
                if (!expected.getMessage().contains("preimage")) throw expected;
            }
        }
        Patch patch = new Patch();
        if (patch.transform("other", "other", input) != input) throw new AssertionError("rewrote another class");
        try {
            patch.transform("unused", "net.minecraft.entity.Entity", input);
            throw new AssertionError("accepted named bytes in the server loader");
        } catch (IllegalArgumentException expected) {
            if (!expected.getMessage().contains("preimage")) throw expected;
        }
        ClassNode type = new ClassNode();
        new ClassReader(output).accept(type, 0);
        int fields = 0;
        int writes = 0;
        Set<String> reads = new HashSet<>();
        for (FieldNode field : type.fields) {
            if (!field.name.equals(PROPERTY)) continue;
            if (field.access != (ACC_PRIVATE | ACC_SYNTHETIC | ACC_TRANSIENT | ACC_FINAL) ||
                    !field.desc.equals("Ljava/util/HashMap;")) throw new AssertionError("wrong access or type");
            fields++;
        }
        for (MethodNode method : type.methods) {
            for (AbstractInsnNode instruction : method.instructions.toArray()) {
                if (!(instruction instanceof FieldInsnNode)) continue;
                FieldInsnNode field = (FieldInsnNode) instruction;
                if (!field.name.equals(PROPERTY)) continue;
                if (!field.owner.equals(OWNER) || !field.desc.equals("Ljava/util/HashMap;")) {
                    throw new AssertionError("field binding");
                }
                if (field.getOpcode() == GETFIELD) {
                    if (!reads.add(method.name)) throw new AssertionError("multiple table reads");
                } else if (field.getOpcode() == PUTFIELD && method.name.equals("<init>")) {
                    writes++;
                } else throw new AssertionError("unexpected table access");
            }
        }
        if (fields != 1 || writes != 1 || reads.size() != 5 ||
                !reads.contains("<init>") || !reads.contains("writeToNBT") || !reads.contains("readFromNBT") ||
                !reads.contains("modporter$ieepV2$register") || !reads.contains("modporter$ieepV2$lookup")) {
            throw new AssertionError("incomplete lifecycle");
        }
        Files.write(Paths.get(args[1]), output);
        System.out.println("IEEP_NAMED_VIEW directReads=5 constructorWrites=1 duplicate=denied " +
                "changed=denied wrongNamespace=denied unrelated=unchanged");
    }
}
