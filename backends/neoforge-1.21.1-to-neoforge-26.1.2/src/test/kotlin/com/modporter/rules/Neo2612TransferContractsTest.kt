package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612LegacyCargoTransfers
import com.modporter.rules.neoforge1211to2612.Neo2612LegacyPackagerTransfers
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.*

class Neo2612TransferContractsTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value) }

    @Test fun `slot owning wrappers defer the successful insert observer and reject delegated inventories`() {
        val api = temp.resolve("slots-api")
        val source = temp.resolve("slots")
        put(source, "gradle.properties", "mod_id=example\n")
        put(api, "net/minecraft/core/NonNullList.java", """
            package net.minecraft.core;
            public class NonNullList<T> extends java.util.ArrayList<T> {
                public static <T> NonNullList<T> withSize(int size,T initial) { return null; }
            }
        """)
        put(api, "net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public class ItemStack { public static final ItemStack EMPTY=null; public int getCount(){return 0;} }")
        put(api, "net/minecraft/world/level/block/entity/RandomizableContainerBlockEntity.java",
            "package net.minecraft.world.level.block.entity; public class RandomizableContainerBlockEntity { public boolean isEmpty() {return false;} }")
        put(api, "net/minecraft/world/level/block/entity/BlockEntityType.java", "package net.minecraft.world.level.block.entity; public class BlockEntityType<T> {}")
        put(api, "net/neoforged/neoforge/items/IItemHandler.java", "package net.neoforged.neoforge.items; public interface IItemHandler {}")
        put(api, "net/neoforged/neoforge/items/wrapper/InvWrapper.java", """
            package net.neoforged.neoforge.items.wrapper;
            import net.minecraft.world.item.ItemStack;
            public class InvWrapper implements net.neoforged.neoforge.items.IItemHandler {
                public InvWrapper(Object storage) {}
                public ItemStack insertItem(int slot, ItemStack stack, boolean test) { return stack; }
            }
        """)
        put(api, "net/neoforged/neoforge/capabilities/Capabilities.java", """
            package net.neoforged.neoforge.capabilities;
            public class Capabilities { public static class ItemHandler { public static final Object BLOCK = null; } }
        """)
        put(api, "net/neoforged/neoforge/capabilities/RegisterCapabilitiesEvent.java", """
            package net.neoforged.neoforge.capabilities;
            public class RegisterCapabilitiesEvent {
                public <T> void registerBlockEntity(Object capability, net.minecraft.world.level.block.entity.BlockEntityType<T> type,
                    java.util.function.BiFunction<T,Object,net.neoforged.neoforge.items.IItemHandler> create) {}
            }
        """)
        val code = """
            package example;
            import net.minecraft.core.NonNullList;
            import net.minecraft.world.item.ItemStack;
            import net.minecraft.world.level.block.entity.*;
            import net.neoforged.neoforge.capabilities.*;
            import net.neoforged.neoforge.items.wrapper.InvWrapper;
            class Store extends RandomizableContainerBlockEntity {
                private NonNullList<ItemStack> slots = NonNullList.withSize(9, ItemStack.EMPTY);
                private int delay;
                static BlockEntityType<Store> TYPE;
                NonNullList<ItemStack> getItems() { return slots; }
                void setItems(NonNullList<ItemStack> replacement) { this.slots = replacement; }
                public boolean locked() { return this.delay > 4; }
                public void reset(int ticks) { this.delay = ticks; }
                static void register(RegisterCapabilitiesEvent event) {
                    event.registerBlockEntity(Capabilities.ItemHandler.BLOCK, TYPE, (be, side) -> new Inventory(be));
                }
            }
            class Inventory extends InvWrapper {
                final Store box;
                Inventory(Store owner) { super(owner); this.box = owner; }
                @Override public ItemStack insertItem(int i, ItemStack offered, boolean probe) {
                    if (probe) { return super.insertItem(i, offered, true); }
                    else {
                        boolean vacant = box.isEmpty();
                        int before = offered.getCount();
                        offered = super.insertItem(i, offered, false);
                        if (vacant && before > offered.getCount()) {
                            if (!box.locked()) { box.reset(4); }
                        }
                        return offered;
                    }
                }
            }
        """.trimIndent()
        val file = put(source, "src/main/java/example/Store.java", code)
        fun convert(text: String): String {
            file.writeText(text)
            val solver = CombinedTypeSolver()
            val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
            solver.add(JavaParserTypeSolver(api, config))
            solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config))
            solver.add(ReflectionTypeSolver())
            val unit = JavaParser(config).parse(file).result.orElseThrow()
            val contract = com.modporter.rules.neoforge1211to2612.Neo2612TransferContracts()
            contract.plan(source, unit).forEach { it() }
            return unit.toString()
        }
        val converted = convert(code)
        assertContains(converted, "LegacyItemHandler.OwnedContainer")
        assertContains(converted, "LegacyItemHandler.afterCommit(() -> box.reset(4))")
        assertContains(converted, "return super.insertItem(i, offered, true);")
        assertContains(converted, "LegacyItemHandler.nativeOf(new Inventory(be))")
        val plain = code.substringBefore("class Inventory").replace("new Inventory(be)", "new InvWrapper(be)")
        assertContains(convert(plain), "VanillaContainerWrapper.of(be)")
        for (bad in listOf(code.replace("return slots;", "return getItems();"), code.replace("box.reset(4)", "box.reset(5)"),
            code.replace("super(owner)", "super(null)"), code.replace("box.reset(4);", "box.reset(4); box.reset(4);"),
            plain.replace("return slots;", "return getItems();"))) {
            assertFailsWith<IllegalArgumentException> { convert(bad) }
        }
    }

    @Test fun `the mounted inventory constructor prints and reparses the full native wrapper type`() {
        val api = temp.resolve("api")
        put(api, "net/neoforged/neoforge/items/wrapper/CombinedInvWrapper.java", """
            package net.neoforged.neoforge.items.wrapper;
            public class CombinedInvWrapper {
                public CombinedInvWrapper(Object[] children) {}
            }
        """.trimIndent())
        val solver = JavaParserTypeSolver(api)
        val parser = JavaParser(ParserConfiguration().setSymbolResolver(JavaSymbolSolver(solver)))
        val unit = LexicalPreservingPrinter.setup(parser.parse("""
            package com.example.kinetic.contraptions;
            import net.neoforged.neoforge.items.wrapper.CombinedInvWrapper;
            class MountedStorageManager {
                private CombinedInvWrapper allItems;
                void attachExternal(Object[] all) {
                    this.allItems = new CombinedInvWrapper(all);
                }
            }
        """.trimIndent()).result.orElseThrow())
        val pkg = "com.modporter.generated.example.v2612.transfer"

        Neo2612LegacyCargoTransfers.planExternalStorage(unit, pkg)!!.invoke()

        val output = LexicalPreservingPrinter.print(unit)
        assertTrue(parser.parse(output).isSuccessful, output)
        assertContains(output, "this.allItems = new $pkg.LegacyCombinedItemHandler(all);")
    }

    @Test fun `the unpacking API prints and reparses its default transactional method`() {
        val unit = LexicalPreservingPrinter.setup(StaticJavaParser.parse("""
            package example.api.packager.unpacking;
            public interface UnpackingHandler {
                Object REGISTRY = new Object();
                UnpackingHandler DEFAULT = null;
                boolean unpack(Object level, Object pos, Object state, Object side, Object stack, OrderContext orderContext, boolean simulate);
            }
        """.trimIndent()))
        val type = unit.getInterfaceByName("UnpackingHandler").orElseThrow()
        Neo2612LegacyPackagerTransfers.planClass(type, "com.modporter.generated.example.v2612.transfer")!!.invoke()

        val target = StaticJavaParser.parse(LexicalPreservingPrinter.print(unit))
            .getInterfaceByName("UnpackingHandler").orElseThrow()
        val method = target.getMethodsByName("unpackTransactional").single()
        assertTrue(method.isDefault)
        assertEquals("return false;", method.body.orElseThrow().statements.single().toString())
        assertTrue(target.getMethodsByName("unpack").single().body.isEmpty)
    }

    @Test fun `a combined index override routes native operations into transactional children`() {
        val source = temp.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        put(api, "net/neoforged/neoforge/items/IItemHandler.java",
            "package net.neoforged.neoforge.items; public interface IItemHandler { int getSlots(); }")
        put(api, "net/neoforged/neoforge/items/IItemHandlerModifiable.java",
            "package net.neoforged.neoforge.items; public interface IItemHandlerModifiable extends IItemHandler {}")
        put(api, "net/neoforged/neoforge/items/wrapper/CombinedInvWrapper.java", """
            package net.neoforged.neoforge.items.wrapper;
            import net.neoforged.neoforge.items.IItemHandlerModifiable;
            public class CombinedInvWrapper implements IItemHandlerModifiable {
                public CombinedInvWrapper(IItemHandlerModifiable... children) {}
                public int getSlots() { return 0; }
                protected int getIndexForSlot(int slot) { return -1; }
            }
        """.trimIndent())
        val input = """
            package example;
            import net.neoforged.neoforge.items.IItemHandlerModifiable;
            import net.neoforged.neoforge.items.wrapper.CombinedInvWrapper;
            final class Offset extends CombinedInvWrapper {
                private final int groupSize;
                private Offset(int groupSize, IItemHandlerModifiable... children) {
                    super(children);
                    this.groupSize = groupSize;
                }
                static CombinedInvWrapper make(int size, IItemHandlerModifiable... children) {
                    return size == 0 ? new CombinedInvWrapper(children) : new Offset(size, children);
                }
                @Override protected int getIndexForSlot(int slot) {
                    if (slot < 0) return -1;
                    return slot / groupSize;
                }
            }
        """.trimIndent()
        val file = put(source, "src/main/java/example/Offset.java", input)
        fun migrate(): com.modporter.core.pipeline.PassResult {
            val solver = CombinedTypeSolver()
            val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
            solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
            val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
            return Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
        }
        val stateful = input.replace("return slot / groupSize;", "return choose(slot);")
            .replace("    @Override protected", "    private int choose(int slot) { return slot; }\n    @Override protected")
        file.writeText(stateful)
        val refused = migrate()
        assertTrue(refused.errors.any { "transactional snapshot ownership" in it }, refused.errors.joinToString())
        assertEquals(stateful, file.readText())

        file.writeText(input)
        val result = migrate()
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        val adapter = "com.modporter.generated.example.v2612.transfer.LegacyCombinedItemHandler"
        assertContains(output, "extends $adapter")
        assertContains(output, "new $adapter(children)")
        assertContains(output, "return slot / groupSize;")
        val generated = source.resolve("src/main/java/${adapter.replace('.', '/')}.java").readText()
        assertContains(generated, "child(index).insert(getSlotFromIndex(slot, index), resource, amount, transaction)")
        assertContains(generated, "child(index).extract(getSlotFromIndex(slot, index), resource, amount, transaction)")
    }

    @Test fun `item handler query preserves single stack evaluation and rejects provider implementations`() {
        val source = temp.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        mapOf(
            "net/neoforged/neoforge/items/IItemHandler.java" to "package net.neoforged.neoforge.items; public interface IItemHandler { int getSlots(); }",
            "net/neoforged/neoforge/capabilities/ItemCapability.java" to "package net.neoforged.neoforge.capabilities; public class ItemCapability<T> {}",
            "net/neoforged/neoforge/capabilities/Capabilities.java" to """
                package net.neoforged.neoforge.capabilities;
                public class Capabilities { public static class ItemHandler {
                    public static final ItemCapability<net.neoforged.neoforge.items.IItemHandler> ITEM = new ItemCapability<>();
                } }
            """.trimIndent(),
            "net/minecraft/world/item/ItemStack.java" to """
                package net.minecraft.world.item;
                public class ItemStack {
                    public <T> T getCapability(net.neoforged.neoforge.capabilities.ItemCapability<T> capability) { return null; }
                }
            """.trimIndent()
        ).forEach { (name, value) -> put(api, name, value) }
        val file = put(source, "src/main/java/example/Consumer.java", """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.neoforged.neoforge.capabilities.Capabilities;
            import net.neoforged.neoforge.items.IItemHandler;
            class Consumer {
                static ItemStack stack() { return null; }
                int count() {
                    IItemHandler handler = stack().getCapability(Capabilities.ItemHandler.ITEM);
                    return handler == null ? 0 : handler.getSlots();
                }
            }
        """.trimIndent())
        fun run(): com.modporter.core.pipeline.PassResult {
            val solver = CombinedTypeSolver()
            val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
            solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
            val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
            return Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
        }
        val provider = put(source, "src/main/java/example/Provider.java", """
            package example;
            import net.neoforged.neoforge.items.IItemHandler;
            class Provider implements IItemHandler { public int getSlots() { return 1; } }
        """.trimIndent())
        val before = file.readText()
        val rejected = run()
        assertTrue(rejected.errors.any { "transactional snapshot ownership" in it }, rejected.errors.joinToString())
        assertEquals(before, file.readText())
        // Change this fixture into an unrelated provider before verifying the supported consumer contract.
        provider.writeText("package example; class Provider {}")
        val result = run()
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(file.readText().contains("IItemHandler handler = com.modporter.generated.example.v2612.transfer.LegacyItemHandler.of(stack())"), file.readText())
        assertTrue(file.readText().contains("import net.neoforged.neoforge.items.IItemHandler;"))
        assertFalse(file.readText().contains("Capabilities.ItemHandler.ITEM"))
        assertTrue(source.resolve("src/main/java/com/modporter/generated/example/v2612/transfer/LegacyItemHandler.java").exists())
    }

    @Test fun `a modifiable wrapper keeps its verified delegate for native and legacy operations`() {
        val source = temp.resolve("input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("api")
        put(api, "net/minecraft/world/item/ItemStack.java", "package net.minecraft.world.item; public class ItemStack {}")
        put(api, "net/neoforged/neoforge/items/IItemHandler.java", """
            package net.neoforged.neoforge.items;
            import net.minecraft.world.item.ItemStack;
            public interface IItemHandler {
                int getSlots();
                ItemStack getStackInSlot(int slot);
                int getSlotLimit(int slot);
                boolean isItemValid(int slot, ItemStack stack);
                ItemStack insertItem(int slot, ItemStack stack, boolean simulate);
                ItemStack extractItem(int slot, int amount, boolean simulate);
            }
        """.trimIndent())
        put(api, "net/neoforged/neoforge/items/IItemHandlerModifiable.java", """
            package net.neoforged.neoforge.items;
            import net.minecraft.world.item.ItemStack;
            public interface IItemHandlerModifiable extends IItemHandler { void setStackInSlot(int slot, ItemStack stack); }
        """.trimIndent())
        val wrapper = """
            package example;
            import net.minecraft.world.item.ItemStack;
            import net.neoforged.neoforge.items.IItemHandlerModifiable;
            class Wrapper implements IItemHandlerModifiable {
                private IItemHandlerModifiable child;
                Wrapper(IItemHandlerModifiable child) { this.child = child; }
                public int getSlots() { return child.getSlots(); }
                public ItemStack getStackInSlot(int slot) { return child.getStackInSlot(slot); }
                public int getSlotLimit(int slot) { return child.getSlotLimit(slot); }
                public boolean isItemValid(int slot, ItemStack stack) { return child.isItemValid(slot, stack); }
                public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) { return child.insertItem(slot, stack, simulate); }
                public ItemStack extractItem(int slot, int amount, boolean simulate) { return child.extractItem(slot, amount, simulate); }
                public void setStackInSlot(int slot, ItemStack stack) { child.setStackInSlot(slot, stack); }
            }
        """.trimIndent()
        val file = put(source, "src/main/java/example/Wrapper.java", wrapper)
        fun run(): com.modporter.core.pipeline.PassResult {
            val solver = CombinedTypeSolver()
            val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
            solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
            val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
            return Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
        }
        val rebound = wrapper.replace("child.setStackInSlot(slot, stack);", "child = null;")
        file.writeText(rebound)
        val refused = run()
        assertTrue(refused.errors.any { "transactional delegate is reassigned" in it }, refused.errors.joinToString())
        assertEquals(rebound, file.readText())
        file.writeText(wrapper)
        val result = run()
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        assertContains(output, "LegacyItemHandler.nativeOf(this.child);")
        assertContains(output, "child.setStackInSlot(slot, stack);")
    }

    @Test fun `block and entity item capability queries adapt modifiable container views and preserve single evaluation`() {
        val source = temp.resolve("cap-input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("cap-api")
        mapOf(
            "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos {}",
            "net/minecraft/core/Direction.java" to "package net.minecraft.core; public enum Direction { UP; }",
            "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState {}",
            "net/minecraft/world/level/block/entity/BlockEntity.java" to "package net.minecraft.world.level.block.entity; public class BlockEntity {}",
            "net/neoforged/neoforge/items/IItemHandler.java" to "package net.neoforged.neoforge.items; public interface IItemHandler { int getSlots(); }",
            "net/neoforged/neoforge/capabilities/BlockCapability.java" to "package net.neoforged.neoforge.capabilities; public class BlockCapability<T, C> {}",
            "net/neoforged/neoforge/capabilities/EntityCapability.java" to "package net.neoforged.neoforge.capabilities; public class EntityCapability<T, C> {}",
            "net/neoforged/neoforge/capabilities/Capabilities.java" to """
                package net.neoforged.neoforge.capabilities;
                public class Capabilities { public static class ItemHandler {
                    public static final BlockCapability<net.neoforged.neoforge.items.IItemHandler, net.minecraft.core.Direction> BLOCK = new BlockCapability<>();
                    public static final EntityCapability<net.neoforged.neoforge.items.IItemHandler, Void> ENTITY = new EntityCapability<>();
                    public static final EntityCapability<net.neoforged.neoforge.items.IItemHandler, net.minecraft.core.Direction> ENTITY_AUTOMATION = new EntityCapability<>();
                } }
            """.trimIndent(),
            "net/minecraft/world/level/Level.java" to """
                package net.minecraft.world.level;
                import net.minecraft.core.BlockPos;
                import net.minecraft.world.level.block.entity.BlockEntity;
                import net.minecraft.world.level.block.state.BlockState;
                import net.neoforged.neoforge.capabilities.BlockCapability;
                public class Level {
                    public <T, C> T getCapability(BlockCapability<T, C> cap, BlockPos pos, C ctx) { return null; }
                    public <T, C> T getCapability(BlockCapability<T, C> cap, BlockPos pos, BlockState state, BlockEntity be, C ctx) { return null; }
                }
            """.trimIndent(),
            "net/minecraft/world/entity/Entity.java" to """
                package net.minecraft.world.entity;
                import net.neoforged.neoforge.capabilities.EntityCapability;
                public class Entity {
                    public <T> T getCapability(EntityCapability<T, Void> cap) { return null; }
                    public <T, C> T getCapability(EntityCapability<T, C> cap, C ctx) { return null; }
                }
            """.trimIndent()
        ).forEach { (name, value) -> put(api, name, value) }
        val file = put(source, "src/main/java/example/Queries.java", """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.core.Direction;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;
            import net.neoforged.neoforge.capabilities.Capabilities;
            import net.neoforged.neoforge.items.IItemHandler;
            class Queries {
                IItemHandler queryBlock3(Level level, BlockPos pos, Direction side) {
                    return level.getCapability(Capabilities.ItemHandler.BLOCK, pos, side);
                }
                IItemHandler queryBlock5(Level level, BlockPos pos, BlockState state, BlockEntity be, Direction side) {
                    return level.getCapability(Capabilities.ItemHandler.BLOCK, pos, state, be, side);
                }
                IItemHandler queryEntity(Entity entity) {
                    return entity.getCapability(Capabilities.ItemHandler.ENTITY);
                }
                IItemHandler queryEntityAuto(Entity entity, Direction side) {
                    return entity.getCapability(Capabilities.ItemHandler.ENTITY_AUTOMATION, side);
                }
            }
        """.trimIndent())
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val result = Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = file.readText()
        val adapter = "com.modporter.generated.example.v2612.transfer.LegacyItemHandler"
        assertContains(output, "return $adapter.block(level, pos, side);")
        assertContains(output, "return $adapter.block(level, pos, state, be, side);")
        assertContains(output, "return $adapter.entity(entity);")
        assertContains(output, "return $adapter.entityAutomation(entity, side);")
        val generated = source.resolve("src/main/java/${adapter.replace('.', '/')}.java").readText()
        assertContains(generated, "class ModifiableContainer extends InvWrapper implements LegacyItemHandler")
        assertContains(generated, "class ModifiableWorldlyContainer extends SidedInvWrapper implements LegacyItemHandler")
        assertContains(generated, "class ModifiableDoubleChest extends CombinedInvWrapper implements LegacyItemHandler")
        assertContains(generated, "class ModifiablePlayerInventory extends PlayerInvWrapper implements LegacyItemHandler")
    }

    @Test fun `generated LegacyBlockEntityCapabilityQueries rewrites energy capability lookup for any mod`() {
        val source = temp.resolve("energy-input").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        val api = temp.resolve("energy-api")
        mapOf(
            "net/minecraft/core/BlockPos.java" to "package net.minecraft.core; public class BlockPos {}",
            "net/minecraft/core/Direction.java" to "package net.minecraft.core; public enum Direction { UP; }",
            "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState {}",
            "net/minecraft/world/level/block/entity/BlockEntity.java" to "package net.minecraft.world.level.block.entity; public class BlockEntity {}",
            "net/neoforged/neoforge/energy/IEnergyStorage.java" to "package net.neoforged.neoforge.energy; public interface IEnergyStorage {}",
            "net/neoforged/neoforge/capabilities/BlockCapability.java" to "package net.neoforged.neoforge.capabilities; public class BlockCapability<T, C> {}",
            "net/neoforged/neoforge/capabilities/Capabilities.java" to """
                package net.neoforged.neoforge.capabilities;
                public class Capabilities { public static class EnergyStorage {
                    public static final BlockCapability<net.neoforged.neoforge.energy.IEnergyStorage, net.minecraft.core.Direction> BLOCK = new BlockCapability<>();
                } }
            """.trimIndent(),
            "net/minecraft/world/level/Level.java" to """
                package net.minecraft.world.level;
                import net.minecraft.core.BlockPos;
                import net.minecraft.world.level.block.entity.BlockEntity;
                import net.minecraft.world.level.block.state.BlockState;
                import net.neoforged.neoforge.capabilities.BlockCapability;
                public class Level {
                    public <T, C> T getCapability(BlockCapability<T, C> cap, BlockPos pos, BlockState state, BlockEntity be, C ctx) { return null; }
                }
            """.trimIndent()
        ).forEach { (name, value) -> put(api, name, value) }
        val queries = put(source, "src/main/java/com/modporter/generated/example/compat/LegacyBlockEntityCapabilityQueries.java", """
            package com.modporter.generated.example.compat;
            import net.minecraft.core.BlockPos;
            import net.minecraft.core.Direction;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;
            import net.neoforged.neoforge.capabilities.BlockCapability;
            import net.neoforged.neoforge.capabilities.Capabilities;
            public class LegacyBlockEntityCapabilityQueries {
                @SuppressWarnings("unchecked")
                public static <T> T query(Level level, BlockCapability<T, Direction> cap, BlockPos pos, BlockState state, BlockEntity be, Direction side) {
                    if (cap == Capabilities.EnergyStorage.BLOCK) {
                        return (T) level.getCapability(Capabilities.EnergyStorage.BLOCK, pos, state, be, side);
                    }
                    return null;
                }
            }
        """.trimIndent())
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
        val result = Neo2612ApiTypesPass(context, { config }, { solver }).apply(source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val output = queries.readText()
        assertContains(output, "Capabilities.Energy.BLOCK")
        assertContains(output, "IEnergyStorage.of(energy)")
    }
}
