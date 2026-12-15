package com.modporter.rules.forge1182to1192

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ForgeFreshLocalModelDataTest {
    @TempDir
    lateinit var root: Path

    private val file = "src/main/java/orchard/LayerShade.java"
    private val original = """
        package orchard;

        import net.minecraftforge.client.model.data.ModelDataMap;
        import net.minecraftforge.client.model.data.ModelProperty;

        public final class LayerShade {
            public static int shade(int seed) {
                final ModelProperty<Integer> explicit = new ModelProperty<>();
                final ModelProperty<Integer> nullable = new ModelProperty<>();
                final ModelProperty<Integer> missing = new ModelProperty<>();
                final ModelDataMap data = new ModelDataMap.Builder()
                    .withInitial(explicit, seed + 1)
                    .withInitial(nullable, null)
                    .withInitial(explicit, seed - 1)
                    .build();
                if (!data.hasProperty(explicit) || !data.hasProperty(nullable) || data.hasProperty(missing)) {
                    return -1;
                }
                return data.getData(nullable) == null && data.getData(missing) == null ? data.getData(explicit) : -2;
            }
        }
    """.trimIndent() + "\n"

    @Test
    fun ordinaryFreshMapKeepsIdentityPresenceAndLastWriteOrder() {
        val p = put(file, original)
        val options = PipelineOptions(offline = true, resolveDeps = false)
        val a = MigrationEngine.run(root, context(), options, dryRun = true)
        assertEquals(listOf(12, 0, 0), listOf(a.totalChanges, a.totalSkipped, a.totalErrors))
        assertEquals(original, Files.readString(p))
        val b = MigrationEngine.run(root, context(), options, dryRun = false)
        assertEquals(listOf(12, 0, 0), listOf(b.totalChanges, b.totalSkipped, b.totalErrors))
        assertEquals(after(original), Files.readString(p))
    }

    @Test
    fun movesASecondImmutableScalarWithOnlyItsClosedRead() {
        val before = """
            package orchard;
            import net.minecraftforge.client.model.data.ModelDataMap;
            import net.minecraftforge.client.model.data.ModelProperty;
            public final class LayerShade {
                public static String label(String value) {
                    final ModelProperty<String> label = new ModelProperty<String>();
                    final ModelDataMap data = new ModelDataMap.Builder().withInitial(label, value).build();
                    return data.getData(label);
                }
            }
        """.trimIndent() + "\n"
        val p = put(file, before)
        val pass = configured()
        val a = pass.analyze(root)
        assertEquals(5, a.changes.size)
        assertEquals(emptyList(), a.skipped)
        assertEquals(before, Files.readString(p))
        assertEquals(a.changes, pass.apply(root).changes)
        assertEquals(after(before), Files.readString(p))
    }

    @Test
    fun keepsAUserPredicateThatTheOldBuilderDidNotRun() =
        hold(original.replace("explicit = new ModelProperty<>();", "explicit = new ModelProperty<>(value -> value > 0);"))

    @Test
    fun keepsAnOverriddenPropertyPredicate() = hold(original.replace(
        "explicit = new ModelProperty<>();",
        "explicit = new ModelProperty<Integer>() { @Override public boolean test(Integer value) { return false; } };"
    ))

    @Test
    fun keepsAPostBuildMutation() =
        hold(original.replace("        if (!data.hasProperty", "        data.setData(explicit, seed);\n        if (!data.hasProperty"))

    @Test
    fun keepsAnEscapingAlias() = hold(original.replace(
        "        if (!data.hasProperty(explicit)", "        final ModelDataMap alias = data;\n        if (!alias.hasProperty(explicit)"
    ))

    @Test
    fun keepsAnIndependentlyRetainedBuilder() = hold(original
        .replace("final ModelDataMap data = new ModelDataMap.Builder()", "final ModelDataMap.Builder builder = new ModelDataMap.Builder()")
        .replace("            .build();\n", "            ;\n        final ModelDataMap data = builder.build();\n        builder.withInitial(explicit, -99);\n"))

    @Test
    fun keepsAFieldOwnedInsteadOfALocallyOwnedKey() = hold(original.replace(
        "    public static int shade(int seed) {\n        final ModelProperty<Integer> explicit",
        "    private static final ModelProperty<Integer> explicit"
    ).replace("explicit = new ModelProperty<>();\n", "explicit = new ModelProperty<>();\n    public static int shade(int seed) {\n"))

    @Test
    fun keepsAnOwnerAppearingInTheGeneratedTree() {
        val target = "src/generated/java/net/minecraftforge/client/model/data/ModelData.java"
        val handwritten = "package net.minecraftforge.client.model.data;\npublic class ModelData {}\n"
        val f = put(target, handwritten)
        hold(original)
        assertEquals(handwritten, Files.readString(f))
    }

    @Test
    fun keepsAnAuthoredScalarNameInTheSamePackage() {
        val authored = "package orchard;\npublic final class Integer {}\n"
        val f = put("src/main/java/orchard/Integer.java", authored)
        val before = original.replace("int shade(int seed)", "Integer shade(Integer seed)")
            .replace("seed + 1", "seed").replace("seed - 1", "seed")
            .replace("return -1;", "return null;").replace(" : -2;", " : null;")
        hold(before)
        assertEquals(authored, Files.readString(f))
    }

    @Test
    fun keepsAMethodReferenceOnTheOldLocal() =
        hold(original.replace("        if (!data.hasProperty",
            "        java.util.function.Predicate<ModelProperty<?>> has = data::hasProperty;\n        if (!data.hasProperty"))

    @Test
    fun ordinaryRuleDoesNotEnterTypedEvidenceOrSideRoutes() {
        assertNotNull(ForgeFreshLocalModelData.select(context(), ForwardOutput(), claimed = false))
        assertNull(ForgeFreshLocalModelData.select(context(), ForwardOutput(), claimed = true))
        assertNull(ForgeFreshLocalModelData.select(context("1.18.1"), ForwardOutput(), claimed = false))
    }

    private fun after(before: String): String = before.replace("ModelDataMap", "ModelData")
        .replace("new ModelData.Builder()", "ModelData.builder()").replace(".withInitial(", ".with(")
        .replace(".hasProperty(", ".has(").replace(".getData(", ".get(")

    private fun configured() = assertNotNull(ForgeFreshLocalModelData.select(context(), ForwardOutput(), claimed = false))

    private fun hold(before: String) {
        val f = put(file, before)
        val pass = configured()
        val a = pass.analyze(root)
        val b = pass.apply(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.errors)
        assertEquals(listOf("$file: unproved fresh local ModelDataMap custody; model data left unchanged"), a.skipped)
        assertEquals(a.changes, b.changes)
        assertEquals(a.skipped, b.skipped)
        assertEquals(a.errors, b.errors)
        assertEquals(before, Files.readString(f))
    }

    private fun put(path: String, value: String): Path = root.resolve(path).also {
        Files.createDirectories(it.parent)
        Files.writeString(it, value)
    }

    private fun context(version: String = "1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", version), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true,
    )
}
