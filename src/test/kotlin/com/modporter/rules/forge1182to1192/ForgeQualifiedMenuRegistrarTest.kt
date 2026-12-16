package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ForgeQualifiedMenuRegistrarTest {
    @TempDir lateinit var project: Path

    private val namespace = """
        package pantry;
        import pantry.init.*;
        public class Main {
            public static final String ID = "pantry";
        }
    """.trimIndent() + "\n"

    private val registrar = """
        package pantry.init;
        import pantry.Main;
        import net.minecraft.world.inventory.AbstractContainerMenu;
        import net.minecraft.world.inventory.MenuType;
        import net.minecraftforge.registries.DeferredRegister;
        import net.minecraftforge.registries.ForgeRegistries;
        import net.minecraftforge.registries.RegistryObject;
        public class Menus {
            public static final DeferredRegister<MenuType<?>> TABLE = DeferredRegister.create(ForgeRegistries.CONTAINERS, Main.ID);
            public static final RegistryObject<MenuType<Cabinet>> SHORT = add("short", Cabinet::small);
            public static final RegistryObject<MenuType<Cabinet>> LONG = add("long", Cabinet::large);

            private static <C extends AbstractContainerMenu> RegistryObject<MenuType<C>> add(String id, MenuType.MenuSupplier<C> factory) {
                return TABLE.register(id, () -> new MenuType<>(factory));
            }
        }
    """.trimIndent() + "\n"

    private val cabinet = """
        package pantry.init;
        import net.minecraft.world.entity.player.Inventory;
        import net.minecraft.world.entity.player.Player;
        import net.minecraft.world.inventory.AbstractContainerMenu;
        public class Cabinet extends AbstractContainerMenu {
            private Cabinet(int id) { super(null, id); }
            public static Cabinet small(int id, Inventory inventory) { return small(id, inventory, 3); }
            public static Cabinet small(int id, Inventory inventory, int rows) { return new Cabinet(id); }
            public static Cabinet large(int id, Inventory inventory) { return new Cabinet(id); }
            @Override public boolean stillValid(Player player) { return true; }
        }
    """.trimIndent() + "\n"

    private fun write(path: String, text: String): Path {
        val file = project.resolve(path)
        Files.createDirectories(file.parent)
        return Files.writeString(file, text)
    }

    private fun verify(
        source: String = registrar,
        main: String = namespace,
        accept: Boolean,
        extra: Pair<String, String>? = null,
    ) {
        val files = linkedMapOf(
            write("src/main/java/pantry/Main.java", main) to main,
            write("src/main/java/pantry/init/Cabinet.java", cabinet) to cabinet,
            write("src/main/java/pantry/init/Menus.java", source) to source,
        )
        if (extra != null) files[write(extra.first, extra.second)] = extra.second
        val target = files.keys.last { it.fileName.toString() == "Menus.java" }
        val pass = ForgeRegistryFieldRenames().withOrdinaryImports(ForwardOutput()).withQualifiedRegisters(true)
        val first = pass.analyze(project)
        assertEquals(0, first.errorCount)
        files.forEach { (path, before) -> assertEquals(before, Files.readString(path)) }
        assertEquals(first, pass.apply(project))
        if (accept) {
            assertEquals(1, first.changes.size)
            assertEquals(listOf("forge-typed-registry-handle-rename"), first.acceptedMatches)
            assertTrue(first.skipped.isEmpty())
            files[target] = source.replace(".CONTAINERS,", ".MENU_TYPES,")
            val again = pass.analyze(project)
            assertTrue(again.changes.isEmpty() && again.skipped.isEmpty())
        } else {
            assertTrue(first.changes.isEmpty() && first.acceptedMatches.isEmpty())
            assertEquals(listOf("src/main/java/pantry/init/Menus.java: unproved qualified DeferredRegister field group"), first.skipped)
        }
        files.forEach { (path, expected) -> assertEquals(expected, Files.readString(path)) }
    }

    @Test fun keepsQualifiedNamespaceAndOverloadedFactory() = verify(accept = true)

    @Test fun mutableNamespaceStaysWhole() =
        verify(main = namespace.replace("static final String", "static String"), accept = false)

    @Test fun alternateHelperBehaviorStaysWhole() =
        verify(source = registrar.replace("register(id,", "register(id.trim(),"), accept = false)

    @Test fun branchFactoryStaysWhole() =
        verify(source = registrar.replace("new MenuType<>(factory)", "id.isEmpty() ? null : new MenuType<>(factory)"), accept = false)

    @Test fun anotherRegistryMemberReadStaysWhole() =
        verify(source = registrar.replace("class Menus {", "class Menus {\n    static Object fork = ForgeRegistries.MENU_TYPES;"), accept = false)

    @Test fun shadowingQualifierStaysWhole() =
        verify(source = registrar.replace("add(String id,", "add(String Main,").replace("register(id,", "register(Main,"), accept = false)

    @Test fun generatedDuplicateNamespaceOwnerStaysWhole() =
        verify(accept = false, extra = "src/generated/java/pantry/Main.java" to namespace)

    @Test fun mismatchedFactoryScopeStaysWhole() =
        verify(source = registrar.replace("Cabinet::large", "Provider::large"), accept = false)
}
