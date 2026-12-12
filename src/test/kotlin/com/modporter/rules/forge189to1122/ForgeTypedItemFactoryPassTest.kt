package com.modporter.rules.forge189to1122

import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoute
import com.modporter.routes.RouteStatus
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedItemFactoryPassTest {
    @TempDir lateinit var temp: Path
    private val provider = Forge189ToForge1122RulePackProvider()
    private val profile = ForgeTypedItemFactory.profile
    private val context = MigrationRoute("test", "forge@1.8.9", "forge@1.12.2",
        listOf("forge189-forge1122"), "", RouteStatus.EXPERIMENTAL).let {
        MigrationContext(it, PlatformProfiles.get(it.source), PlatformProfiles.get(it.target), allowExperimental = true)
    }
    private fun options(): PipelineOptions {
        val manifest = System.getenv("MODPORTER_FORGE189_FACTORY_INPUTS")
        assumeTrue(!manifest.isNullOrBlank())
        return PipelineOptions(routeRuleInputs = Path.of(requireNotNull(manifest)),
            validatedRouteRuleInputProfile = profile)
    }
    private fun rule() = provider.create(context, options()).single()
    private val helper = ForgeTypedBlockRegistration.helper
    private val abi = ForgeTypedBlockRegistration.abi
    private val statement = "GameRegistry.registerBlock(b, Cargo.class, name);"
    private fun fixture(index: String, ctor: String, extra: String = "", field: String = "protected Block held;",
                        call: String = statement, signature: String = "public Cargo(Block b)",
                        host: String = "public static", header: String = "public class Cargo extends ItemBlock"): Pair<Path,Path> {
        val root = temp.resolve(index)
        val dir = Files.createDirectories(root.resolve("src/main/java/demo"))
        val file = Files.writeString(dir.resolve("Register.java"), """
            package demo;
            import net.minecraft.block.Block;
            import net.minecraftforge.fml.common.registry.GameRegistry;
            public final class Register {
                $host void publish(Block b, String name) { $call }
            }
        """.trimIndent())
        Files.writeString(dir.resolve("Cargo.java"), """
            package demo;
            import net.minecraft.block.Block;
            import net.minecraft.item.ItemBlock;
            $header {
                $field
                $signature { $ctor }
                $extra
            }
        """.trimIndent())
        return root to file
    }
    private fun refused(pair: Pair<Path,Path>) {
        val (dir,file) = pair
        val source = Files.readString(file)
        val result = rule().apply(dir)
        assertTrue(result.acceptedMatches.isEmpty() && result.changes.isEmpty() &&
            (result.refusals.isNotEmpty() || result.errors.isNotEmpty()), result.toString())
        assertEquals(source,Files.readString(file))
    }
    @Test fun directFactoryIsExplicitAndConstructorBindingIsPreserved() {
        assertTrue(profile in provider.routeRuleInputProfiles)
        assertTrue(provider.create(context, PipelineOptions()).none { profile in it.registeredRuleIds })
        val (root,file) = fixture("field", "super(b); held = b;")
        val item = file.resolveSibling("Cargo.java")
        val saved = Files.readString(item)
        val original = Files.readString(file)
        val pass = rule()
        val dry = pass.analyze(root)
        assertEquals(listOf(profile), dry.acceptedMatches, dry.toString())
        assertEquals(original, Files.readString(file))
        val applied = pass.apply(root)
        assertEquals(dry.acceptedMatches, applied.acceptedMatches)
        val result = Files.readString(file)
        assertTrue("$helper.custom(\"$abi\", b, name, " in result)
        assertTrue("return new demo.Cargo(fresh);" in result)
        assertTrue("Cargo.class" !in result && "->" !in result && "::" !in result)
        assertEquals(saved, Files.readString(item))
    }
    @Test fun stringArrayOverloadIsNotInvokedByTheDirectCall() {
        val (dir,file) = fixture("overload","super(b); this.variants = null;", """
            public Cargo(Block b, String... variants) { super(b); this.variants = variants; }
            public String[] variants() { return variants; }
            @Override public String getUnlocalizedName() {
                return super.getUnlocalizedName().replaceFirst("tile.", "tile.carrier.");
            }
            @Override public String getUnlocalizedName(net.minecraft.item.ItemStack stack) {
                return getUnlocalizedName();
            }
        ""","private final String[] variants;")
        val result = rule().apply(dir)
        assertEquals(listOf(profile),result.acceptedMatches,result.toString())
        assertTrue("new demo.Cargo(fresh)" in Files.readString(file))
    }
    @Test fun doNotWrapExceptionsGuessNonPublicConstructorsOrChangeAnonymousNames() {
        refused(fixture("throw","super(b); throw new IllegalStateException();"))
        refused(fixture("init","super(b);","static { System.out.println(1); }"))
        refused(fixture("field","super(b);",field = "private long start = System.nanoTime();"))
        refused(fixture("indirect","super(b);","int observe() { return 2; }",signature = "Cargo(Block b)"))
        refused(fixture("nonstrict","super((Block)b);", signature = "public Cargo(Object b)"))
        refused(fixture("instance","super(b);",host = "public"))
        refused(fixture("abstract","super(b);",header = "public abstract class Cargo extends ItemBlock"))
        refused(fixture("extra","super(b);", call = "GameRegistry.registerBlock(b, Cargo.class, name, new Object[] {});"))
        refused(fixture("anonymous","super(b);",call = "Object previous = new Object() {}; $statement"))
    }
    @Test fun virtualNameAndConstructorSideEffectsAreNotAFactoryProof() {
        refused(fixture("getter","super(b);","@Override public String getUnlocalizedName() { return String.valueOf(System.nanoTime()); }"))
        refused(fixture("call","super(b); held = getBlock();"))
        refused(fixture("pattern","super(b);","@Override public String getUnlocalizedName() { return super.getUnlocalizedName().replaceFirst(\"(\", \"x\"); }"))
        refused(fixture("three","super(b); held = b; held = null;"))
        refused(fixture("initializer","super(b);","{ held = null; }"))
        refused(fixture("consumer","super(b);",call = "Block result = GameRegistry.registerBlock(b, Cargo.class, name);"))
    }
}
