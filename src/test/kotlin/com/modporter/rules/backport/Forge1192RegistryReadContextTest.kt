package com.modporter.rules.backport

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Forge1192RegistryReadContextTest {
    @TempDir lateinit var root: Path
    private val main get() = root.resolve("src/main/java/example")
    private val peer get() = root.resolve("src/check/java/example/Peer.java")
    private val name = "net.minecraft.core.registries.BuiltInRegistries"
    private val scoped = "forge1192-lexical-registry-read"
    private val status = """
        package example;
        import $name;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.effect.MobEffect;
        public record Status(ResourceLocation id) {
            record Flag(ResourceLocation id) {
                MobEffect lookup() { return BuiltInRegistries.MOB_EFFECT.get(id); }
            }
            boolean known() { return BuiltInRegistries.MOB_EFFECT.containsKey(id); }
        }
    """.trimIndent()
    private val catalog = """
        package example;
        import java.util.*;
        import com.google.gson.*;
        import net.minecraft.server.packs.resources.*;
        import net.minecraft.resources.ResourceLocation;
        import $name;
        public abstract class Catalog extends SimpleJsonResourceReloadListener {
            Catalog() { super(new Gson(), "ids"); }
            boolean known(ResourceLocation id) { return BuiltInRegistries.MOB_EFFECT.containsKey(id); }
        }
    """.trimIndent()
    private val batch = """
        package example;
        import net.minecraft.network.FriendlyByteBuf;
        import net.minecraft.world.item.Item;
        import net.minecraft.world.item.crafting.*;
        import net.minecraft.resources.ResourceLocation;
        import $name;
        public abstract class Batch implements CraftingRecipe {
            public abstract static class Codec implements RecipeSerializer<Batch> {
                static Item fromKey(ResourceLocation id) { return BuiltInRegistries.ITEM.get(id); }
                static Item read(FriendlyByteBuf source) { return source.readById(BuiltInRegistries.ITEM); }
                static void write(FriendlyByteBuf sink, Item value) { sink.writeId(BuiltInRegistries.ITEM, value); }
            }
        }
    """.trimIndent()

    private fun seed() = linkedMapOf(
        main.resolve("Status.java") to status,
        main.resolve("Catalog.java") to catalog,
        main.resolve("Batch.java") to batch,
        peer to "package example; final class Peer {}"
    )
    private fun put(all: Map<Path, String>) = all.forEach { (file, text) ->
        file.parent.createDirectories()
        file.writeText(text)
    }
    private fun Map<Path, String>.unchanged() = forEach { (file, text) -> assertEquals(text, file.readText()) }
    private fun hold(file: Path, mutation: String) {
        val input = seed()
        assertNotEquals(input[file], mutation)
        input[file] = mutation
        put(input)
        try {
            val result = Forge1192RegistryOwners.apply(root)
            assertTrue(result.errors.isNotEmpty() || result.refusals.isNotEmpty(), "unexpected $result: $mutation")
            assertTrue(result.changes.isEmpty(), result.toString())
            input.unchanged()
        } finally {
            if (file !in seed()) file.deleteIfExists()
        }
    }

    @Test fun scopedReadsKeepExpressionOrderAndReadOnlyPeers() {
        val input = seed()
        put(input)
        val dry = Forge1192RegistryOwners.analyze(root)
        assertEquals(6, dry.changes.size, dry.toString())
        assertTrue(dry.changes.all { it.ruleId == scoped })
        assertTrue(dry.errors.isEmpty() && dry.refusals.isEmpty())
        input.unchanged()
        assertEquals(dry, Forge1192RegistryOwners.apply(root))
        input.forEach { (path, source) ->
            assertEquals(source.replace(name, "net.minecraft.core.Registry")
                .replace("BuiltInRegistries.", "Registry."), path.readText())
        }
        val second = Forge1192RegistryOwners.apply(root)
        assertTrue(second.changes.isEmpty() && second.refusals.isEmpty() && second.errors.isEmpty())
    }

    @Test fun noOpenListenerOrRecordParents() {
        for (mutation in listOf(
            catalog.replace("resources.*", "resources.Other"),
            catalog.replace("java.util.*", "unknown.*"),
            catalog.replace("com.google.gson.*", "static com.google.gson.G.host"),
            catalog.replace("Catalog extends", "Catalog<T> extends"),
            catalog.replace("extends SimpleJsonResourceReloadListener", "extends ListBase"),
            catalog.replace("abstract class", "@outside.Mixin abstract class"),
            catalog.replace("containsKey(id)", "containsKey(null)"),
            catalog.replace("containsKey(id)", "getOptional(id).isPresent()"),
            catalog.replace("containsKey(id)", "<String>containsKey(id)")
        )) hold(main.resolve("Catalog.java"), mutation)
        for (mutation in listOf(
            status.replace("Status(ResourceLocation id)", "Status(ResourceLocation id) implements Marker"),
            status.replace("Flag(ResourceLocation id)", "Flag(ResourceLocation id) implements Marker"),
            status.replace("Flag(ResourceLocation id)", "Flag(ResourceLocation id, Object Registry)"),
            status.replace("get(id)", "getOrThrow(id)"),
            status.replace("MOB_EFFECT", "ITEM"),
            status.replace("MOB_EFFECT", "REGISTRY")
        )) hold(main.resolve("Status.java"), mutation)
    }

    @Test fun noAmbiguousCodecAndNoReorderedBufferUse() {
        for (mutation in listOf(
            batch.replace("item.crafting.*", "item.crafting.CraftingRecipe"),
            batch.replace("network.FriendlyByteBuf", "network.other.FriendlyByteBuf"),
            batch.replace("static class Codec", "class Codec"),
            batch.replace("implements CraftingRecipe", "implements Other"),
            batch.replace("RecipeSerializer<Batch>", "RecipeSerializer<Other>"),
            batch.replace("RecipeSerializer<Batch>", "RecipeSerializer<Batch>, Extra"),
            batch.replace("FriendlyByteBuf source", "Object source"),
            batch.replace("source.readById", "sideEffect(source).readById"),
            batch.replace("source.readById", "source.readEnum"),
            batch.replace("sink.writeId(BuiltInRegistries.ITEM, value)", "sink.writeId(value, BuiltInRegistries.ITEM)"),
            batch.replace("value);", "value, value);"),
            batch.replace("return source", "int source = 0; return source"),
            batch.replace("public abstract class Batch", "public abstract class Batch<FriendlyByteBuf>")
        )) hold(main.resolve("Batch.java"), mutation)
    }

    @Test fun noUnknownProjectDeclarationsOrForeignSourceRoots() {
        for (source in listOf(
            "package example; class RecipeSerializer {}",
            "package example; record CraftingRecipe() {}",
            "package example; class Peer { interface SimpleJsonResourceReloadListener {} }",
            "package example; enum FriendlyByteBuf {}",
            "package net.minecraft.core; public class Registry {}",
            "package net.minecraft.core.registries; public class BuiltInRegistries {}",
            "package example; class Peer { void readById() {} }",
            "package example; class Peer { void writeId() {} }",
            "package example; class Peer {"
        )) hold(peer, source)
        hold(root.resolve("src/check/other/Foreign.java"), "class Foreign {}")
        hold(root.resolve("src/check/java/Alien.kt"), "class Alien")
    }

    private val panel get() = main.resolve("Palette.java")
    private val screenType = "net.minecraft.client.gui.screens.inventory.AbstractContainerScreen"
    private val blockType = "net.minecraft.world.item.BlockItem"
    private val keyType = "net.minecraft.resources.ResourceLocation"
    private val read = "$name.BLOCK.getKey(pick.getBlock())"
    private val palette = """
        package example;
        import $screenType;
        import net.minecraft.world.inventory.ChestMenu;
        import net.minecraft.world.entity.player.Inventory;
        import net.minecraft.network.chat.Component;
        import $keyType;
        public abstract class Palette extends AbstractContainerScreen<ChestMenu> {
            Palette(ChestMenu menu, Inventory inv, Component title) { super(menu, inv, title); }
            ResourceLocation id(Object value) {
                if (value instanceof $blockType pick) {
                    var id = $read;
                    return id;
                }
                return null;
            }
        }
    """.trimIndent()

    private val direct = palette.substringBefore("ResourceLocation id") +
        "ResourceLocation id($blockType pick) { return $read; }\n}"

    private fun migrateScreen(input: String, expected: Int = 1) {
        val all = linkedMapOf(panel to input, peer to "package example; final class Peer {}")
        put(all)
        val dry = Forge1192RegistryOwners.analyze(root)
        all.unchanged()
        assertTrue(dry.errors.isEmpty() && dry.refusals.isEmpty(), dry.toString())
        assertEquals(expected, dry.changes.size)
        assertTrue(dry.changes.all { it.ruleId == scoped })
        assertEquals(dry, Forge1192RegistryOwners.apply(root))
        assertEquals(input.replace(name, "net.minecraft.core.Registry"), panel.readText())
        assertEquals(all.getValue(peer), peer.readText())
        val repeated = Forge1192RegistryOwners.apply(root)
        assertTrue(repeated.changes.isEmpty() && repeated.errors.isEmpty() && repeated.refusals.isEmpty())
    }

    private fun rejectScreen(input: String, other: String? = null) {
        val all = seed()
        all[panel] = input
        if (other != null) all[peer] = other
        put(all)
        val dry = Forge1192RegistryOwners.analyze(root)
        assertTrue(dry.errors.isNotEmpty() || dry.refusals.isNotEmpty(), input)
        assertTrue(dry.changes.isEmpty(), dry.toString())
        all.unchanged()
        assertEquals(dry, Forge1192RegistryOwners.apply(root))
        all.unchanged()
    }

    @Test fun directScreenPreservesAnInstancePatternAndItsBlockRead() = migrateScreen(palette)
    @Test fun importedBlockAndQualifiedParentRetainTheCallChain() {
        migrateScreen(palette.replace("import $screenType;", "import $blockType;")
            .replace("extends AbstractContainerScreen", "extends $screenType")
            .replace("instanceof $blockType", "instanceof BlockItem").replace("var id", "ResourceLocation id"))
    }
    @Test fun typedParameterMayBeReadTwiceWithoutHoistingEitherGetter() {
        migrateScreen(direct.replace("return $read;", "var earlier = $read; return $read;"), 2)
    }
    @Test fun screenPatternKeepsTheOriginalScrutineeAndLocalComments() {
        migrateScreen(palette.replace("if (value", "if (java.util.Objects.requireNonNull(value)")
            .replace("var id =", "/* local */ var id =").replace("getBlock()", "getBlock(/* keep */)"))
    }
    @Test fun alternateParentsAndExtraInterfacesRemainOpen() {
        rejectScreen(palette.replace(screenType, "unknown.AbstractContainerScreen"))
        rejectScreen(palette.replace("<ChestMenu> {", "<ChestMenu> implements Extra {"))
        rejectScreen(palette.replace("extends AbstractContainerScreen", "extends ProjectScreen"))
        rejectScreen(palette.replace("abstract class", "@other.Mixin abstract class"))
    }
    @Test fun rejectAPatternOutsideTheDirectPositiveBlock() {
        rejectScreen(palette.replace("if (value", "if (value != null && value"))
        rejectScreen(palette.replace("if (value", "if (!(value").replace(" pick) {", " pick)) {} else {"))
        rejectScreen(palette.replace("var id = $read;", "if (value != null) { var inner = $read; } var id = (ResourceLocation) null;"))
    }
    @Test fun getterMustBeTheOriginalArgumentOfARegistryRead() {
        rejectScreen(direct.replace("getKey(", "containsKey("))
        rejectScreen(direct.replace("pick.getBlock()", "work(pick)"))
        rejectScreen(direct.replace("pick.getBlock()", "pick.getBlock(0)"))
        rejectScreen(direct.replace("getKey(", "<Object>getKey("))
        rejectScreen(direct.replace("getBlock()", "<Object>getBlock()"))
    }
    @Test fun preserveExpressionCommentsOrRejectBeforeEditing() {
        rejectScreen(palette.replace("registries.BuiltInRegistries", "registries./* owner */BuiltInRegistries"))
    }
    @Test fun otherReceiverTypesAndUnprovedResultTypesAreNotEnough() {
        rejectScreen(direct.replace(blockType, "sample.BlockItem"))
        rejectScreen(palette.replace(blockType, "sample.BlockItem"))
        rejectScreen(direct.replace("ResourceLocation id", "Object id"))
        rejectScreen(palette.replace("var id", "Object id"))
    }
    @Test fun aHiddenPackageRootIsNotAPackageAccess() {
        rejectScreen(palette.replace("Palette(ChestMenu", "static class net {} Palette(ChestMenu"))
        rejectScreen(direct.replace("return ", "var net = holder(); return "))
        rejectScreen(palette.replace("Object value", "Object value, Object net"))
        rejectScreen(direct.replace("ResourceLocation id", "<net> ResourceLocation id"))
    }
    @Test fun noNestedOrDeferredContainerLookups() {
        rejectScreen(direct.replace("return $read;", "java.util.function.Supplier<ResourceLocation> later = () -> $read; return later.get();"))
        rejectScreen(direct.replace("return $read;", "return new Object() { ResourceLocation nested() { return $read; } }.nested();"))
    }
    @Test fun noEraseOfProjectParentsOrTheirNativeAncestors() {
        for (owner in listOf(
            screenType, "net.minecraft.client.gui.screens.Screen", "net.minecraft.client.gui.GuiComponent",
            "net.minecraft.client.gui.components.Renderable", "net.minecraft.client.gui.components.Widget",
            "net.minecraft.client.gui.components.TabOrderedElement",
            "net.minecraft.client.gui.components.events.ContainerEventHandler",
            "net.minecraft.client.gui.components.events.AbstractContainerEventHandler",
            "net.minecraft.client.gui.components.events.GuiEventListener",
            "net.minecraft.client.gui.screens.inventory.MenuAccess", blockType, keyType,
            "net.minecraft.core.DefaultedRegistry", "net.minecraft.world.level.block.Block",
        )) {
            val pkg = owner.substringBeforeLast('.')
            val simple = owner.substringAfterLast('.')
            rejectScreen(direct, "package $pkg; class $simple {}")
        }
    }
    @Test fun aForeignNamesakeDoesNotMaskTheExplicitScreenImport() {
        val other = "package foreign; class AbstractContainerScreen { static int net; }"
        put(mapOf(panel to direct, peer to other))
        val result = Forge1192RegistryOwners.apply(root)
        assertEquals(1, result.changes.size, result.toString())
        assertEquals(direct.replace(name, "net.minecraft.core.Registry"), panel.readText())
        assertEquals(other, peer.readText())
    }

    private val menuType = "net.minecraft.world.inventory.AbstractContainerMenu"
    private val stackType = "net.minecraft.world.item.ItemStack"
    private val menuRead = "BuiltInRegistries.BLOCK.getKey(((BlockItem) choice.getItem()).getBlock())"
    private val menu = """
        package example;
        import $name;
        import $menuType;
        import $keyType;
        import $blockType;
        import $stackType;
        public abstract class Palette extends AbstractContainerMenu {
            protected Palette() { super(null, 0); }
            ResourceLocation key(ItemStack choice) {
                return $menuRead;
            }
        }
    """.trimIndent()

    private fun migrateMenu(source: String, count: Int = 1) {
        val input = linkedMapOf(panel to source, peer to "package example; final class Peer {}")
        put(input)
        val original = Forge1192RegistryOwners.analyze(root)
        input.unchanged()
        assertTrue(original.errors.isEmpty() && original.refusals.isEmpty(), original.toString())
        assertEquals(count, original.changes.size)
        assertTrue(original.changes.all { it.ruleId == scoped })
        assertEquals(original, Forge1192RegistryOwners.apply(root))
        val target = source.replace("import $name;", "import net.minecraft.core.Registry;")
            .replace("BuiltInRegistries.BLOCK", "Registry.BLOCK")
        assertEquals(target, panel.readText())
        assertEquals(input.getValue(peer), peer.readText())
        val again = Forge1192RegistryOwners.apply(root)
        assertTrue(again.changes.isEmpty() && again.errors.isEmpty() && again.refusals.isEmpty())
        assertEquals(target, panel.readText())
    }

    @Test fun plainMenuGetsOnlyTheOwnerAndImportReplaced() = migrateMenu(menu)
    @Test fun preserveQualifiedCastAndOriginalMethodCall() {
        migrateMenu(menu.replace("import $stackType;", "").replace("import $blockType;", "")
            .replace("ItemStack choice", "final $stackType choice").replace("(BlockItem)", "($blockType)"))
    }
    @Test fun aMenuCanReadTheSameStackTwiceWithoutHoistingACheckcast() {
        migrateMenu(menu.replace("return $menuRead;", "var first = $menuRead; return $menuRead;"), 2)
    }
    @Test fun localReadDoesNotDuplicateTheStackInitializerOrLoseItsComment() {
        migrateMenu(menu.replace("ItemStack choice", "ItemStack value").replace("return $menuRead;",
            "ItemStack choice = source(value); /* keep */ var id = $menuRead; return id;")
            .replace("protected Palette", "abstract ItemStack source(ItemStack stack); protected Palette"))
    }
    private val gate = menu.replace("ItemStack choice", "ItemStack choice, boolean active, ResourceLocation other")
        .replace("return $menuRead;", "if (active && $menuRead.equals(other)) return other; return null;")
    @Test fun keepTheLookupOnTheRightOfTheShortCircuitGuard() = migrateMenu(gate)
    @Test fun aDifferentExpressionOrDelayedReadDoesNotQualify() {
        rejectScreen(gate.replace("&&", "||"))
        rejectScreen(gate.replace("equals(other)", "hashCode() == 0"))
        rejectScreen(menu.replace("return $menuRead;",
            "java.util.function.Supplier<ResourceLocation> later = () -> $menuRead; return later.get();"))
        rejectScreen(menu.replace("return $menuRead;", "return wrap($menuRead);"))
    }
    @Test fun noCastOrGetterInferenceOnAnonymousMenuValues() {
        rejectScreen(menu.replace("getItem()", "getItem(1)"))
        rejectScreen(menu.replace("getBlock()", "getBlock(1)"))
        rejectScreen(menu.replace("choice.getItem()", "choice.copy().getItem()"))
        rejectScreen(menu.replace("(BlockItem)", "(UnprovedBlockItem)"))
        rejectScreen(menu.replace("ItemStack choice", "OtherStack choice"))
    }
    @Test fun localStackMustBeDeclaredBeforeTheReadInTheSameBlock() {
        rejectScreen(menu.replace("ItemStack choice", "ItemStack value").replace("return $menuRead;",
            "var id = $menuRead; ItemStack choice = value; return id;"))
        rejectScreen(menu.replace("ItemStack choice", "ItemStack value").replace("return $menuRead;",
            "if (ok()) { ItemStack choice = value; } return $menuRead;"))
    }
    @Test fun inheritedAndLocallyShadowedNamesDoNotBindToTheRegistry() {
        rejectScreen(menu.replace("extends AbstractContainerMenu", "extends OtherMenu"))
        rejectScreen(menu.replace("extends AbstractContainerMenu", "extends AbstractContainerMenu implements Hidden") +
            "\ninterface Hidden { Object Registry = new Object(); }")
        rejectScreen(menu.replace("protected Palette", "Object Registry; protected Palette"))
        rejectScreen(menu.replace("abstract class", "@test.Mixin abstract class"))
        rejectScreen(menu.replace("import $menuType;", "import net.minecraft.world.inventory.*;"))
        rejectScreen(menu.replace("import $stackType;", "import other.net;")
            .replace("ItemStack choice", "$stackType choice"))
    }
    @Test fun mixedReadMustNotExposeAPartialMenuEdit() {
        rejectScreen(menu.replace("return $menuRead;", "var id = $menuRead; return " +
            menuRead.replace("choice.", "alternate().") + ";"))
    }
    @Test fun declarationCensusCoversTheMenuStackAndBothRegistryTypes() {
        for (owner in listOf(menuType, stackType, blockType, "net.minecraft.world.item.Item",
            "net.minecraft.world.level.block.Block", "net.minecraft.core.DefaultedRegistry",
            name, "net.minecraft.core.Registry", keyType)
        ) {
            rejectScreen(menu, "package ${owner.substringBeforeLast('.')}; class ${owner.substringAfterLast('.')} {}")
        }
    }
    @Test fun doNotRewriteACommentedImportToShortenTheOwner() {
        rejectScreen(menu.replace("import $name;", "import net.minecraft.core./* key */registries.BuiltInRegistries;"))
    }

    @Test fun independentGuardAndInitializerInOneMenuKeepAllReadsInPlace() {
        val guardAndLookup = gate.replace("import $keyType;", "")
            .replace("ResourceLocation key(ItemStack choice, boolean active, ResourceLocation other)",
                "int count(ItemStack from, boolean active)")
            .replace("if (active &&", "ItemStack choice = next(from); if (active &&")
            .replace("equals(other)) return other; return null;", "equals(value(from))) return 1; return 0;")
            .replace("protected Palette", """
                abstract ItemStack next(ItemStack seed);
                abstract Object value(ItemStack seed);
                Object use(ItemStack seed) {
                    ItemStack choice = next(seed);
                    var found = $menuRead;
                    return found;
                }
                protected Palette
            """.trimIndent())
        migrateMenu(guardAndLookup, 2)
    }
}
