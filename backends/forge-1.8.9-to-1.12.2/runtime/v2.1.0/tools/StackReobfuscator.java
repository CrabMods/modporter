import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;

/** Map only three pinned ItemStack member references for a standard SRG installation. */
public final class StackReobfuscator extends Remapper {
    private static final String STACK = "net/minecraft/item/ItemStack";
    private int items;
    private int damage;
    private int tags;

    @Override public String mapFieldName(String owner, String name, String desc) {
        if (!owner.startsWith("net/minecraft/")) return name;
        if (STACK.equals(owner)) {
            if ("item".equals(name) && "Lnet/minecraft/item/Item;".equals(desc)) {
                items++;
                return "field_151002_e";
            }
            if ("itemDamage".equals(name) && "I".equals(desc)) {
                damage++;
                return "field_77991_e";
            }
        }
        throw new IllegalArgumentException("Unexpected field: " + owner + "." + name + desc);
    }

    @Override public String mapMethodName(String owner, String name, String desc) {
        if (!owner.startsWith("net/minecraft/")) return name;
        if (STACK.equals(owner) && "getTagCompound".equals(name) &&
                "()Lnet/minecraft/nbt/NBTTagCompound;".equals(desc)) {
            tags++;
            return "func_77978_p";
        }
        if ("net/minecraft/nbt/NBTTagCompound".equals(owner) && "equals".equals(name) &&
                "(Ljava/lang/Object;)Z".equals(desc)) return name;
        throw new IllegalArgumentException("Unexpected invocation: " + owner + "." + name + desc);
    }

    public static void main(String[] args) throws Exception {
        Path path = Paths.get(args[0]);
        ClassReader in = new ClassReader(Files.readAllBytes(path));
        ClassWriter out = new ClassWriter(0);
        StackReobfuscator mappings = new StackReobfuscator();
        in.accept(new ClassRemapper(out, mappings), 0);
        if (mappings.items != 3 || mappings.damage != 3 || mappings.tags != 5) {
            throw new IllegalArgumentException("Unexpected reference counts: " + mappings.items + "/" +
                    mappings.damage + "/" + mappings.tags);
        }
        Files.write(path, out.toByteArray());
        System.out.println("SRG:3 item, 3 damage, 5 tag reads");
    }
}
