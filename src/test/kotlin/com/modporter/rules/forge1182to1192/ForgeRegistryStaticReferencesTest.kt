package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.ProjectCopy
import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ForgeRegistryStaticReferencesTest {
    @TempDir lateinit var project: Path
    private val reg = "net.minecraftforge.registries.ForgeRegistries"
    private val rule = "forge-typed-registry-handle-rename"
    private fun engine() = ForgeRegistryFieldRenames().withExplicitImports(ProjectCopy.PortOutput())
    private fun write(source: String, name: String = "scene/Lookups"): Path {
        val file = project.resolve("src/main/java/$name.java")
        Files.createDirectories(file.parent)
        return Files.writeString(file, source)
    }

    private fun pair(a: String = "ENTITIES", b: String = "BLOCK_ENTITIES") = """
        package scene;
        import static $reg.$a;
        import static $reg.$b;
        final class Lookups {
            static final String hint = "ENTITIES";
            // Keep BLOCK_ENTITIES in this comment.
            static Object machines() { return $b; }
            static Object first = $a;
            static Object mobs() { return id($a); }
            static Object id(Object x) { return x; }
        }
    """.trimIndent().replace("\n", "\r\n")

    @Test fun importsAndExpressionReadsChangeAsOneUnitAndStayIdempotent() {
        val p = write(pair())
        val pass = engine()
        val preview = pass.analyze(project)
        assertEquals(listOf(2, 3, 7, 8, 9), preview.changes.map { it.line })
        assertEquals(List(5) { rule }, preview.acceptedMatches)
        assertEquals(pair(), Files.readString(p))
        val applied = pass.apply(project)
        assertEquals(preview.changes, applied.changes)
        assertEquals(preview.acceptedMatches, applied.acceptedMatches)
        assertEquals(pair("ENTITY_TYPES", "BLOCK_ENTITY_TYPES"), Files.readString(p))
        val done = pass.apply(project)
        assertTrue(done.changes.isEmpty() && done.skipped.isEmpty() && done.acceptedMatches.isEmpty())
    }

    private fun hold(source: String, name: String = "scene/Lookups") {
        val p = write(source, name)
        val pass = engine()
        for (result in listOf(pass.analyze(project), pass.apply(project))) {
            assertTrue(result.changes.isEmpty() && result.acceptedMatches.isEmpty())
            assertEquals(1, result.skipped.size)
            assertTrue(result.skipped.single().contains("unproved explicit Forge registry import"))
        }
        assertEquals(source, Files.readString(p))
    }

    @Test fun bindingAndDestinationCollisionsHoldBothImports() {
        for (name in listOf("ENTITIES", "ENTITY_TYPES", "BLOCK_ENTITY_TYPES", "ENTI\u200BTY_TYPES")) {
            hold(pair().replace("Object x", "Object $name").replace("return x;", "return $name;"))
        }
        hold(pair().replace("class Lookups {", "class Lookups { static Object BLOCK_ENTITIES;"))
        hold(pair().replace("class Lookups {", "class Lookups { static class Inner {}"))
        hold(pair().replace("class Lookups", "class Lookups extends Parent"))
        hold(pair().replace("class Lookups", "class Lookups implements Extra"))
        hold(pair().replace("final class", "import static other.More.*;\nfinal class"))
        hold(pair().replace("final class", "import static other.More.ENTITY_TYPES;\nfinal class"))
    }

    @Test fun callersOutsideDirectValueSlotsDoNotAuthorizePartialImports() {
        for (expr in listOf("BLOCK_ENTITIES.getValues()", "BLOCK_ENTITIES::getValues",
                "$reg.BLOCK_ENTITIES", "null", "(BLOCK_ENTITIES)")) {
            hold(pair().replace("return BLOCK_ENTITIES;", "return $expr;"))
        }
        hold(pair().replace("= ENTITIES;", "= new Object() {};"))
    }

    @Test fun sameNameAuthoredRegistryOwnerIsNotAStockImport() {
        val p = project.resolve("src/generated/java/net/minecraftforge/registries/ForgeRegistries.java")
        Files.createDirectories(p.parent)
        Files.writeString(p, "package net.minecraftforge.registries; public class ForgeRegistries {}")
        hold(pair())
    }

    @Test fun limitedRouteAndUnselectedImportsAreNotOptedIn() {
        val p = write(pair())
        val limited = ForgeRegistryFieldRenames(setOf("BLOCK_ENTITIES"))
        assertTrue(limited.apply(project).changes.isEmpty())
        assertTrue(ForgeRegistryFieldRenames().apply(project).changes.isEmpty())
        assertEquals(pair(), Files.readString(p))
        val other = pair().replace(reg, "other.Registry")
        write(other)
        val r = engine().apply(project)
        assertTrue(r.changes.isEmpty() && r.skipped.isEmpty())
        assertEquals(other, Files.readString(p))
    }

    private val lookup = """
        package orchard;
        import static net.minecraftforge.registries.ForgeRegistries.ENTITIES;
        import static net.minecraftforge.registries.ForgeRegistries.BLOCK_ENTITIES;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.entity.EntityType;
        import net.minecraft.world.level.block.entity.BlockEntityType;
        final class RegistryLookup {
            static EntityType<?> entity(ResourceLocation key) {
                return ENTITIES.getValue(key);
            }
            static BlockEntityType<?> blockEntity(ResourceLocation key) {
                return BLOCK_ENTITIES.getValue(key);
            }
        }
    """.trimIndent()

    private val mapped = lookup.replace("BLOCK_ENTITIES", "BLOCK_ENTITY_TYPES").replace("ENTITIES", "ENTITY_TYPES")

    private val presence = """
        package orchard;

        import static net.minecraftforge.registries.ForgeRegistries.ENTITIES;
        import static net.minecraftforge.registries.ForgeRegistries.BLOCK_ENTITIES;
        import net.minecraft.resources.ResourceLocation;

        public final class RegistryPresence {
            public static boolean hasEntity(ResourceLocation key) {
                return ENTITIES.containsKey(key);
            }

            public static boolean hasBlockEntity(ResourceLocation name) {
                return BLOCK_ENTITIES.containsKey(name);
            }
        }
    """.trimIndent() + "\n"
    private val renamedPresence = presence.replace("BLOCK_ENTITIES", "BLOCK_ENTITY_TYPES")
        .replace("ENTITIES", "ENTITY_TYPES")

    private fun route(name: String, before: String, after: String, lines: List<Int>) {
        val file = write(before, "orchard/$name")
        val plan = MigrationRoutes.planner.plan(
            PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2")
        )
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val options = PipelineOptions(offline = true)
        val preview = MigrationEngine.run(project, context, options, dryRun = true)
        assertEquals(before, Files.readString(file))
        val applied = MigrationEngine.run(project, context, options)
        for (run in listOf(preview, applied)) {
            assertEquals(0, run.totalErrors)
            assertEquals(0, run.totalSkipped)
            assertEquals(4, run.totalChanges)
            val handles = run.passResults.single { rule in it.registeredRuleIds }
            assertEquals(List(4) { rule }, handles.acceptedMatches)
            assertEquals(lines, handles.changes.map { it.line })
            assertEquals(listOf("ENTITIES", "BLOCK_ENTITIES", "ENTITIES", "BLOCK_ENTITIES"),
                handles.changes.map { it.before })
        }
        assertEquals(after, Files.readString(file))
        val done = MigrationEngine.run(project, context, options, dryRun = true)
        assertEquals(0, done.totalChanges)
        assertEquals(0, done.totalSkipped)
        assertEquals(0, done.totalErrors)
    }

    @Test fun bothImportedRegistryLookupsStayOnTheirOriginalKeys() =
        route("RegistryLookup", lookup, mapped, listOf(2, 3, 9, 12))

    @Test fun directPresenceChecksKeepTheirOperationsAndArguments() =
        route("RegistryPresence", presence, renamedPresence, listOf(3, 4, 9, 13))

    @Test fun membershipAndValueLookupsCanShareAReceiver() {
        fun plusPresence(text: String, handle: String) = text.substringBeforeLast("}") +
            "    static boolean known(ResourceLocation key) { return $handle.containsKey(key); }\n}"
        val text = plusPresence(lookup, "ENTITIES")
        val file = write(text, "orchard/RegistryLookup")
        val pass = engine()
        val preview = pass.analyze(project)
        assertEquals(text, Files.readString(file))
        assertEquals(preview, pass.apply(project))
        assertEquals(List(5) { rule }, preview.acceptedMatches)
        assertEquals(plusPresence(mapped, "ENTITY_TYPES"), Files.readString(file))
    }

    private fun holdPresence(text: String) = hold(text, "orchard/RegistryPresence")

    @Test fun computedOrIndirectMembershipHoldsTheWholeGroup() {
        val expr = "BLOCK_ENTITIES.containsKey(name)"
        for (other in listOf(
            "BLOCK_ENTITIES.containsKey(java.util.Objects.requireNonNull(name))",
            "BLOCK_ENTITIES.containsKey(null)", "!BLOCK_ENTITIES.containsKey(name)",
            "java.lang.Boolean.valueOf(BLOCK_ENTITIES.containsKey(name))",
            "BLOCK_ENTITIES.getValue(name) != null"
        )) holdPresence(presence.replace(expr, other))
    }

    @Test fun membershipRequiresTheSameKeyOwnerAndUnambiguousHandles() {
        holdPresence(presence.replace("net.minecraft.resources.ResourceLocation", "other.ResourceLocation"))
        holdPresence(presence.replace("class RegistryPresence {", "class RegistryPresence { static Object ENTITY_TYPES;"))
        holdPresence(presence.replace("class RegistryPresence", "class RegistryPresence extends Base"))
        val owner = project.resolve("src/generated/java/claim/ResourceLocation.java")
        Files.createDirectories(owner.parent)
        val source = "package net.minecraft.resources; class ResourceLocation {}"
        Files.writeString(owner, source)
        holdPresence(presence)
        assertEquals(source, Files.readString(owner))
    }

    @Test fun membershipTriviaIsNotRewritten() {
        fun decorated(text: String) = text.replace("ENTITIES.containsKey(", "ENTITIES /* source */ .containsKey(/* key */ ")
            .replace("ENTITY_TYPES.containsKey(", "ENTITY_TYPES /* source */ .containsKey(/* key */ ")
            .replace("public final class", "// ENTITIES.containsKey(name)\npublic final class")
            .replace("\n", "\r\n")
        route("RegistryPresence", decorated(presence), decorated(renamedPresence), listOf(3, 4, 10, 14))
    }

    @Test fun onlyTheReceiverTokenAndItsImportMove() {
        fun decorate(text: String) = text.replace(".getValue(key)", " /* receiver */ .getValue(/* argument */ key)")
            .replace("final class RegistryLookup {",
                "final class RegistryLookup {\n    static final String NOTE = \"ENTITIES.getValue(key)\";")
            .replace("\n", "\r\n")
        val file = write(decorate(lookup))
        val pass = engine()
        val preview = pass.analyze(project)
        assertEquals(List(4) { rule }, preview.acceptedMatches)
        assertEquals(decorate(lookup), Files.readString(file))
        assertEquals(preview, pass.apply(project))
        assertEquals(decorate(mapped), Files.readString(file))
    }

    @Test fun computedKeyHoldsBothReceiverAndImportPairs() =
        hold(lookup.replace("BLOCK_ENTITIES.getValue(key)",
            "BLOCK_ENTITIES.getValue(java.util.Objects.requireNonNull(key))"))

    @Test fun onlyDirectReturnsOfTheParameterAreSelected() {
        hold(lookup.replace("return ENTITIES.getValue(key);",
            "EntityType<?> found = ENTITIES.getValue(key); return found;"))
        hold(lookup.replace("return ENTITIES.getValue(key);",
            "return java.util.Objects.requireNonNull(ENTITIES.getValue(key));"))
        hold(lookup.replace("return ENTITIES.getValue(key);",
            "return ENTITIES.getValues().iterator().next();"))
    }

    @Test fun localKeyTypesAndUnrelatedImportsCannotSupplyTheStockParameter() {
        hold(lookup.replace("net.minecraft.resources.ResourceLocation", "orchard.other.ResourceLocation"))
        hold(lookup.replace("static EntityType<?> entity(",
            "static <ResourceLocation extends net.minecraft.resources.ResourceLocation> EntityType<?> entity("))
        hold(lookup.replace("final class RegistryLookup {", "final class RegistryLookup { static Object ENTITY_TYPES;"))
    }

    @Test fun generatedLocationDeclarationHoldsTheWholeLookupUnit() {
        val owner = project.resolve("src/generated/java/different/ResourceLocation.java")
        Files.createDirectories(owner.parent)
        val declaration = "package net.minecraft.resources; public class ResourceLocation {}"
        Files.writeString(owner, declaration)
        hold(lookup)
        assertEquals(declaration, Files.readString(owner))
    }

    @Test fun restrictedAndAttributedSelectionsDoNotAcquireDirectImports() {
        val profiles = listOf(
            ForgeRegistryFieldRenames(),
            ForgeRegistryFieldRenames(setOf("BLOCK_ENTITIES")),
            ForgeRegistryFieldRenames(ForgeNamedResourceContracts("", registeredEntityNames = true)),
        )
        for ((name, source) in listOf("RegistryLookup" to lookup, "RegistryPresence" to presence)) {
            val file = write(source, "orchard/$name")
            for (pass in profiles) {
                val preview = pass.analyze(project)
                assertEquals(preview, pass.apply(project))
                assertEquals(0, preview.errorCount)
                assertTrue(preview.changes.isEmpty() && preview.skipped.isEmpty() && preview.acceptedMatches.isEmpty())
                assertEquals(source, Files.readString(file))
            }
        }
    }
}
