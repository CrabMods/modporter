package com.modporter.rules.backport
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Forge1192RegistryOwnersTest {
    @TempDir lateinit var dir: Path
    private val java get() = dir.resolve("src/main/java/example/Statistics.java")
    private val original = """
        package example;
        import net.minecraft.core.Registry;
        import net.minecraft.core.registries.BuiltInRegistries;
        class Statistics {
            void register() { Registry.register(BuiltInRegistries.CUSTOM_STAT, key(), key()); }
        }
    """.trimIndent()

    @Test fun `migrates only reviewed registry field and removes the replaced import`() {
        java.parent.createDirectories()
        java.writeText(original)
        val dry = Forge1192RegistryOwners.analyze(dir)
        assertTrue(dry.errors.isEmpty(), dry.toString())
        assertEquals(1, dry.changes.size)
        assertEquals(original, java.readText())
        assertEquals(dry, Forge1192RegistryOwners.apply(dir))
        assertContains(java.readText(), "Registry.register(Registry.CUSTOM_STAT, key(), key())")
        assertFalse(java.readText().contains("BuiltInRegistries"))
        val second = Forge1192RegistryOwners.apply(dir)
        assertTrue(second.errors.isEmpty() && second.changes.isEmpty(), second.toString())
    }

    @Test fun `rejects unknown and shadowed old owners without writing even another valid file`() {
        java.parent.createDirectories()
        java.writeText(original)
        val bad = java.parent.resolve("Unknown.java")
        for (input in listOf(original.replace("CUSTOM_STAT", "DYNAMIC_UNKNOWN"),
            original.replace("void register()", "void register(Object BuiltInRegistries)"),
            original.replace("void register()", "void register(BuiltInRegistries type)"))) {
            bad.writeText(input)
            val result = Forge1192RegistryOwners.apply(dir)
            assertTrue(result.errors.isNotEmpty() && result.changes.isEmpty(), result.toString())
            assertEquals(input, bad.readText())
            assertEquals(original, java.readText())
        }
    }

    @Test fun `preserves sound registry lookup and holder key ownership`() {
        java.parent.createDirectories()
        val sound = java.parent.resolve("Audio.java")
        sound.writeText("""
            package example;
            import net.minecraft.core.registries.BuiltInRegistries;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.sounds.SoundEvent;
            class Audio {
                void read(ResourceLocation id) {
                    SoundEvent value = BuiltInRegistries.SOUND_EVENT.get(id);
                    BuiltInRegistries.SOUND_EVENT.getResourceKey(value)
                        .ifPresent(key -> BuiltInRegistries.SOUND_EVENT.getHolderOrThrow(key));
                }
            }
        """.trimIndent())
        val tag = java.parent.resolve("Sounds.java")
        tag.writeText("""
            package example;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.sounds.SoundEvent;
            import net.minecraft.tags.TagKey;
            class Sounds {
                TagKey<SoundEvent> tag(ResourceLocation id) {
                    return TagKey.create(Registries.SOUND_EVENT, id);
                }
            }
        """.trimIndent())
        val result = Forge1192RegistryOwners.apply(dir)
        assertTrue(result.errors.isEmpty(), result.toString())
        assertEquals(4, result.changes.size)
        assertContains(sound.readText(), "Registry.SOUND_EVENT.get(id)")
        assertContains(sound.readText(), "Registry.SOUND_EVENT.getResourceKey(value)")
        assertContains(sound.readText(), "Registry.SOUND_EVENT.getHolderOrThrow(key)")
        assertContains(tag.readText(), "TagKey.create(Registry.SOUND_EVENT_REGISTRY, id)")
        val second = Forge1192RegistryOwners.apply(dir)
        assertTrue(second.errors.isEmpty() && second.changes.isEmpty(), second.toString())
    }
    @Test
    fun `holds whole registry traversal and leaves every file in this pass byte-identical`() {
        val setup = dir.resolve("src/main/java/example")
        setup.createDirectories()
        val safe = setup.resolve("ALeaf.java")
        safe.writeText("""
            package example;
            import net.minecraft.core.registries.BuiltInRegistries;
            class ALeaf { Object run() { return BuiltInRegistries.SOUND_EVENT; } }
        """.trimIndent())
        val leafBefore = safe.readText()
        val scope = setup.resolve("ZRoot.java")
        for ((prefix, expression) in listOf(
            "import net.minecraft.core.registries.BuiltInRegistries;" to "BuiltInRegistries.REGISTRY.keySet()",
            "" to "net.minecraft.core.registries.BuiltInRegistries.REGISTRY",
            "import static net.minecraft.core.registries.BuiltInRegistries.REGISTRY;" to "REGISTRY.keySet()",
        )) {
            scope.writeText("package example;\n$prefix\nclass ZRoot { Object run() { return $expression; } }")
            val before = scope.readText()
            val analyzed = Forge1192RegistryOwners.analyze(dir)
            val applied = Forge1192RegistryOwners.apply(dir)
            assertTrue(applied.changes.isEmpty())
            assertEquals(analyzed.errors, applied.errors)
            assertContains(applied.errors.single(), "native root membership differs")
            assertEquals(before, scope.readText())
            assertEquals(leafBefore, safe.readText())
        }
    }


    @Test fun inheritedAndLexicalOwnersCannotCaptureEitherSide() {
        java.parent.createDirectories()
        java.writeText(original)
        val peer = java.parent.resolve("Use.java")
        val imports = """
            package example;
            import net.minecraft.core.Registry;
            import net.minecraft.core.registries.BuiltInRegistries;
        """.trimIndent()
        val call = "return BuiltInRegistries.CUSTOM_STAT;"
        for (body in listOf(
            "class Use extends Base { Object read() { $call } }",
            "class Use implements Named { Object read() { $call } }",
            "class Use { Object value = new Base() { Object read() { $call } }; }",
            "class Use<BuiltInRegistries extends Table> { Object read() { $call } }",
            "class Use<Registry extends Table> { Object read() { $call } }",
            "class Use { Object read(Object o) { if (o instanceof Table BuiltInRegistries) { $call } return null; } }",
            "class Use { Object read(Object o) { if (!(o instanceof Table Registry)) return null; $call } }",
            "import static sample.Data.*;\nclass Use { Object read() { $call } }",
            "import static sample.Data.BuiltInRegistries;\nclass Use { Object read() { $call } }",
            "class Use { Object read() { Table BuiltInRegist\u200bries = table; $call } }",
            "class Use { Object read() { Table R\\u0065gistry = table; $call } }",
        )) {
            val source = "$imports\n$body"
            peer.writeText(source)
            val dry = Forge1192RegistryOwners.analyze(dir)
            assertEquals(dry, Forge1192RegistryOwners.apply(dir), body)
            assertEquals(0, dry.changeCount, body)
            assertEquals("forge1192-registry-owner", dry.refusals.single().ruleId, body)
            assertEquals(original, java.readText())
            assertEquals(source, peer.readText())
        }
    }

    @Test fun packageMismatchesProtectBothActualOwnersAndTagKeyConstruction() {
        java.parent.createDirectories()
        java.writeText(original)
        val peer = java.parent.resolve("Injected.java")
        val input = java.parent.resolve("Notes.java")
        val tag = """
            package example;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.tags.TagKey;
            class Notes { Object read() { return TagKey.create(Registries.SOUND_EVENT, key()); } }
        """.trimIndent()
        input.writeText(tag)
        for (fqn in listOf("net.minecraft.core.Registry", "net.minecraft.core.registries.BuiltInRegistries",
            "net.minecraft.core.registries.Registries", "net.minecraft.tags.TagKey")) {
            peer.writeText("package " + fqn.substringBeforeLast('.') + "; class " + fqn.substringAfterLast('.') + " {}")
            val dry = Forge1192RegistryOwners.analyze(dir)
            assertEquals(dry, Forge1192RegistryOwners.apply(dir))
            assertEquals(0, dry.changeCount)
            assertContains(dry.refusals.single().reason, fqn)
            assertEquals(original, java.readText())
            assertEquals(tag, input.readText())
        }
    }

    @Test fun unrelatedImportAndSiblingInheritanceAreNotLookups() {
        java.parent.createDirectories()
        val code = original.replace("class Statistics", "import static java.util.Objects.requireNonNull;\nclass Statistics") +
            "\nclass Other extends Base { }\n"
        java.writeText(code)
        val dry = Forge1192RegistryOwners.analyze(dir)
        assertEquals(1, dry.changeCount)
        assertEquals(dry, Forge1192RegistryOwners.apply(dir))
        assertContains(java.readText(), "Registry.register(Registry.CUSTOM_STAT, key(), key())")
        assertContains(java.readText(), "class Other extends Base")
    }

    private val typed = """
        package keys;
        import net.minecraft.core.registries.BuiltInRegistries;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.entity.EntityType;
        import net.minecraft.world.level.block.entity.BlockEntity;
        import net.minecraft.world.level.block.entity.BlockEntityType;

        public final class Read {
            public static ResourceLocation direct(EntityType<?> type) {
                return BuiltInRegistries.ENTITY_TYPE.getKey(type);
            }
            public static ResourceLocation tile(BlockEntityType<?> type) {
                return net.minecraft.core.registries.BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(type);
            }
            public static ResourceLocation player(net.minecraft.world.entity.Entity entity) {
                ResourceLocation id = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
                return id;
            }
            public static ResourceLocation position(BlockEntity blockEntity) {
                if (blockEntity == null) return null;
                ResourceLocation id = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(blockEntity.getType());
                return id;
            }
        }
    """.trimIndent()

    @Test fun preservesEntityAndBlockEntityKeyCallsWithoutMovingArguments() {
        java.parent.createDirectories()
        java.writeText(typed)
        val dry = Forge1192RegistryOwners.analyze(dir)
        assertEquals(4, dry.changeCount, dry.toString())
        assertTrue(dry.changes.all { it.ruleId == "forge1192-native-entity-type-key" })
        assertEquals(typed, java.readText())
        assertEquals(dry, Forge1192RegistryOwners.apply(dir))
        val expected = typed.replace("net.minecraft.core.registries.BuiltInRegistries", "net.minecraft.core.Registry")
            .replace("BuiltInRegistries.", "Registry.")
        assertEquals(expected, java.readText())
        assertEquals(0, Forge1192RegistryOwners.apply(dir).changeCount)
    }

    @Test fun unprovedTypeLookupRefusesTheWholeRegistryTransaction() {
        java.parent.createDirectories()
        java.writeText(original)
        val peer = java.parent.resolve("Read.java")
        for (body in listOf(
            typed.replace("direct(EntityType<?> type)", "direct(BlockEntityType<?> type)"),
            typed.replace("BlockEntity blockEntity", "Object blockEntity"),
            typed.replace("world.entity.Entity entity", "world.level.block.entity.BlockEntity entity"),
            typed.replace("world.entity.Entity entity", "world.entity.Entity... entity"),
            typed.replace("world.entity.EntityType;", "other.EntityType;"),
            typed.replace("import net.minecraft.resources.ResourceLocation;", "import other.ResourceLocation;"),
            typed.replace("static ResourceLocation direct", "ResourceLocation direct"),
            typed.replace("static ResourceLocation direct", "static <EntityType> ResourceLocation direct"),
            typed.replace("BuiltInRegistries.ENTITY_TYPE.getKey(type)", "BuiltInRegistries.ENTITY_TYPE"),
            typed.replace("getKey(type)", "get(type)"),
            typed.replace("getKey(type)", "getKey(choose(type))"),
            typed.replace("getKey(type)", "getKey((EntityType<?>) type)"),
            typed.replace("getKey(type)", "getKey(null)"),
            typed.replace("entity.getType()", "other(entity).getType()"),
            typed.replace("blockEntity.getType()", "blockEntity.getOtherType()"),
            typed.replace("ResourceLocation id =", "Object id ="),
            typed.replace("class Read {", "class Read extends Unresolved {"),
            typed.replace("class Read {", "class Read { Object net;"),
            typed.replace("class Read {", "class Read { interface Entity {}"),
            typed.replace("public final class", "import static author.Alias.*; public final class"),
        )) {
            peer.writeText(body)
            val dry = Forge1192RegistryOwners.analyze(dir)
            assertEquals(0, dry.changeCount, body)
            assertTrue(dry.errors.isNotEmpty() || dry.refusals.isNotEmpty(), body)
            assertEquals(dry, Forge1192RegistryOwners.apply(dir))
            assertEquals(original, java.readText())
            assertEquals(body, peer.readText())
        }
    }

    @Test fun realOwnerAndSourceClosureAreRequiredBeforePublishing() {
        java.parent.createDirectories()
        java.writeText(typed)
        val peer = java.parent.resolve("Misplaced.java")
        for (owner in listOf("net.minecraft.world.entity.Entity", "net.minecraft.world.entity.EntityType",
            "net.minecraft.world.level.block.entity.BlockEntity", "net.minecraft.world.level.block.entity.BlockEntityType",
            "net.minecraft.core.DefaultedRegistry", "net.minecraft.resources.ResourceLocation")) {
            peer.writeText("package " + owner.substringBeforeLast('.') + "; class " + owner.substringAfterLast('.') + " {}")
            val dry = Forge1192RegistryOwners.analyze(dir)
            assertEquals(0, dry.changeCount, owner)
            assertEquals(dry, Forge1192RegistryOwners.apply(dir))
            assertContains(dry.refusals.single().reason, owner)
            assertEquals(typed, java.readText())
        }
        peer.writeText("package keys; class Neighbor {}")
        val external = dir.resolve("src/extra/java/Side.java")
        external.parent.createDirectories()
        external.writeText("package external; class Side {}")
        val dry = Forge1192RegistryOwners.analyze(dir)
        assertEquals("forge1192-native-entity-type-key", dry.refusals.single().ruleId)
        assertEquals(dry, Forge1192RegistryOwners.apply(dir))
        assertEquals(typed, java.readText())
    }

    private fun declarations(key: String = "RECIPE_TYPE", kind: String = "RecipeType<?>"): String {
        val owner = when (key) {
            "STRUCTURE_PIECE" -> "world.level.levelgen.structure.pieces.StructurePieceType"
            "STRUCTURE_PROCESSOR" -> "world.level.levelgen.structure.templatesystem.StructureProcessorType"
            "STRUCTURE_TYPE" -> "world.level.levelgen.structure.StructureType"
            "RECIPE_SERIALIZER" -> "world.item.crafting.RecipeSerializer"
            "CREATIVE_MODE_TAB" -> "world.item.CreativeModeTab"
            else -> "world.item.crafting.RecipeType"
        }
        return """
            package example;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.world.item.Item;
            import net.minecraft.$owner;
            public final class Statistics {
                private static final DeferredRegister<Item> FIRST = DeferredRegister.create(ForgeRegistries.ITEMS, "native_table");
                public static final DeferredRegister<$kind> CONTENT = DeferredRegister.create(Registries.$key, "native_table");
            }
        """.trimIndent()
    }

    private fun preserved(input: String, key: String = "RECIPE_TYPE") =
        input.replace("import net.minecraft.core.registries.Registries;", "import net.minecraft.core.Registry;")
            .replace("create(Registries.$key,", "create(Registry.${key}_REGISTRY,")

    private fun verifyKeys(input: String, expected: String? = null, changes: Int = 0, untouched: Boolean = false) {
        java.parent.createDirectories()
        java.writeText(input)
        val pass = Forge1192RegistryOwners
        val dry = pass.analyze(dir)
        assertEquals(input, java.readText())
        assertTrue(dry.errors.isEmpty() && dry.skipped.isEmpty() && dry.fallbacks.isEmpty(), dry.toString())
        assertEquals(changes, dry.changes.size, dry.toString())
        val count = if (expected == null && !untouched) 1 else 0
        assertEquals(count, dry.refusals.size, dry.toString())
        for (row in dry.changes) assertEquals("forge1192-lexical-registry-read", row.ruleId)
        for (row in dry.refusals) assertEquals("forge1192-lexical-registry-read", row.ruleId)
        assertEquals(dry, pass.apply(dir))
        assertEquals(expected ?: input, java.readText())
        if (expected != null) {
            val replay = pass.apply(dir)
            assertTrue(replay.errors.isEmpty() && replay.changes.isEmpty() && replay.refusals.isEmpty())
            assertEquals(expected, java.readText())
        }
    }

    private fun checkFamily(key: String, type: String) {
        val fixture = declarations(key, type)
        verifyKeys(fixture, preserved(fixture, key), 1)
    }

    @Test fun scopedRecipeType() = checkFamily("RECIPE_TYPE", "RecipeType<?>")
    @Test fun scopedSerializer() = checkFamily("RECIPE_SERIALIZER", "RecipeSerializer<?>")
    @Test fun scopedStructureType() = checkFamily("STRUCTURE_TYPE", "StructureType<?>")
    @Test fun scopedStructureProcessor() = checkFamily("STRUCTURE_PROCESSOR", "StructureProcessorType<?>")
    @Test fun nongenericPiece() = checkFamily("STRUCTURE_PIECE", "StructurePieceType")
    @Test fun sharedPrivateConstant() {
        val data = declarations().replace("\"native_table\"", "NAME")
            .replace("Statistics {", "Statistics {\n    private static final String NAME = \"table\";")
        verifyKeys(data, preserved(data), 1)
    }
    @Test fun blockBootstrapAndRepeatedKeysKeepLayout() {
        val one = declarations().replace("world.item.Item;", "world.level.block.Block;")
            .replace("<Item>", "<Block>").replace("ForgeRegistries.ITEMS", "ForgeRegistries.BLOCKS")
        val data = (one.dropLast(2) + " // Registries.RECIPE_TYPE\n" +
            one.lines().first { " CONTENT " in it }.replace(" CONTENT ", " SECOND ") + "\n}\n").replace("\n", "\r\n")
        verifyKeys(data, preserved(data), 2)
    }
    @Test fun cannotMoveBootstrapEarlier() =
        verifyKeys(declarations().lines().filterNot { " FIRST " in it }.joinToString("\n"))
    @Test fun cannotUseAnInstanceFieldAsBootstrap() = verifyKeys(declarations().replace("private static", "private"))
    @Test fun mutableNamespaceIsNotConstant() = verifyKeys(declarations()
        .replace("\"native_table\"", "NAME").replace("Statistics {", "Statistics { private static String NAME = \"x\";"))
    @Test fun mutableKeyField() = verifyKeys(declarations().replace("public static final", "public static"))
    @Test fun orderCannotBeInverted() {
        val lines = declarations().lines().toMutableList()
        val keys = lines.indexOfFirst { " CONTENT " in it }
        lines.add(keys - 1, lines.removeAt(keys))
        verifyKeys(lines.joinToString("\n"))
    }
    @Test fun noOtherFactoryForBootstrap() = verifyKeys(declarations().replace("create(Forge", "from(Forge"))
    @Test fun noMixedDomain() = verifyKeys(declarations().replace("TYPE, \"native_table\"", "TYPE, \"different\""))
    @Test fun noDelayedDomain() = verifyKeys(declarations().replace("TYPE, \"native_table\"", "TYPE, createDomain()"))
    @Test fun bareWildcardsMatter() = verifyKeys(declarations().replace("RecipeType<?>", "RecipeType"))
    @Test fun cannotBorrowTheNeighborType() =
        verifyKeys(declarations().replace("Registries.RECIPE_TYPE,", "Registries.RECIPE_SERIALIZER,"))
    @Test fun creativeTabsAreNotANativeKey() = verifyKeys(declarations("CREATIVE_MODE_TAB", "CreativeModeTab"))
    @Test fun oneUnsupportedSlotHoldsTheUnit() = verifyKeys(declarations().replace(
        "\n}", "\n    static final Object EXTRA = Registries.CREATIVE_MODE_TAB;\n}"))
    @Test fun inlineCommentsAreNotLost() =
        verifyKeys(declarations().replace("Registries.RECIPE_TYPE,", "Registries./* keep */RECIPE_TYPE,"))
    @Test fun importedIdentifierCannotHideANestedType() = verifyKeys(declarations().replace(
        "Statistics {", "Statistics { static class Registry {}"))
    @Test fun noValueCalledRegistry() = verifyKeys(declarations().replace("FIRST =", "Registry ="))
    @Test fun noTypeParameterCalledRegistries() = verifyKeys(declarations().replace("Statistics {", "Statistics<Registries> {"))
    @Test fun inheritedMembersAreNotAssumedAbsent() = verifyKeys(declarations().replace("Statistics {", "Statistics extends Parent {"))
    @Test fun otherStaticInitializerCanChangeBootstrap() =
        verifyKeys(declarations().replace("\n}", "\n    static { inspect(); }\n}"))
    @Test fun unknownImportsCannotSupplyCoreTypes() =
        verifyKeys(declarations().replace("import net.minecraft.world.item.Item;", "import example.Item;"))
    @Test fun projectFactoryIsNotSelectedByItsSpelling() = verifyKeys(
        declarations().replace("net.minecraftforge.registries.DeferredRegister;", "project.DeferredRegister;"), untouched = true)
    @Test fun projectKeyIsNotSelectedByItsSpelling() = verifyKeys(
        declarations().replace("net.minecraft.core.registries.Registries;", "project.Registries;"), untouched = true)
    @Test fun extraMethodCannotBorrowThisProof() = verifyKeys(declarations().replace(
        "\n}", "\n    static void publish() { OTHER.consume(Registries.RECIPE_TYPE); }\n}"))
    @Test fun exactCorePeerHoldsAllFields() {
        val graph = dir.resolve("src/main/java/extra/Side.java")
        graph.parent.createDirectories()
        val original = "package net.minecraft.core; class Registry {}"
        graph.writeText(original)
        verifyKeys(declarations())
        assertEquals(original, graph.readText())
    }
    @Test fun exactForgePeerOutsideThePackageTreeHolds() {
        val peer = dir.resolve("src/main/java/extra/Foreign.java")
        peer.parent.createDirectories()
        val original = "package net.minecraftforge.registries; class DeferredRegister {}"
        peer.writeText(original)
        verifyKeys(declarations())
        assertEquals(original, peer.readText())
    }
    @Test fun laterUnsafeUnitCannotPublishEarlierChanges() {
        val second = java.resolveSibling("Accounts.java")
        second.parent.createDirectories()
        val original = declarations().replace("Statistics", "Accounts")
        second.writeText(original)
        verifyKeys(declarations("CREATIVE_MODE_TAB", "CreativeModeTab"))
        assertEquals(original, second.readText())
    }

    private val symbols = """
        package example.naming;
        public final class Constants {
            public static final String DOMAIN = "native_table";
        }
    """.trimIndent()

    private fun imported(key: String = "RECIPE_TYPE", kind: String = "RecipeType<?>") =
        declarations(key, kind).replace("package example;", "package example.tables;\nimport example.naming.Constants;")
            .replace("\"native_table\"", "Constants.DOMAIN")

    private fun multiple(input: String = imported()): String = input
        .replace("import net.minecraft.world.item.Item;", """
            import net.minecraft.world.item.Item;
            import net.minecraft.world.inventory.MenuType;
            import net.minecraft.world.level.levelgen.feature.Feature;
        """.trimIndent())
        .replace("    public static final DeferredRegister<", """
            |    private static final DeferredRegister<MenuType<?>> UI = DeferredRegister.create(ForgeRegistries.MENU_TYPES, Constants.DOMAIN);
            |    private static final DeferredRegister<Feature<?>> TERRAIN = DeferredRegister.create(ForgeRegistries.FEATURES, Constants.DOMAIN);
            |    public static final DeferredRegister<
        """.trimMargin())

    private fun binding(
        input: String = imported(), provider: String? = symbols, output: String? = null, count: Int = 1,
        peer: Pair<String, String>? = null,
    ) {
        val root = dir.resolve("src/main/java")
        val files = linkedMapOf(root.resolve("example/tables/Statistics.java") to input)
        if (provider != null) files[root.resolve("example/naming/Constants.java")] = provider
        if (peer != null) files[root.resolve(peer.first)] = peer.second
        for ((path, text) in files) { path.parent.createDirectories(); path.writeText(text) }
        val pass = Forge1192RegistryOwners
        val dry = pass.analyze(dir)
        for ((path, text) in files) assertEquals(text, path.readText())
        assertTrue(dry.errors.isEmpty() && dry.skipped.isEmpty() && dry.fallbacks.isEmpty(), dry.toString())
        assertEquals(if (output == null) 1 else 0, dry.refusals.size, dry.toString())
        assertEquals(if (output == null) 0 else count, dry.changes.size, dry.toString())
        for (row in dry.refusals) assertEquals("forge1192-lexical-registry-read", row.ruleId)
        for (row in dry.changes) assertEquals("forge1192-lexical-registry-read", row.ruleId)
        assertEquals(dry, pass.apply(dir))
        if (output != null) files[root.resolve("example/tables/Statistics.java")] = output
        for ((path, text) in files) assertEquals(text, path.readText())
        if (output != null) {
            val replay = pass.apply(dir)
            assertTrue(replay.errors.isEmpty() && replay.changes.isEmpty() && replay.refusals.isEmpty())
            for ((path, text) in files) assertEquals(text, path.readText())
        }
    }

    @Test fun `uses an explicitly imported constant in the same Java source graph`() {
        binding(output = preserved(imported()))
    }

    @Test fun `keeps constant use inlined even if provider initialization would throw`() {
        val extra = "static { stop(); } private static void stop() { throw new AssertionError(); }"
        binding(provider = symbols.replace("}", "$extra }"), output = preserved(imported()))
    }

    @Test fun `keeps the ordered prefix of block menu and feature registrations`() {
        val text = multiple().replace("world.item.Item;", "world.level.block.Block;")
            .replace("<Item>", "<Block>").replace("ForgeRegistries.ITEMS", "ForgeRegistries.BLOCKS")
        binding(text, output = preserved(text))
    }

    @Test fun `accepts a sequence of literal registrations without a supplier`() {
        val text = multiple().replace("import example.naming.Constants;\n", "")
            .replace("Constants.DOMAIN", "\"library.v2-alpha\"")
        binding(text, null, preserved(text))
    }

    @Test fun `keeps the local constant with more than one bootstrap field`() {
        val text = multiple().replace("import example.naming.Constants;\n", "")
            .replace("Constants.DOMAIN", "NAME")
            .replace("Statistics {", "Statistics { private static final String NAME = \"library\";")
        binding(text, null, preserved(text))
    }

    @Test fun `keeps all matching deferred keys in order`() {
        val first = imported("STRUCTURE_PIECE", "StructurePieceType")
        val text = multiple(first).replace("\n}", "\n    " + first.lines().first { "CONTENT" in it }
            .trim().replace("CONTENT", "MORE") + "\n}")
        binding(text, output = preserved(text, "STRUCTURE_PIECE"), count = 2)
    }

    @Test fun `keeps comments outside the edit spans and cross-file constant names`() {
        val text = imported().replace("Constants.DOMAIN", "Constants./*keep*/ZONE")
            .replace("CONTENT =", "CONTENT = /* Registries.RECIPE_TYPE */").replace("\n", "\r\n")
        binding(text, symbols.replace("DOMAIN", "ZONE"), preserved(text))
    }

    @Test fun `does not accept a missing supplier or infer it from a filename`() {
        binding(provider = null)
    }

    @Test fun `does not read an instance value as a constant`() {
        binding(provider = symbols.replace("static final", "final"))
    }

    @Test fun `does not read a package private constant across packages`() {
        binding(provider = symbols.replace("public static", "static"))
    }

    @Test fun `does not evaluate a runtime field during bootstrap`() {
        binding(provider = symbols.replace("\"native_table\"", "String.valueOf(\"native_table\")"))
    }

    @Test fun `does not equate a mutable field to a literal`() {
        binding(provider = symbols.replace("static final", "static"))
    }

    @Test fun `does not evaluate expressions in the provider`() {
        binding(provider = symbols.replace("\"native_table\"", "\"native_\" + \"table\""))
    }

    @Test fun `rejects a supplier with a nested String`() {
        binding(provider = symbols.replace("Constants {", "Constants { static class String {}"))
    }

    @Test fun `declines a duplicate provider in another compilation unit`() {
        binding(peer = "other/Duplicate.java" to "package example.naming; class Constants {}")
    }

    @Test fun `excludes an ambiguous consumer namespace`() {
        binding(peer = "example/tables/Constants.java" to "package example.tables; class Constants {}")
    }

    @Test fun `does not equate the supplier to an expression shadow`() {
        binding(imported().replace("FIRST =", "Constants ="))
    }

    @Test fun `does not lend a constant from the wrong package`() {
        binding(provider = symbols.replace("example.naming", "extra.naming"))
    }

    @Test fun `does not resolve a wildcard supplier import`() {
        binding(imported().replace("import example.naming.Constants;", "import example.naming.*;"))
    }

    @Test fun `declines an unreviewed namespace spelling`() {
        binding(provider = symbols.replace("native_table", "Upper/Case"))
    }

    @Test fun `declines a new key if its constant differs from the prefix`() {
        val text = imported().replace("RECIPE_TYPE, Constants.DOMAIN", "RECIPE_TYPE, Constants.SECOND")
        binding(text, symbols.replace("}", "public static final String SECOND = \"native_table\"; }"))
    }

    @Test fun `does not infer a constant after a literal prefix`() {
        binding(imported().replace("ITEMS, Constants.DOMAIN", "ITEMS, \"native_table\""))
    }

    @Test fun `does not equate a quoted namespace to a dotted operand`() {
        val text = imported().replace("Constants.DOMAIN", "Constants.name")
            .replace("RECIPE_TYPE, Constants.name", "RECIPE_TYPE, \"native_table\"")
        binding(text, symbols.replace("DOMAIN", "name"))
    }

    @Test fun `rejects a bootstrap field after the first ResourceKey`() {
        val line = imported().lines().single { "FIRST =" in it }.replace("FIRST", "LAST")
        binding(imported().replace("\n}", "\n$line\n}"))
    }

    @Test fun `rejects a different namespace on the second bootstrap`() {
        binding(multiple().replace("MENU_TYPES, Constants.DOMAIN", "MENU_TYPES, \"native_table\""))
    }

    @Test fun `a project worldgen type cannot prove a native feature field`() {
        binding(multiple(), peer = "x/Feature.java" to "package net.minecraft.world.level.levelgen.feature; class Feature<T> {}")
    }

    @Test fun `a project inventory type cannot prove a native menu field`() {
        binding(multiple(), peer = "x/MenuType.java" to "package net.minecraft.world.inventory; class MenuType<T> {}")
    }

    @Test fun `a raw menu is not the menu registry element`() {
        binding(multiple().replace("MenuType<?>", "MenuType"))
    }

    @Test fun `a specific feature is not the feature registry element`() {
        binding(multiple().replace("Feature<?>", "Feature<Configuration>"))
    }

    @Test fun `another direct field cannot be edited on a failed namespace proof`() {
        val input = imported()
        val peer = declarations().replace("package example;", "package example.tables;")
            .replace("Statistics", "Other")
        binding(input, symbols.replace("static final", "static"), peer = "example/tables/Other.java" to peer)
    }

    private fun withKey(key: String, element: String): String {
        val name = element.substringAfterLast('.')
        val type = "net.minecraft." + element.removeSuffix("<?>")
        val clause = if (type == "net.minecraft.world.item.Item") "" else "import $type;\n"
        return imported().replace("import net.minecraft.world.item.crafting.RecipeType;\n", clause)
            .replace("DeferredRegister<RecipeType<?>>", "DeferredRegister<$name>")
            .replace("Registries.RECIPE_TYPE", "Registries.$key")
    }

    private fun checkedKey(key: String, element: String) {
        val text = withKey(key, element)
        binding(text, output = preserved(text, key))
    }

    @Test fun `an item entry key leaves the initial Forge registry argument alone`() {
        checkedKey("ITEM", "world.item.Item")
    }

    @Test fun `the block registry key keeps its precise native element`() {
        checkedKey("BLOCK", "world.level.block.Block")
    }

    @Test fun `a fluid entry is not a fluid tag factory`() {
        checkedKey("FLUID", "world.level.material.Fluid")
    }

    @Test fun `an entity registry key is parameterized even for a wildcard declaration`() {
        checkedKey("ENTITY_TYPE", "world.entity.EntityType<?>")
    }

    @Test fun `the block entity registry keeps the element wildcard`() {
        checkedKey("BLOCK_ENTITY_TYPE", "world.level.block.entity.BlockEntityType<?>")
    }

    @Test fun `a sound registry key does not select a live sound entry`() {
        checkedKey("SOUND_EVENT", "sounds.SoundEvent")
    }

    @Test fun `a particle type key has the particle element wildcard`() {
        checkedKey("PARTICLE_TYPE", "core.particles.ParticleType<?>")
    }

    @Test fun `a menu type is distinct from its Forge bootstrap field`() {
        checkedKey("MENU", "world.inventory.MenuType<?>")
    }

    @Test fun `a feature key is not a configured feature key`() {
        checkedKey("FEATURE", "world.level.levelgen.feature.Feature<?>")
    }

    @Test fun `a painting variant key uses the concrete entry`() {
        checkedKey("PAINTING_VARIANT", "world.entity.decoration.PaintingVariant")
    }

    @Test fun `a mob effect entry is not a potion`() {
        checkedKey("MOB_EFFECT", "world.effect.MobEffect")
    }

    @Test fun `a deferred enchantment keeps its key`() {
        checkedKey("ENCHANTMENT", "world.item.enchantment.Enchantment")
    }

    @Test fun `mixing deferred keys preserves every field and its declaration order`() {
        val text = multiple().replace("\n}", """
            |
            |    private static final DeferredRegister<Item> BONUS = DeferredRegister.create(Registries.ITEM, Constants.DOMAIN);
            |}
        """.trimMargin())
        binding(text, output = preserved(text).replace("Registries.ITEM,", "Registry.ITEM_REGISTRY,"), count = 2)
    }

    @Test fun `the same expression in a comment is not another registry read`() {
        val text = withKey("BLOCK", "world.level.block.Block")
            .replace("CONTENT =", "CONTENT = /* Registries.BLOCK */")
        binding(text, output = preserved(text, "BLOCK"))
    }

    @Test fun `a project supplier can have the name of an unused native element`() {
        val text = imported().replace("Constants", "Fluid")
        binding(text, null, preserved(text),
            peer = "example/naming/Fluid.java" to symbols.replace("Constants", "Fluid"))
    }

    @Test fun `an entry does not supply the required wildcard`() {
        binding(withKey("PARTICLE_TYPE", "core.particles.ParticleType"))
    }

    @Test fun `a project fluid cannot certify the old registry key`() {
        binding(withKey("FLUID", "world.level.material.Fluid"),
            peer = "shadow/Fluid.java" to "package net.minecraft.world.level.material; class Fluid {}")
    }

    @Test fun `the receiver must not be an expression shadow`() {
        binding(withKey("BLOCK", "world.level.block.Block").replace("FIRST =", "Registry ="))
    }

    @Test fun `a key read needs a prior native registry bootstrap`() {
        val text = withKey("MOB_EFFECT", "world.effect.MobEffect")
        binding(text.replace(text.lines().single { "FIRST =" in it }, ""))
    }

    @Test fun `do not rewrite a key access that embeds a comment`() {
        binding(withKey("ENCHANTMENT", "world.item.enchantment.Enchantment")
            .replace("Registries.ENCHANTMENT", "Registries./* original */ENCHANTMENT"))
    }

    @Test fun `a runtime namespace on a new element remains a refusal`() {
        binding(withKey("MENU", "world.inventory.MenuType<?>"),
            symbols.replace("\"native_table\"", "System.getProperty(\"group\")"))
    }

    @Test fun `an unsupported creative registry cannot be hidden by a valid item key`() {
        val text = imported("CREATIVE_MODE_TAB", "CreativeModeTab").replace("\n}", """
            |
            |    private static final DeferredRegister<Item> COPY = DeferredRegister.create(Registries.ITEM, Constants.DOMAIN);
            |}
        """.trimMargin())
        binding(text)
    }

    private fun relay(
        text: String = imported(),
        calls: String = "FIRST.register(bus); CONTENT.register(bus);",
        header: String = "public static void install(IEventBus bus)",
    ): String = text.replace("package example.tables;", "package example.tables;\nimport net.minecraftforge.eventbus.api.IEventBus;")
        .removeSuffix("}") + "    $header { $calls }\n}"

    @Test fun `preserves a direct event bus relay`() {
        val text = relay()
        binding(text, output = preserved(text))
    }

    @Test fun `the call order need not be the field order`() {
        val text = relay(multiple(), "TERRAIN.register(bus); FIRST.register(bus); CONTENT.register(bus); UI.register(bus);")
        binding(text, output = preserved(text))
    }

    @Test fun `an event bus relay may precede the declarations`() {
        val text = relay().replace("    public static void install(IEventBus bus) { FIRST.register(bus); CONTENT.register(bus); }\n", "")
            .replace("class Statistics {", "class Statistics {\n    public static void attach(IEventBus b) { CONTENT.register(b); FIRST.register(b); }")
        binding(text, output = preserved(text))
    }

    @Test fun `preserves a final argument and its comments`() {
        val text = relay(withKey("FLUID", "world.level.material.Fluid"),
            "CONTENT.register(/* remap nothing */ wire); FIRST.register(wire);",
            "public static void register(final IEventBus wire)")
        binding(text, output = preserved(text, "FLUID"))
    }

    @Test fun `a different bus type is not the Forge method parameter`() {
        binding(relay().replace("net.minecraftforge.eventbus.api.IEventBus", "other.IEventBus"),
            peer = "other/IEventBus.java" to "package other; public interface IEventBus {}")
    }

    @Test fun `an exact project declaration cannot stand in for the event bus`() {
        binding(relay(), peer = "net/minecraftforge/eventbus/api/IEventBus.java" to
            "package net.minecraftforge.eventbus.api; public interface IEventBus {}")
    }

    @Test fun `a parameter may name the registration and dispatch on the event bus instead`() {
        binding(relay(calls = "FIRST.register(CONTENT); CONTENT.register(CONTENT);",
            header = "public static void attach(IEventBus CONTENT)"))
    }

    @Test fun `the bootstrap receiver may be hidden as well`() {
        binding(relay(calls = "FIRST.register(FIRST); CONTENT.register(FIRST);",
            header = "public static void attach(IEventBus FIRST)"))
    }

    @Test fun `a method cannot replace the omitted native bootstrap`() {
        binding(relay().lineSequence().filterNot { " FIRST = " in it }.joinToString("\n")
            .replace("FIRST.register(bus); ", ""))
    }

    @Test fun `requires each declared slot once`() {
        binding(relay(calls = "CONTENT.register(bus); CONTENT.register(bus);"))
    }

    @Test fun `partial registration remains out of scope`() {
        binding(relay(calls = "FIRST.register(bus);"))
    }

    @Test fun `a duplicate at the end is not a relay`() {
        binding(relay(calls = "CONTENT.register(bus); FIRST.register(bus); CONTENT.register(bus);"))
    }

    @Test fun `the argument cannot be synthesized`() {
        binding(relay(calls = "FIRST.register(bus); CONTENT.register(next());"))
    }

    @Test fun `a supplier registration is a different method`() {
        binding(relay(calls = "FIRST.register(bus); CONTENT.register(\"feature\", () -> null);"))
    }

    @Test fun `do not infer an event bus from an array`() {
        binding(relay(header = "public static void attach(IEventBus... bus)"))
    }

    @Test fun `a mixed receiver is not a deferred field`() {
        binding(relay(calls = "bus.register(FIRST); CONTENT.register(bus);"))
    }

    @Test fun `conditional side effects stay closed`() {
        binding(relay(calls = "FIRST.register(bus); if (bus != null) CONTENT.register(bus);"))
    }

    @Test fun `extra initialization remains out of scope`() {
        binding(relay().replace("class Statistics {", "class Statistics { static { audit(); }"))
    }

    @Test fun `do not admit another method in the holder`() {
        binding(relay().replace("class Statistics {", "class Statistics { static void audit() {}"))
    }

    @Test fun `a parameter annotation is not discarded`() {
        binding(relay(header = "public static void install(@Deprecated IEventBus bus)"))
    }

    @Test fun `a different argument type cannot be proven`() {
        binding(relay(header = "public static void install(Object bus)"))
    }

    @Test fun `an instance callback is not a static handoff`() {
        binding(relay(header = "public void register(IEventBus bus)"))
    }

    @Test fun `an alias to the bus is not the original argument`() {
        binding(relay(calls = "IEventBus another = bus; FIRST.register(another); CONTENT.register(another);"))
    }

    @Test fun `never drop the generic check when a relay exists`() {
        binding(relay().replace("DeferredRegister<RecipeType<?>>", "DeferredRegister<RecipeType>"))
    }

    private fun absolute(input: String = imported()) = input
        .replace("import net.minecraft.core.registries.Registries;\n", "")
        .replace("create(Registries.", "create(net.minecraft.core.registries.Registries.")

    private fun moved(input: String, key: String = "RECIPE_TYPE") = input.replace(
        "net.minecraft.core.registries.Registries.$key,", "net.minecraft.core.Registry.${key}_REGISTRY,")

    @Test fun `a fully qualified field does not need a new import`() {
        val text = absolute()
        binding(text, output = moved(text))
    }

    @Test fun `a fully qualified item key is not a tag factory`() {
        val text = absolute(withKey("ITEM", "world.item.Item"))
        binding(text, output = moved(text, "ITEM"))
    }

    @Test fun `a qualified block key retains the same bootstrap`() {
        val text = absolute(withKey("BLOCK", "world.level.block.Block"))
        binding(text, output = moved(text, "BLOCK"))
    }

    @Test fun `a qualified sound event register is not a tag`() {
        val text = absolute(withKey("SOUND_EVENT", "sounds.SoundEvent"))
        binding(text, output = moved(text, "SOUND_EVENT"))
    }

    @Test fun `the fluid registrar still uses the key overload`() {
        val text = absolute(withKey("FLUID", "world.level.material.Fluid"))
        binding(text, output = moved(text, "FLUID"))
    }

    @Test fun `entity register keeps all its qualification and event routing`() {
        val text = absolute(relay(withKey("ENTITY_TYPE", "world.entity.EntityType<?>")))
        binding(text, output = moved(text, "ENTITY_TYPE"))
    }

    @Test fun `qualified keys may follow an ordered multi-field bootstrap`() {
        val text = absolute(multiple())
        binding(text, output = moved(text))
    }

    @Test fun `each qualified read is moved at its own token span`() {
        val text = absolute().replace("\n}", "\n" + absolute().lines().first { " CONTENT " in it }
            .replace("CONTENT", "MORE") + "\n}")
        binding(text, output = moved(text), count = 2)
    }

    @Test fun `preserve comments and carriage returns outside qualified names`() {
        val text = absolute().replace("CONTENT =", "CONTENT = /* Registries.RECIPE_TYPE */")
            .replace("\n", "\r\n")
        binding(text, output = moved(text))
    }

    @Test fun `a direct project type named net is not a package root`() {
        binding(absolute(), peer = "example/tables/net.java" to "package example.tables; final class net {}")
    }

    @Test fun `a project declaration can own the fully qualified source`() {
        binding(absolute(), peer = "net/minecraft/core/registries/Registries.java" to
            "package net.minecraft.core.registries; public class Registries {}")
    }

    @Test fun `a project declaration can own the fully qualified target`() {
        binding(absolute(), peer = "net/minecraft/core/Registry.java" to
            "package net.minecraft.core; public interface Registry<T> {}")
    }

    @Test fun `do not borrow a registry from an inherited member named net`() {
        binding(absolute().replace("class Statistics {", "class Statistics extends Base {"),
            peer = "example/tables/Base.java" to "package example.tables; class Base { static Object net; }")
    }

    @Test fun `a field named net does not prove a package root`() {
        binding(absolute().replace(" FIRST = ", " net = "))
    }

    @Test fun `do not repurpose a qualified key class parameter`() {
        binding(absolute().replace("class Statistics {", "class Statistics<net> {"))
    }

    @Test fun `do not drop comments inside the fully qualified expression`() {
        binding(absolute().replace("core.registries.", "core./* registry package */registries."))
    }

    @Test fun `the exact edit must preserve even whitespace between tokens`() {
        binding(absolute().replace("registries.Registries.", "registries. Registries."))
    }

    @Test fun `a qualified key still needs the eager bootstrap`() {
        binding(absolute().lineSequence().filterNot { " FIRST = " in it }.joinToString("\n"))
    }

    @Test fun `do not mix the imported and qualified owner in a single plan`() {
        binding(imported().replace("\n}", "\n" + absolute().lines().first { " CONTENT " in it }
            .replace("CONTENT", "MORE") + "\n}"))
    }

    @Test fun `a fully qualified key does not make namespace evaluation inert`() {
        binding(absolute().replace("Constants.DOMAIN", "Constants.DOMAIN.toString()"))
    }

    @Test fun `a qualified register cannot hide a bus receiver`() {
        binding(absolute(relay(calls = "FIRST.register(CONTENT); CONTENT.register(CONTENT);",
            header = "public static void attach(IEventBus CONTENT)")))
    }

    @Test fun `a qualified register keeps its generic contract`() {
        binding(absolute().replace("DeferredRegister<RecipeType<?>>", "DeferredRegister<RecipeType>"))
    }

    @Test fun `never create a live registry for an unavailable creative tab`() {
        binding(absolute(imported("CREATIVE_MODE_TAB", "CreativeModeTab")))
    }

    @Test fun `an unused source import must not slip into the target`() {
        binding(absolute().replace("package example.tables;",
            "package example.tables;\nimport net.minecraft.core.registries.Registries;"))
    }

    private fun primed(
        slot: String, element: String, text: String = imported("STRUCTURE_PIECE", "StructurePieceType"),
    ): String {
        val type = element.substringAfterLast('.')
        val clause = "import net.minecraft." + element.removeSuffix("<?>") + ";\n"
        return text.replace("import net.minecraft.world.item.Item;\n", if (clause in text) "" else clause)
            .replace("DeferredRegister<Item> FIRST", "DeferredRegister<$type> FIRST")
            .replace("ForgeRegistries.ITEMS,", "ForgeRegistries.$slot,")
    }

    private fun checkedPrefix(slot: String, element: String) {
        val text = primed(slot, element)
        binding(text, output = preserved(text, "STRUCTURE_PIECE"))
    }

    @Test fun `an earlier fluids registration keeps its live overload`() {
        checkedPrefix("FLUIDS", "world.level.material.Fluid")
    }

    @Test fun `an earlier mob effects registration keeps its live overload`() {
        checkedPrefix("MOB_EFFECTS", "world.effect.MobEffect")
    }

    @Test fun `an earlier sound events registration keeps its live overload`() {
        checkedPrefix("SOUND_EVENTS", "sounds.SoundEvent")
    }

    @Test fun `an earlier enchantments registration keeps its live overload`() {
        checkedPrefix("ENCHANTMENTS", "world.item.enchantment.Enchantment")
    }

    @Test fun `an earlier painting variants registration keeps its live overload`() {
        checkedPrefix("PAINTING_VARIANTS", "world.entity.decoration.PaintingVariant")
    }

    @Test fun `an earlier block entity types registration keeps its live overload`() {
        checkedPrefix("BLOCK_ENTITY_TYPES", "world.level.block.entity.BlockEntityType<?>")
    }

    @Test fun `an earlier entity types registration keeps its live overload`() {
        checkedPrefix("ENTITY_TYPES", "world.entity.EntityType<?>")
    }

    @Test fun `an earlier particle types registration keeps its live overload`() {
        checkedPrefix("PARTICLE_TYPES", "core.particles.ParticleType<?>")
    }

    @Test fun `an earlier recipe types registration keeps its live overload`() {
        checkedPrefix("RECIPE_TYPES", "world.item.crafting.RecipeType<?>")
    }

    @Test fun `an earlier recipe serializers registration keeps its live overload`() {
        checkedPrefix("RECIPE_SERIALIZERS", "world.item.crafting.RecipeSerializer<?>")
    }

    @Test fun `a single imported type may serve both registration overloads`() {
        val text = primed("RECIPE_TYPES", "world.item.crafting.RecipeType<?>", imported())
        binding(text, output = preserved(text))
    }

    @Test fun `an earlier sound registry may precede a qualified key and a distinct relay order`() {
        val text = absolute(relay(primed("SOUND_EVENTS", "sounds.SoundEvent"),
            "CONTENT.register(bus); FIRST.register(bus);"))
        binding(text, output = moved(text, "STRUCTURE_PIECE"))
    }

    @Test fun `a mixed prefix preserves every original registration in order`() {
        val text = primed("ENCHANTMENTS", "world.item.enchantment.Enchantment",
            multiple(imported("STRUCTURE_PIECE", "StructurePieceType")))
        binding(text, output = preserved(text, "STRUCTURE_PIECE"))
    }

    @Test fun `a related element class cannot substitute for the declared field type`() {
        binding(primed("BLOCK_ENTITY_TYPES", "world.entity.EntityType<?>"))
    }

    @Test fun `a raw particle registration is not proven`() {
        binding(primed("PARTICLE_TYPES", "core.particles.ParticleType"))
    }

    @Test fun `a parameterized fluid registration is not a scalar`() {
        binding(primed("FLUIDS", "world.level.material.Fluid<?>"))
    }

    @Test fun `a guessed plural is not a registry field`() {
        binding(primed("EFFECTS", "world.effect.MobEffect"))
    }

    @Test fun `a registry key on the Forge owner is not a live registry`() {
        binding(primed("Keys.ENTITY_TYPES", "world.entity.EntityType<?>"))
    }

    @Test fun `a Forge field on the vanilla owner cannot prime registration`() {
        binding(primed("ENTITY_TYPES", "world.entity.EntityType<?>")
            .replace("ForgeRegistries.ENTITY_TYPES,", "Registries.ENTITY_TYPES,"))
    }

    @Test fun `a live field cannot move past the earlier key read`() {
        val before = primed("FLUIDS", "world.level.material.Fluid")
        val lines = before.lines().toMutableList()
        val first = lines.indexOfFirst { " FIRST =" in it }
        val second = lines.indexOfFirst { " CONTENT =" in it }
        val tmp = lines[first]
        lines[first] = lines[second]
        lines[second] = tmp
        binding(lines.joinToString("\n"))
    }

    @Test fun `a priming event relay cannot resolve to the bus receiver`() {
        binding(relay(primed("ENCHANTMENTS", "world.item.enchantment.Enchantment"),
            "FIRST.register(FIRST); CONTENT.register(FIRST);", "public static void install(IEventBus FIRST)"))
    }

    @Test fun `a recipe serializer prefix cannot mix namespaces`() {
        binding(primed("RECIPE_SERIALIZERS", "world.item.crafting.RecipeSerializer<?>")
            .replace("RECIPE_SERIALIZERS, Constants.DOMAIN", "RECIPE_SERIALIZERS, \"other\""))
    }

    @Test fun `a shadow of the prefix element cannot be ignored`() {
        binding(primed("PAINTING_VARIANTS", "world.entity.decoration.PaintingVariant"),
            peer = "net/minecraft/world/entity/decoration/PaintingVariant.java" to
                "package net.minecraft.world.entity.decoration; public class PaintingVariant {}")
    }

    @Test fun `old short names remain usable as namespace owners when not imported`() {
        val text = primed("SOUND_EVENTS", "sounds.SoundEvent")
            .replace("Constants", "Fluid")
        binding(text, provider = null, output = preserved(text, "STRUCTURE_PIECE"),
            peer = "example/naming/Fluid.java" to symbols.replace("Constants", "Fluid"))
    }

    private fun optional(input: String = imported(), key: String = "RECIPE_TYPE"): String =
        input.replace("DeferredRegister.create(Registries.$key,",
            "DeferredRegister.createOptional(Registries.$key,")

    private fun keepFactory(input: String, key: String = "RECIPE_TYPE") =
        preserved(input, key).replace("createOptional(Registries.$key,",
            "createOptional(Registry.${key}_REGISTRY,")

    private fun qualifiedFactories(input: String) =
        absolute(input).replace("createOptional(Registries.",
            "createOptional(net.minecraft.core.registries.Registries.")

    private fun checkedOptional(key: String, type: String) {
        val text = optional(withKey(key, type), key)
        binding(text, output = keepFactory(text, key))
    }

    @Test fun `keep the optional recipe type factory`() {
        checkedOptional("RECIPE_TYPE", "world.item.crafting.RecipeType<?>")
    }

    @Test fun `keep the optional recipe serializer factory`() {
        checkedOptional("RECIPE_SERIALIZER", "world.item.crafting.RecipeSerializer<?>")
    }

    @Test fun `keep the optional block factory`() {
        checkedOptional("BLOCK", "world.level.block.Block")
    }

    @Test fun `keep the optional entity type factory`() {
        checkedOptional("ENTITY_TYPE", "world.entity.EntityType<?>")
    }

    @Test fun `keep the optional particle type factory`() {
        checkedOptional("PARTICLE_TYPE", "core.particles.ParticleType<?>")
    }

    @Test fun `keep the optional menu factory`() {
        checkedOptional("MENU", "world.inventory.MenuType<?>")
    }

    @Test fun `keep the optional structure piece factory`() {
        checkedOptional("STRUCTURE_PIECE", "world.level.levelgen.structure.pieces.StructurePieceType")
    }

    @Test fun `keep the optional structure type factory`() {
        checkedOptional("STRUCTURE_TYPE", "world.level.levelgen.structure.StructureType<?>")
    }

    @Test fun `keep the optional sound event factory`() {
        checkedOptional("SOUND_EVENT", "sounds.SoundEvent")
    }

    @Test fun `an earlier live register remains a required overload`() {
        val text = qualifiedFactories(optional(primed("RECIPE_SERIALIZERS", "world.item.crafting.RecipeSerializer<?>",
            imported())))
        binding(text, output = moved(text))
    }

    @Test fun `an optional key keeps its event handoff`() {
        val text = optional(relay())
        binding(text, output = keepFactory(text))
    }

    @Test fun `a fully qualified optional key is not a fluid tag`() {
        val text = qualifiedFactories(optional(withKey("FLUID", "world.level.material.Fluid"), "FLUID"))
        assertTrue("createOptional(net.minecraft.core.registries.Registries.FLUID," in text)
        binding(text, output = moved(text, "FLUID"))
    }

    @Test fun `an ordered mix keeps required and optional factories apart`() {
        val text = optional().replace("    public static final DeferredRegister<",
            "    private static final DeferredRegister<RecipeType<?>> REQUIRED =" +
                " DeferredRegister.create(Registries.RECIPE_TYPE, Constants.DOMAIN);\n" +
                "    public static final DeferredRegister<")
        binding(text, output = keepFactory(text), count = 2)
    }

    @Test fun `a qualified mix keeps optional and required call order`() {
        val text = qualifiedFactories(optional().removeSuffix("}") +
            "    private static final DeferredRegister<RecipeType<?>> LAST =" +
            " DeferredRegister.create(Registries.RECIPE_TYPE, Constants.DOMAIN);\n}")
        binding(text, output = moved(text), count = 2)
    }

    @Test fun `an optional live prefix cannot prove bootstrap`() {
        binding(optional().replace("create(ForgeRegistries.", "createOptional(ForgeRegistries."))
    }

    @Test fun `an optional key still needs an earlier bootstrap`() {
        binding(optional().lines().filterNot { " FIRST =" in it }.joinToString("\n"))
    }

    @Test fun `a different name on the optional call remains unresolved`() {
        binding(optional().replace("RECIPE_TYPE, Constants.DOMAIN", "RECIPE_TYPE, \"alternate\""))
    }

    @Test fun `unknown factory names cannot borrow a nearby approved call`() {
        binding(optional().replace("create(ForgeRegistries.", "createEager(ForgeRegistries."))
    }

    @Test fun `an optional field cannot borrow a different expected type`() {
        binding(optional().replace("DeferredRegister<RecipeType<?>>", "DeferredRegister<Item>"))
    }

    @Test fun `an optional key is not a raw registration`() {
        binding(optional().replace("RecipeType<?>", "RecipeType"))
    }

    @Test fun `a qualified optional key must retain its package root`() {
        binding(qualifiedFactories(optional()), peer = "example/tables/net.java" to "package example.tables; class net {}")
    }

    @Test fun `optional keys also require the actual deferred register type`() {
        binding(optional(), peer = "net/minecraftforge/registries/DeferredRegister.java" to
            "package net.minecraftforge.registries; public class DeferredRegister<T> {}")
    }

    @Test fun `an unavailable optional registry cannot turn into a required one`() {
        binding(optional(imported("CREATIVE_MODE_TAB", "CreativeModeTab"), "CREATIVE_MODE_TAB"))
    }

    @Test fun `a key factory cannot erase an embedded source comment`() {
        binding(optional().replace("Registries.RECIPE_TYPE", "Registries./* retained */ RECIPE_TYPE"))
    }

    private fun publish(
        input: String = imported(), first: String = "DOMAIN", later: String = first,
    ): String = input.replace("import example.naming.Constants;\n", "")
        .replace("Statistics {", "Statistics {\n    public static final String DOMAIN = \"native_table\";")
        .lines().joinToString("\n") {
            it.replace("Constants.DOMAIN", if ("ForgeRegistries." in it) first else later)
        }

    private fun exposed(value: String, output: String? = null, peer: Pair<String, String>? = null) =
        binding(value, provider = null, output = output, peer = peer)

    @Test fun `preserves a public namespace literal at the head of the holder`() {
        val input = publish()
        exposed(input, preserved(input))
    }

    @Test fun `a self qualified public literal binds to this holder`() {
        val input = publish(first = "Statistics.DOMAIN")
        exposed(input, preserved(input))
    }

    @Test fun `a short prefix and qualified second operand name the same literal`() {
        val input = publish(later = "Statistics.DOMAIN")
        exposed(input, preserved(input))
    }

    @Test fun `a qualified live operand need not requalify the next one`() {
        val input = publish(first = "Statistics.DOMAIN", later = "DOMAIN")
        exposed(input, preserved(input))
    }

    @Test fun `a caller may inline a public literal without a new initialization`() {
        val input = publish()
        val use = "package example.use; import example.tables.Statistics; " +
            "class Reader { String name() { return Statistics.DOMAIN; } }"
        exposed(input, preserved(input), "example/use/Reader.java" to use)
    }

    @Test fun `an unrelated package cannot own this String`() {
        val input = publish()
        exposed(input, preserved(input), "other/part/String.java" to "package other.part; class String {}")
    }

    @Test fun `a qualified optional factory keeps an exposed namespace and final bus`() {
        val input = publish(qualifiedFactories(optional(relay())), "Statistics.DOMAIN")
        exposed(input, moved(input))
    }

    @Test fun `multiple live reads keep both public constant spellings`() {
        val input = publish(multiple(), "Statistics.DOMAIN", "DOMAIN")
        exposed(input, preserved(input))
    }

    @Test fun `a sibling may replace java lang String even in a different filename`() {
        exposed(publish(), peer = "example/tables/Other.java" to "package example.tables; class String {}")
    }

    @Test fun `a duplicate package owner is not an exposed namespace witness`() {
        exposed(publish(), peer = "example/tables/Extra.java" to "package example.tables; class Statistics {}")
    }

    @Test fun `a field named after the holder may intercept the qualification`() {
        exposed(publish(first = "Statistics.DOMAIN").replace(" FIRST =", " Statistics ="))
    }

    @Test fun `a same spelled literal in another class is not the same declaration`() {
        exposed(publish(later = "Other.DOMAIN"),
            peer = "example/tables/Other.java" to
                "package example.tables; class Other { public static final String DOMAIN = \"native_table\"; }")
    }

    @Test fun `a type in a namespace prefix blocks an exposed holder`() {
        exposed(publish(), peer = "example/tables.java" to "package example; class tables {}")
    }

    @Test fun `a package private declaration remains outside published names`() {
        exposed(publish().replace("public static final String", "static final String"))
    }

    @Test fun `an overridable qualified expression cannot replace a holder literal`() {
        exposed(publish(later = "owner().DOMAIN"))
    }

    @Test fun `a field path cannot stand in for the public qualifier`() {
        exposed(publish(first = "example.tables.Statistics.DOMAIN"))
    }

    @Test fun `a runtime public namespace expression is still unsafe`() {
        exposed(publish().replace("\"native_table\"", "new String(\"native_table\")"))
    }

    @Test fun `a nonfinal public namespace is not a constant`() {
        exposed(publish().replace("public static final String", "public static String"))
    }

    @Test fun `a protected namespace is not a published literal`() {
        exposed(publish().replace("public static final String", "protected static final String"))
    }

    @Test fun `a class private to its package cannot publish the approved API`() {
        exposed(publish().replace("public final class Statistics", "final class Statistics"))
    }

    @Test fun `a different self qualified field stays unresolved`() {
        exposed(publish(later = "Statistics.SECOND"))
    }

    @Test fun `a quoted spelling cannot masquerade as a published field`() {
        exposed(publish(later = "\"native_table\""))
    }
}
