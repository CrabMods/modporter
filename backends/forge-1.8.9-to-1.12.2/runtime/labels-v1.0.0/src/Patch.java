package com.modporter.runtime.forge1122.labels.boot;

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
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.MethodInsnNode;

/** Restore only the missing default-label merge at the native client locale handoff. */
public final class Patch implements IClassTransformer, Opcodes {
    private static final String OWNER = "net/minecraft/client/resources/LanguageManager";
    private static final String LOCALE = "net/minecraft/client/resources/Locale";
    private static final String LANGUAGE = "net/minecraft/util/text/translation/LanguageMap";
    private static final String LABELS = "com/modporter/runtime/forge1122/labels/NativeLabels";
    private static final String RELOAD = "(Lnet/minecraft/client/resources/IResourceManager;)V";
    private static final String MAP = "(Ljava/util/Map;)V";
    private static final String CLIENT = "17bbc58113ddd95901b0303d257e27fbbd702597faf5138cbc7fbd2a22229673";
    private static final String NAMED = "dd82e1d6d9ecb5ec0d526596f68f90fa69d5bac8e4e6b49fe2cf44af66edabb4";
    private static final String ORIGINAL = "946d1fc5a1ebabb6cf07dfe94b2d52e1cd5a63b0e41acec402201b9c64afdbd3";

    @Override public byte[] transform(String raw, String mapped, byte[] bytes) {
        if (!"net.minecraft.client.resources.LanguageManager".equals(mapped)) return bytes;
        return restore(bytes, false);
    }

    static void checkOld(byte[] input) {
        require(ORIGINAL.equals(hash(input)), "unverified source client");
        MethodNode body = reload(tree(input), true);
        MethodInsnNode merge = call(body, INVOKEVIRTUAL, "net/minecraftforge/fml/common/registry/LanguageRegistry",
            "mergeLanguageTable", "(Ljava/util/Map;Ljava/lang/String;)V");
        MethodInsnNode replace = call(body, INVOKESTATIC, "net/minecraft/util/StringTranslate", "replaceWith", MAP);
        require(previous(previous(previous(replace))) == merge, "source handoff order");
    }

    static byte[] restore(byte[] input, boolean named) {
        require(input != null, "missing client class");
        String sha = hash(input);
        require((named ? NAMED : CLIENT).equals(sha), "unverified language manager: " + sha);
        ClassNode node = tree(input);
        MethodNode body = reload(node, named);
        MethodInsnNode load = call(body, INVOKEVIRTUAL, LOCALE, named ? "loadLocaleDataFiles" : "func_135022_a",
            "(Lnet/minecraft/client/resources/IResourceManager;Ljava/util/List;)V");
        MethodInsnNode replace = call(body, INVOKESTATIC, LANGUAGE, named ? "replaceWith" : "func_135063_a", MAP);
        AbstractInsnNode props = previous(replace);
        AbstractInsnNode locale = previous(props);
        field(props, GETFIELD, LOCALE, named ? "properties" : "field_135032_a", "Ljava/util/Map;");
        field(locale, GETSTATIC, OWNER, named ? "CURRENT_LOCALE" : "field_135049_a", "L" + LOCALE + ";");
        require(previous(locale) == load && body.maxStack >= 2, "unexpected locale handoff");
        body.instructions.insertBefore(replace, new InsnNode(DUP));
        body.instructions.insertBefore(replace,
            new MethodInsnNode(INVOKESTATIC, LABELS, "fillMissing", MAP, false));
        byte[] revised = write(node);
        ClassNode check = tree(revised);
        MethodNode patched = reload(check, named);
        MethodInsnNode hook = call(patched, INVOKESTATIC, LABELS, "fillMissing", MAP);
        AbstractInsnNode dup = hook.getPrevious();
        require(dup.getOpcode() == DUP && hook.getNext() == call(patched, INVOKESTATIC, LANGUAGE,
            named ? "replaceWith" : "func_135063_a", MAP), "incorrect merge position");
        patched.instructions.remove(dup);
        patched.instructions.remove(hook);
        require(Arrays.equals(write(check), write(tree(input))), "unrelated client bytecode change");
        System.out.println("MODPORTER_LANGUAGE_HANDOFF " + sha + " -> " + hash(revised));
        return revised;
    }

    private static AbstractInsnNode previous(AbstractInsnNode at) {
        AbstractInsnNode cursor = at.getPrevious();
        while (cursor != null && cursor.getOpcode() < 0) cursor = cursor.getPrevious();
        require(cursor != null, "missing predecessor");
        return cursor;
    }

    private static MethodNode reload(ClassNode node, boolean named) {
        MethodNode found = null;
        String name = named ? "onResourceManagerReload" : "func_110549_a";
        for (MethodNode m : node.methods) if (name.equals(m.name) && RELOAD.equals(m.desc)) {
            require(found == null && m.access == ACC_PUBLIC, "ambiguous or altered reload");
            found = m;
        }
        require(found != null, "missing reload");
        return found;
    }

    private static MethodInsnNode call(MethodNode body, int op, String owner, String name, String desc) {
        MethodInsnNode result = null;
        for (AbstractInsnNode i = body.instructions.getFirst(); i != null; i = i.getNext()) {
            if (!(i instanceof MethodInsnNode)) continue;
            MethodInsnNode site = (MethodInsnNode) i;
            if (owner.equals(site.owner) && name.equals(site.name)) {
                require(result == null && site.getOpcode() == op && desc.equals(site.desc) && !site.itf,
                    "changed or repeated language operation");
                result = site;
            }
        }
        require(result != null, "missing language operation " + name);
        return result;
    }

    private static void field(AbstractInsnNode i, int op, String owner, String name, String desc) {
        require(i instanceof FieldInsnNode, "missing locale field");
        FieldInsnNode field = (FieldInsnNode) i;
        require(field.getOpcode() == op && owner.equals(field.owner) && name.equals(field.name)
            && desc.equals(field.desc), "unverified locale field");
    }

    private static ClassNode tree(byte[] data) {
        ClassNode node = new ClassNode();
        new ClassReader(data).accept(node, 0);
        require(OWNER.equals(node.name), "wrong language manager");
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
        if (!valid) throw new LinkageError("MODPORTER_LANGUAGE_HOLD: " + reason);
    }
}
