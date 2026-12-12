package com.modporter.rules.forge189to1122

import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoute
import com.modporter.routes.RouteStatus
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedLayerNamesPassTest {
    @TempDir lateinit var temp: Path
    private val provider = Forge189ToForge1122RulePackProvider()
    private val context = MigrationRoute("test", "forge@1.8.9", "forge@1.12.2",
        listOf("forge189-forge1122"), "", RouteStatus.EXPERIMENTAL).let {
        MigrationContext(it, PlatformProfiles.get(it.source), PlatformProfiles.get(it.target), allowExperimental = true)
    }
    private val profile = ForgeTypedLayerNamesPass.profile

    private fun options(): PipelineOptions {
        val manifest = System.getenv("MODPORTER_FORGE189_LAYER_NAMES_INPUTS")
        assumeTrue(!manifest.isNullOrBlank())
        return PipelineOptions(routeRuleInputs = Path.of(requireNotNull(manifest)),
            validatedRouteRuleInputProfile = profile)
    }
    private fun rule() = provider.create(context, options()).single()
    private val pair = """
        package sample;
        import net.minecraft.client.model.ModelBiped;
        import net.minecraft.client.renderer.entity.RenderLiving;
        import net.minecraft.client.renderer.entity.layers.LayerBipedArmor;
        import net.minecraft.entity.EntityLiving;
        class Fixture {
            Object layer(RenderLiving<EntityLiving> renderer) {
                return new LayerBipedArmor(renderer) {
                    @Override protected void initArmor() {
                        this.field_177189_c = new ModelBiped(0.5F);
                        this.field_177186_d = new ModelBiped(1.0F);
                    }
                };
            }
        }
    """.trimIndent() + "\n"
    private val lighting = """
        package sample;
        import net.minecraft.client.renderer.entity.RenderLiving;
        import net.minecraft.entity.EntityLiving;
        class Light {
            private final RenderLiving<EntityLiving> renderer;
            Light(RenderLiving<EntityLiving> renderer) { this.renderer = renderer; }
            void update(EntityLiving entity, float fraction) {
                this.renderer.func_177105_a(entity, fraction);
            }
        }
    """.trimIndent() + "\n"
    private fun sources(label: String, armor: String = pair, lamp: String = lighting): Path {
        val root = temp.resolve(label)
        val dir = Files.createDirectories(root.resolve("src/main/java/sample"))
        Files.writeString(dir.resolve("Fixture.java"), armor)
        Files.writeString(dir.resolve("Light.java"), lamp)
        return root
    }
    private fun read(root: Path, name: String) = Files.readString(root.resolve("src/main/java/sample/$name.java"))
    private fun held(label: String, armor: String = pair, lamp: String = lighting) {
        val root = sources(label, armor, lamp)
        val result = rule().apply(root)
        assertTrue(result.acceptedMatches.isEmpty() && result.changes.isEmpty() &&
            (result.refusals.isNotEmpty() || result.errors.isNotEmpty()), "$label: $result")
        assertEquals(armor, read(root, "Fixture"))
        assertEquals(lamp, read(root, "Light"))
    }

    @Test fun explicitProfileLeavesDefaultAlone() {
        assertTrue(profile in provider.routeRuleInputProfiles)
        assertFalse(provider.create(context, PipelineOptions()).any { profile in it.registeredRuleIds })
    }

    @Test fun onlyTheResolvedSelectorsChangeAcrossBothUnits() {
        val comment = "// this.field_177186_d must stay in a comment.\r\n"
        val armor = comment + pair.replace("\n", "\r\n")
        val root = sources("positive", armor)
        val plan = rule().analyze(root)
        assertEquals(3, plan.acceptedMatches.size, plan.toString())
        assertEquals(armor, read(root, "Fixture"))
        assertEquals(lighting, read(root, "Light"))
        val result = rule().apply(root)
        assertEquals(3, result.acceptedMatches.size, result.toString())
        assertEquals(2, result.changes.size)
        assertTrue(result.errors.isEmpty() && result.refusals.isEmpty())
        val expected = comment + armor.removePrefix(comment).replace("field_177189_c", "modelLeggings")
            .replace("field_177186_d", "modelArmor")
        assertEquals(expected, read(root, "Fixture"))
        assertEquals(lighting.replace("func_177105_a", "setLightmap"), read(root, "Light"))
        val again = rule().apply(root)
        assertTrue(again.errors.isEmpty() && again.changes.isEmpty() && again.refusals.isEmpty())
        assertEquals(expected, read(root, "Fixture"))
    }

    @Test fun refusePartialPairsAndOtherBodies() {
        held("half", pair.replace("field_177186_d", "modelArmor"))
        held("reversed", pair.replace("177189_c", "other").replace("177186_d", "177189_c").replace("other", "177186_d"))
        held("extra", pair.replace("initArmor() {", "initArmor() { Object another = null;"))
        held("super", pair.replace("this.field_", "super.field_"))
    }

    @Test fun refuseBoundOrAuthoredNames() {
        held("shadow", pair.replace("@Override", "ModelBiped field_177189_c; @Override"))
        held("foreign", lamp = """
            package sample;
            import net.minecraft.entity.EntityLiving;
            class Light {
                static class Author { void setLightmap(EntityLiving e, float f) {} }
                private final Author renderer = new Author();
                void update(EntityLiving e, float f) { this.renderer.func_177105_a(e, f); }
            }
        """.trimIndent())
        held("valid", lamp = """
            package sample;
            class Light {
                private final Light renderer = this;
                void func_177105_a(Object e, float f) {}
                void update(Object e, float f) { this.renderer.func_177105_a(e, f); }
            }
        """.trimIndent())
    }

    @Test fun refuseOpenExpressionsAndBrokenSourceAsABatch() {
        held("argument", lamp = lighting.replace("(entity, fraction)", "(entity, fraction++)"))
        held("mutable", lamp = lighting.replace("private final", "private"))
        held("bad", lamp = lighting.replace("void update", "Missing x; void update"))
        held("escape", pair.replace("177189", "17718\\u0039"))
    }
}
