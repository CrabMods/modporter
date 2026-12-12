import com.google.common.io.ByteStreams;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarFile;
import net.minecraftforge.fml.common.asm.transformers.AccessTransformer;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;

/**
 * Build tool, not a coremod. Feed the same exact AT file to Forge for javac only.
 * Never bundle an SDK class or use the compiler view to test runtime access.
 */
public final class EventCompilerView {
    private static final class Configured extends AccessTransformer {
        Configured(String path) throws IOException { super(path); }
    }

    private static byte[] normalized(ClassNode node) {
        ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        return writer.toByteArray();
    }

    public static void main(String[] args) throws Exception {
        AccessTransformer at = new Configured(args[0]);
        Map<String, Set<String>> slots = new LinkedHashMap<>();
        for (String line : Files.readAllLines(Paths.get(args[0]), StandardCharsets.UTF_8)) {
            String[] parts = line.split(" ", -1);
            if (parts.length != 3 || !parts[0].equals("public") ||
                !parts[1].startsWith("net.minecraftforge.event.") || !parts[2].matches("[a-zA-Z]+") ||
                !slots.computeIfAbsent(parts[1], k -> new LinkedHashSet<>()).add(parts[2])) {
                throw new IllegalArgumentException(line);
            }
        }
        int count = 0;
        try (JarFile sdk = new JarFile(args[1])) {
            for (Map.Entry<String, Set<String>> entry : slots.entrySet()) {
                String owner = entry.getKey();
                String path = owner.replace('.', '/') + ".class";
                byte[] original;
                try (InputStream in = sdk.getInputStream(sdk.getJarEntry(path))) {
                    original = ByteStreams.toByteArray(in);
                }
                byte[] result = at.transform(owner, owner, original);
                ClassNode expected = new ClassNode();
                new ClassReader(original).accept(expected, 0);
                ClassNode observed = new ClassNode();
                new ClassReader(result).accept(observed, 0);
                if (!path.equals(expected.name + ".class")) throw new IllegalArgumentException(owner);
                // Compare canonical bytes to an independent access-bit-only expectation.
                for (FieldNode f : expected.fields) {
                    if (!entry.getValue().remove(f.name)) continue;
                    int flags = owner.endsWith(".LivingHurtEvent") ? 0 : Opcodes.ACC_FINAL;
                    if (f.access != (Opcodes.ACC_PRIVATE | flags)) throw new IllegalArgumentException(owner + "." + f.name);
                    f.access = Opcodes.ACC_PUBLIC | flags;
                    System.out.println("FIELD:" + owner + "." + f.name + ":" + f.desc + ":" + f.signature + ":" + f.access);
                    count++;
                }
                if (!entry.getValue().isEmpty() || !Arrays.equals(normalized(expected), normalized(observed))) {
                    throw new IllegalArgumentException("Unexpected Forge 2859 transformation: " + owner);
                }
                Path out = Paths.get(args[2], path);
                Files.createDirectories(out.getParent());
                Files.write(out, result);
            }
        }
        if (count != 9 || slots.size() != 8) throw new IllegalArgumentException("Wrong event-slot closure");
    }
}
