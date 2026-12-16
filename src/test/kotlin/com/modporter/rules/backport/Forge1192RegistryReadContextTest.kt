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

    private val bagRecord = """
        package example.cards;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.item.ItemStack;
        public record Ticket(int amount, ResourceLocation entry) {
            public Ticket { if (entry == null) throw new IllegalArgumentException(); }
            public static Ticket from(ItemStack stack) { return null; }
        }
    """.trimIndent()
    private val inventoryMenu = """
        package example.inventory;
        import example.cards.*;
        import $name;
        import net.minecraft.world.*;
        import net.minecraft.world.inventory.*;
        import net.minecraft.world.item.*;
        public abstract class Rack extends AbstractContainerMenu {
            private final Container slotsView = new SimpleContainer(4);
            Rack() { super(null, 0); }
            abstract int count(Item item);
            int update(boolean canEdit) {
                var entry = slotsView.getItem(2);
                var ticket = Ticket.from(entry);
                var cell = slotsView.getItem(3);
                if (canEdit) ticket = new Ticket(0, BuiltInRegistries.BLOCK.getKey(((BlockItem) cell.getItem()).getBlock()));
                int total = ticket == null ? 0 : count(BuiltInRegistries.BLOCK.get(ticket.entry()).asItem());
                if (ticket != null && cell.is(BuiltInRegistries.BLOCK.get(ticket.entry()).asItem())) total += cell.getCount();
                return total;
            }
        }
    """.trimIndent()

    private fun inventoryTrial(
        code: String = inventoryMenu, record: String? = bagRecord, other: String? = null, migrate: Boolean = false,
    ) {
        val file = main.resolve("inventory/Rack.java")
        val ticket = main.resolve("cards/Ticket.java")
        val input = linkedMapOf(file to code)
        if (record != null) input[ticket] = record
        if (other != null) input[peer] = other
        put(input)
        val plan = Forge1192RegistryOwners.analyze(root)
        input.unchanged()
        assertEquals(plan, Forge1192RegistryOwners.apply(root))
        if (!migrate) {
            assertTrue(plan.refusals.isNotEmpty() || plan.errors.isNotEmpty(), plan.toString())
            assertTrue(plan.changes.isEmpty())
            input.unchanged()
            return
        }
        assertTrue(plan.refusals.isEmpty() && plan.errors.isEmpty(), plan.toString())
        assertEquals(3, plan.changes.size)
        assertTrue(plan.changes.all { it.ruleId == scoped })
        val expected = code.replace("import $name;", "import net.minecraft.core.Registry;")
            .replace("BuiltInRegistries.BLOCK", "Registry.BLOCK")
        input[file] = expected
        input.unchanged()
        val again = Forge1192RegistryOwners.apply(root)
        assertTrue(again.changes.isEmpty() && again.errors.isEmpty() && again.refusals.isEmpty())
        input.unchanged()
    }

    @Test fun inventoryKeysRetainCastSlotReadAndBothShortCircuits() = inventoryTrial(migrate = true)

    @Test fun nestedConditionalUsesInlineInputAndKeepsComments() {
        val nested = inventoryMenu.replace("Ticket.from(entry)", "Ticket.from(slotsView.getItem(2))")
            .replace("var entry", "if (canEdit) { var entry")
            .replace("return total;", "return total; } return -1;")
            .replace("count(BuiltIn", "count(/* after guard */ BuiltIn")
            .replace("\n", "\r\n")
        inventoryTrial(nested, migrate = true)
    }

    @Test fun dispatchOnAnAnonymousStorageImplementationStaysInPlace() {
        val nested = inventoryMenu.replace("new SimpleContainer(4);",
            "new SimpleContainer(4) { @Override public void setChanged() { super.setChanged(); } };")
        inventoryTrial(nested, other = "package different; class Ticket {}", migrate = true)
    }

    @Test fun missingRecordDoesNotPermitPartialKeyRebinding() = inventoryTrial(record = null)

    @Test fun overloadedFactoryOrConstructorCannotSelectTheRecordComponent() {
        inventoryTrial(record = bagRecord.replace("public Ticket {", "public static Ticket from(Object value) { return null; } public Ticket {"))
        inventoryTrial(record = bagRecord.replace("public Ticket {", "public Ticket(long n, ResourceLocation id) { this(0, id); } public Ticket {"))
    }

    @Test fun onlyAnExplicitNativeResourceLocationAccessorSelectsTheDefaultRegistry() {
        inventoryTrial(record = bagRecord.replace("ResourceLocation entry", "net.minecraft.resources.ResourceKey<?> entry"))
        inventoryTrial(record = bagRecord.replace("ResourceLocation entry", "Object entry"))
        inventoryTrial(record = bagRecord.replace("public Ticket {", "public ResourceLocation entry() { return entry; } public Ticket {"))
        inventoryTrial(record = bagRecord.replace("import $keyType;", "import other.ResourceLocation;"))
    }

    @Test fun noMethodNameGuessingForAChangedLookupOrForAnAlternateCast() {
        inventoryTrial(inventoryMenu.replaceFirst("ticket.entry()", "ticket.other()"))
        inventoryTrial(inventoryMenu.replaceFirst("cell.getItem()", "cell.copy().getItem()"))
        inventoryTrial(inventoryMenu.replaceFirst("ticket.entry()", "null"))
        inventoryTrial(inventoryMenu.replace("getKey(", "getKeyOrThrow("))
    }

    @Test fun everyReaderMustUseAnEarlierLocalFromTheSameDirectBlock() {
        inventoryTrial(inventoryMenu.replace("var cell = slotsView.getItem(3);", "var cell = entry.copy();"))
        inventoryTrial(inventoryMenu.replace("Ticket.from(entry)", "Ticket.from(elsewhere())"))
        inventoryTrial(inventoryMenu.replace("var entry", "var key = entry; var entry").replace("Ticket.from(entry)", "Ticket.from(key)"))
        inventoryTrial(inventoryMenu.replace("var cell = slotsView.getItem(3);", "if (canEdit) { var cell = slotsView.getItem(3); }"))
    }

    @Test fun rejectShadowedSlotsAndStaticTypeDisguises() {
        inventoryTrial(inventoryMenu.replace("boolean canEdit", "boolean canEdit, Container slotsView"))
        inventoryTrial(inventoryMenu.replace("boolean canEdit", "boolean canEdit, Object Ticket"))
        inventoryTrial(inventoryMenu.replace("Container slotsView", "Other slotsView"))
        inventoryTrial(inventoryMenu.replace("final Container", "Container"))
    }

    @Test fun notAnOpenWorldWildcardProof() {
        inventoryTrial(inventoryMenu.replace("import example.cards.*;", "import example.cards.*; import alternate.*;"))
        inventoryTrial(inventoryMenu.replace("import example.cards.*;", "import example.cards.*; import other.BlockItem;"))
        inventoryTrial(inventoryMenu.replace("import example.cards.*;", "import example.cards.*; import static other.Values.*;"))
    }

    @Test fun packageSelectorsAndNativeNamesCannotBeReplacedByPeers() {
        for (src in listOf(
            "package example; class cards {}", "package example.inventory; class Registry {}",
            "package example.cards; class BlockItem {}", "package example.inventory; class AbstractContainerMenu {}",
            "package net.minecraft.world; class Container {}", "package net.minecraft.world.item; class Ticket {}",
            "package net.minecraft.resources; class ResourceLocation {}", "package example.cards; class Ticket {}",
        )) inventoryTrial(other = src)
    }

    @Test fun sameNameCandidatesInImplicitAndTargetOnlyNamespacesStayHeld() {
        for (name in listOf("Wearable", "Item", "Thread", "LOGGER")) {
            inventoryTrial(inventoryMenu.replace("Ticket", name), bagRecord.replace("Ticket", name))
        }
    }

    @Test fun refuseDeferredReadersAndAlternateOperators() {
        inventoryTrial(inventoryMenu.replace("int total = ", "java.util.function.IntSupplier later = () -> ")
            .replace("if (ticket !=", "int total = later.getAsInt(); if (ticket !="))
        inventoryTrial(inventoryMenu.replace("ticket != null &&", "ticket == null ||"))
        inventoryTrial(inventoryMenu.replace("ticket == null ?", "ticket != null ?"))
    }

    @Test fun genericAndMixinMenuOwnersStayOut() {
        inventoryTrial(inventoryMenu.replace("class Rack", "class Rack<T>"))
        inventoryTrial(inventoryMenu.replace("public abstract", "@Mixin public abstract"))
        inventoryTrial(inventoryMenu.replace("extends AbstractContainerMenu", "extends AbstractContainerMenu implements Alias"))
    }

    @Test fun editingTheRecordCallDoesNotMakeAnUnrelatedBlockReadSafe() {
        inventoryTrial(inventoryMenu.replace("return total;", "return BuiltInRegistries.BLOCK.size() + total;"))
        inventoryTrial(inventoryMenu.replace("ticket = new Ticket(0,", "ticket = new Ticket(0, other(")
            .replace("getBlock()));", "getBlock())));"))
    }

    @Test fun directRecordArgumentNeedsTheRightComponentAndSingleEvaluation() {
        inventoryTrial(record = bagRecord.replace("int amount, ResourceLocation entry", "ResourceLocation entry, int amount"))
        inventoryTrial(record = bagRecord.replace("int amount", "ResourceLocation amount"))
        inventoryTrial(inventoryMenu.replace("getItem(2)", "getItem(nextSlot())"))
    }

    private val module get() = root.resolve("src/companions/separate-build")

    private fun witness(
        at: Path = module,
        java: String = "package unrelated; class Token {}",
    ) = linkedMapOf(
        at.resolve("settings.gradle") to "rootProject.name = 'independent'\n",
        at.resolve("build.gradle") to "// This build must never run.\n",
        at.resolve("src/main/java/other/Token.java") to java,
    )

    private fun withWitness(
        input: Map<Path, String>, record: String? = bagRecord, accept: Boolean = false,
    ) {
        put(input)
        inventoryTrial(record = record, migrate = accept)
        input.unchanged()
    }

    @Test fun nestedSourcesCanWitnessButAreNeverRewriteTargets() {
        val subject = "package other; import $name; class Token { Object get() { return BuiltInRegistries.BLOCK; } }"
        withWitness(witness(java = subject), accept = true)
    }

    @Test fun disjointBuildRootsAndExtraTestSourcesAreBothChecked() {
        val sources = witness() + witness(root.resolve("src/aux"), "package another; class Ticket {}") +
            (module.resolve("src/check/java/support/Also.java") to "package example.cards; class Also {}")
        withWitness(sources, accept = true)
    }

    @Test fun nestedDuplicateRecordAndSiblingImportPrefixAreAmbiguous() {
        withWitness(witness(java = bagRecord))
        withWitness(witness(java = "package example; class cards {}"))
    }

    @Test fun nestedSDKShadowCountsEvenAtAnUnrelatedJavaPath() {
        withWitness(witness(java = "package net.minecraft.resources; class ResourceLocation {}"))
        withWitness(witness(java = "package net.minecraft.world.inventory; class AbstractContainerMenu {}"))
    }

    @Test fun nestedModuleCannotSupplyTheMissingMainRecord() {
        withWitness(witness(java = bagRecord), record = null)
    }

    @Test fun settingsWithoutTheSiblingBuildStayClosed() {
        val build = module.resolve("build.gradle")
        val sources = witness()
        // Path is Iterable<Path>; subtracting it from a map can remove components instead of this key.
        assertNotNull(sources.remove(build))
        assertEquals(2, sources.size)
        assertFalse(build.exists())
        withWitness(sources)
        assertTrue(module.resolve("settings.gradle").isRegularFile())
        assertFalse(build.exists())
    }

    @Test fun overlappingBuildsStayClosed() {
        val inner = module.resolve("nested")
        val sources = witness() + witness(inner)
        assertEquals(6, sources.size)
        withWitness(sources)
        for (base in listOf(module, inner)) {
            assertTrue(base.resolve("settings.gradle").isRegularFile())
            assertTrue(base.resolve("build.gradle").isRegularFile())
        }
    }

    @Test fun externalClassesAndUnverifiedWrappersRemainOutOfScope() {
        val jar = module.resolve("gradle/wrapper/gradle-wrapper.jar")
        withWitness(witness() + (jar to "not an authenticated wrapper"))
        jar.deleteExisting()
        withWitness(witness() + (module.resolve("src/main/java/other/Token.class") to "binary"))
    }

    @Test fun malformedNestedJavaAndNonJavaInputsStayOut() {
        withWitness(witness(java = "package other; class Token {"))
        withWitness(witness() + (module.resolve("src/other/kotlin/code/Other.kt") to "package code\nclass Other"))
    }

    @Test fun failedMenuProofCannotCommitOtherPlannedUnits() {
        val input = witness(java = "package example.cards; class BlockItem {}") +
            (main.resolve("cards/Ticket.java") to bagRecord) +
            (main.resolve("inventory/Rack.java") to inventoryMenu) + (main.resolve("A.java") to status)
        put(input)
        val plan = Forge1192RegistryOwners.analyze(root)
        assertTrue(plan.refusals.isNotEmpty() && plan.changes.isEmpty(), plan.toString())
        assertEquals(plan, Forge1192RegistryOwners.apply(root))
        input.unchanged()
    }

    @Test fun unrelatedReadersCannotOptIntoNestedBuildsOnTheirOwn() {
        val input = witness() + (main.resolve("Status.java") to status)
        put(input)
        val plan = Forge1192RegistryOwners.analyze(root)
        assertTrue(plan.refusals.isNotEmpty() && plan.changes.isEmpty(), plan.toString())
        assertEquals(plan, Forge1192RegistryOwners.apply(root))
        input.unchanged()
    }

    private val carrierSource = """
        package example.machine;
        import net.minecraftforge.fluids.FluidStack;
        public interface Supply {
            FluidStack take();
            default boolean full() { return !take().isEmpty(); }
        }
    """.trimIndent()
    private val holderSource = """
        package example.machine;
        import net.minecraft.core.*;
        import $name;
        import net.minecraft.world.level.block.entity.BlockEntity;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraftforge.fluids.FluidStack;
        import java.util.*;
        public final class Tank extends BlockEntity implements Supply {
            private int visits;
            Tank() { super(null, BlockPos.ZERO, null); }
            public FluidStack take() { visits++; return FluidStack.EMPTY; }
            public ResourceLocation read() {
                if (visits < 0) return null;
                var key = BuiltInRegistries.FLUID.getKey(take().getFluid());
                return key;
            }
        }
    """.trimIndent()
    private val fluidAccess = "BuiltInRegistries.FLUID.getKey(take().getFluid())"

    private fun fluidTrial(
        code: String = holderSource, role: String? = carrierSource,
        extras: Map<Path, String> = emptyMap(), accepted: Int = 0,
    ) {
        val file = main.resolve("machine/Tank.java")
        val input = linkedMapOf(file to code)
        if (role != null) input[main.resolve("machine/Supply.java")] = role
        input.putAll(extras)
        put(input)
        val plan = Forge1192RegistryOwners.analyze(root)
        input.unchanged()
        assertEquals(plan, Forge1192RegistryOwners.apply(root))
        if (accepted == 0) {
            assertTrue(plan.changes.isEmpty() && (plan.errors.isNotEmpty() || plan.refusals.isNotEmpty()), plan.toString())
            input.unchanged()
            return
        }
        assertTrue(plan.refusals.isEmpty() && plan.errors.isEmpty(), plan.toString())
        assertEquals(accepted, plan.changes.size)
        assertTrue(plan.changes.all { it.ruleId == scoped && it.file == file })
        input[file] = code.replace("import $name;", "import net.minecraft.core.Registry;")
            .replace("BuiltInRegistries.FLUID", "Registry.FLUID")
        input.unchanged()
        val again = Forge1192RegistryOwners.apply(root)
        assertTrue(again.changes.isEmpty() && again.errors.isEmpty() && again.refusals.isEmpty())
        input.unchanged()
    }

    @Test fun fluidKeyEvaluationRetainsTheOriginalStackGetter() = fluidTrial(accepted = 1)

    @Test fun fluidReadWithoutAnInterfaceKeepsDirectThisAndReturn() {
        val code = holderSource.replace(" implements Supply", "")
            .replace("var key = $fluidAccess;\n        return key;", "return BuiltInRegistries.FLUID.getKey(this.take().getFluid());")
        assertTrue("this.take()" in code)
        fluidTrial(code, null, accepted = 1)
    }

    @Test fun twoKeyReadsDoNotFoldRepeatedStackEvaluation() {
        val code = holderSource.replace("return key;", "ResourceLocation second = $fluidAccess; return second;")
        fluidTrial(code, accepted = 2)
    }

    @Test fun unrelatedDefaultMethodImportsCannotOverrideASingleTypeImport() {
        val api = carrierSource.replace("public interface", "import symbols.*;\npublic interface")
        fluidTrial(role = api, accepted = 1)
    }

    @Test fun aNestedWitnessCannotSupplyTheImplementedInterface() {
        val shadow = module.resolve("src/main/java/example/machine/Supply.java")
        fluidTrial(role = null, extras = witness() + (shadow to carrierSource))
    }

    @Test fun nestedSourceCanWitnessButCannotCompeteWithTheCarrier() {
        fluidTrial(extras = witness(java = "package remote; interface Supply {}"), accepted = 1)
        fluidTrial(extras = witness(java = "package example.machine; interface Supply {}"))
    }

    @Test fun unrelatedRecordReadDoesNotBorrowNestedFluidEvidence() {
        fluidTrial(extras = witness() + (main.resolve("Status.java") to status))
    }

    @Test fun inheritedRegistryVariablesOrTypesDenyFluidBinding() {
        for (member in listOf("Object Registry = null;", "class Registry {}", "class BuiltInRegistries {}")) {
            fluidTrial(role = carrierSource.replace("FluidStack take();", "$member FluidStack take();"))
        }
    }

    @Test fun inheritedOrGenericCarrierStaysUnknown() {
        fluidTrial(role = carrierSource.replace("interface Supply", "interface Supply extends Other"))
        fluidTrial(role = carrierSource.replace("interface Supply", "interface Supply<T>"))
        fluidTrial(role = carrierSource.replace("FluidStack take();", "Object take();"))
        fluidTrial(role = carrierSource.replace("net.minecraftforge.fluids", "example.values"))
    }

    @Test fun noImplicitCarrierWithoutDefinition() = fluidTrial(role = null)

    @Test fun inheritedFluidOwnerAndStackCannotBeProjectReplacements() {
        for (owner in listOf(
            "net.minecraft.world.level.block.entity.BlockEntity", "net.minecraft.world.level.material.Fluid",
            "net.minecraftforge.common.capabilities.ICapabilityProvider", "net.minecraftforge.common.extensions.IForgeBlockEntity",
            "net.minecraftforge.common.util.INBTSerializable", "net.minecraftforge.fluids.FluidStack",
        )) fluidTrial(extras = mapOf(peer to "package " + owner.substringBeforeLast('.') + "; class " + owner.substringAfterLast('.') + " {}"))
    }

    @Test fun nestedPackageMaskAndSameHomeTypeAreRejected() {
        for (declaration in listOf(
            "package example; class machine {}", "package example.machine; class Registry {}",
            "package java.util; class Added {}", "package net.minecraft.core; class Added {}",
        )) fluidTrial(extras = mapOf(peer to declaration))
    }

    @Test fun foreignOrTransformedHostCannotProveStackRead() {
        fluidTrial(holderSource.replace("net.minecraft.world.level.block.entity", "rival"))
        fluidTrial(holderSource.replace("public final class", "@Mixin public final class"))
        fluidTrial(holderSource.replace("public final class", "public class"))
        fluidTrial(holderSource.replace("implements Supply", "implements Supply, Extra"))
        fluidTrial(holderSource.replace("import java.util.*;", "import other.*;"))
    }

    @Test fun ambiguousOrUnownedFluidGetterIsNotRebound() {
        fluidTrial(holderSource.replace("net.minecraftforge.fluids", "example.values"))
        fluidTrial(holderSource.replace("private int visits;", "private int visits; FluidStack take(int... a) { return null; }"))
        fluidTrial(holderSource.replace("public FluidStack take", "public static FluidStack take"))
        fluidTrial(holderSource.replace("public FluidStack take", "public <T> FluidStack take"))
        fluidTrial(holderSource.replace("public FluidStack take", "public Object take"))
    }

    @Test fun fluidKeyDoesNotRewriteAliasesOrOtherOverloads() {
        for (arg in listOf("this.field.getFluid()", "other.take().getFluid()", "take(1).getFluid()",
            "take().getFluid(3)", "take().getRawFluid()", "take().getFluid(), null")) {
            fluidTrial(holderSource.replace("take().getFluid()", arg))
        }
    }

    @Test fun fluidKeyCannotUnlockAnUnprovedSecondRead() {
        fluidTrial(holderSource.replace("return key;", "return BuiltInRegistries.FLUID.get(key) == null ? key : null;"))
        fluidTrial(holderSource.replace("return key;", "return BuiltInRegistries.BLOCK.getKey(null);"))
    }

    @Test fun deferredOrWrappedStackReadRemainsClosed() {
        fluidTrial(holderSource.replace("var key =", "java.util.function.Supplier<ResourceLocation> key = () ->")
            .replace("return key;", "return key.get();"))
        fluidTrial(holderSource.replace(fluidAccess, "wrap($fluidAccess)"))
        fluidTrial(holderSource.replace("var key = $fluidAccess;", "ResourceLocation key = $fluidAccess, another = key;"))
    }

    @Test fun fluidNamesAndExactImportCommentsMustRemainUnambiguous() {
        fluidTrial(holderSource.replace("private int visits;", "private Object Registry; private int visits;"))
        fluidTrial(holderSource.replace("import $name;", "import $name; // keep this owner"))
        fluidTrial(holderSource.replace("import java.util.*;", "import static other.Names.*;"))
    }

    private val recordSlot = """
        package example.cards;
        import $name;
        import net.minecraft.resources.ResourceLocation;
        public record Shade(ResourceLocation key, int index) {
            public Shade { if (key == null) throw new IllegalArgumentException(); }
            public static boolean known(ResourceLocation key) {
                var value = BuiltInRegistries.BLOCK.getOptional(key);
                return value.isPresent();
            }
        }
    """.trimIndent()
    private val idleOwner = """
        package example.cards;
        import java.util.*;
        import $name;
        public final class CatalogNote {
            public static int length(String text) { return text.length(); }
        }
    """.trimIndent()
    private val recordCall = "BuiltInRegistries.BLOCK.getOptional(key)"
    private val typedSlot = recordSlot.replace("public record",
        "import net.minecraft.world.level.block.Block;\nimport java.util.Optional;\npublic record")
        .replace("var value", "Optional<Block> value")

    private fun keyTrial(
        slot: String? = recordSlot, note: String? = null, other: Map<Path, String> = emptyMap(), accepted: Int = 0,
    ) {
        val input = linkedMapOf<Path, String>()
        if (slot != null) input[main.resolve("cards/Shade.java")] = slot
        if (note != null) input[main.resolve("cards/CatalogNote.java")] = note
        val all = input + other
        put(all)
        val plan = Forge1192RegistryOwners.analyze(root)
        all.unchanged()
        assertEquals(plan, Forge1192RegistryOwners.apply(root))
        if (accepted == 0) {
            assertTrue(plan.changes.isEmpty() && (plan.errors.isNotEmpty() || plan.refusals.isNotEmpty()), plan.toString())
            all.unchanged()
            return
        }
        assertTrue(plan.errors.isEmpty() && plan.refusals.isEmpty(), plan.toString())
        assertEquals(accepted, plan.changes.size)
        assertTrue(plan.changes.all { it.ruleId == scoped && it.file in input })
        val migrated = input.mapValues { (_, code) ->
            code.replace("import $name;", "import net.minecraft.core.Registry;")
                .replace("BuiltInRegistries.BLOCK", "Registry.BLOCK")
        } + other
        migrated.unchanged()
        val second = Forge1192RegistryOwners.apply(root)
        assertTrue(second.changes.isEmpty() && second.errors.isEmpty() && second.refusals.isEmpty())
        migrated.unchanged()
    }

    @Test fun recordKeyMethodParameterCanShareItsComponentName() = keyTrial(accepted = 1)

    @Test fun optionalResultKeepsBothTypeArgumentsAndTheOriginalOperation() {
        keyTrial(typedSlot, accepted = 1)
        val direct = typedSlot.replace("static boolean", "static Optional<Block>")
            .replace("Optional<Block> value = $recordCall;\n        return value.isPresent();", "return $recordCall;")
        assertTrue("return $recordCall;" in direct)
        keyTrial(direct, accepted = 1)
    }

    @Test fun independentOptionalReadsKeepTheirOrder() {
        val second = "var other = $recordCall; return other.isPresent() && value.isPresent();"
        keyTrial(recordSlot.replace("return value.isPresent();", second), accepted = 2)
    }

    @Test fun optionalAndUnusedOwnerCanStageTogetherWithAWitness() {
        keyTrial(note = idleOwner, other = witness(), accepted = 2)
    }

    @Test fun incompleteOrInvalidWitnessDoesNotUnlockTheRecord() {
        val data = witness().toMutableMap()
        assertNotNull(data.remove(module.resolve("build.gradle")))
        keyTrial(other = data)
    }

    @Test fun optionalReadCannotBorrowAnUnrelatedRoot() {
        keyTrial(other = witness() + (main.resolve("Status.java") to status))
    }

    @Test fun sameHomeReplacementAndOtherRecordImplementationsStayClosed() {
        keyTrial(recordSlot.replace("int index)", "int index) implements Mask"))
        keyTrial(recordSlot.replace("int index)", "int Registry)"))
        keyTrial(recordSlot.replace("record Shade", "record Shade<T>"))
        keyTrial(other = witness(java = "package example.cards; class Registry {}"))
    }

    @Test fun optionalNeedsAnExactScalarResourceLocationParameter() {
        for (type in listOf("Object", "ResourceLocation...", "net.minecraft.resources.ResourceKey<?>")) {
            keyTrial(recordSlot.replace("known(ResourceLocation key)", "known($type key)"))
        }
        keyTrial(recordSlot.replace("static boolean known(ResourceLocation key)", "boolean known()"))
        keyTrial(recordSlot.replace("static boolean known", "static <T> boolean known"))
    }

    @Test fun defaultingAndComputedArgumentsDoNotMasqueradeAsOptional() {
        keyTrial(recordSlot.replace("getOptional", "get"))
        for (key in listOf("null", "select()", "this.key", "(ResourceLocation) key", "key, key")) {
            keyTrial(recordSlot.replace("getOptional(key)", "getOptional($key)"))
        }
    }

    @Test fun optionalCannotChangeItsResultOrImportOwner() {
        keyTrial(typedSlot.replace("net.minecraft.resources", "other"))
        keyTrial(typedSlot.replace("java.util.Optional", "alternate.Optional"))
        keyTrial(typedSlot.replace("net.minecraft.world.level.block.Block", "alternate.Block"))
        keyTrial(typedSlot.replace("Optional<Block>", "Optional<Object>"))
        keyTrial(recordSlot.replace("var value", "Object value"))
    }

    @Test fun optionalRecordRequiresTheExactMainPathAndNoOtherInputs() {
        keyTrial(recordSlot.replace("package example.cards;", "package wrong.cards;"))
        keyTrial(recordSlot.replace("public record", "import example.more.*;\npublic record"))
        keyTrial(recordSlot.replace("public record", "import static other.T.*;\npublic record"))
        keyTrial(recordSlot.replace("public record", "@Mixin public record"))
    }

    @Test fun optionalMixedFileOrLateLambdaDoesNotPartiallyMigrate() {
        keyTrial(recordSlot.replace("return value.isPresent();", "return BuiltInRegistries.BLOCK.size() > 0;"))
        keyTrial(recordSlot.replace("var value", "java.util.function.Supplier<?> value")
            .replace(recordCall, "() -> $recordCall"))
        keyTrial(recordSlot.replace(recordCall, "$recordCall.orElse(null)"))
    }

    @Test fun unusedTypeImportRetainsTheLineAndAllOtherBytes() {
        keyTrial(null, idleOwner, accepted = 1)
        keyTrial(null, idleOwner.replace("\n", "\r\n"), accepted = 1)
    }

    @Test fun anotherUseOfTheImportIsNotIdle() {
        for (field in listOf("BuiltInRegistries field;", "List<BuiltInRegistries> items;", "int Registry;")) {
            keyTrial(null, idleOwner.replace("public static int", "$field public static int"))
        }
    }

    @Test fun ownerMentionsInCommentsAndDocumentationStayAttached() {
        keyTrial(null, idleOwner.replace("import $name;", "import $name; // keep"))
        keyTrial(null, idleOwner.replace("public final", "/** See {@link BuiltInRegistries} */\npublic final"))
        keyTrial(null, idleOwner.replace("import $name;", "// retain\nimport $name;"))
    }

    @Test fun idleOwnerCannotResolveAgainstAnUnprovedHostOrOtherOwner() {
        keyTrial(null, idleOwner.replace("class CatalogNote", "class CatalogNote extends Other"))
        keyTrial(null, idleOwner.replace("public final", "import other.Registry;\npublic final"))
        keyTrial(null, idleOwner, witness(java = "package example.cards; class CatalogNote {}"))
    }

    @Test fun unknownEscapeOrInvisibleCharactersBlockAnIdleOwner() {
        keyTrial(null, idleOwner.replace("text.length()", "text.\\u006cength()"))
        keyTrial(null, idleOwner.replace("length", "len" + 0x200c.toChar() + "gth"))
    }

    @Test fun failedImportBindingCancelsAnEarlierValidRecordRead() {
        keyTrial(note = idleOwner.replace("public final", "class Registry {}\npublic final"))
    }

    private val holderOwner = "BuiltInRegistries.ITEM"
    private val holderLookup = "$holderOwner.getHolder(id)"

    private fun holders(
        body: String, permit: Boolean = false, result: String = "int", param: String = "int id",
        extra: String = "", qualified: Boolean = false,
    ) {
        val file = main.resolve("Selection.java")
        val header = if (qualified) "" else "import $name;"
        val code = if (qualified) body.replace(holderOwner, "$name.ITEM") else body
        val source = """
            package example;
            $header
            import net.minecraft.core.Holder;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.util.RandomSource;
            import net.minecraft.world.item.Item;
            import java.util.Optional;
            public final class Selection {
                static int select(Holder<Item> value) { return 1; }
                static int select(Holder.Reference<Item> value) { return 2; }
                static $result read($param) { $code }
                $extra
            }
        """.trimIndent()
        val first = source.substringBefore("public final class") + """
            final class Earlier { int count() { return $holderOwner.size(); } }
        """.trimIndent()
        val earlier = if (qualified) first.replace(holderOwner, "$name.ITEM") else first
        val input = linkedMapOf(main.resolve("Earlier.java") to earlier, file to source)
        put(input)
        val dry = Forge1192RegistryOwners.analyze(root)
        input.unchanged()
        assertEquals(dry, Forge1192RegistryOwners.apply(root))
        assertTrue(dry.errors.isEmpty(), dry.toString())
        if (!permit) {
            val reason = dry.refusals.single()
            assertEquals("forge1192-registry-owner", reason.ruleId)
            assertEquals(file, reason.file)
            assertContains(reason.reason, "overload selection")
            assertTrue(dry.changes.isEmpty())
            input.unchanged()
            return
        }
        assertTrue(dry.refusals.isEmpty() && dry.changes.isNotEmpty(), dry.toString())
        for ((path, text) in input) assertEquals(
            text.replace(name, "net.minecraft.core.Registry").replace(holderOwner, "Registry.ITEM"),
            path.readText(),
        )
        val repeated = Forge1192RegistryOwners.apply(root)
        assertTrue(repeated.changes.isEmpty() && repeated.refusals.isEmpty() && repeated.errors.isEmpty())
    }

    @Test fun holderOverloadIsNotStableEvenWhenBothVersionsCompile() {
        holders("return select($holderLookup.orElseThrow());")
        holders("return select($holderLookup.get());", param = "ResourceKey<Item> id")
        holders("return select($holderOwner.getRandom(id).get());", param = "RandomSource id")
    }

    @Test fun requiredHolderAndTypedOptionalBothExposeReference() {
        holders("return select($holderOwner.getHolderOrThrow(id));", param = "ResourceKey<Item> id")
        holders("return $holderLookup;", result = "Optional<Holder.Reference<Item>>")
        holders("return $holderLookup.get().key();", result = "ResourceKey<Item>")
    }

    @Test fun parenthesizedOrQualifiedReadStillChecksItsResult() {
        holders("return select((($holderOwner).getHolder(id)).get());")
        holders("return select($holderLookup.get());", qualified = true)
        holders("return select((id < 0 ? $holderOwner : $holderOwner).getHolder(id).get());")
    }

    @Test fun simpleAndAssignedAliasesAreNotAlternateProofs() {
        holders("var r = $holderOwner; var alias = r; return select(alias.getHolder(id).get());")
        holders("var r = $holderOwner; return select(r.getHolder(id).get());")
        holders("net.minecraft.core.Registry<Item> r; r = $holderOwner; return select(r.getHolder(id).get());")
        holders("return select(java.util.Objects.requireNonNull($holderOwner).getHolder(id).get());")
    }

    @Test fun unresolvedGetterReferencesAreNotPlainReads() {
        holders("java.util.function.IntFunction<Optional<Holder.Reference<Item>>> pick = " +
            "($holderOwner)::getHolder; return select(pick.apply(id).get());")
        holders("$holderLookup.ifPresent(Selection::select);", result = "void")
    }

    @Test fun lambdaResultCannotEscapeAfterAValidTagProjection() {
        holders("$holderLookup.ifPresent(h -> { h.tags().count(); select(h); });", result = "void")
        holders("$holderLookup.ifPresent(h -> select(h));", result = "void")
        holders("$holderLookup.ifPresent((Holder.Reference<Item> h) -> h.tags().count());", result = "void")
    }

    @Test fun deferredLookupInAnExpressionLambdaIsNotDiscarded() {
        holders("java.util.function.Supplier<Holder.Reference<Item>> job = () -> " +
            "$holderOwner.getHolderOrThrow(id); return select(job.get());", param = "ResourceKey<Item> id")
    }

    @Test fun failBeforeWritingOnUnprovedOptionalAndSupplierForms() {
        holders("return $holderLookup.map(Selection::select).orElse(0);")
        holders("var picked = $holderLookup; return select(picked.orElseThrow());")
        holders("return select($holderLookup.orElseGet(() -> null));")
    }

    @Test fun opaqueNameTokensCannotChangeResultSelection() {
        val hidden = "getHo" + 0x200c.toChar() + "lder"
        holders("return select($holderOwner.$hidden(id).orElseThrow());")
    }

    @Test fun callbacksKeepTheFullTagChainAndTheirComments() {
        holders("$holderOwner.getHolder($holderOwner.getId(id)).ifPresent(h -> " +
            "h.tags().forEach(tag -> { /* preserve */ tag.toString(); }));", true, "void", "Item id")
        holders("$holderLookup.ifPresent(h -> { h.tags().count(); h.value().toString(); });", true, "void")
    }

    @Test fun bothPresencePredicatesRemainPrimitiveBoolean() {
        holders("return $holderLookup.isPresent();", true, "boolean")
        holders("return $holderLookup.isEmpty();", true, "boolean", "ResourceKey<Item> id", qualified = true)
    }

    @Test fun preserveMemberDispatchOnImmediatelyProjectedHolders() {
        holders("return $holderLookup.orElseThrow().tags().count();", true, "long")
        holders("return $holderOwner.getHolderOrThrow(id).value();", true, "Item", "ResourceKey<Item> id")
        holders("return $holderOwner.getRandom(id).get().value();", true, "Item", "RandomSource id")
    }

    @Test fun ignoredResultAndRealOptionalConsumerAreNotValueCallbacks() {
        holders("$holderOwner.getHolderOrThrow(id);", true, "void", "ResourceKey<Item> id")
        holders("$holderOwner.getResourceKey(id).ifPresent(key -> $holderOwner.getHolderOrThrow(key));",
            true, "void", "Item id")
    }

    @Test fun independentProjectHolderOwnerIsNotARegistryRead() {
        holders("return select(new Other().getHolder(id).get()) + $holderOwner.size();", true,
            extra = "static class Other { Optional<Holder.Reference<Item>> getHolder(int id) { return Optional.empty(); } }")
    }

    @Test fun plainFieldReferenceWithNoImportStillHasAReceiver() {
        val read = "java.util.function.IntFunction<Optional<Holder.Reference<Item>>> op = " +
            "$holderOwner::getHolder; return select(op.apply(id).get());"
        holders(read)
        holders(read, qualified = true)
    }

    @Test fun bareAliasReferenceCannotLoseItsHolderType() {
        val read = "var index = $holderOwner; java.util.function.IntFunction<Optional<Holder.Reference<Item>>> " +
            "op = index::getHolder; return select(op.apply(id).get());"
        holders(read)
        holders(read, qualified = true)
    }

    @Test fun independentProjectReferencesAreNotSuppressed() {
        val read = "java.util.function.IntFunction<Optional<Holder.Reference<Item>>> op = " +
            "new Other()::getHolder; return select(op.apply(id).get()) + $holderOwner.size();"
        val type = "static class Other { Optional<Holder.Reference<Item>> getHolder(int id) { return Optional.empty(); } }"
        holders(read, true, extra = type)
        holders(read, true, extra = type, qualified = true)
    }

    @Test fun checkEveryReferenceBeforeCommittingOtherLookupsInTheFile() {
        val read = "java.util.function.IntFunction<Optional<Holder.Reference<Item>>> op = " +
            "$holderOwner::getHolder; return select(op.apply(id).get()) + $holderOwner.size();"
        holders(read)
        holders(read, qualified = true)
    }

    private val picture get() = main.resolve("window/Palette.java")
    private val selector get() = main.resolve("panel/Palette.java")

    private fun screenView(text: String = palette) = mapOf(
        picture to text.replace("package example;", "package example.window;"),
    )

    private fun menuView(text: String = menu) = mapOf(
        selector to text.replace("package example;", "package example.panel;"),
    )

    private fun publishViews(views: Map<Path, String>, files: Map<Path, String> = witness(), count: Int = 1) {
        val input = files + views
        put(input)
        val plan = Forge1192RegistryOwners.analyze(root)
        input.unchanged()
        assertTrue(plan.errors.isEmpty() && plan.refusals.isEmpty(), plan.toString())
        assertEquals(count, plan.changes.size)
        assertTrue(plan.changes.all { it.ruleId == scoped && it.file in views })
        assertEquals(plan, Forge1192RegistryOwners.apply(root))
        for ((file, code) in views) {
            val expected = code.replace(name, "net.minecraft.core.Registry")
                .replace("BuiltInRegistries.BLOCK", "Registry.BLOCK")
            assertNotEquals(code, expected)
            assertEquals(expected, file.readText())
        }
        files.unchanged()
    }

    private fun blockedView(views: Map<Path, String>, files: Map<Path, String> = witness()) {
        val input = files + views
        put(input)
        val plan = Forge1192RegistryOwners.analyze(root)
        input.unchanged()
        assertTrue(plan.refusals.isNotEmpty() && plan.changes.isEmpty() && plan.errors.isEmpty(), plan.toString())
        assertEquals(plan, Forge1192RegistryOwners.apply(root))
        input.unchanged()
    }

    @Test fun nestedProjectMayObserveThePatternNotSupplyIt() = publishViews(screenView())
    @Test fun directScreenStillUsesTheQualifiedRoot() = publishViews(screenView(direct))
    @Test fun explicitStackCastCanPublishWithAPassiveSibling() = publishViews(menuView())
    @Test fun aViewAndAShortCircuitCanShareTheSameWitness() =
        publishViews(screenView() + menuView(gate), count = 2)

    @Test fun evenAnEligibleViewInsideTheWitnessStaysUnchanged() =
        publishViews(menuView(), witness(java = screenView().getValue(picture)))

    @Test fun anotherPackageMayReuseTheClassName() =
        publishViews(screenView(), witness(java = "package elsewhere; class Palette {}"))

    @Test fun aNestedDeclarationInTheSamePackageIsAmbiguous() =
        blockedView(menuView(), witness(java = "package example.panel; class Palette {}"))

    @Test fun aPackagePrefixCannotBeAProjectType() =
        blockedView(screenView(), witness(java = "package example; class window {}"))

    @Test fun aSecondTopLevelDeclarationLacksAWholeUnitProof() =
        blockedView(screenView(palette + "\nclass Other {}"))

    @Test fun unrelatedPackagePrivateViewsRemainOutsideTheWitness() =
        blockedView(menuView(menu.replace("public abstract", "abstract")))

    @Test fun aSiblingCannotSupplyTheNewRegistryOwner() =
        blockedView(menuView(), witness(java = "package example.panel; class Registry {}"))

    @Test fun aSiblingDoesNotSupplyAnAlternateBase() =
        blockedView(menuView(), witness(java = "package net.minecraft.world.inventory; class AbstractContainerMenu {}"))

    @Test fun aSecondUnprovedLookupBlocksTheViewEvenAfterOneGoodRead() {
        val mixed = menu.replace("return $menuRead;", "var prior = $menuRead; return BuiltInRegistries.BLOCK.getKey(other);")
        blockedView(screenView() + menuView(mixed))
    }

    @Test fun aSecondConcreteMenuSiteNeedsItsOwnProof() {
        val twice = menu.replace("return $menuRead;", "var first = $menuRead; return $menuRead;")
        publishViews(menuView(twice), count = 2)
    }

    private fun verifyReadGap(pkg: String, code: String, subject: String, rule: String) {
        val file = main.parent.resolve(pkg).resolve("$subject.java")
        val other = code.replace("package example;", "package $pkg;")
        val all = witness() + screenView() + menuView() + (file to other)
        put(all)
        val result = Forge1192RegistryOwners.analyze(root)
        all.unchanged()
        assertTrue(result.changes.isEmpty() && result.errors.isEmpty(), result.toString())
        val gap = result.refusals.single()
        assertEquals("A nested Java witness requires a complete set of proved registry reads", gap.reason)
        assertEquals(file, gap.file)
        assertEquals(rule, gap.ruleId)
        assertEquals(other.lines().indexOfFirst { "BuiltInRegistries." in it } + 1, gap.line)
        assertEquals(result, Forge1192RegistryOwners.apply(root))
        all.unchanged()
    }

    private val looseRead = """
        package example;
        import $name;
        import net.minecraft.world.item.Item;
        public class Sample {
            static int number(Item item) { return BuiltInRegistries.ITEM.getId(item); }
        }
    """.trimIndent()

    @Test fun aLaterUnprovedRecordIsReportedInsteadOfTheView() =
        verifyReadGap("late", status, "Status", scoped)

    @Test fun anEarlierOrdinaryReadCannotBorrowProofFromTheMenu() =
        verifyReadGap("early", looseRead, "Sample", "forge1192-registry-owner")

    @Test fun aLaterOrdinaryReadGetsItsOwnLocationAndRule() =
        verifyReadGap("later", looseRead, "Sample", "forge1192-registry-owner")

    private val items get() = main.resolve("dye/Tints.java")
    private val keyRead = "ResourceLocation key = BuiltInRegistries.ITEM.getKey(ink);"
    private val visitTags = "BuiltInRegistries.ITEM.getHolder(BuiltInRegistries.ITEM.getId(ink))" +
        ".ifPresent(h -> h.tags().forEach(label -> emit(label)))"
    private val itemParam = "void key(Item ink) { $keyRead emit(key); }"
    private val stackParam = itemParam.replace("Item ink", "ItemStack piece").replace("(ink)", "(piece.getItem())")
    private val callback = "void key(Stream<Item> values) { values.forEach(ink -> { $keyRead emit(key); }); }"
    private val tagged = "void tags(Stream<Item> values) { values.forEach(ink -> $visitTags); }"

    private fun itemView(body: String) = mapOf(items to """
        package example.dye;
        import $name;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.item.Item;
        import net.minecraft.world.item.ItemStack;
        import net.minecraft.tags.TagKey;
        import java.util.stream.Stream;
        public class Tints {
            void emit(Object o) {}
            void emit(TagKey<Item> tag) {}
            $body
        }
    """.trimIndent())

    private fun relay(body: String, count: Int, files: Map<Path, String> = witness()) {
        val changes = itemView(body) + screenView()
        val input = files + changes
        put(input)
        val plan = Forge1192RegistryOwners.analyze(root)
        input.unchanged()
        assertTrue(plan.errors.isEmpty() && plan.refusals.isEmpty(), plan.toString())
        assertEquals(count + 1, plan.changes.size)
        assertTrue(plan.changes.all { it.ruleId == scoped && it.file in changes })
        assertEquals(plan, Forge1192RegistryOwners.apply(root))
        for ((file, code) in changes) {
            val expected = code.replace(name, "net.minecraft.core.Registry")
                .replace("BuiltInRegistries.ITEM", "Registry.ITEM")
                .replace("BuiltInRegistries.BLOCK", "Registry.BLOCK")
            assertEquals(expected, file.readText())
        }
        files.unchanged()
    }

    @Test fun itemKeyConsumesTheSameNamedItemParameter() = relay(itemParam, 1)
    @Test fun itemKeyPreservesTheStackRead() = relay(stackParam, 1)
    @Test fun directImplicitValueNeedsNoProducerName() = relay(callback, 1)
    @Test fun theOnlyHolderObservationIsItsTagStream() = relay(tagged, 2)
    @Test fun itemAndStackQueriesCanShareAnOwner() = relay(itemParam + stackParam, 2)
    @Test fun callbackMayUseTheSameTagAndKeyView() =
        relay(callback.replace("emit(key);", "emit(key); $visitTags;"), 3)
    @Test fun itemMethodsInAnotherPackageCannotSupplyOrBlockAValue() =
        relay(tagged, 2, witness(java = "package diverse; class Item {} class Registry {}"))
    @Test fun projectionMayPassThroughAnOverloadedConsumer() = relay(
        "static class Sheet { void add(java.util.function.Consumer<Item> f) {} void add(Runnable f) {} } " +
            tagged.replace("Stream<Item>", "Sheet").replace("values.forEach", "values.add"), 2,
    )

    private fun unboundItem(body: String, files: Map<Path, String> = witness()) =
        blockedView(screenView() + itemView(body), files)

    @Test fun theItemIdIsNotAnIndependentResult() =
        unboundItem("int index(Item ink) { return BuiltInRegistries.ITEM.getId(ink); }")
    @Test fun cannotBindTheHolderOfAnUnrelatedIndex() =
        unboundItem(tagged.replace("BuiltInRegistries.ITEM.getId(ink)", "0"))
    @Test fun theHolderCannotReachAnOverload() =
        unboundItem(tagged.replace("h.tags().forEach(label -> emit(label))", "emit(h)"))
    @Test fun evenAnotherHolderProjectionNeedsItsOwnProof() =
        unboundItem(tagged.replace("h.tags().forEach(label -> emit(label))", "emit(h.value())"))
    @Test fun noHolderCaptureInsideTheTagConsumer() =
        unboundItem(tagged.replace("emit(label)", "emit(h.tags())"))
    @Test fun aRegistryNameOutsideTheReadIsNotAProof() =
        unboundItem(itemParam + "Object any() { return BuiltInRegistries.ITEM; }")
    @Test fun unprovedSiblingItemReadHoldsTheCompleteFile() =
        unboundItem(itemParam + "int total() { return BuiltInRegistries.ITEM.size(); }")
    @Test fun getItemAloneDoesNotIdentifyAnItemStack() = unboundItem(
        "static class Piece { Item getItem() { return null; } } " + stackParam.replace("ItemStack piece", "Piece piece"),
    )
    @Test fun noInferredArgumentMemberSelection() =
        unboundItem(callback.replace("Stream<Item>", "Stream<ItemStack>").replace("getKey(ink)", "getKey(ink.getItem())"))
    @Test fun anOuterItemIsNotTheCallbackParameter() =
        unboundItem(callback.replace("values)", "values, Item own)").replace("getKey(ink)", "getKey(own)"))
    @Test fun noTypedCallbackInferenceShortcut() = unboundItem(callback.replace("ink ->", "(Item ink) ->"))
    @Test fun noUnprovedCollectorResultType() = unboundItem(itemParam.replace("ResourceLocation key", "var key"))
    @Test fun aSourcePeerCanOnlyDisproveAnItemOwner() =
        unboundItem(itemParam, witness(java = "package example.dye; class Item {}"))
    @Test fun aPackagePrefixCannotSupplyTheHost() =
        unboundItem(callback, witness(java = "package example; class dye {}"))
    @Test fun aNestedCallerDoesNotInheritTheHostsProof() =
        unboundItem("static class Nested { void emit(Object value) {} $itemParam }")
    @Test fun anAliasDoesNotProveTheInnerLookup() = unboundItem(
        tagged.replace("values.forEach", "var catalog = BuiltInRegistries.ITEM; values.forEach")
            .replace("BuiltInRegistries.ITEM.getId", "catalog.getId"),
    )

    private val ribbons get() = main.resolve("badges/Ribbons.java")
    private val pigments get() = main.resolve("inks/Pigments.java")
    private val shade = """
        package example.inks;
        public class Pigments {
            public static final String GROUP = "colors";
        }
    """.trimIndent()
    private val idFactory = "TagKey.create(Registries.ITEM, new ResourceLocation(space, path))"
    private val ribbon = "static TagKey<Item> label(String path) { return $idFactory; }"
    private val single = ribbon.replace("space, ", "")
    private val paired = ribbon.replace("space", "\"colors\"")
    private val catalogEntry = ribbon.replace("space", "Pigments.GROUP")
    private val fixedEntry = "static final TagKey<Item> WINTER = " +
        "TagKey.create(Registries.ITEM, new ResourceLocation(\"weather\", \"snow\"));"
    private fun tiles(text: String) = text.replace("Registries.ITEM", "Registries.BLOCK")
        .replace("TagKey<Item>", "TagKey<Block>").replace("label(", "tile(").replace("WINTER", "FROST")

    private fun badgeFiles(decl: String): Map<Path, String> {
        val include = if ("Pigments." in decl) "import example.inks.Pigments;" else ""
        return mapOf(ribbons to """
            package example.badges;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.resources.ResourceLocation;
            $include
            public final class Ribbons {
                $decl
            }
        """.trimIndent())
    }

    private fun tagTrial(
        decl: String, count: Int = 0, source: String? = null, extra: Map<Path, String> = witness(),
    ) {
        val untouched = extra + (source?.let { mapOf(pigments to it) } ?: emptyMap())
        val changes = badgeFiles(decl) + screenView()
        if (count == 0) return blockedView(changes, untouched)
        val input = changes + untouched
        put(input)
        val plan = Forge1192RegistryOwners.analyze(root)
        input.unchanged()
        assertTrue(plan.errors.isEmpty() && plan.refusals.isEmpty(), plan.toString())
        assertEquals(count + 1, plan.changes.size)
        assertTrue(plan.changes.all { it.ruleId == scoped && it.file in changes })
        assertEquals(plan, Forge1192RegistryOwners.apply(root))
        assertEquals(changes.getValue(picture).replace(name, "net.minecraft.core.Registry"), picture.readText())
        assertEquals(changes.getValue(ribbons)
            .replace("net.minecraft.core.registries.Registries", "net.minecraft.core.Registry")
            .replace("Registries.ITEM", "Registry.ITEM_REGISTRY")
            .replace("Registries.BLOCK", "Registry.BLOCK_REGISTRY"), ribbons.readText())
        untouched.unchanged()
    }

    @Test fun staticItemFactoryBindsItsResourceKey() = tagTrial(single, 1)
    @Test fun blockFactoryBindsOnlyTheBlockKey() = tagTrial(tiles(paired), 1)
    @Test fun importedConstantMustComeFromTheMainRoot() = tagTrial(catalogEntry, 1, shade)
    @Test fun renamedLiteralNamespaceHasTheSameProof() =
        tagTrial(tiles(catalogEntry.replace("GROUP", "HUE")), 1, shade.replace("GROUP", "HUE"))
    @Test fun aStaticFieldHasAnExplicitTagElement() = tagTrial(fixedEntry, 1)
    @Test fun oneWitnessMayProveEachOfTwoKeys() = tagTrial(fixedEntry + tiles(single), 2)
    @Test fun anAlreadyTypedLocationNeedsNoConstruction() = tagTrial(
        single.replace("String path", "ResourceLocation path").replace("new ResourceLocation(path)", "path"), 1,
    )
    @Test fun anotherPackageCannotReplaceTheNamespace() = tagTrial(
        catalogEntry, 1, shade, witness(java = "package other; class Pigments {}"),
    )

    @Test fun noDynamicNamespaceWithoutANonemptyProof() =
        tagTrial(ribbon.replace("String path", "String space, String path"))
    @Test fun theEmptyNamespaceDefaultsDifferently() = tagTrial(ribbon.replace("space", "\"\""))
    @Test fun emptyThroughAnImportedFinalIsStillEmpty() =
        tagTrial(catalogEntry, source = shade.replace("\"colors\"", "\"\""))
    @Test fun neverAcceptAMutableNamespaceByName() =
        tagTrial(catalogEntry, source = shade.replace(" final String", " String"))
    @Test fun noSiblingMaySupplyAProjectConstant() = tagTrial(catalogEntry, extra = witness(java = shade))
    @Test fun duplicateNamespaceOwnersBlockEvenWhenTheLiteralsMatch() =
        tagTrial(catalogEntry, source = shade, extra = witness(java = shade))
    @Test fun noNamespaceFromAPackageNamedLikeAType() =
        tagTrial(catalogEntry, source = shade, extra = witness(java = "package example; class inks {}"))
    @Test fun aHomeTypeMayShadowTheStringParameter() =
        tagTrial(single, extra = witness(java = "package example.badges; class String {}"))
    @Test fun shadowedCarrierStringCannotEstablishTheConstant() =
        tagTrial(catalogEntry, source = shade, extra = witness(java = "package example.inks; class String {}"))
    @Test fun noAmbientRegistryTypeInAFactory() =
        tagTrial(single, extra = witness(java = "package example.badges; class Registry {}"))
    @Test fun theWholeKeyFileRequiresAProof() =
        tagTrial(single + tiles(paired).replace(", path)", ", path.trim())"))
    @Test fun noInstanceKeyMethodAssumption() = tagTrial(single.removePrefix("static "))
    @Test fun aMutableTagFieldNeedsASeparateProof() = tagTrial(fixedEntry.replace("final ", ""))
    @Test fun aBroadReturnCannotReplaceTheTagType() = tagTrial(single.replace("TagKey<Item>", "Object"))
    @Test fun theLookupIsNotPermittedToEscapeIntoALocal() =
        tagTrial(single.replace("return ", "var raw = ").replace("; }", "; return raw; }"))
    @Test fun anImportedHelperCallIsNotALiteral() = tagTrial(
        catalogEntry, source = shade.replace("\"colors\";", "text(); static String text() { return \"colors\"; }"),
    )

    private fun mixedMenu(pkg: String) {
        val other = main.parent.resolve("$pkg/Status.java")
        val input = witness() + (main.resolve("cards/Ticket.java") to bagRecord) +
            (main.resolve("inventory/Rack.java") to inventoryMenu) +
            (other to status.replace("package example;", "package $pkg;"))
        put(input)
        val result = Forge1192RegistryOwners.analyze(root)
        assertTrue(result.errors.isEmpty() && result.changes.isEmpty(), result.toString())
        assertEquals("A nested Java witness requires a complete set of proved registry reads",
            result.refusals.single().reason)
        input.unchanged()
        assertEquals(result, Forge1192RegistryOwners.apply(root))
        input.unchanged()
    }

    @Test fun nestedMenuCannotUnlockAnEarlierUnrelatedRead() = mixedMenu("audit")
    @Test fun nestedMenuCannotUnlockALaterUnrelatedRead() = mixedMenu("unrelated")
}
