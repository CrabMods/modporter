import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.jar.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;

/**
 * Compatibility link for the private Linux benchmark, never loaded in the product.
 * Its binary calls two private helpers of the historical hand port and assumes the
 * trade handler was rewritten to a different interface. Relink those three calls to
 * the generated API, retaining every comparison, expected value and failure branch.
 */
class LinkLegacyVillagerFixture implements Opcodes {
    public static void main(String[] args) throws Exception {
        Path input = Path.of(args[0]);
        String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(input)));
        if (!sha.equals("374e8d9665c65b52b207f7b02239eebde8d6efb0466936c8f92d4a1c1435f0e3"))
            throw new IllegalArgumentException("Unexpected reference fixture");
        String helpers;
        try (JarFile product = new JarFile(args[2])) {
            var matches = product.stream().map(JarEntry::getName)
                .filter(n -> n.endsWith("/modporterlegacy/LegacyVillagers.class")).toList();
            if (matches.size() != 1) throw new IllegalStateException("Ambiguous generated bridge");
            helpers = matches.get(0).substring(0, matches.get(0).lastIndexOf('/') + 1);
        }
        try (JarFile source = new JarFile(input.toFile());
             JarOutputStream output = new JarOutputStream(Files.newOutputStream(Path.of(args[1]), StandardOpenOption.CREATE_NEW))) {
            for (JarEntry entry : java.util.Collections.list(source.entries())) {
                byte[] bytes;
                try (InputStream stream = source.getInputStream(entry)) { bytes = stream.readAllBytes(); }
                if (entry.getName().equals("bcanativefixture/NativeBCA.class")) bytes = link(bytes, helpers);
                JarEntry dest = new JarEntry(entry.getName());
                dest.setTime(315532800000L);
                output.putNextEntry(dest);
                output.write(bytes);
                output.closeEntry();
            }
        }
    }

    static byte[] link(byte[] bytes, String base) {
        ClassNode type = new ClassNode();
        new ClassReader(bytes).accept(type, 0);
        int trades = 0, selection = 0, merge = 0;
        for (MethodNode method : type.methods) {
            for (AbstractInsnNode insn : method.instructions.toArray()) {
                if (!(insn instanceof MethodInsnNode call)) continue;
                if (call.owner.equals("buildcraftAdditions/villager/NativeEngineerHooks")) {
                    if (call.name.equals("addLegacyCandidate")) {
                        call.name = "addWithCheck";
                        merge++;
                    } else if (call.name.equals("chooseProfession")) {
                        call.name = "applyRandomTrade";
                        call.desc = "(Lnet/minecraft/entity/passive/EntityVillager;Ljava/util/Random;)V";
                        selection++;
                    } else throw new IllegalStateException("Unknown test helper");
                    call.owner = base + "LegacyVillagers";
                } else if (call.owner.equals("net/minecraft/entity/passive/EntityVillager$ITradeList")
                        && call.name.equals("func_179401_a")) {
                    AbstractInsnNode load = call.getPrevious();
                    while (load != null && load.getOpcode() != ALOAD) load = load.getPrevious();
                    if (!(load instanceof VarInsnNode list) || list.var != 3) throw new IllegalStateException("Missing trade list");
                    method.instructions.insertBefore(load, new VarInsnNode(ALOAD, 1)); // actual native villager
                    call.owner = base + "IVillageTradeHandler";
                    call.name = "manipulateTradesForVillager";
                    call.desc = "(Lnet/minecraft/entity/passive/EntityVillager;Lnet/minecraft/village/MerchantRecipeList;Ljava/util/Random;)V";
                    trades++;
                }
            }
        }
        if (trades != 1 || selection != 1 || merge != 1) throw new IllegalStateException("Wrong linkage count");
        ClassWriter out = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        type.accept(out);
        return out.toByteArray();
    }
}
