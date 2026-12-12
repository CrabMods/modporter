import java.nio.file.Path;
import java.util.*;
import java.util.jar.*;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;

/** Verify the old identity strategy and the new reference-key ABI on the
 * caller-authenticated named game JARs. Never load or initialize a game class. */
public final class StateContract {
    private static final String ROOT = "net/minecraft/world/level/block/state/";
    private static final String HOLDER = ROOT + "StateHolder";
    private static final String DEFINITION = ROOT + "StateDefinition";
    private static final String UTIL = "net/minecraft/Util";
    private static final String ENUM = UTIL + "$IdentityStrategy";
    private static final String STRATEGY = "it/unimi/dsi/fastutil/Hash$Strategy";
    private static final String ORIGINAL = "com/google/common/collect/ImmutableMap";
    private static final String REF = "it/unimi/dsi/fastutil/objects/Reference2ObjectArrayMap";
    private static final String GET = "(Ljava/lang/Object;)Ljava/lang/Object;";
    private static final String TABLE = "com/google/common/collect/Table";
    private static final String PAIR = "(Ljava/lang/Object;Ljava/lang/Object;)";
    private static String object(String name) { return "L" + name + ";"; }
    private static void check(boolean ok, String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }

    static ClassNode read(JarFile jar, String name, int version) throws Exception {
        JarEntry entry = jar.getJarEntry(name + ".class");
        check(entry != null && entry.getSize() > 0 && entry.getSize() <= 8_000_000, "missing API " + name);
        try (var stream = jar.getInputStream(entry)) {
            var value = RecordVariantRule.read(stream.readNBytes(8_000_001));
            check(value.name.equals(name) && value.version == version, "different named API " + name);
            return value;
        }
    }

    static AbstractInsnNode target(JumpInsnNode jump) {
        AbstractInsnNode n = jump.label;
        while (n != null && n.getOpcode() < 0) n = n.getNext();
        return n;
    }

    static void identity(ClassNode source, ClassNode strategy, ClassNode dest) {
        String factory = "()"+object(STRATEGY);
        var method = RecordVariantRule.method(source, "identityStrategy", factory);
        check(method.access == (ACC_PUBLIC | ACC_STATIC)
                && dest.methods.stream().noneMatch(m -> m.name.equals("identityStrategy")),
                "not a deleted public static strategy factory");
        RecordVariantRule.sequence(method, GETSTATIC+":"+ENUM+".INSTANCE:"+object(ENUM), ARETURN+":");
        check((strategy.access & (ACC_ENUM | ACC_FINAL)) == (ACC_ENUM | ACC_FINAL)
                && strategy.interfaces.equals(List.of(STRATEGY))
                && RecordVariantRule.field(strategy, "INSTANCE", object(ENUM)).access ==
                        (ACC_PUBLIC | ACC_STATIC | ACC_FINAL | ACC_ENUM),
                "unexpected strategy implementation");
        var hash = RecordVariantRule.method(strategy, "hashCode", "(Ljava/lang/Object;)I");
        RecordVariantRule.sequence(hash, ALOAD+":1",
                INVOKESTATIC+":java/lang/System.identityHashCode(Ljava/lang/Object;)I", IRETURN+":");
        var equal = RecordVariantRule.method(strategy, "equals", PAIR+"Z");
        var op = RecordVariantRule.code(equal);
        check(op.size() == 7 && op.get(0) instanceof VarInsnNode x && x.var == 1 && x.getOpcode() == ALOAD
              && op.get(1) instanceof VarInsnNode y && y.var == 2 && y.getOpcode() == ALOAD
              && op.get(2) instanceof JumpInsnNode cmp && cmp.getOpcode() == IF_ACMPNE && target(cmp) == op.get(5)
              && op.get(3).getOpcode() == ICONST_1
              && op.get(4) instanceof JumpInsnNode end && end.getOpcode() == GOTO && target(end) == op.get(6)
              && op.get(5).getOpcode() == ICONST_0 && op.get(6).getOpcode() == IRETURN,
              "old strategy is not reference identity");
    }

    static void values(ClassNode holder, String fieldType, String returnType) {
        var values = RecordVariantRule.field(holder, "values", object(fieldType));
        check(values.access == (ACC_FINAL | ACC_PRIVATE), "unexpected state property field modifiers");
        var getter = RecordVariantRule.method(holder, "getValues", "()"+object(returnType));
        RecordVariantRule.sequence(getter, ALOAD+":0", GETFIELD+":"+HOLDER+".values:"+object(fieldType), ARETURN+":");
    }

    static void referenceReads(ClassNode holder, ClassNode definition) {
        var methods = new TreeMap<String, Integer>();
        var writes = new ArrayList<String>();
        var reads = new ArrayList<String>();
        for (var m : holder.methods) {
            boolean read = false, queried = false;
            for (var node : m.instructions) {
                if (node instanceof FieldInsnNode f && f.owner.equals(HOLDER) && f.name.equals("values")) {
                    if (f.getOpcode() == PUTFIELD) writes.add(m.name);
                    else {
                        check(f.getOpcode() == GETFIELD, "unexpected state map access");
                        reads.add(m.name);
                        read = true;
                    }
                }
                if (node instanceof MethodInsnNode call && call.owner.equals(REF)) {
                    check(read, "unrelated reference map usage");
                    methods.merge(m.name + "." + call.name + call.desc, 1, Integer::sum);
                    if (call.name.equals("get") && call.desc.equals(GET)) queried = true;
                }
                if (node instanceof MethodInsnNode call && call.owner.equals(TABLE) && call.name.equals("get")) {
                    check(queried && call.desc.equals(PAIR+"Ljava/lang/Object;"), "unprotected neighbour lookup");
                    methods.merge(m.name + ".table", 1, Integer::sum);
                }
            }
        }
        var expected = new TreeMap<String, Integer>();
        for (String lookup : List.of("getValue","getOptionalValue","setValue","trySetValue")) {
            expected.put(lookup+".get"+GET, 1);
        }
        for (String setter : List.of("setValue","trySetValue")) expected.put(setter+".table", 1);
        expected.put("hasProperty.containsKey(Ljava/lang/Object;)Z", 1);
        expected.put("getProperties.keySet()Lit/unimi/dsi/fastutil/objects/ReferenceSet;", 1);
        expected.put("populateNeighbours.entrySet()Lit/unimi/dsi/fastutil/objects/ObjectSet;", 1);
        expected.put("makeNeighbourValues.<init>(Lit/unimi/dsi/fastutil/objects/Reference2ObjectMap;)V", 1);
        check(writes.equals(List.of("<init>")) && reads.size()==9 && methods.equals(expected),
                "unreviewed state map consumers: " + methods + " / " + reads);
        var creation = new ArrayList<String>();
        for (var m : definition.methods) for (var op : m.instructions) {
            if (op instanceof MethodInsnNode call && (call.owner.equals(REF)
                    || call.owner.equals(DEFINITION+"$Factory") && call.name.equals("create"))) {
                creation.add(call.name+call.desc);
            }
        }
        check(creation.equals(List.of("<init>(I)V", "put"+PAIR+"Ljava/lang/Object;",
                "create(Ljava/lang/Object;"+object(REF)+"Lcom/mojang/serialization/MapCodec;)Ljava/lang/Object;")),
                "unreviewed state map creation");
    }

    static void verify(Path from, Path to) throws Exception {
        try (JarFile old = new JarFile(from.toFile()); JarFile now = new JarFile(to.toFile())) {
            identity(read(old, UTIL, V17), read(old, ENUM, V17), read(now, UTIL, V21));
            var holder = read(now, HOLDER, V21);
            values(read(old, HOLDER, V17), ORIGINAL, ORIGINAL);
            values(holder, REF, "java/util/Map");
            referenceReads(holder, read(now, DEFINITION, V21));
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("expected old and new named JARs");
        verify(Path.of(args[0]), Path.of(args[1]));
    }
}
