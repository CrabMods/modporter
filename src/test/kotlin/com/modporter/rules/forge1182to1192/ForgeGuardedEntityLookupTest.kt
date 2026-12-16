package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ForgeGuardedEntityLookupTest {
    @TempDir lateinit var project: Path
    private val base = """
        package orchard;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.entity.EntityType;
        import static net.minecraftforge.registries.ForgeRegistries.ENTITIES;

        public class Lookup {
            public static EntityType<?> find(String name) {
                ResourceLocation id = parse(name);
                return ENTITIES.containsKey(id) ? ENTITIES.getValue(id) : null;
            }
            private static ResourceLocation parse(String name) { return new ResourceLocation(name); }
        }
    """.trimIndent() + "\n"

    private val optional = base
        .replace("import static", "import java.util.*;\nimport static")
        .replace("EntityType<?> find(String name) {", "Optional<EntityType<?>> find(String name) {\n        try {")
        .replace("? ENTITIES.getValue(id) : null;", "? Optional.ofNullable(ENTITIES.getValue(id)) : Optional.empty();\n        } catch (IllegalArgumentException error) { return Optional.empty(); }")

    private fun check(text: String, accept: Boolean, peer: Pair<String, String>? = null) {
        fun write(path: String, body: String): Path {
            val f = project.resolve(path)
            Files.createDirectories(f.parent)
            return Files.writeString(f, body)
        }
        val path = "src/main/java/orchard/Lookup.java"
        val f = write(path, text)
        val extra = peer?.let { write(it.first, it.second) }
        val pass = ForgeRegistryFieldRenames().withOrdinaryImports(ForwardOutput()).withQualifiedRegisters(true)
        val analysis = pass.analyze(project)
        assertEquals(0, analysis.errorCount)
        assertEquals(text, Files.readString(f))
        assertEquals(analysis, pass.apply(project))
        if (accept) {
            assertEquals(List(3) { "ENTITIES" }, analysis.changes.map { it.before })
            assertEquals(List(3) { "ENTITY_TYPES" }, analysis.changes.map { it.after })
            assertEquals(List(3) { "forge-typed-registry-handle-rename" }, analysis.acceptedMatches)
            assertTrue(analysis.skipped.isEmpty())
            assertEquals(text.replace("ENTITIES", "ENTITY_TYPES"), Files.readString(f))
            assertTrue(pass.analyze(project).changes.isEmpty())
        } else {
            assertTrue(analysis.changes.isEmpty() && analysis.acceptedMatches.isEmpty())
            assertEquals(listOf("$path: unproved explicit Forge registry import or value binding"), analysis.skipped)
            assertEquals(text, Files.readString(f))
        }
        if (extra != null) assertEquals(requireNotNull(peer).second, Files.readString(extra))
    }

    @Test fun nullFallbackKeepsTwoShortCircuitedReads() = check(base, true)

    @Test fun optionalFallbackKeepsOriginalTryAndNullableLookup() = check(optional, true)

    @Test fun computedSecondLookupStaysWhole() =
        check(base.replace("getValue(id)", "getValue(parse(name))"), false)

    @Test fun aDifferentFallbackStaysWhole() =
        check(base.replace(" : null;", " : fallback();"), false)

    @Test fun optionalConversionChangeStaysWhole() =
        check(optional.replace("ofNullable", "of"), false)

    @Test fun generatedOptionalShadowStaysWhole() = check(optional, false,
        "src/generated/java/orchard/Optional.java" to "package orchard; public class Optional<T> {}")

    @Test fun anotherHandleReadStaysWhole() =
        check(base.replace("class Lookup {", "class Lookup {\n    static Object also = ENTITIES;"), false)

    @Test fun foreignOnDemandTypeOwnerStaysWhole() =
        check(optional.replace("java.util.*", "foreign.*"), false)
}
