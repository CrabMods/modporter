package com.modporter.rules.forge1182to1192;

import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Required public symbols and a direct JavaFML boot edge for the historical dictionary.
 * This is a shape rejection check, not issuer authentication, a class loader or a behavior proof.
 */
final class LegacyDictionaryAbi {
    static final String MOD = "modporter_legacy_biome_1182";
    static final String OWNER = "com/modporter/compat/forge1182/BiomeDictionary";
    static final String TYPE = OWNER + "$Type";
    static final String INFO = OWNER + "$BiomeInfo";
    static final Set<String> TYPE_FIELDS = Set.of(
        "HOT", "COLD", "SPARSE", "DENSE", "WET", "DRY", "SAVANNA", "CONIFEROUS", "JUNGLE",
        "SPOOKY", "DEAD", "LUSH", "MUSHROOM", "MAGICAL", "RARE", "PLATEAU", "MODIFIED", "OCEAN", "RIVER", "WATER",
        "MESA", "FOREST", "PLAINS", "HILLS", "SWAMP", "SANDY", "SNOWY", "WASTELAND", "BEACH", "VOID", "UNDERGROUND",
        "PEAK", "SLOPE", "MOUNTAIN", "OVERWORLD", "NETHER", "END");
    private static final String KEY = "Lnet/minecraft/resources/ResourceKey;";
    private static final String ARG = "L" + TYPE + ";";
    private static final String STR = "Ljava/lang/String;";
    private static final Set<String> API = Set.of(
        "init()V", "addTypes(" + KEY + "[" + ARG + ")V",
        "getBiomes(" + ARG + ")Ljava/util/Set;", "getTypes(" + KEY + ")Ljava/util/Set;",
        "hasAnyType(" + KEY + ")Z", "areSimilar(" + KEY + KEY + ")Z",
        "hasType(" + KEY + ARG + ")Z");
    private static final Set<String> TYPES = Set.of(
        "getType(" + STR + "[" + ARG + ")" + ARG, "hasType(" + STR + ")Z",
        "getName()" + STR, "toString()" + STR, "getAll()Ljava/util/Collection;");
    private static final Set<String> INSTANCE = Set.of("getName()" + STR, "toString()" + STR);
    private static final String BIOME_KEY = "Lnet/minecraft/resources/ResourceKey<Lnet/minecraft/world/level/biome/Biome;>;";
    private static final Map<String,String> SIGNATURES = Map.of(
        "addTypes", "(" + BIOME_KEY + "[" + ARG + ")V",
        "getBiomes", "(" + ARG + ")Ljava/util/Set<" + BIOME_KEY + ">;",
        "getTypes", "(" + BIOME_KEY + ")Ljava/util/Set<" + ARG + ">;",
        "hasAnyType", "(" + BIOME_KEY + ")Z",
        "areSimilar", "(" + BIOME_KEY + BIOME_KEY + ")Z",
        "hasType", "(" + BIOME_KEY + ARG + ")Z",
        "getAll", "()Ljava/util/Collection<" + ARG + ">;");
    private static final String MOD_MARK = "Lnet/minecraftforge/fml/common/Mod;";
    private static final Set<String> CTORS = Set.of("()V", "(Lnet/minecraftforge/fml/javafmlmod/FMLJavaModLoadingContext;)V");

    private LegacyDictionaryAbi() {}

    static boolean conforms(Map<String,byte[]> files) {
        if (!files.keySet().containsAll(Set.of(OWNER, TYPE, INFO))) return false;
        int hosts = 0;
        for (var file : files.entrySet()) {
            String name = file.getKey();
            if (name.startsWith(OWNER+"$") && !name.equals(TYPE) && !name.equals(INFO)) return false;
            var role = new Role(name);
            if (platform(name) || name.equals("module-info")) return false;
            byte[] bytecode = file.getValue();
            if (bytecode.length < 10 || java.nio.ByteBuffer.wrap(bytecode).getInt() != 0xCAFEBABE) return false;
            var reader = new ClassReader(bytecode);
            if (!closedClassRefs(reader, files.keySet())) return false;
            reader.accept(role, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            if (!role.valid()) return false;
            if (role.annotations == 1) hosts++;
        }
        return hosts == 1;
    }

    private static boolean platform(String name) {
        return name.startsWith("java/") || name.startsWith("javax/annotation/")
            || name.startsWith("com/google/common/") || name.startsWith("org/apache/logging/log4j/")
            || name.startsWith("net/minecraft/") || name.startsWith("net/minecraftforge/");
    }

    // Require every explicit CONSTANT_Class outside the platform to be present in the same jar.
    // Descriptor-only types are checked for the required API; this is not a transitive linker.
    private static boolean closedClassRefs(ClassReader reader, Set<String> entries) {
        char[] buffer = new char[reader.getMaxStringLength()];
        for (int i = 1; i < reader.getItemCount(); ++i) {
            int pos = reader.getItem(i);
            if (pos == 0 || reader.readByte(pos-1) != 7) continue;
            String name = reader.readUTF8(pos, buffer);
            if (name.startsWith("[")) {
                var type = org.objectweb.asm.Type.getType(name).getElementType();
                if (type.getSort() != org.objectweb.asm.Type.OBJECT) continue;
                name = type.getInternalName();
            }
            if (!entries.contains(name) && !platform(name)) return false;
        }
        return true;
    }

    private static final class Role extends ClassVisitor {
        private final String name;
        private final Set<String> calls;
        private final Set<String> fields;
        private final Set<String> declared = new HashSet<>();
        private final Set<String> members = new HashSet<>();
        private int access, annotations, ids, constructors, initialized;
        private boolean pass = true, typeNested, infoNested;

        Role(String name) {
            super(Opcodes.ASM9);
            this.name=name;
            calls=new HashSet<>(name.equals(OWNER) ? API : name.equals(TYPE) ? TYPES : Set.of());
            fields=new HashSet<>(name.equals(TYPE) ? TYPE_FIELDS : Set.of());
        }

        @Override public void visit(int version, int flags, String actual, String signature, String parent, String[] interfaces) {
            pass &= name.equals(actual) && version>=Opcodes.V1_8 && version<=Opcodes.V17;
            access = flags;
            if (name.equals(OWNER) || name.equals(TYPE) || name.equals(INFO)) {
                pass &= "java/lang/Object".equals(parent) && (flags & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE)) == 0;
                if (!name.equals(INFO)) pass &= (flags & Opcodes.ACC_PUBLIC)!=0;
            }
        }

        @Override public void visitInnerClass(String actual, String enclosing, String simple, int flags) {
            if (!OWNER.equals(enclosing)) return;
            if (actual.equals(TYPE) && "Type".equals(simple) && staticMember(flags)) typeNested=true;
            if (actual.equals(INFO) && "BiomeInfo".equals(simple) && (flags & Opcodes.ACC_STATIC)!=0) infoNested=true;
        }

        @Override public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
            if (!MOD_MARK.equals(descriptor)) return null;
            annotations++;
            pass &= visible;
            return new AnnotationVisitor(Opcodes.ASM9) {
                @Override public void visit(String key, Object value) {
                    if ("value".equals(key) && MOD.equals(value)) ids++;
                    else pass=false;
                }
            };
        }

        private static boolean staticMember(int flags) {
            int both=Opcodes.ACC_STATIC|Opcodes.ACC_PUBLIC;
            return (flags & both)==both;
        }

        @Override public FieldVisitor visitField(int flags, String key, String descriptor, String signature, Object value) {
            pass &= declared.add(key);
            if (fields.remove(key)) pass &= ARG.equals(descriptor) && staticMember(flags) && (flags & Opcodes.ACC_FINAL)!=0;
            return null;
        }

        @Override public MethodVisitor visitMethod(int flags, String key, String descriptor, String signature, String[] exceptions) {
            String id=key+descriptor;
            pass &= members.add(id);
            if ((flags & Opcodes.ACC_PUBLIC) != 0 && (name.equals(OWNER) || name.equals(TYPE))) {
                // Additional public overloads could steal an otherwise admitted Java call, e.g. getType(String).
                var family = name.equals(OWNER) ? API : TYPES;
                if (!family.contains(id) && family.stream().anyMatch(s -> s.startsWith(key+"("))) pass=false;
            }
            if (calls.contains(id)) {
                String expected = name.equals(TYPE) && key.equals("hasType") ? null : SIGNATURES.get(key);
                pass &= Objects.equals(expected, signature) && (exceptions == null || exceptions.length == 0);
                pass &= (flags & (Opcodes.ACC_NATIVE|Opcodes.ACC_ABSTRACT|Opcodes.ACC_PUBLIC))==Opcodes.ACC_PUBLIC;
                pass &= ((flags & Opcodes.ACC_STATIC)==0)==INSTANCE.contains(id);
                if (key.equals("getType") || key.equals("addTypes")) pass &= (flags & Opcodes.ACC_VARARGS)!=0;
                return new MethodVisitor(Opcodes.ASM9) {
                    private final int normalReturn = org.objectweb.asm.Type.getReturnType(descriptor).getOpcode(Opcodes.IRETURN);
                    @Override public void visitInsn(int opcode) {
                        if (opcode == normalReturn) calls.remove(id);
                    }
                };
            }
            if (!key.equals("<init>")) return null;
            constructors++;
            if ((flags & (Opcodes.ACC_STATIC | Opcodes.ACC_PUBLIC)) != Opcodes.ACC_PUBLIC
                    || !CTORS.contains(descriptor)) return null;
            return new MethodVisitor(Opcodes.ASM9) {
                private boolean branch, direct;
                @Override public void visitJumpInsn(int opcode, Label label) { branch=true; }
                @Override public void visitTryCatchBlock(Label start, Label end, Label handler, String type) { branch=true; }
                @Override public void visitLookupSwitchInsn(Label dflt, int[] keys, Label[] labels) { branch=true; }
                @Override public void visitTableSwitchInsn(int min, int max, Label dflt, Label... labels) { branch=true; }
                @Override public void visitMethodInsn(int op,String owner,String target,String desc,boolean itf) {
                    if (op==Opcodes.INVOKESTATIC && !itf && owner.equals(OWNER) && target.equals("init") && desc.equals("()V")) {
                        if (direct) branch=true;
                        direct=true;
                    }
                }
                @Override public void visitInsn(int opcode) {
                    if (opcode==Opcodes.ATHROW || (opcode==Opcodes.RETURN && !direct)) branch=true;
                    if (opcode==Opcodes.RETURN && direct && !branch) initialized++;
                }
                @Override public void visitEnd() { if (branch && annotations>0) pass=false; }
            };
        }

        boolean valid() {
            if (!pass || !fields.isEmpty() || !calls.isEmpty()) return false;
            if (name.equals(OWNER) && !(typeNested && infoNested)) return false;
            if (name.equals(TYPE) && !typeNested) return false;
            if (name.equals(INFO) && (!infoNested || !members.contains("<init>()V"))) return false;
            if (annotations==0) return true;
            if (name.equals(OWNER) || name.equals(TYPE) || name.equals(INFO)) return false;
            return annotations==1 && ids==1 && constructors==1 && initialized==1
                && (access & (Opcodes.ACC_ABSTRACT|Opcodes.ACC_INTERFACE|Opcodes.ACC_PUBLIC))==Opcodes.ACC_PUBLIC;
        }
    }
}
