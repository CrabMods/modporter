import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.*;

/** Build tool: rebind only the eight proved native member references; never load game classes. */
public final class Bind extends Remapper implements Opcodes {
    private final Map<String,String> names = new HashMap<>();
    private final Set<String> used = new HashSet<>();

    private String binding(String owner, String name, String desc) {
        if (!owner.startsWith("net/minecraft/")) return name;
        String key = owner + " " + name + " " + desc;
        String result = names.get(key);
        if (result == null) throw new AssertionError("Unexpected native reference: " + key);
        used.add(key);
        return result;
    }

    @Override public String mapMethodName(String owner, String name, String desc) { return binding(owner, name, desc); }
    @Override public String mapFieldName(String owner, String name, String desc) { return binding(owner, name, desc); }

    private static void verifyWorld(Path input, boolean old) throws Exception {
        ClassNode world = new ClassNode();
        new ClassReader(Files.readAllBytes(input)).accept(world, 0);
        String p = old ? "Lnet/minecraft/util/BlockPos;" : "Lnet/minecraft/util/math/BlockPos;";
        int reads = 0, predicates = 0;
        for (MethodNode m : world.methods) {
            if ("getBlockState".equals(m.name) && ("(" + p + ")Lnet/minecraft/block/state/IBlockState;").equals(m.desc)) {
                if (m.access != ACC_PUBLIC) throw new AssertionError("Expected virtual read");
                reads++;
                StringBuilder calls = new StringBuilder();
                for (AbstractInsnNode insn : m.instructions.toArray()) {
                    if (insn instanceof MethodInsnNode) {
                        MethodInsnNode ref = (MethodInsnNode)insn;
                        calls.append(insn.getOpcode()).append(':').append(ref.name).append(';');
                    }
                    if (insn instanceof FieldInsnNode) calls.append(((FieldInsnNode)insn).name).append(';');
                }
                String prefix = old ? "183:isValid;air;" : "182:isOutsideBuildHeight;AIR;";
                if (!(prefix + "182:getDefaultState;182:getChunkFromBlockCoords;182:getBlockState;").equals(calls.toString()))
                    throw new AssertionError("World read changed: " + calls);
            }
            if (old && "isValid".equals(m.name) && ("(" + p + ")Z").equals(m.desc)) {
                if (m.access != ACC_PRIVATE) throw new AssertionError("Expected private validator");
                predicates++;
                StringBuilder calls = new StringBuilder();
                for (AbstractInsnNode insn : m.instructions.toArray()) {
                    if (insn instanceof MethodInsnNode) calls.append(((MethodInsnNode)insn).name);
                    if (insn instanceof LdcInsnNode) calls.append(((LdcInsnNode)insn).cst);
                    if (insn instanceof IntInsnNode) calls.append(((IntInsnNode)insn).operand);
                    if (insn instanceof JumpInsnNode) calls.append(':').append(insn.getOpcode()).append(';');
                }
                if (!"getX-30000000:161;getZ-30000000:161;getX30000000:162;getZ30000000:162;getY:155;getY256:162;:167;".equals(calls.toString()))
                    throw new AssertionError("World bounds changed: " + calls);
            }
        }
        if (reads != 1 || predicates != (old ? 1 : 0)) throw new AssertionError("Missing original World contract");
    }

    public static void main(String[] args) throws Exception {
        verifyWorld(Paths.get(args[0]),true);
        verifyWorld(Paths.get(args[1]),false);
        Bind binding = new Bind();
        for (String s : Files.readAllLines(Paths.get(args[2]), StandardCharsets.UTF_8)) {
            int p = s.lastIndexOf(' ');
            if (binding.names.put(s.substring(0,p),s.substring(p+1)) != null)
                throw new AssertionError("Duplicate member binding");
        }
        Path source = Paths.get(args[3]);
        ClassReader reader = new ClassReader(Files.readAllBytes(source));
        ClassWriter out = new ClassWriter(0);
        reader.accept(new ClassRemapper(out, binding),0);
        if (binding.names.size() != 8 || !binding.names.keySet().equals(binding.used))
            throw new AssertionError("Incomplete native binding coverage " + binding.used);
        Files.write(source,out.toByteArray());
    }
}
