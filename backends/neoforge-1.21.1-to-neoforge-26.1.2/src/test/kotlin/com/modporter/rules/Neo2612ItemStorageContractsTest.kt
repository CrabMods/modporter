package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612ItemStorageContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, text: String) = root.resolve(name).also {
        it.parent.createDirectories(); it.writeText(text.trimIndent())
    }
    private val source = """
        package example;
        import net.neoforged.neoforge.items.ItemStackHandler;
        import net.minecraft.nbt.CompoundTag;
        import net.minecraft.core.HolderLookup;
        class Storage {
            int changed;
            private final ItemStackHandler handler = create();
            private ItemStackHandler create() {
                return new ItemStackHandler(size()) {
                    @Override public int getSlotLimit(int slot) { return 1; }
                    @Override protected void onContentsChanged(int slot) {
                        changed++;
                        super.onContentsChanged(slot);
                    }
                };
            }
            int size() { return 6; }
            private ItemStackHandler inventory() { return handler; }
            HolderLookup.Provider registries() { return null; }
            CompoundTag tag() { return null; }
            CompoundTag save() { return inventory().serializeNBT(registries()); }
            void load() {
                CompoundTag saved = new CompoundTag();
                saved.put("inventory", inventory().serializeNBT(registries()));
                inventory().deserializeNBT(registries(), saved.getCompound("inventory"));
            }
        }
    """.trimIndent()

    private fun run(label: String, text: String): Pair<com.modporter.core.pipeline.PassResult, Path> {
        val root = temp.resolve(label).createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        put(api, "net/minecraft/nbt/CompoundTag.java", "package net.minecraft.nbt; public class CompoundTag { " +
            "public boolean contains(String key) { return true; } public CompoundTag getCompound(String key) { return this; } " +
            "public CompoundTag put(String key, CompoundTag value) { return value; } }")
        put(api, "net/minecraft/core/HolderLookup.java", "package net.minecraft.core; public interface HolderLookup { interface Provider {} }")
        put(api, "net/neoforged/neoforge/items/ItemStackHandler.java", """
            package net.neoforged.neoforge.items;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.core.HolderLookup;
            public class ItemStackHandler {
                protected Object stacks;
                public ItemStackHandler() {} public ItemStackHandler(int size) {} public ItemStackHandler(java.util.List<Object> stacks) {}
                public int getSlotLimit(int slot) { return 64; }
                protected void onContentsChanged(int slot) {}
                public CompoundTag serializeNBT(HolderLookup.Provider provider) { return null; }
                public void deserializeNBT(HolderLookup.Provider provider, CompoundTag tag) {}
            }
        """)
        put(root, "src/main/java/example/Storage.java", text)
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(root) to root
    }

    private fun snapshot(root: Path) = Files.walk(root).use { stream -> stream.filter { it.isRegularFile() }
        .toList().associate { root.relativize(it).toString() to it.readText() } }

    @Test fun `construction and NBT adapters preserve SDK ABI and evaluate source expressions once`() {
        val (result, root) = run("accepted", source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Storage.java").readText()
        val parsed = StaticJavaParser.parse(output)
        val type = parsed.getClassByName("Storage").orElseThrow()
        assertEquals("ItemStackHandler", type.getMethodsByName("create").single().typeAsString)
        assertTrue(output.contains("new com.modporter.generated.example.v2612.transfer.LegacyItemStackHandler(size())"), output)
        assertTrue(output.contains("onCommittedContentsChanged(int slot)"), output)
        assertTrue(output.contains("super.onCommittedContentsChanged(slot)"), output)
        assertTrue(output.contains("LegacyItemStackHandler.serializeNBT(inventory(), registries())"), output)
        assertTrue(output.contains("LegacyItemStackHandler.deserializeNBT(inventory(), registries(), saved.getCompound"), output)
        // The handler compound read is proven 1.21.1-or-port data (lead decision: provenance per read site).
        assertTrue(result.notes.any { it.section == "26.1.2 item data provenance" && "inventory().serializeNBT(registries())" in it.text }, result.notes.joinToString())
        for ((name, count) in mapOf("size" to 1, "inventory" to 3, "registries" to 3, "tag" to 0)) {
            assertEquals(count, parsed.findAll(com.github.javaparser.ast.expr.MethodCallExpr::class.java).count { it.nameAsString == name })
        }
        assertTrue(root.resolve("src/main/java/com/modporter/generated/example/v2612/transfer/LegacyItemStackHandler.java").isRegularFile())
        assertTrue(root.resolve("src/main/java/com/modporter/generated/example/v2612/transfer/LegacyItemHandler.java").isRegularFile())
    }

    @Test fun `a nested block inventory can read older root entries only with proven Items writers`() {
        put(temp.resolve("api"), "net/minecraft/world/level/block/entity/BlockEntity.java", """
            package net.minecraft.world.level.block.entity;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.core.HolderLookup;
            public class BlockEntity {
                protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {}
                protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {}
            }
        """)
        val storage = """
            package example;
            import net.neoforged.neoforge.items.ItemStackHandler;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.core.HolderLookup;
            class Storage extends net.minecraft.world.level.block.entity.BlockEntity {
                private final ItemStackHandler handler = new ItemStackHandler(4);
                @Override public void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
                    super.loadAdditional(tag, registries);
                    CompoundTag section;
                    if (tag.contains("Storage")) section = tag.getCompound("Storage");
                    else section = tag;
                    handler.deserializeNBT(registries, section);
                }
                @Override public void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
                    super.saveAdditional(tag, registries);
                    tag.put("Storage", handler.serializeNBT(registries));
                }
                String dynamicKey() { return "Items"; }
            }
        """.trimIndent()
        val (result, root) = run("root-fallback", storage)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(result.notes.any { "root handler fallback" in it.text && "Items" in it.text }, result.notes.joinToString())
        assertContains(root.resolve("src/main/java/example/Storage.java").readText(), "LegacyItemStackHandler.deserializeNBT")
        val write = """tag.put("Storage", handler.serializeNBT(registries));"""
        for ((label, bad) in listOf(
            "unmarked" to """$write tag.put("Items", new CompoundTag());""",
            "dynamic" to """$write tag.put(dynamicKey(), new CompoundTag());""",
            "unpaired" to write.replace("Storage", "Other"),
            "foreign" to """tag.put("Storage", new CompoundTag());"""
        )) {
            val (refused, input) = run(label, storage.replace(write, bad))
            assertTrue(refused.errors.any { "item data provenance" in it }, "$label: ${refused.errors}")
            assertEquals(storage.replace(write, bad), input.resolve("src/main/java/example/Storage.java").readText())
        }
    }

    @Test fun `an optional source inventory saves marked data or an empty compound`() {
        val withOptional = source.replace(
            "saved.put(\"inventory\", inventory().serializeNBT(registries()));",
            """
                CompoundTag itemData = java.util.Optional.of(inventory())
                    .map(value -> value.serializeNBT(registries()))
                    .orElse(new CompoundTag());
                saved.put("inventory", itemData);
            """.trimIndent()
        )
        val (result, root) = run("optional", withOptional)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Storage.java").readText()
        assertContains(output, "LegacyItemStackHandler.serializeNBT(value, registries())")
        assertContains(output, ".orElse(new CompoundTag())")
    }

    @Test fun `a local map callback retains ownership of the handlers inserted before iteration`() {
        val withMap = source.replace(
            "inventory().deserializeNBT(registries(), saved.getCompound(\"inventory\"));",
            """
                java.util.Map<String, ItemStackHandler> handlers = new java.util.HashMap<>();
                handlers.put("inventory", inventory());
                handlers.forEach((key, value) -> value.deserializeNBT(registries(), saved.getCompound("inventory")));
            """.trimIndent()
        )
        val (result, root) = run("local-map", withMap)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Storage.java").readText()
        assertContains(output, "LegacyItemStackHandler.deserializeNBT(value, registries(), saved.getCompoundOrEmpty(\"inventory\"))")
    }

    @Test fun `a stack limit override without state writes keeps its call site and a writing one refuses`() {
        val limit = """
            @Override public int getSlotLimit(int slot) { return 1; }
                    protected int getStackLimit(int slot, net.minecraft.world.item.ItemStack stack) {
                        int limit = super.getStackLimit(slot, stack);
                        if (stack.isEmpty()) { limit = 1; }
                        return Math.min(1, limit);
                    }
        """.trimIndent()
        fun api(root: Path) {
            put(temp.resolve("api"), "net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public final class ItemStack { public boolean isEmpty() { return false; } }")
            put(temp.resolve("api"), "net/neoforged/neoforge/items/ItemStackHandler.java", """
                package net.neoforged.neoforge.items;
                import net.minecraft.nbt.CompoundTag;
                import net.minecraft.core.HolderLookup;
                public class ItemStackHandler {
                    protected Object stacks;
                    public ItemStackHandler() {} public ItemStackHandler(int size) {} public ItemStackHandler(java.util.List<Object> stacks) {}
                    public int getSlotLimit(int slot) { return 64; }
                    protected int getStackLimit(int slot, net.minecraft.world.item.ItemStack stack) { return 64; }
                    protected void onContentsChanged(int slot) {}
                    public CompoundTag serializeNBT(HolderLookup.Provider provider) { return null; }
                    public void deserializeNBT(HolderLookup.Provider provider, CompoundTag tag) {}
                }
            """)
        }
        api(temp)
        val accepted = source.replace("@Override public int getSlotLimit(int slot) { return 1; }", limit)
        val (result, root) = runWithApi("limit", accepted)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Storage.java").readText()
        assertTrue(output.contains("int limit = super.getStackLimit(slot, stack);"), output)
        val (refused, refusedRoot) = runWithApi("limit-write", accepted.replace("limit = 1;", "changed = 1;"))
        assertTrue(refused.errors.any { "Item storage getStackLimit writes state outside the transaction journal" in it }, refused.errors.joinToString())
        assertEquals(accepted.replace("limit = 1;", "changed = 1;"), refusedRoot.resolve("src/main/java/example/Storage.java").readText())
    }

    @Test fun `forwarding super getSlots override is accepted while custom getSlots still refuses`() {
        val api = temp.resolve("api")
        put(api, "net/minecraft/nbt/CompoundTag.java", "package net.minecraft.nbt; public class CompoundTag { " +
            "public CompoundTag getCompound(String key) { return this; } public CompoundTag put(String key, CompoundTag value) { return value; } }")
        put(api, "net/minecraft/core/HolderLookup.java", "package net.minecraft.core; public interface HolderLookup { interface Provider {} }")
        put(api, "net/neoforged/neoforge/items/ItemStackHandler.java", """
            package net.neoforged.neoforge.items;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.core.HolderLookup;
            public class ItemStackHandler {
                protected Object stacks;
                public ItemStackHandler() {} public ItemStackHandler(int size) {} public ItemStackHandler(java.util.List<Object> stacks) {}
                public int getSlots() { return 0; }
                public int getSlotLimit(int slot) { return 64; }
                protected void onContentsChanged(int slot) {}
                public CompoundTag serializeNBT(HolderLookup.Provider provider) { return null; }
                public void deserializeNBT(HolderLookup.Provider provider, CompoundTag tag) {}
            }
        """)
        val forwarding = source.replace(
            "@Override public int getSlotLimit(int slot) { return 1; }",
            "public int getSlots() { return super.getSlots(); }"
        )
        val (ok, okRoot) = runWithApi("forwarding-getslots", forwarding)
        assertTrue(ok.errors.isEmpty(), ok.errors.joinToString())
        assertContains(okRoot.resolve("src/main/java/example/Storage.java").readText(), "LegacyItemStackHandler")

        val custom = source.replace(
            "@Override public int getSlotLimit(int slot) { return 1; }",
            "public int getSlots() { return 4; }"
        )
        val (bad, badRoot) = runWithApi("custom-getslots", custom)
        assertTrue(bad.errors.any { "Item storage override needs explicit journal transport" in it }, bad.errors.joinToString())
        assertEquals(custom, badRoot.resolve("src/main/java/example/Storage.java").readText())
    }

    /** [run] without rewriting the shared API stubs this test replaced. */
    private fun runWithApi(label: String, text: String): Pair<com.modporter.core.pipeline.PassResult, Path> {
        val root = temp.resolve(label).createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        put(api, "net/minecraft/nbt/CompoundTag.java", "package net.minecraft.nbt; public class CompoundTag { " +
            "public CompoundTag getCompound(String key) { return this; } public CompoundTag put(String key, CompoundTag value) { return value; } }")
        put(api, "net/minecraft/core/HolderLookup.java", "package net.minecraft.core; public interface HolderLookup { interface Provider {} }")
        put(root, "src/main/java/example/Storage.java", text)
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        return Neo2612ApiTypesPass(context, { config }, { solver }).apply(root) to root
    }

    @Test fun `a client-only notification may read the backing list and any other access refuses`() {
        val api = temp.resolve("api")
        put(api, "net/minecraft/world/level/Level.java", "package net.minecraft.world.level; public class Level { public boolean isClientSide; }")
        put(api, "net/minecraft/world/level/block/entity/BlockEntity.java",
            "package net.minecraft.world.level.block.entity; public class BlockEntity { protected net.minecraft.world.level.Level level; }")
        put(api, "net/neoforged/neoforge/items/ItemStackHandler.java", """
            package net.neoforged.neoforge.items;
            public class ItemStackHandler {
                protected java.util.List<Object> stacks;
                public ItemStackHandler() {} public ItemStackHandler(int size) {}
                protected void onContentsChanged(int slot) {}
            }
        """)
        val basin = """
            package example;
            import net.neoforged.neoforge.items.ItemStackHandler;
            class Storage extends net.minecraft.world.level.block.entity.BlockEntity {
                Object shown;
                private final ItemStackHandler handler = new ItemStackHandler() {
                    @Override protected void onContentsChanged(int slot) {
                        if (level != null && level.isClientSide) {
                            shown = stacks.get(0);
                        }
                    }
                };
            }
        """.trimIndent()
        val (accepted, root) = runWithApi("client-read", basin)
        assertTrue(accepted.errors.isEmpty(), accepted.errors.joinToString())
        assertTrue(root.resolve("src/main/java/example/Storage.java").readText().contains("protected void onCommittedContentsChanged(int slot)"))
        val refusals = listOf(
            basin.replace("level != null && level.isClientSide", "level != null"),
            basin.replace("level != null && level.isClientSide", "level != null && !level.isClientSide"),
            basin.replace("level != null && level.isClientSide", "level.hashCode() != 0 && level.isClientSide"),
            basin.replace("shown = stacks.get(0);", "stacks.set(0, shown);"))
        for ((index, text) in refusals.withIndex()) {
            val (refused, refusedRoot) = runWithApi("client-read-refused-$index", text)
            assertTrue(refused.errors.any { "Direct item storage access needs explicit snapshot ownership" in it }, refused.errors.joinToString())
            assertEquals(text, refusedRoot.resolve("src/main/java/example/Storage.java").readText())
        }
    }

    @Test fun `a named storage subclass inherits the journal and its unjournaled members refuse`() {
        // Beyond the Veil FlaskBE.FlaskStackHandler: a block entity's handler class with a final shape and pure queries.
        val flask = """
            package example;
            import net.neoforged.neoforge.items.ItemStackHandler;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.core.HolderLookup;
            class Storage {
                enum Shape { SMALL, LARGE; boolean items() { return this == LARGE; } }
                private final ItemStackHandler handler = create(Shape.LARGE);
                static ItemStackHandler create(Shape shape) { return new Handler(shape); }
                HolderLookup.Provider registries() { return null; }
                void load() {
                    CompoundTag saved = new CompoundTag();
                    saved.put("stack", handler.serializeNBT(registries()));
                    handler.deserializeNBT(registries(), saved.getCompound("stack"));
                }
                static class Handler extends ItemStackHandler {
                    private final Shape shape;
                    Handler(Shape shape) { this.shape = shape; }
                    @Override public int getSlotLimit(int slot) { return shape.items() ? 16 : 0; }
                    @Override protected void onContentsChanged(int slot) { super.onContentsChanged(slot); }
                }
            }
        """.trimIndent()
        val (result, root) = run("subclass", flask)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = root.resolve("src/main/java/example/Storage.java").readText()
        assertTrue(output.contains("static class Handler extends com.modporter.generated.example.v2612.transfer.LegacyItemStackHandler"), output)
        assertTrue(output.contains("protected void onCommittedContentsChanged(int slot) { super.onCommittedContentsChanged(slot); }"), output)
        assertTrue(output.contains("return shape.items() ? 16 : 0;"), output)
        assertTrue(output.contains("LegacyItemStackHandler.serializeNBT(handler, registries())"), output)
        assertTrue(output.contains("LegacyItemStackHandler.deserializeNBT(handler, registries(), saved.getCompound"), output)
        assertTrue(root.resolve("src/main/java/com/modporter/generated/example/v2612/transfer/LegacyItemStackHandler.java").isRegularFile())
        val rebound = flask.replace("private final ItemStackHandler handler = create(Shape.LARGE);", "Handler handler = new Handler(Shape.LARGE);")
        val (reboundResult, reboundRoot) = run("rebound-subclass", rebound)
        assertTrue(reboundResult.errors.isEmpty(), reboundResult.errors.joinToString())
        val reboundOutput = reboundRoot.resolve("src/main/java/example/Storage.java").readText()
        assertContains(reboundOutput, "handler.serializeNBT(registries())")
        assertContains(reboundOutput, "handler.deserializeNBT(registries(), saved.getCompound")
        val journal = reboundRoot.resolve("src/main/java/com/modporter/generated/example/v2612/transfer/LegacyItemStackHandler.java").readText()
        assertContains(journal, "public CompoundTag serializeNBT(HolderLookup.Provider registries)")
        assertContains(journal, "public void deserializeNBT(HolderLookup.Provider registries, CompoundTag nbt)")
        val refusals = mapOf(
            "field shape is not final" to flask.replace("private final Shape shape;", "private Shape shape;"),
            "reads the backing list" to flask.replace("{ super.onContentsChanged(slot); }", "{ Object first = stacks; }"),
            "replaces the backing list" to flask.replace("this.shape = shape; }", "this.shape = shape; stacks = null; }"),
            "aliases a list the journal does not own" to flask.replace("Handler(Shape shape) { this.shape", "Handler(Shape shape) { super(java.util.List.of()); this.shape"),
            "method reset writes or answers outside" to flask.replace("@Override public int getSlotLimit", "void reset() {}\n        @Override public int getSlotLimit"),
            "An anonymous subclass of a named item storage subclass" to flask.replace("return new Handler(shape);", "return new Handler(shape) {};"))
        for ((reason, text) in refusals) {
            val (refused, refusedRoot) = run("subclass-" + reason.replace(' ', '-'), text)
            assertTrue(refused.errors.any { reason in it }, "$reason: " + refused.errors.joinToString())
            assertEquals(text, refusedRoot.resolve("src/main/java/example/Storage.java").readText())
        }
    }

    @Test fun `unjournaled overrides protected storage writes and aliased lists refuse every Java write`() {
        val variants = listOf(
            source.replace("getSlotLimit", "getSlots"),
            source.replace("changed++;", "this.stacks = null; changed++;"),
            source.replace("new ItemStackHandler(size())", "new ItemStackHandler(java.util.List.of())"),
            source.replace("return 1;", "return changed++;"),
            source.replace("int changed;", "int changed; java.util.function.Supplier<ItemStackHandler> factory = ItemStackHandler::new;"),
            // A handler the project may not have created (a non-private, non-final field) would reach LegacyItemStackHandler's refusal.
            source.replace("private ItemStackHandler inventory() { return handler; }", "private ItemStackHandler inventory() { return other; } ItemStackHandler other;"))
        for ((index, text) in variants.withIndex()) {
            val (result, root) = run("refused-$index", text)
            assertTrue(result.errors.isNotEmpty(), "unsupported storage accepted: $text")
            assertEquals(text, root.resolve("src/main/java/example/Storage.java").readText())
            assertEquals(2, snapshot(root).size)
        }
    }
}
