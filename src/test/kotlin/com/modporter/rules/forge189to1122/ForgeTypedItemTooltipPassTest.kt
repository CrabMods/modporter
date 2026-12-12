package com.modporter.rules.forge189to1122

import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoute
import com.modporter.routes.RouteStatus
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedItemTooltipPassTest {
    @TempDir lateinit var temp: Path
    private val provider = Forge189ToForge1122RulePackProvider()
    private val profile = ForgeTypedItemTooltipPass.profile
    private val context = MigrationRoute("test", "forge@1.8.9", "forge@1.12.2",
        listOf("forge189-forge1122"), "", RouteStatus.EXPERIMENTAL).let {
        MigrationContext(it, PlatformProfiles.get(it.source), PlatformProfiles.get(it.target), allowExperimental = true)
    }
    private fun manifest(): Path {
        val manifest = System.getenv("MODPORTER_FORGE189_ITEM_TOOLTIP_INPUTS")
        assumeTrue(!manifest.isNullOrBlank())
        return Path.of(requireNotNull(manifest))
    }
    private fun rule(path: Path = manifest()) = provider.create(context, PipelineOptions(
        routeRuleInputs = path, validatedRouteRuleInputProfile = profile)).single()
    private val call = "super.addInformation(value, player, lines, advanced);"
    private val prefix = """
        package sample;
        import java.util.List;
        import net.minecraft.item.*;
        import net.minecraft.entity.player.EntityPlayer;
        import net.minecraftforge.fml.relauncher.*;
    """.trimIndent() + "\n"

    private fun graph(tag: String, body: String = """lines.add("first");""", forwarded: String = call,
                      side: String = "@SideOnly(Side.CLIENT)", extra: String = ""): Path {
        val root = temp.resolve(tag)
        val p = Files.createDirectories(root.resolve("src/main/java/sample"))
        Files.writeString(p.resolve("Root.java"), prefix + """
            public class Root extends Item {
                @Override $side
                public void addInformation(ItemStack value, EntityPlayer player, List<String> lines, boolean advanced) {
                    $body
                }
                $extra
            }
        """.trimIndent())
        Files.writeString(p.resolve("Child.java"), prefix + """
            public final class Child extends Root {
                @SideOnly(Side.CLIENT) @Override
                public void addInformation(ItemStack value, EntityPlayer player, List lines, boolean advanced) {
                    $forwarded
                    lines.add("second");
                }
            }
        """.trimIndent().replace("\n", "\r\n"))
        return root
    }
    private fun files(root: Path) = listOf("Root", "Child").associate {
        root.resolve("src/main/java/sample/$it.java").let { p -> p to Files.readString(p) }
    }
    private fun held(root: Path, manifest: Path = manifest()) {
        val before = files(root)
        val r = rule(manifest).apply(root)
        assertTrue(r.acceptedMatches.isEmpty() && r.changes.isEmpty() &&
            (r.errors.isNotEmpty() || r.refusals.isNotEmpty()), r.toString())
        assertEquals(before,files(root))
    }
    @Test fun preserveBothSlotsAndRawSuperOrder() {
        val root = graph("pair")
        assertTrue(profile in provider.routeRuleInputProfiles)
        assertTrue(provider.create(context, PipelineOptions()).none { profile in it.registeredRuleIds })
        val before = files(root)
        val pass = rule()
        val dry = pass.analyze(root)
        assertEquals(listOf(profile,profile),dry.acceptedMatches,dry.toString())
        assertEquals(before,files(root))
        val r = pass.apply(root)
        assertEquals(dry.acceptedMatches,r.acceptedMatches,r.toString())
        val after = files(root)
        for ((path, code) in after) {
            assertEquals(2,code.split("public void addInformation(").size-1)
            assertEquals(1,code.split("net.minecraft.client.util.ITooltipFlag advanced").size-1)
            assertEquals(1,code.split("EntityPlayer player").size-1)
            assertTrue("net.minecraft.world.World player" in code)
            if (path.fileName.toString() == "Child.java") {
                assertEquals(2,code.split(call).size-1)
                assertTrue("\r\n\r\n    @java.lang.Override\r\n" in code)
            } else assertTrue("super.addInformation" !in code)
        }
        val idempotent = pass.apply(root)
        assertTrue(idempotent.errors.isEmpty() && idempotent.refusals.isEmpty() &&
            idempotent.changes.isEmpty(),idempotent.toString())
        assertEquals(after,files(root))
        val file = after.keys.first()
        val value = after.getValue(file)
        val at = value.lastIndexOf("first")
        assertTrue(at > value.indexOf("first"))
        Files.writeString(file,value.replaceRange(at,at+5,"other"))
        held(root)
    }
    @Test fun cannotSynthesizePlayerReadFlagOrDefaultParent() {
        held(graph("player","if (player != null) lines.clear();"))
        held(graph("flag","if (advanced) return;"))
        held(graph("default",call))
        held(graph("negate",forwarded=call.replace("advanced", "!advanced")))
        held(graph("null",forwarded=call.replace("player", "null")))
    }
    @Test fun cannotEscapeOrUseAnUnprovedStack() {
        held(graph("direct",extra="void direct() { addInformation(new ItemStack(this,0), null, null, false); }"))
        held(graph("indirect","ItemStack other = value; other.getItem();"))
        held(graph("constructor","new Object();"))
        held(graph("reference",extra="""
            interface Invocation { void go(ItemStack s, EntityPlayer p, List<String> list, boolean b); }
            Invocation bound() { return this::addInformation; }
        """.trimIndent()))
    }
    @Test fun requireClientAnnotationAndVerifiedCompilerRoles() {
        held(graph("server",side="@SideOnly(Side.SERVER)"))
        held(graph("none",side=""))
        val swapped = Files.readAllLines(manifest()).toMutableList()
        val old = swapped[1]
        swapped[1] = swapped[2]
        swapped[2] = old
        held(graph("wrong"),Files.writeString(temp.resolve("wrong.txt"),swapped.joinToString("\n") + "\n"))
    }
    @Test fun verifyScalarBoxingAndRejectAChangedReceiverOrEnumIdentity() {
        fun scalar(tag: String, field: String, expression: String): Path {
            val root = graph(tag, "lines.add(EnumChatFormatting.GOLD + StatCollector.translateToLocalFormatted(\"sample.count\", $expression));",
                extra = field)
            val file = files(root).keys.first()
            Files.writeString(file,Files.readString(file).replace("import java.util.List;",
                "import java.util.List;\nimport net.minecraft.util.EnumChatFormatting;\nimport net.minecraft.util.StatCollector;"))
            return root
        }
        val root = scalar("boxed","private final int count = 12;", "count")
        val r = rule().apply(root)
        assertEquals(2,r.changes.size,r.toString())
        val text = files(root).values.first()
        assertEquals(2,text.split("TextFormatting.GOLD + I18n.translateToLocalFormatted(\"sample.count\", count)").size-1)
        held(scalar("mutable","private int count = 12;", "count"))
        held(scalar("expression","private final int count = 12;", "count + 1"))
        held(scalar("enum","", "EnumChatFormatting.GOLD"))
    }
    @Test fun laterFailureRestoresEarlierWritesButDoesNotClobberReplacement() {
        val root = graph("rollback")
        val before = files(root)
        val first = before.keys.first()
        val second = before.keys.last()
        fun snapshots() = before.mapValues { Forge189SourcePreimage.capture(it.key) }
        val edits = before.mapValues { it.value + "\n// changed" }
        assertFailsWith<IllegalArgumentException> {
            Forge189SourceBatch.publish(snapshots(), edits) { staged ->
                require(staged.getValue(second) == before.getValue(second))
            }
        }
        assertEquals(before,files(root))
        assertFailsWith<java.io.IOException> {
            Forge189SourceBatch.publish(snapshots(), edits) { staged ->
                if (staged.getValue(second) != before.getValue(second)) {
                    Files.writeString(first,"external")
                    throw IllegalArgumentException("injected conflict")
                }
            }
        }
        assertEquals(before + (first to "external"),files(root))
        Files.list(first.parent).use { assertEquals(2L,it.count()) }
    }
}
