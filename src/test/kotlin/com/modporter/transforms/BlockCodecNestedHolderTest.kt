package com.modporter.core.transforms.structural

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class BlockCodecNestedHolderTest {
    @Test
    fun retainsRegisteredBlockIdentityAndRefusesAmbiguity(@TempDir root: Path) = runControls(root)

    companion object {
        internal fun runControls(root: Path) {
            val pass = StructuralRefactorPass()
            val target = """
                package neutral.block;
                import net.minecraft.world.level.block.Block;
                public class BeaconPlant extends Block {
                    public BeaconPlant(int age) { super(Properties.of()); }
                }
            """.trimIndent()
            val owner = """
                package neutral.registry;
                import net.minecraft.world.level.block.Block;
                import net.neoforged.neoforge.registries.DeferredRegister;
                import net.neoforged.neoforge.registries.DeferredHolder;
                import neutral.block.BeaconPlant;
                // fake: public static final DeferredHolder<Block, BeaconPlant> GHOST = PLANTS.register("ghost", () -> new BeaconPlant(3));
                public final class RootPlants {
                    private static final DeferredRegister<Block> PLANTS = null;
                    public static final class Group {
                        public static final class Actual {
                            public static final DeferredHolder<Block, BeaconPlant> REAL =
                                PLANTS.register("plant", () -> new BeaconPlant(1));
                        }
                    }
                }
            """.trimIndent()
            fun lookup(body: String = owner, leaf: String = target, extra: List<String> = emptyList()): BlockRegistryHolderLookup {
                val all = listOf(body, leaf) + extra
                return pass.findBlockRegistryHolderExpression(all, ProjectSourceDeclarations.of(all), leaf, "BeaconPlant")
            }
            val expected = "neutral.registry.RootPlants.Group.Actual.REAL.get()"
            check(lookup() == BlockRegistryHolderLookup(expected))
            val crlf = owner.replace("    public static final class Group", "\tpublic static final class Group")
                .replace("public static final DeferredHolder<Block, BeaconPlant> REAL =", "public /* 世界🌱 */ static final DeferredHolder<Block, BeaconPlant> REAL =")
                .replace("\n", "\r\n")
            check(lookup(crlf).expression == expected) { lookup(crlf) }
            check(lookup(owner.replace("net.neoforged.neoforge.registries", "net.minecraftforge.registries")
                .replace("DeferredHolder", "RegistryObject").replace("RegistryObject<Block, BeaconPlant>", "RegistryObject<BeaconPlant>")).expression == expected)
            check(lookup(owner.replace("import net.neoforged.neoforge.registries.DeferredHolder;", "import net.neoforged.neoforge.registries.DeferredBlock;")
                .replace("DeferredHolder<Block, BeaconPlant>", "DeferredBlock<BeaconPlant>")
                .replace("DeferredRegister<Block> PLANTS", "DeferredRegister.Blocks PLANTS")).expression == expected)
            val ambiguous = owner.replace("REAL =", """OTHER = PLANTS.register("other", () -> new BeaconPlant(2));
                            public static final DeferredHolder<Block, BeaconPlant> REAL =""")
            val denied = listOf(
                "private parent" to owner.replace("public static final class Group", "private static final class Group"),
                "wrong package accessibility" to owner.replace("public final class RootPlants", "final class RootPlants"),
                "not static nested" to owner.replace("static final class Actual", "final class Actual"),
                "wrong registered owner" to owner.replace("import neutral.block.BeaconPlant;", "import foreign.block.BeaconPlant;"),
                "fake holder class" to owner.replace("import net.neoforged.neoforge.registries.DeferredHolder;", "import foreign.DeferredHolder;"),
                "fake register class" to owner.replace("import net.neoforged.neoforge.registries.DeferredRegister;", "import foreign.DeferredRegister;"),
                "shadowed capture" to owner.replace("class Actual {", "class Actual { private static final int PLANTS = 0;"),
                "shadowed API type" to owner.replace("class Actual {", "class Actual { private static class DeferredHolder<A, B> {}"),
                "ambiguous identity" to ambiguous,
                "nonconstructor supplier" to owner.replace("() -> new BeaconPlant(1)", "() -> wrap(new BeaconPlant(1))"),
                "anonymous type" to owner.replace("new BeaconPlant(1)", "new BeaconPlant(1) {}"),
                "duplicate scope declaration" to owner.replace("class Actual {", "class Actual { private static class Actual {}"),
                "ambiguous import" to owner.replace("import neutral.block.BeaconPlant;", "import neutral.block.BeaconPlant;\nimport foreign.block.BeaconPlant;")
            )
            denied.forEach { (why, input) ->
                check(lookup(input) == BlockRegistryHolderLookup(null, blocked = true)) { "$why: ${lookup(input)}" }
            }
            check(lookup(leaf = target.replace("extends Block {", "extends Block { private static final int neutral = 0;")).blocked)
            check(lookup(leaf = target.replace("extends Block {", "extends LocalBase {"), extra = listOf("""
                package neutral.block;
                import net.minecraft.world.level.block.Block;
                abstract class LocalBase extends Block { int neutral; LocalBase(Properties p) { super(p); } }
            """.trimIndent())).blocked)
            check(lookup(extra = listOf(owner.replace("RootPlants", "SecondOwner"))).blocked)
            check(lookup(extra = listOf(owner.replace("private static final DeferredRegister<Block> PLANTS = null;",
                "private static final DeferredRegister<Block> PLANTS = null; /* duplicate top-level name */"))).blocked)
            check(lookup(owner.replace("public final class RootPlants", "final class RootPlants")
                .replace("package neutral.registry;", "package neutral.block;").replace("import neutral.block.BeaconPlant;\n", ""))
                .expression == "neutral.block.RootPlants.Group.Actual.REAL.get()")
            val legacyTop = """
                package neutral.block;
                class RenamedTop {
                    public static final ForeignHolder<BeaconPlant> BARE = register("plant", () -> new BeaconPlant(1));
                }
            """.trimIndent()
            check(lookup(legacyTop).expression == "neutral.block.RenamedTop.BARE.get()")
            check(lookup(owner.substringBefore("public final class RootPlants")).expression == null)

            fun put(relative: String, text: String): Path {
                val file = root.resolve("src/main/java/" + relative)
                Files.createDirectories(file.parent)
                Files.writeString(file, text)
                return file
            }
            val lone = put("neutral/block/BeaconPlant.java", target)
            val reg = put("neutral/registry/RootPlants.java", owner)
            check(pass.addBaseEntityBlockCodec(root, true).count { it.file == lone } == 1)
            check(Files.readString(lone) == target)
            val applied = pass.addBaseEntityBlockCodec(root, false)
            check(applied.count { it.file == lone } == 1 && Files.readString(reg) == owner)
            val now = Files.readString(lone)
            check(now.contains("MapCodec.unit(() -> $expected)") && now.contains("super(Properties.of());"))
            check(pass.addBaseEntityBlockCodec(root, false).isEmpty() && Files.readString(lone) == now)
            Files.writeString(lone, target)
            Files.writeString(reg, ambiguous)
            check(pass.addBaseEntityBlockCodec(root, false).none { it.file == lone } && Files.readString(lone) == target)
            Files.writeString(reg, """
                package neutral.registry;
                import neutral.block.BeaconPlant;
                final class Registration {
                    static final Object SINGLE = register("plain", () -> new BeaconPlant(12));
                }
            """.trimIndent())
            check(pass.addBaseEntityBlockCodec(root, false).any { it.file == lone })
            check(Files.readString(lone).contains("MapCodec.unit(() -> new BeaconPlant(12))"))
        }
    }
}
