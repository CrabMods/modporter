package com.modporter.rules.forge1182to1192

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
    private fun engine() = ForgeRegistryFieldRenames().withExplicitImports(ForwardOutput())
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

    private val identity = """
        package orchard;

        import static net.minecraftforge.registries.ForgeRegistries.ENTITIES;
        import static net.minecraftforge.registries.ForgeRegistries.BLOCK_ENTITIES;
        import java.util.Optional;
        import net.minecraft.resources.ResourceKey;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.entity.EntityType;
        import net.minecraft.world.level.block.entity.BlockEntityType;

        public final class RegistryIdentity {
            public static ResourceLocation entityName(EntityType<?> entity) {
                return ENTITIES.getKey(entity);
            }

            public static boolean isKnown(BlockEntityType<?> block) {
                return BLOCK_ENTITIES.containsValue(block);
            }

            public static Optional<ResourceKey<BlockEntityType<?>>> blockKey(BlockEntityType<?> type) {
                return BLOCK_ENTITIES.getResourceKey(type);
            }
        }
    """.trimIndent() + "\n"
    private val renamedIdentity = identity.replace("BLOCK_ENTITIES", "BLOCK_ENTITY_TYPES")
        .replace("ENTITIES", "ENTITY_TYPES")

    private fun route(
        name: String, before: String, after: String, lines: List<Int>,
        handlesBefore: List<String> = listOf("ENTITIES", "BLOCK_ENTITIES", "ENTITIES", "BLOCK_ENTITIES"),
    ) {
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
            assertEquals(handlesBefore.size, run.totalChanges)
            val handles = run.passResults.single { rule in it.registeredRuleIds }
            assertEquals(List(handlesBefore.size) { rule }, handles.acceptedMatches)
            assertEquals(lines, handles.changes.map { it.line })
            assertEquals(handlesBefore, handles.changes.map { it.before })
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

    @Test fun reverseReadsPreserveOriginalOperationsAndReturnTypes() =
        route("RegistryIdentity", identity, renamedIdentity, listOf(3, 4, 13, 17, 21),
            listOf("ENTITIES", "BLOCK_ENTITIES", "ENTITIES", "BLOCK_ENTITIES", "BLOCK_ENTITIES"))

    @Test fun eitherRegistrySupportsEachValueOperation() {
        fun reverse(entity: String, block: String) = """
            package orchard;
            import static $reg.$entity;
            import static $reg.$block;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.level.block.entity.BlockEntityType;
            final class RegistryIdentity {
                static Object blockName(BlockEntityType<?> b) { return $block.getKey(b); }
                static boolean hasEntity(EntityType<?> e) { return $entity.containsValue(e); }
                static Object entityKey(EntityType<?> e) { return $entity.getResourceKey(e); }
            }
        """.trimIndent()
        route("RegistryIdentity", reverse("ENTITIES", "BLOCK_ENTITIES"), reverse("ENTITY_TYPES", "BLOCK_ENTITY_TYPES"),
            listOf(2, 3, 7, 8, 9), listOf("ENTITIES", "BLOCK_ENTITIES", "BLOCK_ENTITIES", "ENTITIES", "ENTITIES"))
    }

    private fun holdIdentity(text: String) = hold(text, "orchard/RegistryIdentity")

    @Test fun onlyStockWildcardValueTypesForThatHandleAreSelected() {
        for (arg in listOf("EntityType", "EntityType<? extends net.minecraft.world.entity.Entity>",
                "BlockEntityType<?>", "EntityType<?>...", "Object")) {
            holdIdentity(identity.replace("EntityType<?> entity", "$arg entity"))
        }
        holdIdentity(identity.replace("boolean isKnown(BlockEntityType<?>", "boolean isKnown(EntityType<?>"))
        holdIdentity(identity.replace("net.minecraft.world.entity.EntityType", "other.EntityType"))
        holdIdentity(identity.replace("class RegistryIdentity {", "class RegistryIdentity<EntityType> {"))
        holdIdentity(identity.replace("static boolean isKnown", "static <BlockEntityType> boolean isKnown"))
    }

    @Test fun reverseLookupsDoNotAuthorizeWrappingOrComputingAnyArgument() {
        val expr = "BLOCK_ENTITIES.getResourceKey(type)"
        for (other in listOf("BLOCK_ENTITIES.getResourceKey(java.util.Objects.requireNonNull(type))",
                "BLOCK_ENTITIES.getResourceKey(null)",
                "java.util.Objects.requireNonNull(BLOCK_ENTITIES.getResourceKey(type))")) {
            holdIdentity(identity.replace(expr, other))
        }
        holdIdentity(identity.replace("return ENTITIES.getKey(entity);",
            "ResourceLocation name = ENTITIES.getKey(entity); return name;"))
        holdIdentity(identity.replace("return BLOCK_ENTITIES.containsValue(block);",
            "return !BLOCK_ENTITIES.containsValue(block);"))
    }

    @Test fun generatedValueTypePreservesOtherReverseImportsToo() {
        val owner = project.resolve("src/generated/java/claim/BlockEntityType.java")
        Files.createDirectories(owner.parent)
        val source = "package net.minecraft.world.level.block.entity; public class BlockEntityType<T> {}"
        Files.writeString(owner, source)
        holdIdentity(identity)
        assertEquals(source, Files.readString(owner))
    }

    @Test fun onlyTheNamedReverseHandleMovesAcrossTrivia() {
        fun decorated(text: String) = text.replace(".getKey(entity)", " /* owner */ .getKey(/* keep */ entity)")
            .replace("public final class", "// ENTITIES.getKey(entity)\npublic final class")
            .replace("\n", "\r\n")
        route("RegistryIdentity", decorated(identity), decorated(renamedIdentity), listOf(3, 4, 14, 18, 22),
            listOf("ENTITIES", "BLOCK_ENTITIES", "ENTITIES", "BLOCK_ENTITIES", "BLOCK_ENTITIES"))
    }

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

    private val views = """
        package orchard;

        import static net.minecraftforge.registries.ForgeRegistries.ENTITIES;
        import static net.minecraftforge.registries.ForgeRegistries.BLOCK_ENTITIES;
        import java.util.Collection;
        import java.util.Map;
        import java.util.Set;
        import net.minecraft.resources.ResourceKey;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.entity.EntityType;
        import net.minecraft.world.level.block.entity.BlockEntityType;

        public final class RegistryViews {
            public static Set<ResourceLocation> entityNames() {
                return ENTITIES.getKeys();
            }

            public static Set<ResourceLocation> blockNames() {
                return BLOCK_ENTITIES.getKeys();
            }

            public static Collection<EntityType<?>> entities() {
                return ENTITIES.getValues();
            }

            public static Collection<BlockEntityType<?>> blocks() {
                return BLOCK_ENTITIES.getValues();
            }

            public static Set<Map.Entry<ResourceKey<EntityType<?>>, EntityType<?>>> entityEntries() {
                return ENTITIES.getEntries();
            }

            public static Set<Map.Entry<ResourceKey<BlockEntityType<?>>, BlockEntityType<?>>> blockEntries() {
                return BLOCK_ENTITIES.getEntries();
            }
        }
    """.trimIndent() + "\n"

    private fun viewRoute(text: String) {
        val after = text.replace("BLOCK_ENTITIES", "BLOCK_ENTITY_TYPES").replace("ENTITIES", "ENTITY_TYPES")
        route("RegistryViews", text, after, listOf(3, 4, 15, 19, 23, 27, 31, 35),
            List(8) { if (it % 2 == 0) "ENTITIES" else "BLOCK_ENTITIES" })
    }

    private fun holdViews(text: String) = hold(text, "orchard/RegistryViews")

    @Test fun bothHandlesRetainTheirOwnKeyValueAndEntryViews() = viewRoute(views)

    @Test fun singleImportedEntryAndTriviaDoNotChangeTheExpressions() {
        val text = views.replace("Map.Entry<", "Entry<")
            .replace("import java.util.Map;", "import java.util.Map.Entry;")
            .replace("return ENTITIES.", "return ENTITIES /* receiver */ .")
            .replace("getEntries();", "getEntries(/* preserve */);")
        viewRoute(text.replace("\n", "\r\n"))
    }

    @Test fun aCopyChainOrExtraStatementHoldsBothImports() {
        for (expression in listOf("java.util.List.copyOf(BLOCK_ENTITIES.getValues())",
            "BLOCK_ENTITIES.getValues().stream().toList()", "BLOCK_ENTITIES.getValues(1)",
            "BLOCK_ENTITIES.<Object>getValues()", "BLOCK_ENTITIES.asCollection()")) {
            holdViews(views.replace("BLOCK_ENTITIES.getValues()", expression))
        }
        holdViews(views.replace("return ENTITIES.getKeys();", "int n = 0; return ENTITIES.getKeys();"))
        holdViews(views.replace("entityNames()", "entityNames(int unused)"))
    }

    @Test fun entryKeysAndValuesMustMatchThisRegistryWithoutErasure() {
        for (replacement in listOf(
            "EntityType<?>", "ResourceKey<BlockEntityType<?>>", "ResourceKey", "ResourceKey<EntityType>",
            "ResourceKey<EntityType<? extends Object>>"
        )) holdViews(views.replace("ResourceKey<EntityType<?>>", replacement))
        holdViews(views.replace(">>, EntityType<?>>>", ">>, BlockEntityType<?>>>"))
        holdViews(views.replace("Set<ResourceLocation>", "Set<?>"))
        holdViews(views.replace("Collection<EntityType<?>>", "Collection"))
        holdViews(views.replace("Collection<BlockEntityType<?>>", "Object"))
        holdViews(views.replace("Collection<BlockEntityType<?>>", "Collection<? extends BlockEntityType<?>>"))
    }

    @Test fun anUnrelatedContainerOrPayloadCannotDescribeTheRegistryView() {
        for (type in listOf("java.util.Set", "java.util.Collection", "java.util.Map",
            "net.minecraft.resources.ResourceKey", "net.minecraft.resources.ResourceLocation",
            "net.minecraft.world.entity.EntityType", "net.minecraft.world.level.block.entity.BlockEntityType")) {
            holdViews(views.replace("import $type;", "import local.${type.substringAfterLast('.')};"))
        }
        holdViews(views.replace("class RegistryViews", "class RegistryViews<Set>"))
        holdViews(views.replace("static Set<ResourceLocation> entityNames", "static <Set> Set<ResourceLocation> entityNames"))
        holdViews(views.replace("Map.Entry<", "Entry<").replace("import java.util.Map;", "import local.Entry;"))
        holdViews(views.replace("static Set<ResourceLocation> entityNames", "static Set<ResourceLocation> ENTITY_TYPES"))
    }

    @Test fun generatedRegistryOrPayloadOwnersKeepTheWholeUnit() {
        val owner = project.resolve("src/generated/java/mapped/Owner.java")
        Files.createDirectories(owner.parent)
        for (declaration in listOf(
            "package net.minecraftforge.registries; interface IForgeRegistry<T> {}",
            "package net.minecraft.world.entity; class EntityType<T> {}",
            "package net.minecraft.world.level.block.entity; class BlockEntityType<T> {}",
            "package net.minecraft.resources; class ResourceKey<T> {}"
        )) {
            Files.writeString(owner, declaration)
            holdViews(views)
            assertEquals(declaration, Files.readString(owner))
        }
    }

    private val holders = """
        package orchard;

        import static net.minecraftforge.registries.ForgeRegistries.ENTITIES;
        import static net.minecraftforge.registries.ForgeRegistries.BLOCK_ENTITIES;
        import java.util.Optional;
        import net.minecraft.core.Holder;
        import net.minecraft.resources.ResourceKey;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.entity.EntityType;
        import net.minecraft.world.level.block.entity.BlockEntityType;

        public final class RegistryHolders {
            public static Optional<Holder<EntityType<?>>> entityAt(ResourceLocation name) {
                return ENTITIES.getHolder(name);
            }

            public static Optional<Holder<BlockEntityType<?>>> blockAt(ResourceLocation name) {
                return BLOCK_ENTITIES.getHolder(name);
            }

            public static Optional<Holder<EntityType<?>>> entityKey(ResourceKey<EntityType<?>> key) {
                return ENTITIES.getHolder(key);
            }

            public static Optional<Holder<BlockEntityType<?>>> blockKey(ResourceKey<BlockEntityType<?>> key) {
                return BLOCK_ENTITIES.getHolder(key);
            }

            public static Optional<Holder<EntityType<?>>> entityValue(EntityType<?> value) {
                return ENTITIES.getHolder(value);
            }

            public static Optional<Holder<BlockEntityType<?>>> blockValue(BlockEntityType<?> value) {
                return BLOCK_ENTITIES.getHolder(value);
            }
        }
    """.trimIndent() + "\n"

    private fun holderRoute(text: String) {
        val after = text.replace("BLOCK_ENTITIES", "BLOCK_ENTITY_TYPES").replace("ENTITIES", "ENTITY_TYPES")
        route("RegistryHolders", text, after, listOf(3, 4, 14, 18, 22, 26, 30, 34),
            List(8) { if (it % 2 == 0) "ENTITIES" else "BLOCK_ENTITIES" })
    }

    private fun holdHolders(text: String) = hold(text, "orchard/RegistryHolders")

    @Test fun nativeOptionalHoldersKeepTheirNameKeyAndValueOverloads() = holderRoute(holders)

    @Test fun holderLookupKeepsArgumentNamesTriviaAndLineEndings() {
        val text = holders.replace(" name)", " address)").replace("(name)", "(/* name */ address)")
            .replace(".getHolder(key)", " /* receiver */ .getHolder(key)")
        holderRoute(text.replace("\n", "\r\n"))
    }

    @Test fun indirectOrChainedHolderReadsKeepBothImportsIntact() {
        for (replacement in listOf(
            "BLOCK_ENTITIES.getHolder(java.util.Objects.requireNonNull(name))",
            "BLOCK_ENTITIES.getHolder(name).map(h -> h)", "BLOCK_ENTITIES.getHolder(null)",
            "BLOCK_ENTITIES.getHolder()", "BLOCK_ENTITIES.getHolder(name, name)",
            "BLOCK_ENTITIES.<Object>getHolder(name)", "BLOCK_ENTITIES.getDelegate(name)"
        )) holdHolders(holders.replace("BLOCK_ENTITIES.getHolder(name)", replacement))
        holdHolders(holders.replace("blockAt(ResourceLocation name)", "blockAt(ResourceLocation... name)"))
        holdHolders(holders.replace("entityValue(EntityType<?> value)", "entityValue(EntityType<?> value, int n)"))
        holdHolders(holders.replace("return ENTITIES.getHolder(value);", "log(); return ENTITIES.getHolder(value);"))
    }

    @Test fun inputsMustIdentifyTheOriginalHolderOverloadWithoutGuessing() {
        for (type in listOf("Object", "EntityType", "EntityType<? extends Object>", "BlockEntityType<?>")) {
            holdHolders(holders.replace("entityValue(EntityType<?> value)", "entityValue($type value)"))
        }
        for (type in listOf("ResourceKey", "ResourceKey<?>", "ResourceKey<BlockEntityType<?>>",
            "ResourceKey<EntityType>", "ResourceKey<EntityType<? super Object>>")) {
            holdHolders(holders.replace("entityKey(ResourceKey<EntityType<?>> key)", "entityKey($type key)"))
        }
    }

    @Test fun aBareMismatchedOrRawReturnCannotDescribeAnOptionalHolder() {
        for (type in listOf("Optional", "Holder<EntityType<?>>", "Optional<EntityType<?>>", "Optional<Holder>",
            "Optional<Holder<?>>", "Optional<Holder<BlockEntityType<?>>>", "Optional<Holder<EntityType>>",
            "Optional<Holder<EntityType<? extends Object>>>")) {
            holdHolders(holders.replace("Optional<Holder<EntityType<?>>> entityAt", "$type entityAt"))
        }
    }

    @Test fun projectTypesCannotStandInForTheHolderContract() {
        for (type in listOf("java.util.Optional", "net.minecraft.core.Holder",
            "net.minecraft.resources.ResourceKey", "net.minecraft.resources.ResourceLocation",
            "net.minecraft.world.entity.EntityType", "net.minecraft.world.level.block.entity.BlockEntityType")) {
            holdHolders(holders.replace("import $type;", "import local.${type.substringAfterLast('.')};"))
        }
        holdHolders(holders.replace("class RegistryHolders", "class RegistryHolders<Holder>"))
        holdHolders(holders.replace("static Optional<", "static <ResourceKey> Optional<"))
    }

    @Test fun aGeneratedOwnerAlsoHoldsAllTheDirectLookups() {
        val owner = project.resolve("src/generated/java/mapped/Owner.java")
        Files.createDirectories(owner.parent)
        for (declaration in listOf(
            "package net.minecraftforge.registries; interface IForgeRegistry<T> {}",
            "package net.minecraft.core; interface Holder<T> {}",
            "package net.minecraft.resources; class ResourceKey<T> {}",
            "package net.minecraft.world.entity; class EntityType<T> {}"
        )) {
            Files.writeString(owner, declaration)
            holdHolders(holders)
            assertEquals(declaration, Files.readString(owner))
        }
    }

    private val metadata = """
        package orchard;

        import static net.minecraftforge.registries.ForgeRegistries.ENTITIES;
        import static net.minecraftforge.registries.ForgeRegistries.BLOCK_ENTITIES;
        import net.minecraft.core.Registry;
        import net.minecraft.resources.ResourceKey;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.entity.EntityType;
        import net.minecraft.world.level.block.entity.BlockEntityType;

        public final class RegistryInfo {
            public static ResourceKey<Registry<EntityType<?>>> entityKey() {
                return ENTITIES.getRegistryKey();
            }

            public static ResourceKey<Registry<BlockEntityType<?>>> blockKey() {
                return BLOCK_ENTITIES.getRegistryKey();
            }

            public static ResourceLocation entityName() {
                return ENTITIES.getRegistryName();
            }

            public static ResourceLocation blockName() {
                return BLOCK_ENTITIES.getRegistryName();
            }

            public static ResourceLocation entityDefault() {
                return ENTITIES.getDefaultKey();
            }

            public static ResourceLocation blockDefault() {
                return BLOCK_ENTITIES.getDefaultKey();
            }

            public static boolean noEntities() {
                return ENTITIES.isEmpty();
            }

            public static boolean noBlockEntities() {
                return BLOCK_ENTITIES.isEmpty();
            }
        }
    """.trimIndent() + "\n"

    private fun metadataRoute(text: String) {
        val after = text.replace("BLOCK_ENTITIES", "BLOCK_ENTITY_TYPES").replace("ENTITIES", "ENTITY_TYPES")
        route("RegistryInfo", text, after, listOf(3, 4, 13, 17, 21, 25, 29, 33, 37, 41),
            List(10) { if (it % 2 == 0) "ENTITIES" else "BLOCK_ENTITIES" })
    }

    private fun holdMetadata(text: String) = hold(text, "orchard/RegistryInfo")

    @Test fun registryKeyNameDefaultAndEmptyRemainIndependentReads() = metadataRoute(metadata)

    @Test fun metadataCallsDoNotCreateImplicitFallbacksOrReformatTrivia() {
        metadataRoute(metadata.replace(".getDefaultKey()", " /* native */ .getDefaultKey(/* nullable */)")
            .replace(".isEmpty()", ".isEmpty( /* native */ )").replace("\n", "\r\n"))
    }

    @Test fun wrappingTheNullableDefaultHoldsTheWholeUnit() {
        holdMetadata(metadata.replace("ResourceLocation blockDefault()", "java.util.Optional<ResourceLocation> blockDefault()")
            .replace("return BLOCK_ENTITIES.getDefaultKey();", "return java.util.Optional.ofNullable(BLOCK_ENTITIES.getDefaultKey());"))
        holdMetadata(metadata.replace("ENTITIES.getRegistryName();", "ENTITIES.getRegistryKey().location();"))
        holdMetadata(metadata.replace("return ENTITIES.isEmpty();", "return !ENTITIES.isEmpty();"))
        holdMetadata(metadata.replace("return ENTITIES.getDefaultKey();", "mark(); return ENTITIES.getDefaultKey();"))
    }

    @Test fun nativeMetadataHasExactResultTypesAndNoArguments() {
        for (type in listOf("Registry<EntityType<?>>", "ResourceKey<EntityType<?>>", "ResourceKey",
            "ResourceKey<Registry>", "ResourceKey<Registry<BlockEntityType<?>>>", "ResourceKey<Registry<?>>")) {
            holdMetadata(metadata.replace("ResourceKey<Registry<EntityType<?>>> entityKey", "$type entityKey"))
        }
        holdMetadata(metadata.replace("boolean noEntities()", "Boolean noEntities()"))
        holdMetadata(metadata.replace("ResourceLocation entityName()", "Object entityName()"))
        holdMetadata(metadata.replace("ResourceLocation blockDefault()", "Object blockDefault()"))
        holdMetadata(metadata.replace("entityName()", "entityName(int ignored)"))
        holdMetadata(metadata.replace("ENTITIES.getRegistryName()", "ENTITIES.getRegistryName(null)"))
        holdMetadata(metadata.replace("ENTITIES.getRegistryKey()", "ENTITIES.getRegistrySuperType()"))
    }

    @Test fun metadataReliesOnTheOriginalTypesNotJustTheirSimpleNames() {
        for (type in listOf("net.minecraft.core.Registry", "net.minecraft.resources.ResourceLocation",
            "net.minecraft.resources.ResourceKey", "net.minecraft.world.entity.EntityType",
            "net.minecraft.world.level.block.entity.BlockEntityType")) {
            holdMetadata(metadata.replace("import $type;", "import local.${type.substringAfterLast('.')};"))
        }
        holdMetadata(metadata.replace("class RegistryInfo", "class RegistryInfo<Registry>"))
        holdMetadata(metadata.replace("static ResourceLocation entityName", "static <T> ResourceLocation entityName"))
    }

    @Test fun generatedOwnersCannotSupplyMetadataContracts() {
        val owner = project.resolve("src/generated/java/mapped/Owner.java")
        Files.createDirectories(owner.parent)
        for (declaration in listOf(
            "package net.minecraftforge.registries; interface IForgeRegistry<T> {}",
            "package net.minecraft.core; class Registry<T> {}",
            "package net.minecraft.resources; class ResourceLocation {}"
        )) {
            Files.writeString(owner, declaration)
            holdMetadata(metadata)
            assertEquals(declaration, Files.readString(owner))
        }
    }

    private val codecFields = """
        package orchard;

        import static net.minecraftforge.registries.ForgeRegistries.ENTITIES;
        import static net.minecraftforge.registries.ForgeRegistries.BLOCK_ENTITIES;
        import com.mojang.serialization.Codec;
        import net.minecraft.world.entity.EntityType;
        import net.minecraft.world.level.block.entity.BlockEntityType;

        public final class RegistryCodecs {
            public static final Codec<EntityType<?>> ENTITY_CODEC = ENTITIES.getCodec();
            public static final Codec<BlockEntityType<?>> BLOCK_CODEC = BLOCK_ENTITIES.getCodec();
        }
    """.trimIndent() + "\n"

    private fun codecRoute(text: String) {
        val after = text.replace("BLOCK_ENTITIES", "BLOCK_ENTITY_TYPES").replace("ENTITIES", "ENTITY_TYPES")
        route("RegistryCodecs", text, after, listOf(3, 4, 10, 11))
    }

    private fun holdCodec(text: String) = hold(text, "orchard/RegistryCodecs")

    @Test fun staticFinalRegistryCodecsKeepTheirNativeInitializers() = codecRoute(codecFields)

    @Test fun surroundingInitializersAndTriviaRemainInOrder() {
        val ordered = codecFields
            .replace("class RegistryCodecs {", "class RegistryCodecs { static int step; static { step++; }")
            .replace("ENTITIES.getCodec();\n    public", "ENTITIES /* first */ .getCodec(); static { step++; }\n    public")
            .replace("BLOCK_ENTITIES.getCodec();", "BLOCK_ENTITIES.getCodec(/* second */); static { step++; }")
        codecRoute(ordered.replace("\n", "\r\n"))
    }

    @Test fun computedOrDecoratedCodecInitializersHoldAllImports() {
        for (expression in listOf(
            "java.util.Objects.requireNonNull(BLOCK_ENTITIES.getCodec())",
            "BLOCK_ENTITIES.getCodec().stable()",
            "BLOCK_ENTITIES.getCodec(0)", "BLOCK_ENTITIES.<Object>getCodec()",
            "BLOCK_ENTITIES.getRegistryKey()", "BLOCK_ENTITIES.tags()"
        )) holdCodec(codecFields.replace("BLOCK_ENTITIES.getCodec()", expression))
    }

    @Test fun codecStorageMustBeASingleStaticFinalField() {
        val first = "public static final Codec<EntityType<?>> ENTITY_CODEC = ENTITIES.getCodec();"
        for (replacement in listOf(
            first.replace("static ", ""), first.replace("final ", ""), "@Deprecated $first",
            first.replace(";", ", SECOND = ENTITY_CODEC;"),
            "static Codec<EntityType<?>> lookup() { return ENTITIES.getCodec(); }",
            "static void store() { final Codec<EntityType<?>> local = ENTITIES.getCodec(); }"
        )) holdCodec(codecFields.replace(first, replacement))
    }

    @Test fun exactCodecAndPayloadTypeArgumentsMatter() {
        for (type in listOf("Codec", "Codec<?>", "Codec<BlockEntityType<?>>", "Codec<EntityType>",
            "Codec<EntityType<? extends Object>>", "Codec<? extends EntityType<?>>", "Object")) {
            holdCodec(codecFields.replace("Codec<EntityType<?>> ENTITY_CODEC", "$type ENTITY_CODEC"))
        }
        holdCodec(codecFields.replace("class RegistryCodecs", "class RegistryCodecs<Codec>"))
        for (type in listOf("com.mojang.serialization.Codec", "net.minecraft.world.entity.EntityType",
            "net.minecraft.world.level.block.entity.BlockEntityType")) {
            holdCodec(codecFields.replace("import $type;", "import local.${type.substringAfterLast('.')};"))
        }
    }

    @Test fun generatedCodecOrRegistryDeclarationsAreNotPlatformTypes() {
        val owner = project.resolve("src/generated/java/mapped/Owner.java")
        Files.createDirectories(owner.parent)
        for (declaration in listOf(
            "package com.mojang.serialization; interface Codec<T> {}",
            "package net.minecraftforge.registries; interface IForgeRegistry<T> {}",
            "package net.minecraft.world.level.block.entity; class BlockEntityType<T> {}"
        )) {
            Files.writeString(owner, declaration)
            holdCodec(codecFields)
            assertEquals(declaration, Files.readString(owner))
        }
    }

    @Test fun anUnrelatedCodecTypeDoesNotOwnTheExplicitImport() {
        val declaration = "package orchard.local; interface Codec<T> {}"
        val local = write(declaration, "orchard/local/Codec")
        codecRoute(codecFields)
        assertEquals(declaration, Files.readString(local))
    }

    private val importedEntries = """
        package orchard;

        import static net.minecraftforge.registries.ForgeRegistries.*;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.entity.EntityType;
        import net.minecraft.world.level.block.entity.BlockEntityType;

        public final class RegistryEntries {
            public static EntityType<?> entity(ResourceLocation key) {
                return ENTITIES.getValue(key);
            }

            public static BlockEntityType<?> block(ResourceLocation key) {
                return BLOCK_ENTITIES.getValue(key);
            }
        }
    """.trimIndent() + "\n"

    private fun entriesRoute(text: String) {
        val after = text.replace("BLOCK_ENTITIES.getValue", "BLOCK_ENTITY_TYPES.getValue")
            .replace("ENTITIES.getValue", "ENTITY_TYPES.getValue")
        route("RegistryEntries", text, after, listOf(10, 14), listOf("ENTITIES", "BLOCK_ENTITIES"))
    }

    private fun holdEntries(source: String) {
        val file = write(source, "orchard/RegistryEntries")
        val pass = ForgeRegistryFieldRenames().withOrdinaryImports(ForwardOutput())
        val preview = pass.analyze(project)
        assertEquals(preview, pass.apply(project))
        assertEquals(0, preview.errorCount)
        assertTrue(preview.changes.isEmpty() && preview.acceptedMatches.isEmpty())
        assertEquals(listOf("src/main/java/orchard/RegistryEntries.java: unproved on-demand Forge registry receiver group"),
            preview.skipped)
        assertEquals(source, Files.readString(file))
    }

    @Test fun unambiguousOnDemandLookupPreservesTheStaticImport() = entriesRoute(importedEntries)

    @Test fun aStaticStarIsNotAReplacementSite() {
        val text = importedEntries.replace("ForgeRegistries.*;", "ForgeRegistries.*; // ENTITIES and BLOCK_ENTITIES")
            .replace("ResourceLocation key)", "ResourceLocation id)")
            .replace("getValue(key)", "getValue( /* preserve */ id)")
        entriesRoute(text.replace("\n", "\r\n"))
    }

    @Test fun anExtraImportOrAnInheritedMemberNeedsSeparateBindingEvidence() {
        for (extra in listOf("import static custom.Values.ENTITY_TYPES;", "import static other.Values.*;",
            "import static custom.Values.ENTITIES;", "import java.util.*;", "import static $reg.Keys.*;")) {
            holdEntries(importedEntries.replace("public final class", "$extra\npublic final class"))
        }
        holdEntries(importedEntries.replace("class RegistryEntries", "class RegistryEntries extends Base"))
        holdEntries(importedEntries.replace("class RegistryEntries", "class RegistryEntries implements Contract"))
        holdEntries(importedEntries.replace("class RegistryEntries", "class RegistryEntries<T>"))
    }

    @Test fun rejectCompetitionForAnyOldOrNewOnDemandName() {
        for (id in listOf("ENTITIES", "BLOCK_ENTITIES", "ENTITY_TYPES", "BLOCK_ENTITY_TYPES")) {
            holdEntries(importedEntries.replace("class RegistryEntries {", "class RegistryEntries { static Object $id;"))
            holdEntries(importedEntries.replace("ResourceLocation key", "ResourceLocation $id")
                .replace("getValue(key)", "getValue($id)"))
        }
    }

    @Test fun everyMemberMustBeAStandaloneLookupOfTheExpectedType() {
        holdEntries(importedEntries.replace("BLOCK_ENTITIES.getValue(key)",
            "BLOCK_ENTITIES.getValue(java.util.Objects.requireNonNull(key))"))
        holdEntries(importedEntries.replace("class RegistryEntries {", "class RegistryEntries { static int marker;"))
        holdEntries(importedEntries.replace("class RegistryEntries {", "class RegistryEntries { static void setup() {}"))
        holdEntries(importedEntries.replace("static EntityType<?> entity", "static Object entity"))
        holdEntries(importedEntries.replace("static EntityType<?> entity", "EntityType<?> entity"))
        holdEntries(importedEntries.replace("static BlockEntityType<?> block", "static EntityType<?> block"))
        holdEntries(importedEntries.replace("net.minecraft.resources.ResourceLocation;", "custom.ResourceLocation;"))
        holdEntries(importedEntries.replace("net.minecraft.world.entity.EntityType;", "custom.EntityType;"))
    }

    @Test fun generatedOwnersCannotAuthorizeAStar() {
        val owner = project.resolve("src/generated/java/mapped/Owner.java")
        Files.createDirectories(owner.parent)
        for (declaration in listOf(
            "package net.minecraftforge.registries; class ForgeRegistries {}",
            "package net.minecraftforge.registries; interface IForgeRegistry<T> {}",
            "package net.minecraft.world.entity; class EntityType<T> {}",
            "package net.minecraft.resources; class ResourceLocation {}"
        )) {
            Files.writeString(owner, declaration)
            holdEntries(importedEntries)
            assertEquals(declaration, Files.readString(owner))
        }
    }

    @Test fun unrelatedAndUnselectedStarsDoNotCreateAProposal() {
        val source = importedEntries.replace("return ENTITIES.getValue(key);", "return null; // ENTITIES")
            .replace("return BLOCK_ENTITIES.getValue(key);", "return null; // BLOCK_ENTITIES")
        for ((pass, text) in listOf(
            engine() to importedEntries,
            ForgeRegistryFieldRenames().withOrdinaryImports(ForwardOutput()) to source,
            ForgeRegistryFieldRenames().withOrdinaryImports(ForwardOutput()) to
                importedEntries.replace("import static $reg.*;", "import static other.More.*;")
        )) {
            val file = write(text, "orchard/RegistryEntries")
            val preview = pass.analyze(project)
            assertEquals(preview, pass.apply(project))
            assertEquals(0, preview.errorCount)
            assertTrue(preview.changes.isEmpty() && preview.skipped.isEmpty() && preview.acceptedMatches.isEmpty())
            assertEquals(text, Files.readString(file))
        }
    }

    private val deferredTypes = """
        package orchard;

        import static net.minecraftforge.registries.ForgeRegistries.*;
        import net.minecraft.world.entity.EntityType;
        import net.minecraft.world.level.block.entity.BlockEntityType;
        import net.minecraftforge.registries.DeferredRegister;

        public final class DeferredTypes {
            private static final String MOD_ID = "orchard";
            public static final DeferredRegister<EntityType<?>> CREATURES =
                DeferredRegister.create(ENTITIES, MOD_ID);
            public static final DeferredRegister<BlockEntityType<?>> MACHINES =
                DeferredRegister.create(BLOCK_ENTITIES, MOD_ID);
        }
    """.trimIndent() + "\n"

    private fun deferredRoute(text: String, lines: List<Int>) {
        val after = text.replace("create(ENTITIES,", "create(ENTITY_TYPES,")
            .replace("create(BLOCK_ENTITIES,", "create(BLOCK_ENTITY_TYPES,")
        route("DeferredTypes", text, after, lines, listOf("ENTITIES", "BLOCK_ENTITIES"))
    }

    private fun holdDeferred(text: String) {
        val file = write(text, "orchard/DeferredTypes")
        val pass = ForgeRegistryFieldRenames().withOrdinaryImports(ForwardOutput())
        val result = pass.analyze(project)
        assertEquals(result, pass.apply(project))
        assertEquals(0, result.errorCount)
        assertTrue(result.changes.isEmpty() && result.acceptedMatches.isEmpty())
        assertEquals(listOf("src/main/java/orchard/DeferredTypes.java: unproved on-demand Forge registry receiver group"),
            result.skipped)
        assertEquals(text, Files.readString(file))
    }

    @Test fun deferredFieldsKeepTheirFactoryAndModIdInOrder() =
        deferredRoute(deferredTypes, listOf(11, 13))

    @Test fun literalNamespacesAndCommentsRemainUntouched() {
        val text = deferredTypes.replace("    private static final String MOD_ID = \"orchard\";\n", "")
            .replace(", MOD_ID);", ", /* namespace */ \"other\"); // ENTITIES")
            .replace("        DeferredRegister.create", "\tDeferredRegister.create")
        deferredRoute(text.replace("\n", "\r\n"), listOf(10, 12))
    }

    @Test fun unprovedNamespaceOrFactoryHoldsBothInitializers() {
        for (value in listOf("MOD_ID.trim()", "Other.MOD_ID", "id()", "(MOD_ID)", "null")) {
            holdDeferred(deferredTypes.replace("BLOCK_ENTITIES, MOD_ID", "BLOCK_ENTITIES, $value"))
        }
        holdDeferred(deferredTypes.replace("final String MOD_ID", "String MOD_ID"))
        holdDeferred(deferredTypes.replace("String MOD_ID", "Object MOD_ID"))
        holdDeferred(deferredTypes.replace("\"orchard\"", "System.getProperty(\"namespace\")"))
        holdDeferred(deferredTypes.replace("DeferredRegister.create(ENTITIES", "Other.create(ENTITIES"))
        holdDeferred(deferredTypes.replace("create(ENTITIES", "createOptional(ENTITIES"))
        holdDeferred(deferredTypes.replace("create(ENTITIES", "create(MOD_ID, ENTITIES"))
        holdDeferred(deferredTypes.replace("create(ENTITIES", "<EntityType<?>>create(ENTITIES"))
        holdDeferred(deferredTypes.replace("create(ENTITIES", "create((ENTITIES)"))
    }

    @Test fun deferredDeclarationsRequireTheStockFactoryAndPayload() {
        for (type in listOf("DeferredRegister", "Object", "DeferredRegister<EntityType>",
            "DeferredRegister<BlockEntityType<?>>", "DeferredRegister<EntityType<? extends Object>>")) {
            holdDeferred(deferredTypes.replace("DeferredRegister<EntityType<?>>", type))
        }
        holdDeferred(deferredTypes.replace("final DeferredRegister", "DeferredRegister"))
        holdDeferred(deferredTypes.replace("static final DeferredRegister", "final DeferredRegister"))
        holdDeferred(deferredTypes.replace("net.minecraftforge.registries.DeferredRegister;", "local.DeferredRegister;"))
        holdDeferred(deferredTypes.replace("net.minecraft.world.entity.EntityType;", "local.EntityType;"))
        holdDeferred(deferredTypes.replace("class DeferredTypes {", "class DeferredTypes extends Other {"))
    }

    @Test fun factoryShadowingAndMixedMembersHoldTheGroup() {
        for (name in listOf("DeferredRegister", "ENTITY_TYPES", "BLOCK_ENTITIES", "BLOCK_ENTITY_TYPES")) {
            holdDeferred(deferredTypes.replace("CREATURES", name))
        }
        for (extra in listOf("static Object marker;", "static void register() {}", "static class Other {}",
            "private static final String NOT_USED = \"unused\";")) {
            holdDeferred(deferredTypes.replace("class DeferredTypes {", "class DeferredTypes { $extra"))
        }
        holdDeferred(deferredTypes.replace("public final class", "import static local.More.*;\npublic final class"))
        holdDeferred(deferredTypes.replace("public final class", "import local.String;\npublic final class"))
    }

    @Test fun generatedDeclarationsCannotSupplyDeferredTypes() {
        val owner = project.resolve("src/generated/java/graph/Owner.java")
        Files.createDirectories(owner.parent)
        for (declaration in listOf(
            "package orchard; class String {}",
            "package net.minecraftforge.registries; class DeferredRegister<T> {}",
            "package net.minecraftforge.registries; class RegistryManager {}",
            "package net.minecraftforge.registries; class ForgeRegistry<T> {}",
            "package net.minecraftforge.registries; interface IForgeRegistryEntry<T> {}",
            "package net.minecraftforge.registries; class ForgeRegistries {}",
            "package net.minecraftforge.registries; interface IForgeRegistry<T> {}",
            "package net.minecraft.world.entity; class EntityType<T> {}",
            "package net.minecraft.world.level.block.entity; class BlockEntityType<T> {}",
        )) {
            Files.writeString(owner, declaration)
            holdDeferred(deferredTypes)
            assertEquals(declaration, Files.readString(owner))
        }
    }

    @Test fun deferredFieldsDoNotOptInOtherRoutes() {
        val file = write(deferredTypes, "orchard/DeferredTypes")
        for (pass in listOf(engine(), ForgeRegistryFieldRenames(),
                ForgeRegistryFieldRenames(setOf("BLOCK_ENTITIES")),
                ForgeRegistryFieldRenames(ForgeNamedResourceContracts("", registeredEntityNames = true)))) {
            val result = pass.analyze(project)
            assertEquals(result, pass.apply(project))
            assertEquals(0, result.errorCount)
            assertTrue(result.changes.isEmpty() && result.skipped.isEmpty() && result.acceptedMatches.isEmpty())
            assertEquals(deferredTypes, Files.readString(file))
        }
    }

    private val factories = """
        package orchard;

        import net.minecraft.core.Registry;
        import net.minecraft.resources.ResourceKey;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraftforge.registries.RegistryObject;

        public final class RegistryHandles {
            public static <T> RegistryObject<T> byName(ResourceLocation name, ResourceLocation registry, String caller) {
                return RegistryObject.of(name, registry, caller);
            }

            public static <V> RegistryObject<V> byKey(ResourceLocation id, ResourceKey<? extends Registry<V>> key, String mod) {
                return RegistryObject.of(id, key, mod);
            }
        }
    """.trimIndent() + "\n"

    private val factoryRule = "forge-registry-object-required-factory"

    private fun factoryRoute(before: String, lines: List<Int> = listOf(10, 14)) {
        val file = write(before, "orchard/RegistryHandles")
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
            assertEquals(lines.size, run.totalChanges)
            val pass = run.passResults.single { factoryRule in it.registeredRuleIds }
            assertEquals(List(lines.size) { factoryRule }, pass.acceptedMatches)
            assertEquals(lines, pass.changes.map { it.line })
            assertTrue(pass.changes.all { it.before == "of" && it.after == "create" && it.ruleId == factoryRule })
        }
        assertEquals(before.replace("RegistryObject.of(", "RegistryObject.create("), Files.readString(file))
        val again = MigrationEngine.run(project, context, options, dryRun = true)
        assertEquals(0, again.totalChanges)
        assertEquals(0, again.totalSkipped)
        assertEquals(0, again.totalErrors)
    }

    private fun holdFactories(source: String, keyed: Boolean = false) {
        val file = write(source, "orchard/RegistryHandles")
        val pass = ForgeRegistryFieldRenames().withOrdinaryImports(ForwardOutput())
            .withQualifiedRegisters(keyed)
        val preview = pass.analyze(project)
        assertEquals(preview, pass.apply(project))
        assertEquals(0, preview.errorCount)
        assertTrue(preview.changes.isEmpty() && preview.acceptedMatches.isEmpty())
        assertEquals(listOf("src/main/java/orchard/RegistryHandles.java: unproved required RegistryObject factory group"),
            preview.skipped)
        assertEquals(source, Files.readString(file))
    }

    @Test fun bothRequiredRegistryObjectFactoriesKeepTheirOriginalOverloads() = factoryRoute(factories)

    @Test fun callerNamesAndSourceLayoutAreNotPartOfTheRule() {
        val text = factories.replace("caller", "module").replace("byName", "namedView")
            .replace("name, registry, module);", "name, /* registry */ registry, module); // of")
            .replace("return RegistryObject.of", "\treturn RegistryObject.of")
        factoryRoute(text.replace("\n", "\r\n"))
    }

    @Test fun aComputedArgumentOrAnUnprovenOverloadHoldsTheEntireFactoryGroup() {
        for (bad in listOf("id, key, mod.trim()", "id, null, mod", "id, key", "id, getRegistry(), mod",
            "id, mod, key", "id, Item.class, mod", "id, () -> Item.class")) {
            holdFactories(factories.replace("of(id, key, mod)", "of($bad)"))
        }
        holdFactories(factories.replace("ResourceLocation registry", "Object registry"))
        holdFactories(factories.replace("String mod", "CharSequence mod"))
    }

    @Test fun onlyTheExactRegistryKeyAndResultTypeParameterAreAdmitted() {
        for (bad in listOf("ResourceKey", "ResourceKey<?>", "ResourceKey<Registry<V>>",
            "ResourceKey<? extends Registry<?>>", "ResourceKey<? extends Registry<String>>")) {
            holdFactories(factories.replace("ResourceKey<? extends Registry<V>>", bad))
        }
        holdFactories(factories.replace("RegistryObject<V>", "RegistryObject<?>"))
        holdFactories(factories.replace("static <V>", "static <V extends Object>"))
        holdFactories(factories.replace("static <V>", "<V>"))
        holdFactories(factories.replace("RegistryObject.of(id", "RegistryObject.<V, V>of(id"))
    }

    @Test fun competingAndInheritedFactoryBindingsAreNotAuthorized() {
        for (before in listOf("net.minecraft.resources.ResourceLocation", "net.minecraft.core.Registry",
            "net.minecraft.resources.ResourceKey")) {
            holdFactories(factories.replace(before, "custom." + before.substringAfterLast('.')))
        }
        holdFactories(factories.replace("class RegistryHandles", "class RegistryHandles extends Base"))
        holdFactories(factories.replace("class RegistryHandles {", "class RegistryHandles { static Object RegistryObject;"))
        holdFactories(factories.replace("ResourceLocation name", "ResourceLocation RegistryObject")
            .replace("of(name,", "of(RegistryObject,"))
        holdFactories(factories.replace("public final class", "import vendor.String;\npublic final class"))
        holdFactories(factories.replace("public final class", "import static vendor.Values.*;\npublic final class"))
    }

    @Test fun generatedFactoryOwnersAndCallerTypeAreStillChecked() {
        val owner = project.resolve("src/generated/java/mapped/Owner.java")
        Files.createDirectories(owner.parent)
        for (declaration in listOf(
            "package net.minecraftforge.registries; class RegistryObject<V> {}",
            "package net.minecraft.core; class Registry<V> {}",
            "package net.minecraft.resources; class ResourceKey<V> {}",
            "package net.minecraft.resources; class ResourceLocation {}",
            "package orchard; class String {}"
        )) {
            Files.writeString(owner, declaration)
            holdFactories(factories)
            assertEquals(declaration, Files.readString(owner))
        }
    }

    @Test fun foreignAndOptionalFactoriesDoNotCreateAProposal() {
        for (source in listOf(
            factories.replace("net.minecraftforge.registries.RegistryObject", "custom.RegistryObject"),
            factories.replace("RegistryObject.of(", "RegistryObject.createOptional("),
            factories.replace("RegistryObject.of(", "RegistryObject.create(")
        )) {
            val file = write(source, "orchard/RegistryHandles")
            val pass = ForgeRegistryFieldRenames().withOrdinaryImports(ForwardOutput())
            val preview = pass.analyze(project)
            assertEquals(preview, pass.apply(project))
            assertEquals(0, preview.errorCount)
            assertTrue(preview.changes.isEmpty() && preview.skipped.isEmpty() && preview.acceptedMatches.isEmpty())
            assertEquals(source, Files.readString(file))
        }
    }

    @Test fun namedCommonAndLegacyImportRoutesRetainTheirOriginalScope() {
        val file = write(factories, "orchard/RegistryHandles")
        val passes = listOf(engine(), ForgeRegistryFieldRenames(),
            ForgeRegistryFieldRenames(setOf("BLOCK_ENTITIES")).forCommonOutput(ForwardOutput()),
            ForgeRegistryFieldRenames(ForgeNamedResourceContracts("", registeredEntityNames = true)))
        for (pass in passes) {
            assertFalse(factoryRule in pass.registeredRuleIds)
            val preview = pass.analyze(project)
            assertEquals(preview, pass.apply(project))
            assertEquals(0, preview.errorCount)
            assertTrue(preview.changes.isEmpty() && preview.skipped.isEmpty() && preview.acceptedMatches.isEmpty())
            assertEquals(factories, Files.readString(file))
        }
    }

    @Test fun restrictedAndAttributedSelectionsDoNotAcquireDirectImports() {
        val profiles = listOf(
            ForgeRegistryFieldRenames(),
            ForgeRegistryFieldRenames(setOf("BLOCK_ENTITIES")),
            ForgeRegistryFieldRenames(ForgeNamedResourceContracts("", registeredEntityNames = true)),
        )
        for ((name, source) in listOf("RegistryLookup" to lookup, "RegistryPresence" to presence,
                "RegistryIdentity" to identity, "RegistryViews" to views,
                "RegistryHolders" to holders, "RegistryInfo" to metadata, "RegistryCodecs" to codecFields,
                "RegistryEntries" to importedEntries)) {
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

    private val importedQueries = """
        package orchard;

        import static net.minecraftforge.registries.ForgeRegistries.*;
        import java.util.Collection;
        import java.util.Map;
        import java.util.Optional;
        import java.util.Set;
        import net.minecraft.core.Holder;
        import net.minecraft.core.Registry;
        import net.minecraft.resources.ResourceKey;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.entity.EntityType;
        import net.minecraft.world.level.block.entity.BlockEntityType;

        public final class RegistryQueries {
            public static ResourceLocation entityRegistryName() {
                return ENTITIES.getRegistryName();
            }
            public static ResourceKey<Registry<BlockEntityType<?>>> blockRegistryKey() {
                return BLOCK_ENTITIES.getRegistryKey();
            }
            public static boolean hasEntityName(ResourceLocation key) {
                return ENTITIES.containsKey(key);
            }
            public static boolean hasMachine(BlockEntityType<?> value) {
                return BLOCK_ENTITIES.containsValue(value);
            }
            public static boolean noMachines() {
                return BLOCK_ENTITIES.isEmpty();
            }
            public static EntityType<?> byName(ResourceLocation key) {
                return ENTITIES.getValue(key);
            }
            public static ResourceLocation location(EntityType<?> value) {
                return ENTITIES.getKey(value);
            }
            public static Optional<ResourceKey<BlockEntityType<?>>> key(BlockEntityType<?> value) {
                return BLOCK_ENTITIES.getResourceKey(value);
            }
            public static Optional<Holder<EntityType<?>>> holder(ResourceKey<EntityType<?>> key) {
                return ENTITIES.getHolder(key);
            }
            public static Optional<Holder<EntityType<?>>> holder(ResourceLocation key) {
                return ENTITIES.getHolder(key);
            }
            public static Optional<Holder<BlockEntityType<?>>> machine(BlockEntityType<?> value) {
                return BLOCK_ENTITIES.getHolder(value);
            }
            public static Set<ResourceLocation> names() {
                return BLOCK_ENTITIES.getKeys();
            }
            public static Collection<EntityType<?>> entities() {
                return ENTITIES.getValues();
            }
            public static Set<Map.Entry<ResourceKey<BlockEntityType<?>>, BlockEntityType<?>>> machines() {
                return BLOCK_ENTITIES.getEntries();
            }
            public static ResourceLocation fallback() {
                return ENTITIES.getDefaultKey();
            }
        }
    """.trimIndent() + "\n"

    private fun queriesRoute(source: String) {
        val after = source.replace("BLOCK_ENTITIES.", "BLOCK_ENTITY_TYPES.")
            .replace("ENTITIES.", "ENTITY_TYPES.")
        route("RegistryQueries", source, after, (17..59 step 3).toList(), listOf(
            "ENTITIES", "BLOCK_ENTITIES", "ENTITIES", "BLOCK_ENTITIES", "BLOCK_ENTITIES",
            "ENTITIES", "ENTITIES", "BLOCK_ENTITIES", "ENTITIES", "ENTITIES",
            "BLOCK_ENTITIES", "BLOCK_ENTITIES", "ENTITIES", "BLOCK_ENTITIES", "ENTITIES"
        ))
    }

    private fun holdQueries(source: String) {
        val file = write(source, "orchard/RegistryQueries")
        val pass = ForgeRegistryFieldRenames().withOrdinaryImports(ForwardOutput())
        val preview = pass.analyze(project)
        assertEquals(0, preview.errorCount)
        assertTrue(preview.changes.isEmpty() && preview.acceptedMatches.isEmpty())
        assertEquals(listOf("src/main/java/orchard/RegistryQueries.java: unproved on-demand Forge registry receiver group"),
            preview.skipped)
        assertEquals(source, Files.readString(file))
        assertEquals(preview, pass.apply(project))
        assertEquals(source, Files.readString(file))
    }

    @Test fun nativeQueriesRetainTheirIndividualOverloadsAndResultSemantics() =
        queriesRoute(importedQueries)

    @Test fun onlyReceiverTokensChangeAcrossCommentsTabsAndCrlf() {
        queriesRoute(importedQueries.replace("ForgeRegistries.*;", "ForgeRegistries.*; // ENTITIES, BLOCK_ENTITIES")
            .replace("return ENTITIES.", "\treturn /* native */ ENTITIES.")
            .replace("getHolder(key)", "getHolder( /* original */ key)")
            .replace("\n", "\r\n"))
    }

    @Test fun aSnapshotOrRemappedKeyIsNotADirectRegistryQuery() {
        holdQueries(importedQueries.replace("return ENTITIES.getValues();",
            "return java.util.List.copyOf(ENTITIES.getValues());"))
        holdQueries(importedQueries.replace("return ENTITIES.getKey(value);",
            "return ENTITIES.getResourceKey(value).map(ResourceKey::location).orElse(null);"))
        holdQueries(importedQueries.replace("BLOCK_ENTITIES.containsValue(value)",
            "BLOCK_ENTITIES.containsValue(java.util.Objects.requireNonNull(value))"))
    }

    @Test fun queryResultAndInputShapesAreBothRequired() {
        for ((before, after) in listOf(
            "boolean hasEntityName" to "Boolean hasEntityName",
            "boolean hasMachine" to "Object hasMachine",
            "ResourceLocation location(" to "Object location(",
            "Optional<ResourceKey<BlockEntityType<?>>> key" to "Optional<?> key",
            "Optional<Holder<EntityType<?>>>" to "Optional<Holder<BlockEntityType<?>>>",
            "ResourceKey<EntityType<?>> key" to "ResourceKey<?> key",
            "ResourceLocation key" to "String key",
            "hasMachine(BlockEntityType<?> value)" to "hasMachine(EntityType<?> value)",
            "Set<ResourceLocation> names" to "Collection<ResourceLocation> names",
            "Map.Entry<ResourceKey<BlockEntityType<?>>" to "Map.Entry<ResourceKey<EntityType<?>>"
        )) {
            assertTrue(before in importedQueries)
            holdQueries(importedQueries.replace(before, after))
        }
    }

    @Test fun noInferredReceiverOrTypeParameterForAnOnDemandRead() {
        holdQueries(importedQueries.replace("static boolean noMachines()", "boolean noMachines()"))
        holdQueries(importedQueries.replace("static boolean noMachines()", "static <T> boolean noMachines()"))
        holdQueries(importedQueries.replace("fallback() {", "fallback() throws Exception {"))
        holdQueries(importedQueries.replace("entityRegistryName()", "entityRegistryName(Object argument)"))
        holdQueries(importedQueries.replace("getDefaultKey()", "getKey()"))
        holdQueries(importedQueries.replace("ENTITIES.getRegistryName()", "ENTITIES.<Object>getRegistryName()"))
    }

    @Test fun allOnDemandQueryOwnersAndDestinationsStayUnambiguous() {
        for (type in listOf("java.util.Map", "java.util.Optional", "net.minecraft.core.Holder",
            "net.minecraft.resources.ResourceKey", "net.minecraft.world.entity.EntityType")) {
            holdQueries(importedQueries.replace("import $type;", "import other.${type.substringAfterLast('.')};"))
        }
        holdQueries(importedQueries.replace("class RegistryQueries", "class RegistryQueries extends Parent"))
        holdQueries(importedQueries.replace("fallback()", "ENTITY_TYPES()"))
        holdQueries(importedQueries.replace("import java.util.Map;",
            "import java.util.Map; import static other.Types.BLOCK_ENTITY_TYPES;"))
    }

    @Test fun aGeneratedHolderSourceHoldsEvenTheOtherRegistry() {
        val generated = project.resolve("src/generated/java/net/minecraft/core/Holder.java")
        Files.createDirectories(generated.parent)
        val declaration = "package net.minecraft.core; public interface Holder<T> {}"
        Files.writeString(generated, declaration)
        holdQueries(importedQueries)
        assertEquals(declaration, Files.readString(generated))
    }

    @Test fun widenedQueriesAreNotSelectedByNarrowerRoutes() {
        val file = write(importedQueries, "orchard/RegistryQueries")
        for (pass in listOf(engine(), ForgeRegistryFieldRenames(setOf("BLOCK_ENTITIES")),
            ForgeRegistryFieldRenames(ForgeNamedResourceContracts("", registeredEntityNames = true)))) {
            val preview = pass.analyze(project)
            assertEquals(preview, pass.apply(project))
            assertTrue(preview.changes.isEmpty() && preview.acceptedMatches.isEmpty())
            assertEquals(0, preview.errorCount)
            assertEquals(importedQueries, Files.readString(file))
        }
    }

    private val qualifiedCatalog = """
        package orchard;

        import net.minecraft.world.entity.npc.VillagerProfession;
        import net.minecraft.world.inventory.MenuType;
        import net.minecraftforge.registries.DeferredRegister;
        import net.minecraftforge.registries.ForgeRegistries;

        public final class CatalogRegisters {
            private static final String DOMAIN = "orchard";
            public static final DeferredRegister<MenuType<?>> MENUS =
                DeferredRegister.create(ForgeRegistries.CONTAINERS, DOMAIN);
            public static final DeferredRegister<VillagerProfession> WORK =
                DeferredRegister.create(ForgeRegistries.PROFESSIONS, DOMAIN);
        }
    """.trimIndent() + "\n"

    private fun catalogRoute(text: String, lines: List<Int>) {
        val expected = text.replace(".CONTAINERS,", ".MENU_TYPES,")
            .replace(".PROFESSIONS,", ".VILLAGER_PROFESSIONS,")
        route("CatalogRegisters", text, expected, lines, listOf("CONTAINERS", "PROFESSIONS"))
    }

    private fun holdCatalog(text: String) {
        val file = write(text, "orchard/CatalogRegisters")
        val pass = ForgeRegistryFieldRenames().withOrdinaryImports(ForwardOutput()).withQualifiedRegisters(true)
        val preview = pass.analyze(project)
        assertEquals(0, preview.errorCount)
        assertTrue(preview.changes.isEmpty() && preview.acceptedMatches.isEmpty())
        assertEquals(listOf("src/main/java/orchard/CatalogRegisters.java: unproved qualified DeferredRegister field group"),
            preview.skipped)
        assertEquals(text, Files.readString(file))
        assertEquals(preview, pass.apply(project))
        assertEquals(text, Files.readString(file))
    }

    @Test fun qualifiedMenuAndProfessionPreserveFactoryAndNamespace() =
        catalogRoute(qualifiedCatalog, listOf(11, 13))

    @Test fun qualifiedInitializerTokensRetainCommentsTabsAndCrlf() {
        val text = qualifiedCatalog.replace("    private static final String DOMAIN = \"orchard\";\n", "")
            .replace("        DeferredRegister.create", "\tDeferredRegister.create")
            .replace(", DOMAIN);", ", /* domain */ \"other\"); // CONTAINERS and PROFESSIONS")
            .replace("ForgeRegistries.", "ForgeRegistries /* native */ .")
        catalogRoute(text.replace("\n", "\r\n"), listOf(10, 12))
    }

    @Test fun computedDomainOrASecondFactoryNeverChangesTheFirstField() {
        for (arg in listOf("DOMAIN.trim()", "owner.MOD_ID", "id()", "(DOMAIN)")) {
            holdCatalog(qualifiedCatalog.replace("PROFESSIONS, DOMAIN", "PROFESSIONS, $arg"))
        }
        holdCatalog(qualifiedCatalog.replace("DeferredRegister.create(ForgeRegistries.PROFESSIONS",
            "Other.create(ForgeRegistries.PROFESSIONS"))
        holdCatalog(qualifiedCatalog.replace("ForgeRegistries.PROFESSIONS", "ForgeRegistries.Keys.VILLAGER_PROFESSIONS"))
        holdCatalog(qualifiedCatalog.replace("final String DOMAIN", "String DOMAIN"))
    }

    @Test fun bothCatalogPayloadsRequireTheExactNativeType() {
        for ((from, to) in listOf(
            "MenuType<?>" to "MenuType",
            "MenuType<?>" to "MenuType<? extends Widget>",
            "<VillagerProfession> WORK" to "<MenuType<?>> WORK",
            "DeferredRegister<VillagerProfession> WORK" to "Object WORK",
            "net.minecraft.world.inventory.MenuType" to "local.MenuType",
            "net.minecraft.world.entity.npc.VillagerProfession" to "other.VillagerProfession",
        )) {
            assertTrue(from in qualifiedCatalog)
            holdCatalog(qualifiedCatalog.replace(from, to))
        }
    }

    @Test fun localOrInheritedOwnersCannotResolveCatalogRegisters() {
        holdCatalog(qualifiedCatalog.replace("class CatalogRegisters", "class CatalogRegisters extends Parent"))
        holdCatalog(qualifiedCatalog.replace("class CatalogRegisters", "class CatalogRegisters<ForgeRegistries>"))
        holdCatalog(qualifiedCatalog.replace("String DOMAIN", "String ForgeRegistries"))
        holdCatalog(qualifiedCatalog.replace("String DOMAIN", "String DeferredRegister"))
        holdCatalog(qualifiedCatalog.replace("public final class", "import static local.Names.*;\npublic final class"))
        holdCatalog(qualifiedCatalog.replace("public final class", "class Another {}\npublic final class"))
    }

    @Test fun generatedNativeOwnerLeavesBothQualifiedInitializersAlone() {
        val file = project.resolve("src/generated/java/net/minecraft/world/entity/npc/VillagerProfession.java")
        val definition = "package net.minecraft.world.entity.npc; public class VillagerProfession {}"
        Files.createDirectories(file.parent)
        Files.writeString(file, definition)
        holdCatalog(qualifiedCatalog)
        assertEquals(definition, Files.readString(file))
    }

    @Test fun unqualifiedOrForeignCatalogExpressionsHaveNoQualifiedEdits() {
        val pass = ForgeRegistryFieldRenames().withOrdinaryImports(ForwardOutput()).withQualifiedRegisters(true)
        for (text in listOf(
            qualifiedCatalog.replace("net.minecraftforge.registries.ForgeRegistries", "other.ForgeRegistries"),
            qualifiedCatalog.replace("import net.minecraftforge.registries.ForgeRegistries;",
                "import static net.minecraftforge.registries.ForgeRegistries.*;").replace("create(ForgeRegistries.", "create("),
            qualifiedCatalog.replace("ForgeRegistries.CONTAINERS", "ForgeRegistries.Keys.MENU_TYPES")
                .replace("ForgeRegistries.PROFESSIONS", "ForgeRegistries.Keys.VILLAGER_PROFESSIONS"),
        )) {
            val file = write(text, "orchard/CatalogRegisters")
            val check = pass.analyze(project)
            assertEquals(check, pass.apply(project))
            assertEquals(0, check.errorCount)
            assertTrue(check.changes.isEmpty() && check.skipped.isEmpty() && check.acceptedMatches.isEmpty())
            assertEquals(text, Files.readString(file))
        }
    }

    @Test fun selectedProfilesAndNarrowerPassesDoNotAcquireCatalogOwnership() {
        val file = write(qualifiedCatalog, "orchard/CatalogRegisters")
        for (pass in listOf(
            ForgeRegistryFieldRenames().withOrdinaryImports(ForwardOutput()).withQualifiedRegisters(false),
            engine().withQualifiedRegisters(true),
            ForgeRegistryFieldRenames(setOf("BLOCK_ENTITIES")).forCommonOutput(ForwardOutput()).withQualifiedRegisters(true),
            ForgeRegistryFieldRenames(ForgeNamedResourceContracts("", registeredEntityNames = true)).withQualifiedRegisters(true),
        )) {
            val check = pass.analyze(project)
            assertEquals(check, pass.apply(project))
            assertEquals(0, check.errorCount)
            assertTrue(check.changes.isEmpty() && check.skipped.isEmpty() && check.acceptedMatches.isEmpty())
            assertEquals(qualifiedCatalog, Files.readString(file))
        }
    }

    // The same two pure Keys references formerly had no ordinary route.
    // Keep the profession field and registry-key overload byte-for-byte.
    private val keyedCatalog = qualifiedCatalog
        .replace("ForgeRegistries.CONTAINERS", "ForgeRegistries.Keys.CONTAINER_TYPES")
        .replace("ForgeRegistries.PROFESSIONS", "ForgeRegistries.Keys.VILLAGER_PROFESSIONS")

    @Test fun theRequiredMenuKeyMovesButTheProfessionKeyAndFactoryStayNative() {
        route("CatalogRegisters", keyedCatalog, keyedCatalog.replace(".CONTAINER_TYPES,", ".MENU_TYPES,"),
            listOf(11), listOf("CONTAINER_TYPES"))
    }

    @Test fun aSingleMenuKeyRetainsItsScopeAndTrivia() {
        val before = keyedCatalog.substringBefore("    public static final DeferredRegister<VillagerProfession>")
            .replace("    private static final String DOMAIN = \"orchard\";\n", "")
            .replace("CONTAINER_TYPES, DOMAIN", "CONTAINER_TYPES, \"orchard\"")
            .replace("Keys.", "Keys /* CONTAINER_TYPES */ .\t") + "}\n"
        val text = before.replace("\n", "\r\n")
        route("CatalogRegisters", text, text.replace(".\tCONTAINER_TYPES,", ".\tMENU_TYPES,"),
            listOf(10), listOf("CONTAINER_TYPES"))
    }

    @Test fun unstableOrOptionalKeyGroupsHoldEveryInitializer() {
        for ((old, replacement) in listOf(
            "create(ForgeRegistries.Keys.VILLAGER_PROFESSIONS" to
                "createOptional(ForgeRegistries.Keys.VILLAGER_PROFESSIONS",
            "create(ForgeRegistries.Keys.CONTAINER_TYPES" to "createOptional(ForgeRegistries.Keys.CONTAINER_TYPES",
            "VILLAGER_PROFESSIONS, DOMAIN" to "VILLAGER_PROFESSIONS, DOMAIN.trim()",
            "ForgeRegistries.Keys.VILLAGER_PROFESSIONS" to "ForgeRegistries.PROFESSIONS",
            "ForgeRegistries.Keys.VILLAGER_PROFESSIONS" to "Other.Keys.VILLAGER_PROFESSIONS",
            "ForgeRegistries.Keys.VILLAGER_PROFESSIONS" to "ForgeRegistries.Keys.ITEMS",
            "CONTAINER_TYPES, DOMAIN" to "CONTAINER_TYPES.location(), DOMAIN",
            "net.minecraft.world.inventory.MenuType" to "other.MenuType",
            "MenuType<?>" to "MenuType<? extends Window>",
            "<VillagerProfession> WORK" to "<MenuType<?>> WORK",
        )) {
            assertTrue(old in keyedCatalog)
            holdCatalog(keyedCatalog.replace(old, replacement))
        }
    }

    @Test fun projectRegistryKeyDefinitionsPreventTheStockOverloadAssumption() {
        val file = project.resolve("src/generated/java/net/minecraft/resources/ResourceKey.java")
        val code = "package net.minecraft.resources; public final class ResourceKey<T> {}"
        Files.createDirectories(file.parent)
        Files.writeString(file, code)
        holdCatalog(keyedCatalog)
        assertEquals(code, Files.readString(file))
    }

    @Test fun directKeysAndUnrelatedOwnersAreNotMenuKeyReceivers() {
        val pass = ForgeRegistryFieldRenames().withOrdinaryImports(ForwardOutput()).withQualifiedRegisters(true)
        for (text in listOf(
            keyedCatalog.replace("ForgeRegistries.Keys.", "Foreign.Keys."),
            keyedCatalog.replace("ForgeRegistries.Keys.", "Keys.")
                .replace("import $reg;", "import $reg.Keys;"),
            keyedCatalog.replace("net.minecraftforge.registries.ForgeRegistries", "other.ForgeRegistries"),
            keyedCatalog.replace("ForgeRegistries.Keys.CONTAINER_TYPES", "ForgeRegistries.CONTAINER_TYPES"),
        )) {
            val file = write(text, "orchard/CatalogRegisters")
            val preview = pass.analyze(project)
            assertEquals(preview, pass.apply(project))
            assertEquals(0, preview.errorCount)
            assertTrue(preview.changes.isEmpty() && preview.skipped.isEmpty() && preview.acceptedMatches.isEmpty())
            assertEquals(text, Files.readString(file))
        }
    }

    @Test fun anAlreadySelectedRegistryProfileGetsNoAutomaticKeyMigration() {
        val file = write(keyedCatalog, "orchard/CatalogRegisters")
        val pass = ForgeRegistryFieldRenames().withOrdinaryImports(ForwardOutput()).withQualifiedRegisters(false)
        val preview = pass.analyze(project)
        assertEquals(preview, pass.apply(project))
        assertEquals(0, preview.errorCount)
        assertTrue(preview.changes.isEmpty() && preview.skipped.isEmpty() && preview.acceptedMatches.isEmpty())
        assertEquals(keyedCatalog, Files.readString(file))
    }

    private val keyedObjects = """
        package orchard;

        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.entity.EntityType;
        import net.minecraft.world.entity.npc.VillagerProfession;
        import net.minecraft.world.item.Item;
        import net.minecraft.world.level.block.Block;
        import net.minecraft.world.level.block.entity.BlockEntityType;
        import net.minecraftforge.registries.ForgeRegistries;
        import net.minecraftforge.registries.RegistryObject;

        public final class RegistryHandles {
            private static final String OWNER = "orchard";
            public static final RegistryObject<Item> FRUIT = RegistryObject.of(
                new ResourceLocation(OWNER, "pear"), ForgeRegistries.Keys.ITEMS, OWNER);
            public static final RegistryObject<Block> TREE = RegistryObject.of(
                new ResourceLocation(OWNER, "tree"), ForgeRegistries.Keys.BLOCKS, OWNER);
            public static final RegistryObject<EntityType<?>> BIRD = RegistryObject.of(
                new ResourceLocation(OWNER, "bird"), ForgeRegistries.Keys.ENTITY_TYPES, OWNER);
            public static final RegistryObject<BlockEntityType<?>> MILL = RegistryObject.of(
                new ResourceLocation(OWNER, "mill"), ForgeRegistries.Keys.BLOCK_ENTITY_TYPES, OWNER);
            public static final RegistryObject<VillagerProfession> TRADE = RegistryObject.of(
                new ResourceLocation(OWNER, "grower"), ForgeRegistries.Keys.VILLAGER_PROFESSIONS, OWNER);
        }
    """.trimIndent() + "\n"

    @Test fun typedRequiredKeyFieldsKeepAllLocationsAndCallers() =
        factoryRoute(keyedObjects, listOf(14, 16, 18, 20, 22))

    @Test fun inlineAndNamespacedLocationsPreserveInitializationOrderAndTrivia() {
        val text = keyedObjects.replace("new ResourceLocation(OWNER, \"pear\")",
            "new ResourceLocation(\"orchard:pear\")")
            .replace("ForgeRegistries.Keys.", "ForgeRegistries.Keys /* native */ .")
            .replace("Keys /* native */ .BLOCKS, OWNER", "Keys /* native */ .BLOCKS, \"other\"")
            .replace("    public static", "\tpublic static").replace("\n", "\r\n")
        factoryRoute(text, listOf(14, 16, 18, 20, 22))
    }

    @Test fun anUnverifiedFactoryOrCallerKeepsTheEntireRequiredGroup() {
        for ((from, to) in listOf(
            "VILLAGER_PROFESSIONS, OWNER" to "VILLAGER_PROFESSIONS, OWNER.trim()",
            "VILLAGER_PROFESSIONS, OWNER" to "VILLAGER_PROFESSIONS, otherCaller",
            "VILLAGER_PROFESSIONS, OWNER" to "VILLAGER_PROFESSIONS",
            "Keys.VILLAGER_PROFESSIONS" to "Keys.VILLAGER_PROFESSIONS.location()",
            "Keys.VILLAGER_PROFESSIONS" to "VILLAGER_PROFESSIONS",
            "TRADE = RegistryObject.of(" to "TRADE = RegistryObject.createOptional(",
            "OWNER, \"grower\"" to "OWNER, path()",
            "final String OWNER" to "String OWNER",
            "private static final String OWNER" to "public static final String OWNER",
            "public final class RegistryHandles" to "public final class RegistryHandles extends Catalog",
        )) {
            assertTrue(from in keyedObjects)
            holdFactories(keyedObjects.replace(from, to), keyed = true)
        }
    }

    @Test fun resultTypeAndKeyMustAgreeBeforeChangingAnInitializer() {
        for ((from, to) in listOf(
            "Keys.ITEMS" to "Keys.BLOCKS", "Keys.BLOCKS" to "Keys.ITEMS",
            "<EntityType<?>>" to "<EntityType>", "<BlockEntityType<?>>" to "<EntityType<?>>",
            "<EntityType<?>>" to "<EntityType<? extends Bird>>",
            "<VillagerProfession>" to "<Item>",
            "net.minecraft.world.item.Item" to "other.Item",
            "net.minecraftforge.registries.ForgeRegistries" to "other.ForgeRegistries",
            "RegistryObject<Block>" to "Object",
        )) {
            assertTrue(from in keyedObjects)
            holdFactories(keyedObjects.replace(from, to), keyed = true)
        }
    }

    @Test fun generatedTypedOwnersKeepTheRequiredGroupUnchanged() {
        val definition = project.resolve("src/generated/java/mapped/Owner.java")
        Files.createDirectories(definition.parent)
        for (source in listOf(
            "package net.minecraftforge.registries; class ForgeRegistries {}",
            "package net.minecraftforge.registries; class RegistryObject<V> {}",
            "package net.minecraft.resources; class ResourceKey<V> {}",
            "package net.minecraft.core; class Registry<V> {}",
            "package net.minecraft.world.item; class Item {}",
            "package net.minecraft.world.level.block; class Block {}",
        )) {
            Files.writeString(definition, source)
            holdFactories(keyedObjects, keyed = true)
            assertEquals(source, Files.readString(definition))
        }
    }

    @Test fun qualifiedKeyFactoryAdmissionDoesNotLeakToProfilesOrForeignImports() {
        for ((source, ordinary) in listOf(
            keyedObjects to false,
            keyedObjects.replace("net.minecraftforge.registries.RegistryObject", "other.RegistryObject") to true,
            keyedObjects.replace("RegistryObject.of(", "RegistryObject.createOptional(") to true,
        )) {
            val file = write(source, "orchard/RegistryHandles")
            val pass = ForgeRegistryFieldRenames().withOrdinaryImports(ForwardOutput())
                .withQualifiedRegisters(ordinary)
            val preview = pass.analyze(project)
            assertEquals(preview, pass.apply(project))
            assertEquals(0, preview.errorCount)
            assertTrue(preview.changes.isEmpty() && preview.skipped.isEmpty() && preview.acceptedMatches.isEmpty())
            assertEquals(source, Files.readString(file))
        }
    }

    private val menuHandles = """
        package orchard;

        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.inventory.MenuType;
        import net.minecraft.world.item.Item;
        import net.minecraftforge.registries.ForgeRegistries;
        import net.minecraftforge.registries.RegistryObject;

        public final class RegistryHandles {
            private static final String OWNER = "orchard";
            public static final RegistryObject<MenuType<?>> PRESS = RegistryObject.of(
                new ResourceLocation(OWNER, "press"), ForgeRegistries.Keys.CONTAINER_TYPES, OWNER);
            public static final RegistryObject<MenuType<?>> MILL = RegistryObject.create(
                new ResourceLocation(OWNER, "mill"), ForgeRegistries.Keys.CONTAINER_TYPES, OWNER);
            public static final RegistryObject<Item> FRUIT = RegistryObject.of(
                new ResourceLocation(OWNER, "pear"), ForgeRegistries.Keys.ITEMS, OWNER);
        }
    """.trimIndent() + "\n"

    private fun menuRoute(before: String, names: List<String>, lines: List<Int>) {
        val file = write(before, "orchard/RegistryHandles")
        val plan = MigrationRoutes.planner.plan(
            PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2")
        )
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val options = PipelineOptions(offline = true)
        val expected = before.replace("RegistryObject.of(", "RegistryObject.create(")
            .replace("CONTAINER_TYPES,", "MENU_TYPES,")
        for (dry in listOf(true, false)) {
            val result = MigrationEngine.run(project, context, options, dryRun = dry)
            assertEquals(0, result.totalErrors)
            assertEquals(0, result.totalSkipped)
            assertEquals(names.size, result.totalChanges)
            val stage = result.passResults.single { factoryRule in it.registeredRuleIds }
            assertEquals(names, stage.acceptedMatches)
            assertEquals(names, stage.changes.map { it.ruleId })
            assertEquals(lines, stage.changes.map { it.line })
            assertEquals(names.map { if (it == rule) "CONTAINER_TYPES" else "of" }, stage.changes.map { it.before })
            assertEquals(names.map { if (it == rule) "MENU_TYPES" else "create" }, stage.changes.map { it.after })
            assertEquals(if (dry) before else expected, Files.readString(file))
        }
        val again = MigrationEngine.run(project, context, options, dryRun = true)
        assertEquals(0, again.totalErrors)
        assertEquals(0, again.totalSkipped)
        assertEquals(0, again.totalChanges)
    }

    @Test fun menuFactoryAndResourceKeyAreOneVerifiedGroup() {
        menuRoute(menuHandles, listOf(factoryRule, rule, rule, factoryRule), listOf(11, 12, 14, 15))
    }

    @Test fun anAlreadyRequiredFactoryOnlyChangesItsRegistryKey() {
        menuRoute(menuHandles.replace("RegistryObject.of(", "RegistryObject.create("),
            listOf(rule, rule), listOf(12, 14))
    }

    @Test fun keyAndFactoryOnOneLineKeepTheirOriginalSpans() {
        val text = menuHandles.replace("(\n        new", "(\tnew")
            .replace(".CONTAINER_TYPES,", ". /* key */ CONTAINER_TYPES,").replace("\n", "\r\n")
        menuRoute(text, listOf(factoryRule, rule, rule, factoryRule), listOf(11, 11, 12, 13))
    }

    @Test fun unresolvedMenuPayloadDoesNotPartiallyMigrateItsNeighbors() {
        for ((from, to) in listOf(
            "MenuType<?>" to "MenuType",
            "MenuType<?>" to "MenuType<? extends Item>",
            "MenuType<?>" to "MenuType<? super Item>",
            "MenuType<?>" to "Item",
            "net.minecraft.world.inventory.MenuType" to "other.MenuType",
            "CONTAINER_TYPES, OWNER" to "ITEMS, OWNER",
            "Keys.CONTAINER_TYPES" to "CONTAINERS",
        )) {
            assertTrue(from in menuHandles)
            holdFactories(menuHandles.replaceFirst(from, to), keyed = true)
        }
    }

    @Test fun optionalOrComputedMenuSitesRetainTheFullGroup() {
        for ((from, to) in listOf(
            "MILL = RegistryObject.create(" to "MILL = RegistryObject.createOptional(",
            "CONTAINER_TYPES, OWNER" to "CONTAINER_TYPES, OWNER.trim()",
            "MILL = RegistryObject.create(" to "MILL = Other.create(",
            "CONTAINER_TYPES, OWNER" to "CONTAINER_TYPES, null",
            "new ResourceLocation(OWNER, \"press\")" to "lookup()",
            "Keys.CONTAINER_TYPES" to "Keys.MENU_TYPES",
        )) {
            assertTrue(from in menuHandles)
            holdFactories(menuHandles.replaceFirst(from, to), keyed = true)
        }
    }

    @Test fun twoArgumentRegistryLookupIsNotTheRequiredKeyContract() {
        holdFactories(menuHandles.replace("ForgeRegistries.Keys.CONTAINER_TYPES, OWNER",
            "ForgeRegistries.CONTAINERS"), keyed = true)
    }

    @Test fun generatedMenuPayloadHasToBeOwnedByTheSdk() {
        val text = "package net.minecraft.world.inventory; class MenuType<T> {}"
        val file = project.resolve("src/generated/java/net/minecraft/world/inventory/MenuType.java")
        Files.createDirectories(file.parent)
        Files.writeString(file, text)
        holdFactories(menuHandles, keyed = true)
        assertEquals(text, Files.readString(file))
    }

    @Test fun keyedSourceMustNotEnterAnAttributionOnlyProfile() {
        val file = write(menuHandles, "orchard/RegistryHandles")
        val pass = ForgeRegistryFieldRenames().withOrdinaryImports(ForwardOutput())
            .withQualifiedRegisters(false)
        val preview = pass.analyze(project)
        assertEquals(preview, pass.apply(project))
        assertEquals(0, preview.errorCount)
        assertTrue(preview.changes.isEmpty() && preview.acceptedMatches.isEmpty() && preview.skipped.isEmpty())
        assertEquals(menuHandles, Files.readString(file))
    }

    private val catalogLookup = """
        package orchard;

        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.entity.npc.VillagerProfession;
        import net.minecraft.world.inventory.MenuType;
        import net.minecraftforge.registries.ForgeRegistries;

        public final class CatalogLookup {
            public static MenuType<?> lookupMenu(ResourceLocation id) {
                return ForgeRegistries.CONTAINERS.getValue(id);
            }
            public static boolean hasMenu(ResourceLocation id) {
                return ForgeRegistries.CONTAINERS.containsKey(id);
            }
            public static VillagerProfession lookupTrade(ResourceLocation id) {
                return ForgeRegistries.PROFESSIONS.getValue(id);
            }
            public static boolean hasTrade(ResourceLocation id) {
                return ForgeRegistries.PROFESSIONS.containsKey(id);
            }
        }
    """.trimIndent() + "\n"

    private fun catalogLookupRoute(text: String) {
        val after = text.replace(".CONTAINERS.", ".MENU_TYPES.")
            .replace(".PROFESSIONS.", ".VILLAGER_PROFESSIONS.")
        route("CatalogLookup", text, after, listOf(10, 13, 16, 19),
            listOf("CONTAINERS", "CONTAINERS", "PROFESSIONS", "PROFESSIONS"))
    }

    private fun holdCatalogLookup(text: String, name: String = "CatalogLookup") {
        val file = write(text, "orchard/$name")
        val pass = ForgeRegistryFieldRenames().withOrdinaryImports(ForwardOutput())
            .withQualifiedRegisters(true)
        val preview = pass.analyze(project)
        assertEquals(0, preview.errorCount)
        assertTrue(preview.changes.isEmpty() && preview.acceptedMatches.isEmpty())
        assertEquals(listOf("src/main/java/orchard/$name.java: unproved qualified Forge registry reader group"),
            preview.skipped)
        assertEquals(text, Files.readString(file))
        assertEquals(preview, pass.apply(project))
        assertEquals(text, Files.readString(file))
    }

    @Test fun catalogPresenceAndDefaultReadsRetainTheirOwnOperations() = catalogLookupRoute(catalogLookup)

    @Test fun catalogReadsKeepIdentifierCommentsAndCrLfOffsets() {
        val text = catalogLookup.replace("return ForgeRegistries.", "return\tForgeRegistries.")
            .replace("(id);", "(/* key */ id); // CONTAINERS and PROFESSIONS")
            .replace("\n", "\r\n")
        catalogLookupRoute(text)
    }

    @Test fun catalogPayloadAndKeyTypesMustBeStock() {
        for ((from, to) in listOf(
            "MenuType<?>" to "MenuType",
            "MenuType<?>" to "MenuType<? extends ResourceLocation>",
            "net.minecraft.world.inventory.MenuType" to "other.MenuType",
            "net.minecraft.world.entity.npc.VillagerProfession" to "other.VillagerProfession",
            "net.minecraft.resources.ResourceLocation" to "other.ResourceLocation",
            "boolean hasTrade" to "Boolean hasTrade",
            "VillagerProfession lookupTrade" to "MenuType<?> lookupTrade",
        )) {
            assertTrue(from in catalogLookup)
            holdCatalogLookup(catalogLookup.replaceFirst(from, to))
        }
    }

    @Test fun transformedKeysAndOtherOperationsKeepAllCatalogReaders() {
        for ((from, to) in listOf(
            "containsKey(id)" to "containsKey(new ResourceLocation(id.toString()))",
            "containsKey(id)" to "containsKey(null)",
            "containsKey(id)" to "containsValue(id)",
            "PROFESSIONS.getValue" to "OTHER.getValue",
            "CONTAINERS.getValue(id)" to "CONTAINERS.getValue(id).copy()",
            "getValue(id)" to "getValue(id, id)",
            "getValue(id)" to "<Object>getValue(id)",
        )) {
            assertTrue(from in catalogLookup)
            holdCatalogLookup(catalogLookup.replaceFirst(from, to))
        }
    }

    @Test fun ambiguousCatalogOwnersAndMixedBodiesAreNotStaticReaders() {
        for ((from, to) in listOf(
            "CatalogLookup {" to "CatalogLookup extends CatalogBase {",
            "CatalogLookup {" to "CatalogLookup { static Object ForgeRegistries;",
            "CatalogLookup {" to "CatalogLookup { static void unrelated() {}",
            "ResourceLocation id)" to "ResourceLocation ForgeRegistries)",
            "static boolean hasTrade" to "boolean hasTrade",
            "return ForgeRegistries" to "trace(id); return ForgeRegistries",
        )) {
            assertTrue(from in catalogLookup)
            holdCatalogLookup(catalogLookup.replaceFirst(from, to))
        }
    }

    @Test fun projectRegistryInterfaceKeepsTheCatalogGroup() {
        val file = project.resolve("src/generated/java/net/minecraftforge/registries/IForgeRegistry.java")
        val text = "package net.minecraftforge.registries; interface IForgeRegistry<T> {}"
        Files.createDirectories(file.parent)
        Files.writeString(file, text)
        holdCatalogLookup(catalogLookup)
        assertEquals(text, Files.readString(file))
    }

    @Test fun claimedSourcesDoNotAcquireCatalogReaderEdits() {
        val file = write(catalogLookup, "orchard/CatalogLookup")
        for (pass in listOf(
            ForgeRegistryFieldRenames().withOrdinaryImports(ForwardOutput()).withQualifiedRegisters(false),
            engine().withQualifiedRegisters(true),
            ForgeRegistryFieldRenames(setOf("BLOCK_ENTITIES")).forCommonOutput(ForwardOutput())
                .withQualifiedRegisters(true),
        )) {
            val preview = pass.analyze(project)
            assertEquals(preview, pass.apply(project))
            assertEquals(0, preview.errorCount)
            assertTrue(preview.changes.isEmpty() && preview.acceptedMatches.isEmpty() && preview.skipped.isEmpty())
            assertEquals(catalogLookup, Files.readString(file))
        }
    }

    private val catalogIdentity = """
        package orchard;

        import java.util.Optional;
        import net.minecraft.resources.ResourceKey;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.entity.npc.VillagerProfession;
        import net.minecraft.world.inventory.MenuType;
        import net.minecraftforge.registries.ForgeRegistries;

        public final class CatalogIdentity {
            public static boolean hasMenu(MenuType<?> menu) {
                return ForgeRegistries.CONTAINERS.containsValue(menu);
            }
            public static ResourceLocation menuName(MenuType<?> menu) {
                return ForgeRegistries.CONTAINERS.getKey(menu);
            }
            public static Optional<ResourceKey<MenuType<?>>> menuKey(MenuType<?> menu) {
                return ForgeRegistries.CONTAINERS.getResourceKey(menu);
            }
            public static boolean hasProfession(VillagerProfession job) {
                return ForgeRegistries.PROFESSIONS.containsValue(job);
            }
            public static ResourceLocation professionName(VillagerProfession job) {
                return ForgeRegistries.PROFESSIONS.getKey(job);
            }
            public static Optional<ResourceKey<VillagerProfession>> professionKey(VillagerProfession job) {
                return ForgeRegistries.PROFESSIONS.getResourceKey(job);
            }
        }
    """.trimIndent() + "\n"

    private fun identityRoute(text: String) {
        val after = text.replace(".CONTAINERS.", ".MENU_TYPES.")
            .replace(".PROFESSIONS.", ".VILLAGER_PROFESSIONS.")
        route("CatalogIdentity", text, after, listOf(12, 15, 18, 21, 24, 27),
            listOf("CONTAINERS", "CONTAINERS", "CONTAINERS", "PROFESSIONS", "PROFESSIONS", "PROFESSIONS"))
    }

    @Test fun activePresenceDefaultKeyAndInactiveOwnerLookupsStayDistinct() = identityRoute(catalogIdentity)

    @Test fun qualifiedReaderGroupsCanKeepBothLookupDirections() {
        val both = catalogIdentity.replace("hasProfession(VillagerProfession job)", "hasProfession(ResourceLocation id)")
            .replace("containsValue(job)", "containsKey(id)")
            .replace("ResourceLocation menuName(MenuType<?> menu)", "MenuType<?> menuByName(ResourceLocation id)")
            .replace("getKey(menu)", "getValue(id)")
        identityRoute(both)
    }

    @Test fun reverseArgumentsNeedTheActualStockValueOnEachReceiver() {
        for ((old, new) in listOf(
            "MenuType<?> menu" to "MenuType menu",
            "MenuType<?> menu" to "MenuType<? super Object> menu",
            "MenuType<?> menu" to "VillagerProfession menu",
            "VillagerProfession job" to "VillagerProfession<?> job",
            "VillagerProfession job" to "ResourceLocation job",
            "VillagerProfession job" to "MenuType<?> job",
            "net.minecraft.world.entity.npc.VillagerProfession" to "other.VillagerProfession",
            "net.minecraft.world.inventory.MenuType" to "other.MenuType",
            "CONTAINERS.getKey(menu)" to "PROFESSIONS.getKey(menu)",
        )) {
            assertTrue(old in catalogIdentity)
            holdCatalogLookup(catalogIdentity.replaceFirst(old, new), "CatalogIdentity")
        }
    }

    @Test fun optionalResourceKeyRequiresBothOwnerAndWrappedValue() {
        for ((old, new) in listOf(
            "java.util.Optional" to "other.Optional",
            "net.minecraft.resources.ResourceKey" to "other.ResourceKey",
            "net.minecraft.resources.ResourceLocation" to "other.ResourceLocation",
            "Optional<ResourceKey<MenuType<?>>>" to "Optional<ResourceKey<VillagerProfession>>",
            "Optional<ResourceKey<MenuType<?>>>" to "Optional<ResourceKey<MenuType>>",
            "Optional<ResourceKey<VillagerProfession>>" to "Optional<VillagerProfession>",
            "Optional<ResourceKey<VillagerProfession>>" to "ResourceKey<VillagerProfession>",
            "boolean hasProfession" to "Boolean hasProfession",
            "ResourceLocation menuName" to "Object menuName",
        )) {
            assertTrue(old in catalogIdentity)
            holdCatalogLookup(catalogIdentity.replaceFirst(old, new), "CatalogIdentity")
        }
    }

    @Test fun aComputedOrConvertedReverseQueryHoldsTheWholeReaderGroup() {
        for ((old, new) in listOf(
            "getResourceKey(job)" to "getResourceKey(java.util.Objects.requireNonNull(job))",
            "getKey(menu)" to "getKey(null)",
            "getKey(menu)" to "getKey((MenuType<?>) menu)",
            "getKey(job)" to "getKey(job).withPrefix(\"other/\")",
            "getResourceKey(menu)" to "getHolder(menu)",
            "containsValue(job)" to "containsKey(job)",
            "containsValue(menu)" to "containsValue()",
            "containsValue(menu)" to "<MenuType<?>>containsValue(menu)",
        )) {
            assertTrue(old in catalogIdentity)
            holdCatalogLookup(catalogIdentity.replaceFirst(old, new), "CatalogIdentity")
        }
    }

    @Test fun generatedRegistryKeyDeclarationKeepsAllReverseReads() {
        val file = project.resolve("src/generated/java/net/minecraft/resources/ResourceKey.java")
        val text = "package net.minecraft.resources; public final class ResourceKey<T> {}"
        Files.createDirectories(file.parent)
        Files.writeString(file, text)
        holdCatalogLookup(catalogIdentity, "CatalogIdentity")
        assertEquals(text, Files.readString(file))
    }

    @Test fun reverseGroupRetainsCrLfAndSurroundingTrivia() {
        identityRoute(catalogIdentity.replace("return ForgeRegistries.", "return\tForgeRegistries.")
            .replace("(job);", "(/* value */ job); // CONTAINERS PROFESSIONS")
            .replace("\n", "\r\n"))
    }

    private val catalogIndex = """
        package orchard;

        import java.util.Collection;
        import java.util.Map;
        import java.util.Optional;
        import java.util.Set;
        import net.minecraft.core.Holder;
        import net.minecraft.core.Registry;
        import net.minecraft.resources.ResourceKey;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.entity.npc.VillagerProfession;
        import net.minecraft.world.inventory.MenuType;
        import net.minecraftforge.registries.ForgeRegistries;

        public final class CatalogIndex {
            public static ResourceLocation menuRegistryName() {
                return ForgeRegistries.CONTAINERS.getRegistryName();
            }
            public static ResourceKey<Registry<MenuType<?>>> menuRegistryKey() {
                return ForgeRegistries.CONTAINERS.getRegistryKey();
            }
            public static ResourceLocation defaultProfession() {
                return ForgeRegistries.PROFESSIONS.getDefaultKey();
            }
            public static boolean noProfessions() {
                return ForgeRegistries.PROFESSIONS.isEmpty();
            }
            public static Set<ResourceLocation> menuIds() {
                return ForgeRegistries.CONTAINERS.getKeys();
            }
            public static Collection<VillagerProfession> professions() {
                return ForgeRegistries.PROFESSIONS.getValues();
            }
            public static Set<Map.Entry<ResourceKey<MenuType<?>>, MenuType<?>>> menus() {
                return ForgeRegistries.CONTAINERS.getEntries();
            }
            public static Optional<Holder<MenuType<?>>> holderByName(ResourceLocation id) {
                return ForgeRegistries.CONTAINERS.getHolder(id);
            }
            public static Optional<Holder<VillagerProfession>> holderByKey(ResourceKey<VillagerProfession> key) {
                return ForgeRegistries.PROFESSIONS.getHolder(key);
            }
            public static Optional<Holder<MenuType<?>>> holderByValue(MenuType<?> menu) {
                return ForgeRegistries.CONTAINERS.getHolder(menu);
            }
        }
    """.trimIndent() + "\n"

    private fun indexRoute(text: String) {
        val after = text.replace(".CONTAINERS.", ".MENU_TYPES.")
            .replace(".PROFESSIONS.", ".VILLAGER_PROFESSIONS.")
        route("CatalogIndex", text, after, listOf(17, 20, 23, 26, 29, 32, 35, 38, 41, 44),
            listOf("CONTAINERS", "CONTAINERS", "PROFESSIONS", "PROFESSIONS", "CONTAINERS",
                "PROFESSIONS", "CONTAINERS", "CONTAINERS", "PROFESSIONS", "CONTAINERS"))
    }

    @Test fun stockCatalogMetadataViewsAndHolderOverloadsMoveTogether() = indexRoute(catalogIndex)

    @Test fun catalogEntriesCanUseAnExplicitEntryImport() {
        indexRoute(catalogIndex.replace("java.util.Map;", "java.util.Map.Entry;")
            .replace("Set<Map.Entry<", "Set<Entry<")
            .replace("return ForgeRegistries.", "return\tForgeRegistries.")
            .replace(".getEntries();", ".getEntries(); // No copy of CONTAINERS")
            .replace("\n", "\r\n"))
    }

    @Test fun holderKeysAndValuesRetainTheirSeparateGenericRoles() {
        indexRoute(catalogIndex
            .replace("holderByValue(MenuType<?> menu)", "holderByValue(ResourceKey<MenuType<?>> menu)")
            .replace("holderByKey(ResourceKey<VillagerProfession> key)", "holderByKey(VillagerProfession key)"))
    }

    private fun keepIndex(vararg replacements: Pair<String, String>) {
        for ((old, new) in replacements) {
            assertTrue(old in catalogIndex)
            holdCatalogLookup(catalogIndex.replaceFirst(old, new), "CatalogIndex")
        }
    }

    @Test fun catalogKeepsTheRegistryAndValueKeysDistinct() = keepIndex(
        "Registry<MenuType<?>>" to "MenuType<?>",
        "Registry<MenuType<?>>" to "Registry<VillagerProfession>",
        "ResourceLocation defaultProfession" to "Optional<ResourceLocation> defaultProfession",
        "ResourceLocation menuRegistryName" to "Object menuRegistryName",
        "boolean noProfessions" to "Boolean noProfessions",
        "getRegistryName()" to "getRegistryName(null)",
        "noProfessions()" to "noProfessions(VillagerProfession ignored)",
        "getDefaultKey()" to "getDefaultKey(id)",
    )

    @Test fun catalogViewsRequireLiveNativeShapesAndExactEntries() = keepIndex(
        "ForgeRegistries.CONTAINERS.getKeys()" to "Set.copyOf(ForgeRegistries.CONTAINERS.getKeys())",
        "getEntries()" to "getEntries().stream().toList()",
        "java.util.Map" to "other.Map",
        "java.util.Collection" to "other.Collection",
        "Set<ResourceLocation>" to "Collection<ResourceLocation>",
        "Collection<VillagerProfession>" to "Collection<MenuType<?>>",
        "Map.Entry<ResourceKey<MenuType<?>>, MenuType<?>>" to "Map.Entry<ResourceLocation, MenuType<?>>",
        "Map.Entry<ResourceKey<MenuType<?>>, MenuType<?>>" to "Map.Entry<ResourceKey<MenuType<?>>, VillagerProfession>",
    )

    @Test fun holderRequiresTheExactStockResultAndAnUntouchedParameter() = keepIndex(
        "net.minecraft.core.Holder" to "other.Holder",
        "java.util.Optional" to "other.Optional",
        "Optional<Holder<MenuType<?>>>" to "Holder<MenuType<?>>",
        "Optional<Holder<MenuType<?>>>" to "Optional<Holder<VillagerProfession>>",
        "holderByKey(ResourceKey<VillagerProfession> key)" to "holderByKey(ResourceKey<MenuType<?>> key)",
        "holderByValue(MenuType<?> menu)" to "holderByValue(MenuType menu)",
        "holderByName(ResourceLocation id)" to "holderByName(VillagerProfession id)",
        "getHolder(key)" to "getHolder(key.location())",
        "getHolder(menu)" to "getHolder(null)",
        "getHolder(id)" to "getHolder(id).orElseThrow()",
        "getHolder(id)" to "getHolder()",
    )

    @Test fun catalogDoesNotAcquireRegistrationOrSerializerMethods() = keepIndex(
        "getRegistryName()" to "getRegistrySuperType()",
        "getEntries()" to "getCodec()",
        "getValues()" to "getValuesCollection()",
        "getKeys()" to "getSlaveMap()",
        "getHolder(menu)" to "register(menu)",
    )

    @Test fun generatedHolderWithTheSameNamePreventsAnyCatalogChange() {
        val file = project.resolve("src/generated/java/net/minecraft/core/Holder.java")
        val text = "package net.minecraft.core; public interface Holder<T> {}"
        Files.createDirectories(file.parent)
        Files.writeString(file, text)
        holdCatalogLookup(catalogIndex, "CatalogIndex")
        assertEquals(text, Files.readString(file))
    }

    private val mixedTable = """
        package orchard;

        import net.minecraft.world.entity.EntityType;
        import net.minecraft.world.entity.npc.VillagerProfession;
        import net.minecraft.world.inventory.MenuType;
        import net.minecraft.world.level.block.entity.BlockEntityType;
        import net.minecraftforge.registries.DeferredRegister;
        import net.minecraftforge.registries.ForgeRegistries;

        public final class RegistrationTables {
            private static final String DOMAIN = "orchard";
            public static final DeferredRegister<EntityType<?>> ACTORS =
                DeferredRegister.create(ForgeRegistries.ENTITIES, DOMAIN);
            public static final DeferredRegister<MenuType<?>> SCREENS =
                DeferredRegister.create(ForgeRegistries.CONTAINERS, DOMAIN);
            public static final DeferredRegister<BlockEntityType<?>> DECOR =
                DeferredRegister.create(ForgeRegistries.BLOCK_ENTITIES, DOMAIN);
            public static final DeferredRegister<VillagerProfession> JOBS =
                DeferredRegister.create(ForgeRegistries.PROFESSIONS, DOMAIN);
        }
    """.trimIndent() + "\n"

    private val withStableNeighbors = mixedTable
        .replace("import net.minecraft.world.level.block.entity.BlockEntityType;",
            "import net.minecraft.world.item.Item;\nimport net.minecraft.world.level.block.Block;\n" +
                "import net.minecraft.world.level.block.entity.BlockEntityType;")
        .replace("}\n",
            "    public static final DeferredRegister<Item> FRUIT = DeferredRegister.create(ForgeRegistries.ITEMS, DOMAIN);\n" +
                "    public static final DeferredRegister<Block> TREES = DeferredRegister.create(ForgeRegistries.BLOCKS, DOMAIN);\n}\n")

    private fun mixedTableRoute(text: String, delta: Int = 0) {
        val expected = text.replace(".ENTITIES,", ".ENTITY_TYPES,")
            .replace(".BLOCK_ENTITIES,", ".BLOCK_ENTITY_TYPES,")
            .replace(".CONTAINERS,", ".MENU_TYPES,")
            .replace(".PROFESSIONS,", ".VILLAGER_PROFESSIONS,")
        route("RegistrationTables", text, expected, listOf(13, 15, 17, 19).map { it + delta },
            listOf("ENTITIES", "CONTAINERS", "BLOCK_ENTITIES", "PROFESSIONS"))
    }

    @Test fun allActiveHandlesInADeclarationTableMoveTogether() = mixedTableRoute(mixedTable)

    @Test fun itemAndBlockNeighborsAreVerifiedButNotRenamed() = mixedTableRoute(withStableNeighbors, 2)

    @Test fun declarationOrderAndLiteralDomainTriviaRemainUntouched() {
        val input = mixedTable.replace("    private static final String DOMAIN = \"orchard\";\n", "")
            .replace(", DOMAIN);", ", /* domain */ \"orchard\");")
            .replace("ForgeRegistries.", "ForgeRegistries /* active */ .")
            .replace("\n", "\r\n")
        mixedTableRoute(input, -1)
    }

    private fun holdMixedTable(text: String) {
        val file = write(text, "orchard/RegistrationTables")
        val pass = ForgeRegistryFieldRenames().withOrdinaryImports(ForwardOutput()).withQualifiedRegisters(true)
        val preview = pass.analyze(project)
        assertEquals(0, preview.errorCount)
        assertTrue(preview.changes.isEmpty() && preview.acceptedMatches.isEmpty())
        assertEquals(listOf("src/main/java/orchard/RegistrationTables.java: unproved qualified DeferredRegister field group"),
            preview.skipped)
        assertEquals(text, Files.readString(file))
        assertEquals(preview, pass.apply(project))
        assertEquals(text, Files.readString(file))
    }

    @Test fun computedDomainsDoNotLeaveOnlyTheEntityHalfMigrated() {
        holdMixedTable(mixedTable.replace("PROFESSIONS, DOMAIN", "PROFESSIONS, DOMAIN.trim()"))
        holdMixedTable(mixedTable.replace("ENTITIES, DOMAIN", "ENTITIES, DOMAIN.toString()"))
    }

    @Test fun allFourPayloadsMustStillBelongToTheirOwnRegisters() {
        holdMixedTable(mixedTable.replace("EntityType<?>> ACTORS", "EntityType> ACTORS"))
        holdMixedTable(mixedTable.replace("BlockEntityType<?>>", "BlockEntityType<? extends Object>>"))
        holdMixedTable(mixedTable.replace("MenuType<?>>", "EntityType<?>>"))
        holdMixedTable(mixedTable.replace("<VillagerProfession>", "<MenuType<?>>"))
        holdMixedTable(withStableNeighbors.replace(".ITEMS,", ".BLOCKS,"))
        holdMixedTable(withStableNeighbors.replace("<Block> TREES", "<Item> TREES"))
    }

    @Test fun aKeyOrAlternateFactoryIsNotAnActiveTableEntry() {
        holdMixedTable(mixedTable.replace("ForgeRegistries.ENTITIES,", "ForgeRegistries.Keys.ENTITY_TYPES,"))
        holdMixedTable(mixedTable.replace("create(ForgeRegistries.CONTAINERS,",
            "createOptional(ForgeRegistries.Keys.CONTAINER_TYPES,"))
        holdMixedTable(mixedTable.replace("create(ForgeRegistries.PROFESSIONS,", "defer(ForgeRegistries.PROFESSIONS,"))
    }

    @Test fun locallyDefinedPayloadsHoldEveryEntryIncludingEarlierOnes() {
        val file = project.resolve("src/generated/java/net/minecraft/world/level/block/Block.java")
        val source = "package net.minecraft.world.level.block; public class Block {}"
        Files.createDirectories(file.parent)
        Files.writeString(file, source)
        holdMixedTable(withStableNeighbors)
        assertEquals(source, Files.readString(file))
    }

    @Test fun preselectedProfilesRetainOnlyTheirPreviousEntityEdits() {
        val file = write(mixedTable, "orchard/RegistrationTables")
        val pass = ForgeRegistryFieldRenames().withOrdinaryImports(ForwardOutput()).withQualifiedRegisters(false)
        val preview = pass.analyze(project)
        assertEquals(listOf("ENTITIES", "BLOCK_ENTITIES"), preview.changes.map { it.before })
        assertEquals(0, preview.errorCount)
        assertTrue(preview.skipped.isEmpty())
        assertEquals(preview, pass.apply(project))
        assertEquals(mixedTable.replace(".ENTITIES,", ".ENTITY_TYPES,")
            .replace(".BLOCK_ENTITIES,", ".BLOCK_ENTITY_TYPES,"), Files.readString(file))
    }

    private val registryNames = """
        package orchard;

        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.entity.EntityType;
        import net.minecraft.world.entity.npc.VillagerProfession;
        import net.minecraft.world.inventory.MenuType;
        import net.minecraft.world.level.block.entity.BlockEntityType;
        import net.minecraftforge.registries.ForgeRegistries;

        public final class RegistryNames {
            public static ResourceLocation id(EntityType<?> type) {
                return ForgeRegistries.ENTITIES.getKey(type);
            }
            public static ResourceLocation id(MenuType<?> type) {
                return ForgeRegistries.CONTAINERS.getKey(type);
            }
            public static ResourceLocation id(BlockEntityType<?> type) {
                return ForgeRegistries.BLOCK_ENTITIES.getKey(type);
            }
            public static ResourceLocation id(VillagerProfession job) {
                return ForgeRegistries.PROFESSIONS.getKey(job);
            }
        }
    """.trimIndent() + "\n"

    private val stableNames = registryNames
        .replace("import net.minecraft.world.inventory.MenuType;\n", "import net.minecraft.world.inventory.MenuType;\n" +
            "import net.minecraft.world.item.Item;\nimport net.minecraft.world.level.block.Block;\n")
        .removeSuffix("}\n") + """
            public static ResourceLocation id(Item item) {
                return ForgeRegistries.ITEMS.getKey(item);
            }
            public static ResourceLocation id(Block block) {
                return ForgeRegistries.BLOCKS.getKey(block);
            }
        }
    """.trimIndent() + "\n"

    private fun registryNamesRoute(text: String, delta: Int = 0) {
        val expected = text.replace(".ENTITIES.", ".ENTITY_TYPES.")
            .replace(".BLOCK_ENTITIES.", ".BLOCK_ENTITY_TYPES.")
            .replace(".CONTAINERS.", ".MENU_TYPES.")
            .replace(".PROFESSIONS.", ".VILLAGER_PROFESSIONS.")
        route("RegistryNames", text, expected, listOf(12, 15, 18, 21).map { it + delta },
            listOf("ENTITIES", "CONTAINERS", "BLOCK_ENTITIES", "PROFESSIONS"))
    }

    @Test fun reverseIndexMovesEveryOverloadAndPreservesTheNativeDefault() =
        registryNamesRoute(registryNames)

    @Test fun stableItemAndBlockNamesParticipateInOverloadChecksWithoutEdits() =
        registryNamesRoute(stableNames, 2)

    @Test fun optionalTypedKeysKeepTheirOwnOwnerLookup() {
        var text = registryNames.replace("import net.minecraft.resources.ResourceLocation;",
            "import java.util.Optional;\nimport net.minecraft.resources.ResourceKey;")
            .replace(".getKey(", ".getResourceKey(")
        for (type in listOf("EntityType<?>", "MenuType<?>", "BlockEntityType<?>", "VillagerProfession")) {
            text = text.replace("ResourceLocation id($type ", "Optional<ResourceKey<$type>> key($type ")
        }
        registryNamesRoute(text, 1)
    }

    @Test fun oneConvertedParameterStopsTheEntireOverloadedIndex() {
        holdCatalogLookup(registryNames.replace("CONTAINERS.getKey(type)",
            "CONTAINERS.getKey(java.util.Objects.requireNonNull(type))"), "RegistryNames")
    }

    @Test fun erasureNotReturnTypeSeparatesNativeIndexOverloads() {
        var text = registryNames.replace("import net.minecraft.resources.ResourceLocation;",
            "import java.util.Optional;\nimport net.minecraft.core.Holder;\nimport net.minecraft.resources.ResourceKey;")
            .replace(".getKey(", ".getHolder(")
        for (type in listOf("EntityType<?>", "MenuType<?>", "BlockEntityType<?>", "VillagerProfession")) {
            text = text.replace("ResourceLocation id($type ", "Optional<Holder<$type>> holder(ResourceKey<$type> ")
        }
        holdCatalogLookup(text, "RegistryNames")
    }

    @Test fun wrongStablePayloadOrOwnerCannotAuthorizeASubset() {
        holdCatalogLookup(stableNames.replace("id(Item item)", "id(Object item)"), "RegistryNames")
        holdCatalogLookup(stableNames.replace("import net.minecraft.world.item.Item;",
            "import orchard.model.Item;"), "RegistryNames")
    }

    @Test fun generatedRegistryBindingsKeepEachReaderUnchanged() {
        val leaf = project.resolve("src/generated/java/net/minecraft/world/inventory/MenuType.java")
        val source = "package net.minecraft.world.inventory; public class MenuType<T> {}"
        Files.createDirectories(leaf.parent)
        Files.writeString(leaf, source)
        holdCatalogLookup(registryNames, "RegistryNames")
        assertEquals(source, Files.readString(leaf))
    }

    @Test fun claimedSourcesKeepTheIndependentEntityHandlePolicy() {
        val file = write(registryNames, "orchard/RegistryNames")
        val pass = ForgeRegistryFieldRenames().withOrdinaryImports(ForwardOutput()).withQualifiedRegisters(false)
        val preview = pass.analyze(project)
        assertEquals(0, preview.errorCount)
        assertTrue(preview.skipped.isEmpty())
        assertEquals(listOf("ENTITIES", "BLOCK_ENTITIES"), preview.changes.map { it.before })
        assertEquals(registryNames, Files.readString(file))
        assertEquals(preview, pass.apply(project))
        assertEquals(registryNames.replace(".ENTITIES.", ".ENTITY_TYPES.")
            .replace(".BLOCK_ENTITIES.", ".BLOCK_ENTITY_TYPES."), Files.readString(file))
    }

    private val linkHandles = """
        package orchard;

        import net.minecraft.core.particles.ParticleType;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.sounds.SoundEvent;
        import net.minecraft.stats.StatType;
        import net.minecraft.world.effect.MobEffect;
        import net.minecraft.world.entity.ai.attributes.Attribute;
        import net.minecraft.world.entity.ai.memory.MemoryModuleType;
        import net.minecraft.world.entity.ai.sensing.SensorType;
        import net.minecraft.world.entity.ai.village.poi.PoiType;
        import net.minecraft.world.entity.schedule.Activity;
        import net.minecraft.world.entity.schedule.Schedule;
        import net.minecraft.world.item.alchemy.Potion;
        import net.minecraft.world.item.crafting.RecipeSerializer;
        import net.minecraft.world.item.enchantment.Enchantment;
        import net.minecraft.world.level.material.Fluid;
        import net.minecraftforge.registries.ForgeRegistries;
        import net.minecraftforge.registries.RegistryObject;

        public final class RegistryHandles {
            private static final String OWNER = "orchard";
            public static final RegistryObject<Fluid> SAP =
                RegistryObject.of(new ResourceLocation(OWNER, "sap"), ForgeRegistries.Keys.FLUIDS, OWNER);
            public static final RegistryObject<MobEffect> CALM =
                RegistryObject.of(new ResourceLocation(OWNER, "calm"), ForgeRegistries.Keys.MOB_EFFECTS, OWNER);
            public static final RegistryObject<Potion> TEA =
                RegistryObject.of(new ResourceLocation(OWNER, "tea"), ForgeRegistries.Keys.POTIONS, OWNER);
            public static final RegistryObject<Attribute> LUCK =
                RegistryObject.of(new ResourceLocation(OWNER, "luck"), ForgeRegistries.Keys.ATTRIBUTES, OWNER);
            public static final RegistryObject<SoundEvent> CHIME =
                RegistryObject.of(new ResourceLocation(OWNER, "chime"), ForgeRegistries.Keys.SOUND_EVENTS, OWNER);
            public static final RegistryObject<Enchantment> HARVEST =
                RegistryObject.of(new ResourceLocation(OWNER, "harvest"), ForgeRegistries.Keys.ENCHANTMENTS, OWNER);
            public static final RegistryObject<PoiType> PRESS =
                RegistryObject.of(new ResourceLocation(OWNER, "press"), ForgeRegistries.Keys.POI_TYPES, OWNER);
            public static final RegistryObject<Schedule> MARKET =
                RegistryObject.of(new ResourceLocation(OWNER, "market"), ForgeRegistries.Keys.SCHEDULES, OWNER);
            public static final RegistryObject<Activity> PRUNE =
                RegistryObject.of(new ResourceLocation(OWNER, "prune"), ForgeRegistries.Keys.ACTIVITIES, OWNER);
            public static final RegistryObject<StatType<?>> YIELD =
                RegistryObject.of(new ResourceLocation(OWNER, "yield"), ForgeRegistries.Keys.STAT_TYPES, OWNER);
            public static final RegistryObject<ParticleType<?>> BLOSSOM =
                RegistryObject.of(new ResourceLocation(OWNER, "blossom"), ForgeRegistries.Keys.PARTICLE_TYPES, OWNER);
            public static final RegistryObject<RecipeSerializer<?>> JUICE =
                RegistryObject.of(new ResourceLocation(OWNER, "juice"), ForgeRegistries.Keys.RECIPE_SERIALIZERS, OWNER);
            public static final RegistryObject<MemoryModuleType<?>> ORCHARD =
                RegistryObject.of(new ResourceLocation(OWNER, "orchard"), ForgeRegistries.Keys.MEMORY_MODULE_TYPES, OWNER);
            public static final RegistryObject<SensorType<?>> GARDEN =
                RegistryObject.of(new ResourceLocation(OWNER, "garden"), ForgeRegistries.Keys.SENSOR_TYPES, OWNER);
        }
    """.trimIndent() + "\n"

    @Test fun requiredRegistryLinksKeepNativePayloadsAndCallerIds() =
        factoryRoute(linkHandles, (24..50 step 2).toList())

    @Test fun stableLinksAndAnExistingRequiredMenuMoveAsOneGroup() {
        val before = """
            package orchard;

            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.sounds.SoundEvent;
            import net.minecraft.world.inventory.MenuType;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraftforge.registries.RegistryObject;

            public final class CatalogLinks {
                private static final String OWNER = "orchard";
                public static final RegistryObject<SoundEvent> CHIME =
                    RegistryObject.of(new ResourceLocation(OWNER, "chime"), ForgeRegistries.Keys.SOUND_EVENTS, OWNER);
                public static final RegistryObject<MenuType<?>> PRESS =
                    RegistryObject.create(new ResourceLocation(OWNER, "press"), ForgeRegistries.Keys.CONTAINER_TYPES, OWNER);
            }
        """.trimIndent() + "\n"
        val after = before.replace("RegistryObject.of(", "RegistryObject.create(")
            .replace("Keys.CONTAINER_TYPES", "Keys.MENU_TYPES")
        val file = write(before, "orchard/CatalogLinks")
        val plan = MigrationRoutes.planner.plan(
            PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.19.2")
        )
        val context = MigrationEngine.context(plan, allowExperimental = true)
        val options = PipelineOptions(offline = true)
        val preview = MigrationEngine.run(project, context, options, dryRun = true)
        assertEquals(before, Files.readString(file))
        val applied = MigrationEngine.run(project, context, options)
        for (run in listOf(preview, applied)) {
            assertEquals(0, run.totalSkipped)
            assertEquals(0, run.totalErrors)
            assertEquals(2, run.totalChanges)
            val pass = run.passResults.single { factoryRule in it.registeredRuleIds }
            assertEquals(listOf(factoryRule, rule), pass.acceptedMatches)
            assertEquals(listOf(12, 14), pass.changes.map { it.line })
        }
        assertEquals(after, Files.readString(file))
        val replay = MigrationEngine.run(project, context, options, dryRun = true)
        assertEquals(0, replay.totalChanges + replay.totalSkipped + replay.totalErrors)
    }

    @Test fun oneComputedCallerHoldsEveryRequiredLink() =
        holdFactories(linkHandles.replace("Keys.SOUND_EVENTS, OWNER", "Keys.SOUND_EVENTS, OWNER.trim()"), keyed = true)

    @Test fun oneWrongKeyOrForeignPayloadHoldsSiblingLinks() {
        holdFactories(linkHandles.replace("Keys.SOUND_EVENTS", "Keys.FLUIDS"), keyed = true)
        holdFactories(linkHandles.replace("net.minecraft.sounds.SoundEvent", "other.SoundEvent"), keyed = true)
    }

    @Test fun theWildcardMustMatchTheDeclaredRegistryKey() {
        for (argument in listOf("ParticleType", "ParticleType<? extends Object>", "ParticleType<Object>")) {
            holdFactories(linkHandles.replace("ParticleType<?>", argument), keyed = true)
        }
        holdFactories(linkHandles.replace("RegistryObject<SoundEvent>", "RegistryObject<SoundEvent<?>>"), keyed = true)
    }

    @Test fun anOptionalLinkCannotAuthorizeItsRequiredNeighbors() =
        holdFactories(linkHandles.replaceFirst("RegistryObject.of(", "RegistryObject.createOptional("), keyed = true)

    @Test fun aGeneratedStockPayloadDeclarationHoldsItsWholeGroup() {
        val text = "package net.minecraft.sounds; public class SoundEvent {}"
        val file = project.resolve("src/generated/java/net/minecraft/sounds/SoundEvent.java")
        Files.createDirectories(file.parent)
        Files.writeString(file, text)
        holdFactories(linkHandles, keyed = true)
        assertEquals(text, Files.readString(file))
    }

    @Test fun stableLinkFactoriesDoNotEnterARestrictedProfile() {
        val file = write(linkHandles, "orchard/RegistryHandles")
        val pass = ForgeRegistryFieldRenames().withOrdinaryImports(ForwardOutput())
            .withQualifiedRegisters(false)
        val preview = pass.analyze(project)
        assertEquals(preview, pass.apply(project))
        assertEquals(0, preview.errorCount)
        assertTrue(preview.changes.isEmpty() && preview.skipped.isEmpty() && preview.acceptedMatches.isEmpty())
        assertEquals(linkHandles, Files.readString(file))
    }

    private val keyedCatalogWithNeighbors = """
        package orchard;

        import net.minecraft.core.particles.ParticleType;
        import net.minecraft.sounds.SoundEvent;
        import net.minecraft.world.entity.EntityType;
        import net.minecraft.world.inventory.MenuType;
        import net.minecraft.world.item.Item;
        import net.minecraftforge.registries.DeferredRegister;
        import net.minecraftforge.registries.ForgeRegistries;

        public final class CatalogRegisters {
            private static final String DOMAIN = "orchard";
            public static final DeferredRegister<Item> PRODUCE =
                DeferredRegister.create(ForgeRegistries.Keys.ITEMS, DOMAIN);
            public static final DeferredRegister<MenuType<?>> PRESS =
                DeferredRegister.create(ForgeRegistries.Keys.CONTAINER_TYPES, DOMAIN);
            public static final DeferredRegister<ParticleType<?>> BLOSSOM =
                DeferredRegister.create(ForgeRegistries.Keys.PARTICLE_TYPES, DOMAIN);
            public static final DeferredRegister<SoundEvent> CHIMES =
                DeferredRegister.create(ForgeRegistries.Keys.SOUND_EVENTS, DOMAIN);
            public static final DeferredRegister<EntityType<?>> POLLINATORS =
                DeferredRegister.create(ForgeRegistries.Keys.ENTITY_TYPES, DOMAIN);
        }
    """.trimIndent() + "\n"

    @Test fun requiredMenuStaysOnTheKeyOverloadWithUnchangedAdjacentKeys() {
        val before = keyedCatalogWithNeighbors
        route("CatalogRegisters", before, before.replace("Keys.CONTAINER_TYPES", "Keys.MENU_TYPES"),
            listOf(16), listOf("CONTAINER_TYPES"))
    }

    @Test fun everyStockKeyKeepsItsExactPayloadAndOrder() {
        val entries = listOf(
            Triple("FLUIDS", "Fluid", "net.minecraft.world.level.material.Fluid"),
            Triple("MOB_EFFECTS", "MobEffect", "net.minecraft.world.effect.MobEffect"),
            Triple("POTIONS", "Potion", "net.minecraft.world.item.alchemy.Potion"),
            Triple("ATTRIBUTES", "Attribute", "net.minecraft.world.entity.ai.attributes.Attribute"),
            Triple("SOUND_EVENTS", "SoundEvent", "net.minecraft.sounds.SoundEvent"),
            Triple("ENCHANTMENTS", "Enchantment", "net.minecraft.world.item.enchantment.Enchantment"),
            Triple("POI_TYPES", "PoiType", "net.minecraft.world.entity.ai.village.poi.PoiType"),
            Triple("SCHEDULES", "Schedule", "net.minecraft.world.entity.schedule.Schedule"),
            Triple("ACTIVITIES", "Activity", "net.minecraft.world.entity.schedule.Activity"),
            Triple("STAT_TYPES", "StatType<?>", "net.minecraft.stats.StatType"),
            Triple("PARTICLE_TYPES", "ParticleType<?>", "net.minecraft.core.particles.ParticleType"),
            Triple("RECIPE_SERIALIZERS", "RecipeSerializer<?>", "net.minecraft.world.item.crafting.RecipeSerializer"),
            Triple("MEMORY_MODULE_TYPES", "MemoryModuleType<?>", "net.minecraft.world.entity.ai.memory.MemoryModuleType"),
            Triple("SENSOR_TYPES", "SensorType<?>", "net.minecraft.world.entity.ai.sensing.SensorType"),
            Triple("ITEMS", "Item", "net.minecraft.world.item.Item"),
            Triple("BLOCKS", "Block", "net.minecraft.world.level.block.Block"),
            Triple("ENTITY_TYPES", "EntityType<?>", "net.minecraft.world.entity.EntityType"),
            Triple("BLOCK_ENTITY_TYPES", "BlockEntityType<?>", "net.minecraft.world.level.block.entity.BlockEntityType"),
            Triple("VILLAGER_PROFESSIONS", "VillagerProfession", "net.minecraft.world.entity.npc.VillagerProfession"),
            Triple("CONTAINER_TYPES", "MenuType<?>", "net.minecraft.world.inventory.MenuType"),
        )
        val before = buildString {
            appendLine("package orchard;")
            appendLine("import net.minecraftforge.registries.DeferredRegister;")
            appendLine("import net.minecraftforge.registries.ForgeRegistries;")
            for (entry in entries) appendLine("import ${entry.third};")
            appendLine("public final class CatalogRegisters {")
            for ((key, payload) in entries) {
                appendLine("    static final DeferredRegister<$payload> TABLE_$key = " +
                    "DeferredRegister.create(ForgeRegistries.Keys.$key, \"orchard\");")
            }
            appendLine("}")
        }
        val after = before.replace("Keys.CONTAINER_TYPES,", "Keys.MENU_TYPES,")
        route("CatalogRegisters", before, after, listOf(44), listOf("CONTAINER_TYPES"))
    }

    @Test fun siblingPayloadMismatchRetainsTheMenuKey() {
        for ((old, replacement) in listOf(
            "Keys.ITEMS" to "Keys.SOUND_EVENTS",
            "Keys.ENTITY_TYPES" to "Keys.BLOCK_ENTITY_TYPES",
            "net.minecraft.sounds.SoundEvent" to "orchard.api.SoundEvent",
            "ParticleType<?>" to "ParticleType",
            "ParticleType<?>" to "ParticleType<? extends Object>",
            "DeferredRegister<Item>" to "DeferredRegister<Item<?>>",
        )) {
            assertTrue(old in keyedCatalogWithNeighbors)
            holdCatalog(keyedCatalogWithNeighbors.replace(old, replacement))
        }
    }

    @Test fun aSiblingMustUseTheSameRequiredKeyOverload() {
        for (replacement in listOf(
            "createOptional(ForgeRegistries.Keys.PARTICLE_TYPES, DOMAIN)",
            "create(ForgeRegistries.Keys.PARTICLE_TYPES.location(), DOMAIN)",
            "create(ForgeRegistries.PARTICLE_TYPES, DOMAIN)",
            "create(ForgeRegistries.Keys.PARTICLE_TYPES, DOMAIN.trim())",
        )) holdCatalog(keyedCatalogWithNeighbors.replace(
            "create(ForgeRegistries.Keys.PARTICLE_TYPES, DOMAIN)", replacement))
    }

    @Test fun aGeneratedSiblingTypeHoldsTheEntireKeyTable() {
        val code = "package net.minecraft.world.entity; public class EntityType<T> {}"
        val file = project.resolve("src/generated/java/net/minecraft/world/entity/EntityType.java")
        Files.createDirectories(file.parent)
        Files.writeString(file, code)
        holdCatalog(keyedCatalogWithNeighbors)
        assertEquals(code, Files.readString(file))
    }

    @Test fun aRequiredKeyTableCannotEnterAnExplicitProfile() {
        val file = write(keyedCatalogWithNeighbors, "orchard/CatalogRegisters")
        val pass = ForgeRegistryFieldRenames().withOrdinaryImports(ForwardOutput())
            .withQualifiedRegisters(false)
        val preview = pass.analyze(project)
        assertEquals(preview, pass.apply(project))
        assertEquals(0, preview.errorCount)
        assertTrue(preview.skipped.isEmpty() && preview.changes.isEmpty() && preview.acceptedMatches.isEmpty())
        assertEquals(keyedCatalogWithNeighbors, Files.readString(file))
    }

    private val catalogWithParts = """
        package orchard;

        import net.minecraft.world.entity.npc.VillagerProfession;
        import net.minecraft.world.inventory.MenuType;
        import net.minecraft.world.item.Item;
        import net.minecraft.world.level.block.Block;
        import net.minecraftforge.registries.DeferredRegister;
        import net.minecraftforge.registries.ForgeRegistries;

        public final class CatalogRegisters {
            private static final String DOMAIN = "orchard";
            public static final DeferredRegister<Block> STANDS =
                DeferredRegister.create(ForgeRegistries.BLOCKS, DOMAIN);
            public static final DeferredRegister<MenuType<?>> SCREENS =
                DeferredRegister.create(ForgeRegistries.CONTAINERS, DOMAIN);
            public static final DeferredRegister<Item> GOODS =
                DeferredRegister.create(ForgeRegistries.ITEMS, DOMAIN);
            public static final DeferredRegister<VillagerProfession> TRADERS =
                DeferredRegister.create(ForgeRegistries.PROFESSIONS, DOMAIN);
        }
    """.trimIndent() + "\n"

    @Test fun activeItemAndBlockDeclarationsDoNotRequireAnEntityTable() =
        catalogRoute(catalogWithParts, listOf(15, 19))

    @Test fun aSingleMenuAmongStableHandlesPreservesLiteralIdsAndFormatting() {
        val before = catalogWithParts.substringBefore("    public static final DeferredRegister<VillagerProfession>")
            .replace("    private static final String DOMAIN = \"orchard\";\n", "")
            .replace(", DOMAIN);", ", /* domain */ \"orchard\");")
            .replace("Registries.", "Registries\t.")
            .plus("}\n").replace("\n", "\r\n")
        val after = before.replace(".CONTAINERS,", ".MENU_TYPES,")
        route("CatalogRegisters", before, after, listOf(14), listOf("CONTAINERS"))
    }

    @Test fun anUnprovedActiveSiblingBlocksBothCatalogChanges() {
        for ((from, to) in listOf(
            "ForgeRegistries.ITEMS" to "ForgeRegistries.Keys.ITEMS",
            "ForgeRegistries.BLOCKS" to "ForgeRegistries.ITEMS",
            "net.minecraft.world.item.Item" to "other.Item",
            "DeferredRegister<Block>" to "DeferredRegister<Block<?>>",
            "ForgeRegistries.ITEMS, DOMAIN" to "ForgeRegistries.ITEMS, DOMAIN.trim()",
            "create(ForgeRegistries.BLOCKS" to "createOptional(ForgeRegistries.BLOCKS",
        )) {
            assertTrue(from in catalogWithParts)
            holdCatalog(catalogWithParts.replace(from, to))
        }
    }

    @Test fun aGeneratedBlockMustNotAuthorizeAnActiveCatalog() {
        val code = "package net.minecraft.world.level.block; public class Block {}"
        val file = project.resolve("src/generated/java/net/minecraft/world/level/block/Block.java")
        Files.createDirectories(file.parent)
        Files.writeString(file, code)
        holdCatalog(catalogWithParts)
        assertEquals(code, Files.readString(file))
    }

    @Test fun anActiveCatalogWithStablePartsKeepsExistingOwnershipRestrictions() {
        val file = write(catalogWithParts, "orchard/CatalogRegisters")
        for (pass in listOf(
            ForgeRegistryFieldRenames().withOrdinaryImports(ForwardOutput()).withQualifiedRegisters(false),
            engine().withQualifiedRegisters(true),
        )) {
            val preview = pass.analyze(project)
            assertEquals(preview, pass.apply(project))
            assertEquals(0, preview.errorCount)
            assertTrue(preview.changes.isEmpty() && preview.skipped.isEmpty() && preview.acceptedMatches.isEmpty())
            assertEquals(catalogWithParts, Files.readString(file))
        }
    }

    private val catalogNames = """
        package orchard;

        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.entity.npc.VillagerProfession;
        import net.minecraft.world.inventory.MenuType;
        import net.minecraft.world.item.Item;
        import net.minecraft.world.level.block.Block;
        import net.minecraftforge.registries.ForgeRegistries;

        public final class CatalogNames {
            public static ResourceLocation id(Item product) {
                return ForgeRegistries.ITEMS.getKey(product);
            }
            public static ResourceLocation id(MenuType<?> menu) {
                return ForgeRegistries.CONTAINERS.getKey(menu);
            }
            public static ResourceLocation id(Block block) {
                return ForgeRegistries.BLOCKS.getKey(block);
            }
            public static ResourceLocation id(VillagerProfession job) {
                return ForgeRegistries.PROFESSIONS.getKey(job);
            }
        }
    """.trimIndent() + "\n"

    private val catalogPair = """
        package orchard;

        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.entity.npc.VillagerProfession;
        import net.minecraft.world.inventory.MenuType;
        import net.minecraftforge.registries.ForgeRegistries;

        public final class CatalogNames {
            public static ResourceLocation id(MenuType<?> menu) {
                return ForgeRegistries.CONTAINERS.getKey(menu);
            }
            public static ResourceLocation id(VillagerProfession job) {
                return ForgeRegistries.PROFESSIONS.getKey(job);
            }
        }
    """.trimIndent() + "\n"

    private fun catalogNamesRoute(text: String, lines: List<Int>) {
        val expected = text.replace(".CONTAINERS.", ".MENU_TYPES.")
            .replace(".PROFESSIONS.", ".VILLAGER_PROFESSIONS.")
        route("CatalogNames", text, expected, lines, listOf("CONTAINERS", "PROFESSIONS"))
    }

    @Test fun reverseLookupsKeepStableBlocksAndItemsWithoutAnEntityReader() =
        catalogNamesRoute(catalogNames, listOf(15, 21))

    @Test fun twoDifferentNativeValueTypesCanShareAnAccessorName() =
        catalogNamesRoute(catalogPair, listOf(10, 13))

    @Test fun theOriginalKeyFallbackAndTriviaSurviveTogether() {
        val before = catalogNames.replace("getKey(", "getKey( /* retain fallback */ ")
            .replace("return ", "return\t").replace("\n", "\r\n")
        catalogNamesRoute(before, listOf(15, 21))
    }

    @Test fun anErasedKeyParameterCannotDistinguishTwoHolderOverloads() {
        var text = catalogPair.replace("import net.minecraft.resources.ResourceLocation;",
            "import net.minecraft.resources.ResourceKey;\nimport net.minecraft.core.Holder;\nimport java.util.Optional;")
            .replace(".getKey(", ".getHolder(")
        for (type in listOf("MenuType<?>", "VillagerProfession")) {
            text = text.replace("ResourceLocation id($type ",
                "Optional<Holder<$type>> find(ResourceKey<$type> ")
        }
        holdCatalogLookup(text, "CatalogNames")
    }

    @Test fun anUnprovedStableSiblingKeepsBothOverloadedCatalogMethods() {
        for ((from, to) in listOf(
            "ITEMS.getKey(product)" to "ITEMS.getKey(java.util.Objects.requireNonNull(product))",
            "ITEMS.getKey(product)" to "BLOCKS.getKey(product)",
            "net.minecraft.world.item.Item" to "other.Item",
            "Block block" to "Object block",
            "id(Item product)" to "id(Item... product)",
        )) {
            assertTrue(from in catalogNames)
            holdCatalogLookup(catalogNames.replace(from, to), "CatalogNames")
        }
    }

    @Test fun aGeneratedItemDeclarationKeepsOtherCatalogLookups() {
        val code = "package net.minecraft.world.item; public class Item {}"
        val file = project.resolve("src/generated/java/net/minecraft/world/item/Item.java")
        Files.createDirectories(file.parent)
        Files.writeString(file, code)
        holdCatalogLookup(catalogNames, "CatalogNames")
        assertEquals(code, Files.readString(file))
    }

    @Test fun anOverloadedCatalogNeverActivatesARestrictedProfile() {
        val file = write(catalogNames, "orchard/CatalogNames")
        val pass = ForgeRegistryFieldRenames().withOrdinaryImports(ForwardOutput())
            .withQualifiedRegisters(false)
        val preview = pass.analyze(project)
        assertEquals(preview, pass.apply(project))
        assertEquals(0, preview.errorCount)
        assertTrue(preview.changes.isEmpty() && preview.skipped.isEmpty() && preview.acceptedMatches.isEmpty())
        assertEquals(catalogNames, Files.readString(file))
    }
}
