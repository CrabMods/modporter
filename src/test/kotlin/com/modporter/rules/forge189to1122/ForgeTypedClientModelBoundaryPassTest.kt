package com.modporter.rules.forge189to1122

import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoute
import com.modporter.routes.RouteStatus
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedClientModelBoundaryPassTest {
    @TempDir lateinit var temp: Path
    private val provider = Forge189ToForge1122RulePackProvider()
    private val profile = ForgeTypedClientModelBoundary.profile
    private val context = MigrationRoute("test", "forge@1.8.9", "forge@1.12.2",
        listOf("forge189-forge1122"), "", RouteStatus.EXPERIMENTAL).let {
        MigrationContext(it, PlatformProfiles.get(it.source), PlatformProfiles.get(it.target), allowExperimental = true)
    }
    private fun options(): PipelineOptions {
        val manifest = System.getenv("MODPORTER_FORGE189_CLIENT_BOUNDARY_INPUTS")
        assumeTrue(!manifest.isNullOrBlank())
        return PipelineOptions(routeRuleInputs = Path.of(requireNotNull(manifest)),
            validatedRouteRuleInputProfile = profile)
    }
    private fun rule() = provider.create(context, options()).single()
    private fun source(name: String, annotation: String = "@SideOnly(Side.CLIENT)", contract: String = "",
                       variant: String = "inventory", expression: String = "keys[i]", extra: String = ""): Path {
        val root = temp.resolve(name)
        val p = Files.createDirectories(root.resolve("src/main/java/api"))
        Files.writeString(p.resolve("Callback.java"), """
            package api;
            import net.minecraftforge.fml.relauncher.*;
            public interface Callback {
                @SideOnly(Side.CLIENT) void install();
                $contract
            }
        """.trimIndent())
        Files.writeString(p.resolve("Widget.java"), """
            package api;
            import net.minecraft.block.Block;
            import net.minecraft.item.ItemBlock;
            import net.minecraftforge.fml.relauncher.*;
            import net.minecraftforge.client.model.ModelLoader;
            import net.minecraft.client.resources.model.ModelResourceLocation;
            public class Widget extends ItemBlock implements Callback {
                public Widget(Block b) { super(b); }
                public String[] keys() { return new String[] { "space:Item" }; }
                @Override $annotation public void install() {
                    String[] keys = keys();
                    for (int i=0; i<keys.length; i++) {
                        ModelLoader.setCustomModelResourceLocation(this, i, new ModelResourceLocation($expression, "$variant"));
                    }
                }
                $extra
            }
        """.trimIndent())
        Files.writeString(p.resolve("Caller.java"), """
            package api;
            import net.minecraft.block.Block;
            import net.minecraftforge.fml.common.registry.GameRegistry;
            public final class Caller {
                public static void call(Block b) {
                    GameRegistry.registerBlock(b, Widget.class, "sample");
                }
            }
        """.trimIndent())
        return root
    }
    private fun files(root: Path) = listOf("Caller", "Callback", "Widget").associateWith {
        Files.readString(root.resolve("src/main/java/api/$it.java"))
    }
    private fun hold(root: Path) {
        val before = files(root)
        val r = rule().apply(root)
        assertTrue(r.changes.isEmpty() && r.acceptedMatches.isEmpty() &&
            (r.errors.isNotEmpty() || r.refusals.isNotEmpty()), r.toString())
        assertEquals(before,files(root))
    }
    @Test fun retainExactUnresolvedClientBodyAndOnlyBindRegistration() {
        val root = source("client")
        val old = files(root)
        assertTrue(profile in provider.routeRuleInputProfiles)
        assertTrue(provider.create(context, PipelineOptions()).none { profile in it.registeredRuleIds })
        val pass = rule()
        val dry = pass.analyze(root)
        assertEquals(listOf(profile),dry.acceptedMatches,dry.toString())
        assertEquals(old,files(root))
        val result = pass.apply(root)
        assertEquals(dry.acceptedMatches,result.acceptedMatches)
        val now = files(root)
        assertEquals(old - "Caller",now - "Caller")
        assertTrue("new api.Widget(fresh)" in now.getValue("Caller"))
        assertTrue("Unresolved client model key left unchanged" in result.toString())
        assertTrue("space:Item" in now.getValue("Widget"))
    }
    @Test fun rejectActiveInterfaceMembers() {
        hold(source("field",contract = "Object CONSTANT = new Object();"))
        hold(source("default",contract = "default void prepare() {}"))
        hold(source("static",contract = "static void begin() {}"))
    }
    @Test fun rejectWrongSideAndOtherRoles() {
        hold(source("none",annotation = ""))
        hold(source("server",annotation = "@SideOnly(Side.SERVER)"))
        hold(source("other",variant = "other"))
        hold(source("receiver",expression = "keys[0]"))
    }
    @Test fun requireExactPairOfDiagnostics() {
        hold(source("extra",extra = "public ModelResourceLocation also() { return null; }"))
        hold(source("another",extra = "public void more(Block b) { b.getBlockBoundsMinX(); }"))
    }
}
