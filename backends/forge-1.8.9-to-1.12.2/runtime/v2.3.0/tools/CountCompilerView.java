import com.google.common.io.ByteStreams;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.jar.JarFile;
import net.minecraftforge.fml.common.asm.transformers.AccessTransformer;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodNode;

/** Build only. Forge's original AT widens precisely one field for javac. No game class is packaged. */
public final class CountCompilerView {
    private static final String OWNER = "net/minecraft/item/ItemStack";

    private static final class Configured extends AccessTransformer {
        Configured(String file) throws IOException { super(file); }
    }

    private static byte[] normalized(ClassNode node) {
        ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        return writer.toByteArray();
    }

    private static ClassNode read(byte[] data) {
        ClassNode node = new ClassNode();
        new ClassReader(data).accept(node, 0);
        return node;
    }

    private static ClassNode stack(String file, int access) throws IOException {
        String entry = OWNER + ".class";
        try (JarFile sdk = new JarFile(file); InputStream in = sdk.getInputStream(sdk.getJarEntry(entry))) {
            ClassNode node = read(ByteStreams.toByteArray(in));
            if (!OWNER.equals(node.name) || (node.access & Opcodes.ACC_FINAL) == 0) {
                throw new IllegalArgumentException("Expected a final stock stack");
            }
            int count = 0;
            for (FieldNode field : node.fields) {
                if (!"stackSize".equals(field.name)) continue;
                if (!"I".equals(field.desc) || field.access != access || field.value != null) {
                    throw new IllegalArgumentException("Wrong signed count field");
                }
                count++;
            }
            if (count != 1) throw new IllegalArgumentException("Ambiguous signed count field");
            return node;
        }
    }

    private static void map(Path path) throws IOException {
        ClassNode cls = read(Files.readAllBytes(path));
        int reads = 0;
        int links = 0;
        for (MethodNode method : cls.methods) {
            for (AbstractInsnNode instruction : method.instructions.toArray()) {
                if (instruction instanceof org.objectweb.asm.tree.MethodInsnNode &&
                        ((org.objectweb.asm.tree.MethodInsnNode) instruction).owner.startsWith("net/minecraft/")) {
                    throw new IllegalArgumentException("Unexpected stock method");
                }
                if (!(instruction instanceof FieldInsnNode)) continue;
                FieldInsnNode field = (FieldInsnNode) instruction;
                if (!field.owner.startsWith("net/minecraft/")) continue;
                if (field.getOpcode() != Opcodes.GETFIELD || !OWNER.equals(field.owner) ||
                        !"stackSize".equals(field.name) || !"I".equals(field.desc)) {
                    throw new IllegalArgumentException("Unexpected Minecraft field");
                }
                if ("read".equals(method.name)) reads++;
                else if ("link".equals(method.name)) links++;
                else throw new IllegalArgumentException("Unexpected access site");
                field.name = "field_77994_a";
            }
        }
        if (reads != 1 || links != 1) throw new IllegalArgumentException("Expected two distinct reads");
        Files.write(path, normalized(cls));
        System.out.println("SRG:1 signed count read, 1 linkage check");
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 1) {
            map(Paths.get(args[0]));
            return;
        }
        stack(args[1], Opcodes.ACC_PUBLIC);
        ClassNode expected = stack(args[2], Opcodes.ACC_PRIVATE);
        String entry = OWNER + ".class";
        String name = OWNER.replace('/', '.');
        byte[] result;
        try (JarFile sdk = new JarFile(args[2]); InputStream in = sdk.getInputStream(sdk.getJarEntry(entry))) {
            result = new Configured(args[0]).transform(name, name, ByteStreams.toByteArray(in));
        }
        for (FieldNode field : expected.fields) if ("stackSize".equals(field.name)) field.access = Opcodes.ACC_PUBLIC;
        if (!Arrays.equals(normalized(expected), normalized(read(result)))) {
            throw new IllegalArgumentException("Forge changed more or less than the count visibility");
        }
        Path out = Paths.get(args[3], entry);
        Files.createDirectories(out.getParent());
        Files.write(out, result);
    }
}
