package com.modporter.runtime.forge1122.ieep.boot;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import net.minecraft.launchwrapper.IClassTransformer;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * One loader hook, one constructor-owned table. All private state access
 * instructions execute in Entity. The two namespaces share the same patch,
 * but the actual coremod accepts only the audited post-deobfuscation bytes.
 */
public final class Patch implements IClassTransformer, Opcodes {
    private static final String SRG = "3a7d3427056d1653c659867b271e4ffe1e19ee0e1a0c38cecd49ac2fbeeb5ffc";
    private static final String NAMED = "486b40d77b3d1a578c39d7b2c3a55704e2604e79c1629a4c50c39694045dcbdd";
    private static final String ENTITY = "net/minecraft/entity/Entity";
    private static final String WORLD = "Lnet/minecraft/world/World;";
    private static final String TAG = "Lnet/minecraft/nbt/NBTTagCompound;";
    private static final String STRING = "Ljava/lang/String;";
    private static final String TABLE = "Ljava/util/HashMap;";
    private static final String HELPER = "com/modporter/runtime/forge1122/ieep/LegacyEntityProperties";
    private static final String CALLBACK = "L" + HELPER + "$IExtendedEntityProperties;";
    private static final String DISPATCH = "Lnet/minecraftforge/common/capabilities/CapabilityDispatcher;";
    private static final String PREFIX = "modporter$ieepV2$";
    private static final String STATE = PREFIX + "properties";

    @Override public byte[] transform(String original, String mapped, byte[] bytes) {
        if (!"net.minecraft.entity.Entity".equals(mapped)) return bytes;
        return instrument(bytes, false);
    }

    // Package-private entry for the separately compiled, non-shipped named compiler tool.
    static byte[] instrument(byte[] input, boolean named) {
        require(input != null, "Missing Entity");
        String digest = hash(input);
        require(digest.equals(named ? NAMED : SRG), "Unsupported Entity preimage " + digest);
        ClassNode type = new ClassNode();
        new ClassReader(input).accept(type, 0);
        require(ENTITY.equals(type.name), "Wrong class");
        for (FieldNode field : type.fields) {
            require(!field.name.startsWith("modporter$ieep"), "Duplicate state");
        }
        for (MethodNode method : type.methods) {
            require(!method.name.startsWith("modporter$ieep"), "Duplicate ABI");
        }
        MethodNode ctor = method(type, "<init>", "(" + WORLD + ")V");
        MethodNode save = method(type, named ? "writeToNBT" : "func_189511_e", "(" + TAG + ")" + TAG);
        MethodNode read = method(type, named ? "readFromNBT" : "func_70020_e", "(" + TAG + ")V");
        constructor(ctor);
        io(save, "save");
        io(read, "read");
        type.fields.add(new FieldNode(ACC_PRIVATE | ACC_FINAL | ACC_TRANSIENT | ACC_SYNTHETIC,
                STATE, TABLE, null, null));
        type.methods.add(bridge(true));
        type.methods.add(bridge(false));
        // Only straight-line statements at an empty stack; do not resolve or load
        // game types to recompute common ancestors during class loading.
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        type.accept(writer);
        byte[] output = writer.toByteArray();
        System.out.println("MODPORTER_IEEP_DIRECT " + digest + " -> " + hash(output) +
                " private=1 ctor=1 init=1 save=1 read=1 register=1 lookup=1");
        return output;
    }

    private static void constructor(MethodNode ctor) {
        AbstractInsnNode captured = null;
        AbstractInsnNode init = null;
        for (AbstractInsnNode insn : ctor.instructions.toArray()) {
            if (field(insn, PUTFIELD, "capturedDrops", "Ljava/util/ArrayList;")) {
                require(captured == null && init == null, "Unexpected capture initialization");
                captured = insn;
            }
            if (call(insn, INVOKESTATIC, "net/minecraftforge/event/ForgeEventFactory",
                    "gatherCapabilities", "(L" + ENTITY + ";)" + DISPATCH)) {
                AbstractInsnNode receiver = prev(prev(insn));
                AbstractInsnNode pop = prev(receiver);
                require(captured != null && init == null && self(receiver) && self(prev(insn))
                        && pop.getOpcode() == POP && call(prev(pop), INVOKEVIRTUAL,
                            "net/minecraftforge/fml/common/eventhandler/EventBus", "post",
                            "(Lnet/minecraftforge/fml/common/eventhandler/Event;)Z")
                        && field(next(insn), PUTFIELD, "capabilities", DISPATCH), "Unexpected construction order");
                init = receiver;
            }
        }
        require(captured != null && init != null, "Incomplete Entity constructor");
        // Same position as the old eagerly allocated table, before entityInit and the constructing event.
        InsnList allocate = new InsnList();
        allocate.add(new VarInsnNode(ALOAD, 0));
        allocate.add(new TypeInsnNode(NEW, "java/util/HashMap"));
        allocate.add(new InsnNode(DUP));
        allocate.add(new MethodInsnNode(INVOKESPECIAL, "java/util/HashMap", "<init>", "()V", false));
        allocate.add(new FieldInsnNode(PUTFIELD, ENTITY, STATE, TABLE));
        ctor.instructions.insert(captured, allocate);
        InsnList invoke = table();
        invoke.add(new VarInsnNode(ALOAD, 0));
        invoke.add(new VarInsnNode(ALOAD, 1));
        invoke.add(new MethodInsnNode(INVOKESTATIC, HELPER, "init", "(" + TABLE + "L" + ENTITY + ";" + WORLD + ")V", false));
        ctor.instructions.insertBefore(init, invoke);
    }

    private static void io(MethodNode method, String hook) {
        AbstractInsnNode anchor = null;
        for (AbstractInsnNode insn : method.instructions.toArray()) {
            if (field(insn, GETFIELD, "capabilities", DISPATCH) && next(insn).getOpcode() == IFNULL) {
                require(anchor == null && self(prev(insn)), "Unexpected " + hook + " sequence");
                anchor = prev(insn);
            }
        }
        require(anchor != null, "Missing " + hook + " anchor");
        InsnList invoke = table();
        invoke.add(new VarInsnNode(ALOAD, 1));
        invoke.add(new MethodInsnNode(INVOKESTATIC, HELPER, hook, "(" + TABLE + TAG + ")V", false));
        method.instructions.insertBefore(anchor, invoke);
    }

    private static MethodNode bridge(boolean register) {
        String args = STRING + (register ? CALLBACK : "");
        String result = register ? STRING : CALLBACK;
        MethodNode method = new MethodNode(ACC_PUBLIC | ACC_FINAL, PREFIX + (register ? "register" : "lookup"),
                "(" + args + ")" + result, null, null);
        method.instructions.add(table());
        method.instructions.add(new VarInsnNode(ALOAD, 1));
        if (register) method.instructions.add(new VarInsnNode(ALOAD, 2));
        method.instructions.add(new MethodInsnNode(INVOKESTATIC, HELPER, register ? "register" : "find",
                "(" + TABLE + args + ")" + result, false));
        method.instructions.add(new InsnNode(ARETURN));
        return method;
    }

    private static InsnList table() {
        InsnList load = new InsnList();
        load.add(new VarInsnNode(ALOAD, 0));
        load.add(new FieldInsnNode(GETFIELD, ENTITY, STATE, TABLE));
        return load;
    }

    private static MethodNode method(ClassNode type, String name, String desc) {
        MethodNode found = null;
        for (MethodNode m : type.methods) {
            if (m.name.equals(name) && m.desc.equals(desc)) {
                require(found == null, "Ambiguous " + name);
                found = m;
            }
        }
        require(found != null, "Missing " + name);
        return found;
    }

    private static boolean field(AbstractInsnNode n, int opcode, String name, String desc) {
        if (!(n instanceof FieldInsnNode) || n.getOpcode() != opcode) return false;
        FieldInsnNode field = (FieldInsnNode) n;
        return field.owner.equals(ENTITY) && field.name.equals(name) && field.desc.equals(desc);
    }

    private static boolean call(AbstractInsnNode n, int opcode, String owner, String name, String desc) {
        if (!(n instanceof MethodInsnNode) || n.getOpcode() != opcode) return false;
        MethodInsnNode method = (MethodInsnNode) n;
        return method.owner.equals(owner) && method.name.equals(name) && method.desc.equals(desc);
    }

    private static AbstractInsnNode prev(AbstractInsnNode n) {
        do { n = n.getPrevious(); } while (n != null && n.getOpcode() < 0);
        require(n != null, "Missing predecessor");
        return n;
    }

    private static AbstractInsnNode next(AbstractInsnNode n) {
        do { n = n.getNext(); } while (n != null && n.getOpcode() < 0);
        require(n != null, "Missing successor");
        return n;
    }

    private static boolean self(AbstractInsnNode n) {
        return n instanceof VarInsnNode && n.getOpcode() == ALOAD && ((VarInsnNode) n).var == 0;
    }

    private static String hash(byte[] raw) {
        try {
            StringBuilder result = new StringBuilder();
            for (byte value : MessageDigest.getInstance("SHA-256").digest(raw)) {
                result.append(String.format(Locale.ROOT, "%02x", value & 255));
            }
            return result.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new AssertionError(ex);
        }
    }

    private static void require(boolean pass, String why) {
        if (!pass) throw new IllegalArgumentException("Unsupported Forge 2859 Entity: " + why);
    }
}
