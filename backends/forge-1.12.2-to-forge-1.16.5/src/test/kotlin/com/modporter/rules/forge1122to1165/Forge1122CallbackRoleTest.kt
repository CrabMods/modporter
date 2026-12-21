package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122CallbackRoleTest {
    @TempDir lateinit var root: Path
    private val file get() = root.resolve("src/main/java/local/Surface.java")
    private val lang get() = root.resolve("src/main/resources/assets/local/lang/en_us.lang")
    private val json get() = lang.resolveSibling("en_us.json")
    private val body = """
        package local;
        import java.util.List;
        import javax.annotation.Nonnull;
        import net.minecraft.entity.EntityLivingBase;
        import net.minecraft.util.EnumHand;
        import net.minecraft.item.ItemStack;
        public interface Surface {
            // EnumHand and EntityLivingBase inside comments are not descriptor slots.
            boolean enabled();
            @Nonnull ItemStack obtain(EntityLivingBase actor, EnumHand first);
            void merge(List<ItemStack> input, @Nonnull EntityLivingBase target);
            Object view(EnumHand second);
        }
    """.trimIndent()
    private fun put(path: Path, source: String) {
        Files.createDirectories(path.parent)
        Files.writeString(path, source)
    }
    private fun declarations() = Forge1122StableProducerPass(Forge1122StableProducerPass.DESCRIPTORS_MODE)
    private fun pass() = Forge1122ProjectResourcesPass.combine(listOf(
        declarations(), Forge1122ProjectLanguagesPass("closed")))

    @BeforeEach fun setup() {
        assumeTrue(listOf(Forge1122StableProducerPass.STABLE, Forge1122StableProducerPass.API_ANNOTATIONS,
            Forge1122StatePropertiesPass.SOURCE_ABI_ENV, Forge1122StockGeometryPass.CLIENT,
            Forge1122StockGeometryPass.SERVER).all { System.getenv(it) != null },
            "Verified native types and parameter annotation required")
        put(file, body)
        put(lang, "local.surface=Layer\n")
    }


    @Test fun listIdentityFlagsAndReturnContractsDoNotBecomeExecutableCode() {
        val preview = pass().analyze(root)
        assertTrue(preview.refusals.isEmpty(), preview.refusals.toString())
        assertEquals(6, preview.changes.count { it.file == file })
        assertEquals(body, Files.readString(file))
        assertFalse(Files.exists(json))
        val result = pass().apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        val expected = body.lines().joinToString("\n") {
            if (it.trim().startsWith("//")) it else it.replace("EnumHand", "Hand")
                .replace("EntityLivingBase", "LivingEntity")
        }
        assertEquals(expected, Files.readString(file))
        assertTrue(Files.exists(json))
        val again = pass().apply(root)
        assertTrue(again.changes.isEmpty() && again.refusals.isEmpty(), again.refusals.toString())
    }

    private fun reject(changed: String) {
        put(file, changed)
        val result = pass().apply(root)
        assertTrue(result.changes.isEmpty() && result.refusals.isNotEmpty(), changed)
        assertEquals(changed, Files.readString(file))
        assertFalse(Files.exists(json))
        assertTrue(Files.exists(lang))
    }

    @Test fun noErasedOrVariantListsEvenWhenTheyRemainJavaCompatible() {
        for (slot in listOf("List", "List<?>", "List<? extends ItemStack>", "List<? super ItemStack>",
            "List<ItemStack[]>", "List<List<ItemStack>>", "List<EnumHand>", "List<EntityLivingBase>",
            "List<Object>", "List<net.minecraft.item.ItemStack>", "List<ItemStack>[]")) {
            reject(body.replace("List<ItemStack>", slot))
        }
        reject(body.replace("java.util.List", "java.util.ArrayList").replace("List<", "ArrayList<"))
    }

    @Test fun rejectBroaderContractsAndNewBodies() {
        for (candidate in listOf(
            body.replace("@Nonnull ItemStack", "@Nonnull Object"),
            body.replace("@Nonnull ItemStack", "@Nonnull(when=javax.annotation.meta.When.MAYBE) ItemStack"),
            body.replace("@Nonnull ItemStack", "@Deprecated ItemStack"),
            body.replace("boolean enabled()", "boolean enabled(long id)"),
            body.replace("boolean enabled()", "int enabled()"),
            body.replace("boolean enabled();", "default boolean enabled() { return false; }"),
            body.replace("List<ItemStack> input", "List<ItemStack> input, Object value"),
            body.replace("Object view", "String view")
        )) reject(candidate)
    }

    @Test fun noImplicitObjectOrLivingTypeAliasesFromSiblings() {
        val alias = file.resolveSibling("Object.java")
        put(alias, "package local; public class Object {}")
        reject(body)
        Files.delete(alias)
        put(file.resolveSibling("LivingEntity.java"), "package local; public class LivingEntity {}")
        reject(body.replace("Object view", "LivingEntity view"))
    }
}
