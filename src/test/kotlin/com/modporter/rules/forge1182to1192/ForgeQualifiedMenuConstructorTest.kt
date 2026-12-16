package com.modporter.rules.forge1182to1192

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeQualifiedMenuConstructorTest {
    @TempDir lateinit var project: Path

    private val namespaces = """
        package pantry;
        public class Main { public static final String ID = "pantry"; }
    """.trimIndent() + "\n"

    private val registrar = """
        package pantry.init;
        import pantry.Main;
        import pantry.menu.Cabinet;
        import net.minecraft.world.inventory.AbstractContainerMenu;
        import net.minecraft.world.inventory.MenuType;
        import net.minecraftforge.registries.DeferredRegister;
        import net.minecraftforge.registries.ForgeRegistries;
        import net.minecraftforge.registries.RegistryObject;
        public class Menus {
            public static final DeferredRegister<MenuType<?>> TABLE = DeferredRegister.create(ForgeRegistries.CONTAINERS, Main.ID);
            public static final RegistryObject<MenuType<Cabinet>> CABINET = add("cabinet", Cabinet::new);

            private static <C extends AbstractContainerMenu> RegistryObject<MenuType<C>> add(String id, MenuType.MenuSupplier<C> factory) {
                return TABLE.register(id, () -> new MenuType<>(factory));
            }
        }
    """.trimIndent() + "\n"

    private val peer = """
        package pantry.menu;
        import net.minecraft.world.entity.player.Inventory;
        import net.minecraft.world.entity.player.Player;
        import net.minecraft.world.inventory.AbstractContainerMenu;
        public class Cabinet extends AbstractContainerMenu {
            public Cabinet(int id, Inventory inventory, int rows) { super(null, id); }
            public Cabinet(int id, Inventory inventory) { this(id, inventory, 2); }
            @Override public boolean stillValid(Player player) { return true; }
        }
    """.trimIndent() + "\n"

    private fun put(name: String, contents: String) = project.resolve(name).also {
        Files.createDirectories(it.parent)
        Files.writeString(it, contents)
    }

    private fun verify(accept: Boolean, ctor: String = peer, menus: String = registrar, extra: Pair<String, String>? = null) {
        val root = "src/main/java"
        val path = "$root/pantry/init/Menus.java"
        val files = linkedMapOf(
            put("$root/pantry/Main.java", namespaces) to namespaces,
            put("$root/pantry/menu/Cabinet.java", ctor) to ctor,
            put(path, menus) to menus,
        )
        extra?.let { files[put(it.first, it.second)] = it.second }
        val pass = ForgeRegistryFieldRenames().withOrdinaryImports(ForwardOutput()).withQualifiedRegisters(true)
        val found = pass.analyze(project)
        files.forEach { (p,b) -> assertEquals(b, Files.readString(p)) }
        assertEquals(found, pass.apply(project))
        if (accept) {
            assertEquals(1, found.changes.size)
            assertEquals(listOf("forge-typed-registry-handle-rename"), found.acceptedMatches)
            assertTrue(found.skipped.isEmpty())
            files[project.resolve(path)] = menus.replace(".CONTAINERS,", ".MENU_TYPES,")
        } else {
            assertTrue(found.changes.isEmpty() && found.acceptedMatches.isEmpty())
            assertEquals(listOf("$path: unproved qualified DeferredRegister field group"), found.skipped)
        }
        files.forEach { (p,b) -> assertEquals(b, Files.readString(p)) }
    }

    @Test fun exactPublicConstructorAndDifferentArityPeerAreUnchanged() = verify(true)
    @Test fun inexactBoxedIdIsHeld() = verify(false, ctor = peer.replace("Cabinet(int id, Inventory inventory) {",
        "Cabinet(Integer id, Inventory inventory) {"))
    @Test fun constructorVisibilityIsNotGuessed() = verify(false, ctor = peer.replace(
        "public Cabinet(int id, Inventory inventory) {", "private Cabinet(int id, Inventory inventory) {"))
    @Test fun competingFixedArityConstructorIsHeld() = verify(false, ctor = peer.replace(
        "@Override public boolean", "public Cabinet(int id, Object inventory) { super(null, id); }\n    @Override public boolean"))
    @Test fun potentiallyCompetingVarargsConstructorIsHeld() = verify(false, ctor = peer.replace(
        "@Override public boolean", "public Cabinet(int id, Inventory... inventory) { super(null, id); }\n    @Override public boolean"))
    @Test fun foreignInventoryImportIsHeld() = verify(false, ctor = peer.replace(
        "net.minecraft.world.entity.player.Inventory", "foreign.Inventory"))
    @Test fun generatedConstructorOwnerPeerIsHeld() = verify(false,
        extra = "src/generated/java/pantry/menu/Cabinet.java" to peer)
    @Test fun invalidResolutionDoesNotPartiallyRewriteAnotherHandle() = verify(false, menus = registrar.replace(
        "private static <C", "public static final RegistryObject<MenuType<Cabinet>> OTHER = add(\"other\", ForeignCabinet::new);\n\n    private static <C"))
}
