package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ForgeNestedRegistryBatchTest {
    @TempDir lateinit var project: Path
    private val constants = """
        package atelier;
        public final class Constants {
            public enum Names { ;
                public static final String MILL = "mill";
            }
        }
    """.trimIndent() + "\n"
    private val namespace = """
        package atelier;
        public final class BuildConfig { public static final String DOMAIN = "atelier"; }
    """.trimIndent() + "\n"
    private val register = """
        package atelier;
        import net.minecraft.world.inventory.MenuType;
        import net.minecraft.world.level.block.entity.BlockEntityType;
        import net.minecraftforge.common.extensions.IForgeMenuType;
        import net.minecraftforge.network.IContainerFactory;
        import net.minecraftforge.registries.DeferredRegister;
        import net.minecraftforge.registries.ForgeRegistries;
        import net.minecraftforge.registries.RegistryObject;
        import static atelier.BuildConfig.DOMAIN;
        import static atelier.Constants.Names.*;

        public final class Registration {
            public static final class Blocks {
                static final DeferredRegister<BlockEntityType<?>> ENTRIES =
                    DeferredRegister.create(ForgeRegistries.BLOCK_ENTITIES, DOMAIN);
            }
            public static final class Menus {
                static final DeferredRegister<MenuType<?>> ENTRIES = DeferredRegister.create(ForgeRegistries.CONTAINERS, DOMAIN);
                public static RegistryObject<MenuType<MillMenu>> SCREEN =
                    attach(MILL, (windowId, inventory, data) -> new MillMenu(windowId, inventory, data.readBlockPos()));

                private static <M extends MillMenu> RegistryObject<MenuType<M>> attach(String id, IContainerFactory<M> maker) {
                    return ENTRIES.register(id, () -> IForgeMenuType.create(maker));
                }
            }
        }
    """.trimIndent() + "\n"

    private fun directions(
        accept: Boolean,
        source: String = register,
        peer: String = constants,
        extra: Pair<String, String>? = null,
    ) {
        val leaves = linkedMapOf(
            "src/main/java/atelier/Registration.java" to source,
            "src/main/java/atelier/Constants.java" to peer,
            "src/generated/java/atelier/BuildConfig.java" to namespace,
        )
        if (extra != null) leaves[extra.first] = extra.second
        for ((name, value) in leaves) {
            val file = project.resolve(name)
            Files.createDirectories(file.parent)
            Files.writeString(file, value)
        }
        val pass = ForgeRegistryFieldRenames().withOrdinaryImports(ForwardOutput()).withQualifiedRegisters(true)
        val plan = pass.analyze(project)
        assertEquals(0, plan.errorCount)
        for ((name, value) in leaves) assertEquals(value, Files.readString(project.resolve(name)))
        val result = pass.apply(project)
        assertEquals(plan, result)
        if (accept) {
            assertEquals(listOf("BLOCK_ENTITIES", "CONTAINERS"), plan.changes.map { it.before })
            assertEquals(listOf("BLOCK_ENTITY_TYPES", "MENU_TYPES"), plan.changes.map { it.after })
            assertEquals(List(2) { "forge-typed-registry-handle-rename" }, plan.acceptedMatches)
            assertTrue(plan.skipped.isEmpty())
            leaves["src/main/java/atelier/Registration.java"] =
                source.replace(".BLOCK_ENTITIES,", ".BLOCK_ENTITY_TYPES,").replace(".CONTAINERS,", ".MENU_TYPES,")
            assertTrue(pass.analyze(project).changes.isEmpty())
        } else {
            assertTrue(plan.changes.isEmpty() && plan.acceptedMatches.isEmpty())
            assertEquals(1, plan.skipped.size)
            assertTrue(plan.skipped.single().startsWith("src/main/java/atelier/Registration.java:"))
        }
        for ((name, value) in leaves) assertEquals(value, Files.readString(project.resolve(name)))
    }

    @Test fun movesBothQualifiedNativeFieldsKeepingTheExtraDataFactory() = directions(true)

    @Test fun staticStarShadowHolds() = directions(false,
        peer = constants.replace("public static final String MILL", "public static final String ForgeRegistries = \"other\";\n                public static final String MILL"))

    @Test fun ambiguousPeerAcrossSourcesHolds() = directions(false,
        extra = "src/generated/java/atelier/Constants.java" to constants)

    @Test fun unsupportedMenuFactoryHoldsBothFields() =
        directions(false, source = register.replace("IForgeMenuType.create(maker)", "redirect(maker)"))

    @Test fun foreignStaticStarHolds() =
        directions(false, source = register.replace("import static atelier.Constants.Names.*", "import static foreign.Constants.Names.*"))

    @Test fun generatedStockOwnerHolds() = directions(false,
        extra = "src/generated/java/net/minecraftforge/registries/ForgeRegistries.java" to
            "package net.minecraftforge.registries; public final class ForgeRegistries {}")

    @Test fun oldHandleOnASecondPathHoldsTheWholeGroup() = directions(false,
        source = register.replace("public static final class Blocks {",
            "public static final class Blocks {\n            static Object other = ForgeRegistries.CONTAINERS;"))
}
