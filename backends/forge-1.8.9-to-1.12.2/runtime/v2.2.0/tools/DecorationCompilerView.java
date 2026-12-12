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
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/** Build-time only. No access transformer or deobfuscated game bytes are embedded. */
public final class DecorationCompilerView implements Opcodes {
    private static final String EVENT = "net/minecraftforge/event/terraingen/DecorateBiomeEvent";
    private static final String DECORATE = EVENT + "$Decorate";
    private static final String POS = "Lnet/minecraft/util/math/BlockPos;";
    private static final String TYPE = "L" + DECORATE + "$EventType;";

    private static final class Configured extends AccessTransformer {
        Configured(String cfg) throws IOException { super(cfg); }
    }

    private static byte[] normalized(ClassNode node) {
        ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        return writer.toByteArray();
    }

    private static ClassNode parse(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        return node;
    }

    private static byte[] read(JarFile jar, String owner) throws IOException {
        try (InputStream in = jar.getInputStream(jar.getJarEntry(owner + ".class"))) {
            return ByteStreams.toByteArray(in);
        }
    }

    private static void checkField(ClassNode node, String owner, String name, String desc, int flags) {
        if (!node.name.equals(owner)) throw new IllegalArgumentException("Wrong class");
        int count = 0;
        for (FieldNode field : node.fields) if (name.equals(field.name)) {
            if ((field.access & ~ACC_DEPRECATED) != flags || !field.desc.equals(desc))
                throw new IllegalArgumentException("Unexpected access or descriptor: " + name);
            field.access = (field.access & ACC_DEPRECATED) | ACC_PUBLIC | ACC_FINAL;
            count++;
        }
        if (count != 1) throw new IllegalArgumentException("Missing or duplicate " + name);
    }

    private static void prepare(AccessTransformer at, JarFile old, JarFile target, Path root,
                                String owner, String name, String oldDesc, String desc) throws IOException {
        checkField(parse(read(old, owner)), owner, name, oldDesc, ACC_PUBLIC | ACC_FINAL);
        byte[] input = read(target, owner);
        String dotted = owner.replace('/', '.');
        byte[] transformed = at.transform(dotted, dotted, input);
        ClassNode expected = parse(input);
        checkField(expected, owner, name, desc, ACC_PRIVATE | ACC_FINAL);
        if (!Arrays.equals(normalized(expected), normalized(parse(transformed))))
            throw new IllegalArgumentException("Unexpected AT change: " + owner);
        Path dest = root.resolve(owner + ".class");
        Files.createDirectories(dest.getParent());
        Files.write(dest, transformed);
        System.out.println("SLOT:" + owner + "." + name + ":" + oldDesc + "->" + desc);
    }

    private static void checkRuntime(Path source) throws IOException {
        ClassNode helper = parse(Files.readAllBytes(source));
        int type = 0, pos = 0;
        for (MethodNode m : helper.methods) {
            for (AbstractInsnNode insn : m.instructions.toArray()) {
                if (insn instanceof MethodInsnNode) {
                    String owner = ((MethodInsnNode) insn).owner;
                    if (owner.startsWith("net/minecraft"))
                        throw new IllegalArgumentException("Unexpected game method call");
                }
                if (!(insn instanceof FieldInsnNode)) continue;
                FieldInsnNode ref = (FieldInsnNode) insn;
                if (!ref.owner.startsWith("net/minecraft")) continue;
                if (ref.getOpcode() != GETFIELD) throw new IllegalArgumentException("Not a field read");
                if (ref.owner.equals(EVENT) && ref.name.equals("pos") && ref.desc.equals(POS)) pos++;
                else if (ref.owner.equals(DECORATE) && ref.name.equals("type") && ref.desc.equals(TYPE)) type++;
                else throw new IllegalArgumentException("Unexpected field");
            }
        }
        if (type != 2 || pos != 2) throw new IllegalArgumentException("Incomplete reads");
        System.out.println("DIRECT:GETFIELD:type=2,pos=2,gameCalls=0");
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 1) {
            checkRuntime(Paths.get(args[0]));
            return;
        }
        Configured at = new Configured(args[0]);
        try (JarFile old = new JarFile(args[1]); JarFile sdk = new JarFile(args[2])) {
            prepare(at, old, sdk, Paths.get(args[3]), EVENT, "pos", "Lnet/minecraft/util/BlockPos;", POS);
            prepare(at, old, sdk, Paths.get(args[3]), DECORATE, "type", TYPE, TYPE);
        }
    }
}
