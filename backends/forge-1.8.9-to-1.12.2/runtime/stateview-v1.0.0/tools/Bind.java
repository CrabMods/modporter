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

/** Build tool: rebind only the exact property, state, block and constructor references; never load game classes. */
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

    private static void checkCodec(Path path, String expected) throws Exception {
        ClassNode block = new ClassNode();
        new ClassReader(Files.readAllBytes(path)).accept(block, 0);
        int checked = 0;
        for (MethodNode method : block.methods) {
            if (!method.name.equals("getStateFromMeta") && !method.name.equals("getMetaFromState")) continue;
            if (method.access != ACC_PUBLIC) throw new AssertionError("Not a public virtual codec");
            StringBuilder fields = new StringBuilder();
            for (AbstractInsnNode instruction : method.instructions.toArray()) {
                if (instruction.getOpcode() == GETSTATIC) {
                    FieldInsnNode field = (FieldInsnNode)instruction;
                    if (!field.owner.equals(block.name)) throw new AssertionError("Foreign property");
                    fields.append(field.name).append(';');
                }
            }
            if (!expected.equals(fields.toString())) throw new AssertionError("Codec drift: " + fields);
            checked++;
        }
        if (checked != 2) throw new AssertionError("Missing codec");
    }

    public static void main(String[] args) throws Exception {
        Path root = Paths.get(args[0]);
        checkCodec(root.resolve("oldBlockTripWire.class"), "POWERED;SUSPENDED;ATTACHED;DISARMED;");
        checkCodec(root.resolve("namedBlockTripWire.class"), "POWERED;ATTACHED;DISARMED;");
        checkCodec(root.resolve("oldBlockCommandBlock.class"), "TRIGGERED;");
        checkCodec(root.resolve("namedBlockCommandBlock.class"), "FACING;CONDITIONAL;");
        Bind binding = new Bind();
        for (String s : Files.readAllLines(Paths.get(args[1]), StandardCharsets.UTF_8)) {
            int p = s.lastIndexOf(' ');
            if (binding.names.put(s.substring(0,p),s.substring(p+1)) != null)
                throw new AssertionError("Duplicate member binding");
        }
        for (int i = 2; i < args.length; i++) {
            Path source = Paths.get(args[i]);
            ClassReader reader = new ClassReader(Files.readAllBytes(source));
            ClassWriter out = new ClassWriter(0);
            reader.accept(new ClassRemapper(out, binding),0);
            Files.write(source, out.toByteArray());
        }
        if (binding.names.size() != 18 || !binding.names.keySet().equals(binding.used))
            throw new AssertionError("Incomplete native binding coverage " + binding.used);
    }
}
