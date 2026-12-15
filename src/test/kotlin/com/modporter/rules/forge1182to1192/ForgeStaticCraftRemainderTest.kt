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

class ForgeStaticCraftRemainderTest {
    @TempDir
    lateinit var root: Path

    private val ownerPath = "src/main/java/orchard/OrchardFlasks.java"
    private val callerPath = "src/main/java/orchard/CraftRemainder.java"
    private val owner = """
        package orchard;

        import net.minecraft.world.item.Item;
        import net.minecraft.world.item.Items;
        import net.minecraftforge.fml.common.Mod;
        import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
        import net.minecraftforge.registries.DeferredRegister;
        import net.minecraftforge.registries.ForgeRegistries;
        import net.minecraftforge.registries.RegistryObject;

        @Mod("orchard")
        public final class OrchardFlasks {
            private static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, "orchard");
            public static final RegistryObject<Item> FILLED =
                ITEMS.register("filled_flask", () -> new Item(new Item.Properties().craftRemainder(Items.GLASS_BOTTLE)));

            public OrchardFlasks() {
                ITEMS.register(FMLJavaModLoadingContext.get().getModEventBus());
            }
        }
    """.trimIndent() + "\n"
    private val original = """
        package orchard;

        import net.minecraft.world.item.ItemStack;
        import net.minecraftforge.common.ForgeHooks;

        public final class CraftRemainder {
            public static ItemStack fromOwnDirect() {
                return ForgeHooks.getContainerItem(new ItemStack(OrchardFlasks.FILLED.get()));
            }

            public static ItemStack fromOwnLocal() {
                final ItemStack bottle = new ItemStack(OrchardFlasks.FILLED.get());
                return ForgeHooks.getContainerItem(bottle);
            }
        }
    """.trimIndent() + "\n"
    private val custom = """
        package orchard;
        import net.minecraft.world.item.Item;
        import net.minecraft.world.item.ItemStack;
        public final class OrchardFlask extends Item {
            public OrchardFlask(Item.Properties properties) { super(properties); }

            @Override
            public boolean hasContainerItem(ItemStack used) { return used.getCount() == 1; }
        }
    """.trimIndent() + "\n"

    @Test
    fun ordinaryKeepsTheForgeHandlerAndBothDistinctOriginalStackConstructions() {
        val registered = put(ownerPath, owner)
        val f = put(callerPath, original)
        val options = PipelineOptions(offline = true, resolveDeps = false)
        val a = MigrationEngine.run(root, context(), options, dryRun = true)
        assertEquals(listOf(2, 0, 0), listOf(a.totalChanges, a.totalSkipped, a.totalErrors))
        assertEquals(original, Files.readString(f))
        val p = MigrationEngine.run(root, context(), options)
        assertEquals(listOf(2, 0, 0), listOf(p.totalChanges, p.totalSkipped, p.totalErrors))
        assertEquals(after(original), Files.readString(f))
        assertEquals(owner, Files.readString(registered))
    }

    @Test
    fun provesTheSelectedKeyRatherThanRefusingAnUnrelatedAuthoredItem() {
        val customPath = put("src/main/java/orchard/OrchardFlask.java", custom)
        val registered = owner.replace("    public OrchardFlasks() {",
            "    public static final RegistryObject<Item> OTHER =\n" +
                "        ITEMS.register(\"different\", () -> new OrchardFlask(new Item.Properties()));\n\n" +
                "    public OrchardFlasks() {")
        val c = put(ownerPath, registered)
        val f = put(callerPath, original)
        val p = configured()
        val a = p.analyze(root)
        assertEquals(2, a.changes.size)
        assertEquals(emptyList(), a.skipped)
        assertEquals(original, Files.readString(f))
        assertEquals(a.changes, p.apply(root).changes)
        assertEquals(after(original), Files.readString(f))
        assertEquals(registered, Files.readString(c))
        assertEquals(custom, Files.readString(customPath))
    }

    @Test
    fun keepsAnUnboundedInputStackAndItsProofGroup() = hold(original.replace(
        "fromOwnLocal() {\n        final ItemStack bottle = new ItemStack(OrchardFlasks.FILLED.get());",
        "fromOwnLocal(ItemStack bottle) {"
    ))

    @Test
    fun keepsAnInputThatWasUsedForSomethingElse() = hold(original.replace(
        "        return ForgeHooks.getContainerItem(bottle);",
        "        bottle.shrink(1);\n        return ForgeHooks.getContainerItem(bottle);"
    ))

    @Test
    fun keepsAnInputFromAnAuthoredSelectedItemSubclass() {
        val f = put("src/main/java/orchard/OrchardFlask.java", custom)
        hold(original, owner.replace("new Item(new Item.Properties()", "new OrchardFlask(new Item.Properties()"))
        assertEquals(custom, Files.readString(f))
    }

    @Test
    fun keepsAnUnsupportedStaticImportWithoutPretendingItIsAStackGetter() = hold(original
        .replace("import net.minecraftforge.common.ForgeHooks;", "import static net.minecraftforge.common.ForgeHooks.getContainerItem;")
        .replace("ForgeHooks.getContainerItem(", "getContainerItem("))

    @Test
    fun keepsASeparateNativeStaticMethodReference() = hold(original.dropLast(2) + """
        |    public static java.util.function.UnaryOperator<ItemStack> callback() {
        |        return ForgeHooks::getContainerItem;
        |    }
        |}
        |""".trimMargin())

    @Test
    fun keepsAnInputWithoutClosedSourceRegistryCustody() {
        val alt = owner.replace("ITEMS.register(FMLJavaModLoadingContext.get().getModEventBus());",
            "/* registration lives elsewhere */")
        hold(original, alt)
    }

    @Test
    fun refusesAnAuthoredSameFqnForgeHooksClass() {
        val source = "package net.minecraftforge.common;\npublic final class ForgeHooks {}\n"
        val f = put("src/generated/java/net/minecraftforge/common/ForgeHooks.java", source)
        hold(original)
        assertEquals(source, Files.readString(f))
    }

    @Test
    fun refusesASecondUnprovedItemRegistrar() {
        val source = """
            package orchard;
            import net.minecraft.world.item.Item;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            public final class AnotherItemRegistrar {
                private static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, "orchard");
            }
        """.trimIndent() + "\n"
        val f = put("src/main/java/orchard/AnotherItemRegistrar.java", source)
        hold(original)
        assertEquals(source, Files.readString(f))
    }

    @Test
    fun keepsTheIndependentStackMethodOutOfThisRule() {
        val before = original.dropLast(2) + """
            |    public static ItemStack other(ItemStack value) { return value.getContainerItem(); }
            |}
            |""".trimMargin()
        val f = put(callerPath, before)
        put(ownerPath, owner)
        val p = configured()
        val a = p.analyze(root)
        assertEquals(2, a.changes.size)
        assertEquals(emptyList(), a.skipped)
        assertEquals(a.changes, p.apply(root).changes)
        assertEquals(after(before), Files.readString(f))
    }

    @Test
    fun ordinarySelectorDoesNotEnterClaimedOrSideRoutes() {
        assertNotNull(ForgeStaticCraftRemainder.select(context(), ForwardOutput(), claimed = false))
        assertNull(ForgeStaticCraftRemainder.select(context(), ForwardOutput(), claimed = true))
        assertNull(ForgeStaticCraftRemainder.select(context("1.18.1"), ForwardOutput(), claimed = false))
    }

    private fun after(text: String): String =
        text.replace("ForgeHooks.getContainerItem(", "ForgeHooks.getCraftingRemainingItem(")

    private fun hold(before: String, registered: String = owner) {
        val f = put(callerPath, before)
        val o = put(ownerPath, registered)
        val p = configured()
        val a = p.analyze(root)
        val b = p.apply(root)
        assertEquals(emptyList(), a.changes)
        assertEquals(emptyList(), a.errors)
        assertEquals(listOf("$callerPath: unproved static Forge crafting remainder input; calls left unchanged"), a.skipped)
        assertEquals(a.changes, b.changes)
        assertEquals(a.skipped, b.skipped)
        assertEquals(a.errors, b.errors)
        assertEquals(before, Files.readString(f))
        assertEquals(registered, Files.readString(o))
    }

    private fun configured() = assertNotNull(ForgeStaticCraftRemainder.select(context(), ForwardOutput(), claimed = false))

    private fun put(path: String, value: String): Path = root.resolve(path).also {
        Files.createDirectories(it.parent)
        Files.writeString(it, value)
    }

    private fun context(version: String = "1.18.2") = MigrationEngine.context(
        MigrationRoutes.planner.plan(PlatformCoordinate("forge", version), PlatformCoordinate("forge", "1.19.2")),
        allowExperimental = true,
    )
}
