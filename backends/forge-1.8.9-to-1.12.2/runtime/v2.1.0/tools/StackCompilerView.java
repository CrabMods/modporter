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

/** Build only. Forge's original AT widens precisely two fields for javac. No game class is packaged. */
public final class StackCompilerView {
    private static final String OWNER = "net/minecraft/item/ItemStack";
    private static final String TAG = "Lnet/minecraft/nbt/NBTTagCompound;";

    private static final class Configured extends AccessTransformer {
        Configured(String file) throws IOException { super(file); }
    }

    private static byte[] normalized(ClassNode node) {
        ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        return writer.toByteArray();
    }

    private static void verifyGetter(ClassNode node) {
        if ((node.access & Opcodes.ACC_FINAL) == 0) throw new IllegalArgumentException("Open ItemStack");
        int count = 0;
        for (MethodNode method : node.methods) {
            if (!"getTagCompound".equals(method.name) || !("()" + TAG).equals(method.desc)) continue;
            if (method.access != Opcodes.ACC_PUBLIC || !method.tryCatchBlocks.isEmpty()) throw new IllegalArgumentException();
            int[] code = {Opcodes.ALOAD, Opcodes.GETFIELD, Opcodes.ARETURN};
            int index = 0;
            for (AbstractInsnNode insn : method.instructions.toArray()) {
                if (insn.getOpcode() < 0) continue;
                if (index == code.length || insn.getOpcode() != code[index++]) throw new IllegalArgumentException();
                if (insn instanceof FieldInsnNode) {
                    FieldInsnNode field = (FieldInsnNode) insn;
                    if (!OWNER.equals(field.owner) || !"stackTagCompound".equals(field.name) ||
                            !TAG.equals(field.desc)) throw new IllegalArgumentException();
                }
            }
            if (index != code.length) throw new IllegalArgumentException();
            count++;
        }
        if (count != 1) throw new IllegalArgumentException("Attached-tag getter changed");
    }

    public static void main(String[] args) throws Exception {
        String path = OWNER + ".class";
        byte[] original;
        try (JarFile sdk = new JarFile(args[1]); InputStream in = sdk.getInputStream(sdk.getJarEntry(path))) {
            original = ByteStreams.toByteArray(in);
        }
        String name = OWNER.replace('/', '.');
        byte[] result = new Configured(args[0]).transform(name, name, original);
        ClassNode expected = new ClassNode();
        ClassNode observed = new ClassNode();
        new ClassReader(original).accept(expected, 0);
        new ClassReader(result).accept(observed, 0);
        if (!OWNER.equals(expected.name)) throw new IllegalArgumentException();
        verifyGetter(expected);
        int count = 0;
        for (FieldNode f : expected.fields) {
            if ("item".equals(f.name) && "Lnet/minecraft/item/Item;".equals(f.desc) &&
                    f.access == (Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL)) {
                f.access = Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL;
            } else if ("itemDamage".equals(f.name) && "I".equals(f.desc) && f.access == 0) {
                f.access = Opcodes.ACC_PUBLIC;
            } else {
                continue;
            }
            System.out.println("FIELD:" + OWNER + "." + f.name + ":" + f.desc + ":" + f.access);
            count++;
        }
        if (count != 2 || !Arrays.equals(normalized(expected), normalized(observed))) {
            throw new IllegalArgumentException("Unexpected Forge AT result");
        }
        Path out = Paths.get(args[2], path);
        Files.createDirectories(out.getParent());
        Files.write(out, result);
    }
}
